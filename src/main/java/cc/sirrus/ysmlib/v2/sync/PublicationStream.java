package cc.sirrus.ysmlib.v2.sync;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/** Connection-confined, bounded assembly of immutable typed operations. Sequence order and
 * publication order are independent. A delta belongs to the authority at its first fragment,
 * not whichever snapshot happens to be current when the last fragment arrives. */
public final class PublicationStream<P, O> {
    public record Batch<P, O>(P baseline, List<O> operations, boolean drifted) {}
    /** Fragment accounting is part of the duplicate identity.  Otherwise a
     * replay with the same operation but a different declared byte count could
     * bypass the transfer budget because only the first count is charged. */
    private record Part<O>(boolean terminal, int bytes, int collection, int records, O operation) {}
    private final int maxFragments;
    private final long maxBytes;
    private final int[] limits;
    private long highWater;
    private Transfer active;

    public PublicationStream(int maxFragments, long maxBytes, int... limits) {
        if (maxFragments <= 0 || maxBytes <= 0 || limits.length == 0) throw new IllegalArgumentException("Invalid publication limits");
        this.maxFragments = maxFragments;
        this.maxBytes = maxBytes;
        this.limits = limits.clone();
        for (int limit : limits) if (limit <= 0) throw new IllegalArgumentException("Invalid record limit");
    }

    /** Clear incomplete coverage, but never permit an old transfer ID to be replayed. */
    public void clear() { active = null; }

    public Optional<Batch<P, O>> accept(boolean full, long id, int sequence, boolean terminal,
                                        int bytes, int collection, int records, O operation, P current) throws IOException {
        try {
            if (id == 0 || sequence < 0 || sequence >= maxFragments || bytes < 0 || records < 1
                    || collection < 0 || collection >= limits.length) throw new IOException("Invalid publication fragment");
            if (active == null) {
                if (highWater == 0 && (!full || id != 1)) throw new IOException("First publication must be full transfer 1");
                if (Long.compareUnsigned(id, highWater) <= 0) throw new IOException("Publication ID is not strictly increasing");
                if (!full && current == null) throw new IOException("Missing delta baseline");
                active = new Transfer(full, current);
                highWater = id;
            } else if (id != highWater || active.full != full) {
                throw new IOException("Overlapping publications");
            }
            if (!full && active.baseline != current) active.drifted = true;
            active.add(sequence, bytes, new Part<>(terminal, bytes, collection, records,
                    Objects.requireNonNull(operation)));
            if (active.parts.size() != active.expected) return Optional.empty();
            var completed = active;
            active = null;
            return Optional.of(new Batch<>(completed.baseline,
                    completed.parts.values().stream().map(Part::operation).toList(), completed.drifted));
        } catch (IOException | RuntimeException invalid) {
            clear();
            throw invalid;
        }
    }

    private final class Transfer {
        final boolean full;
        final P baseline;
        final TreeMap<Integer, Part<O>> parts = new TreeMap<>();
        final int[] counts = new int[limits.length];
        long remaining = maxBytes;
        int expected = -1;
        boolean drifted;

        Transfer(boolean full, P current) {
            this.full = full;
            this.baseline = full ? null : current;
        }

        void add(int sequence, int bytes, Part<O> part) throws IOException {
            var prior = parts.get(sequence);
            if (prior != null) {
                if (!prior.equals(part)) throw new IOException("Conflicting publication duplicate");
                return;
            }
            if (expected >= 0 && (sequence >= expected || part.terminal())
                    || part.terminal() && parts.higherKey(sequence) != null)
                throw new IOException("Conflicting publication terminal coverage");
            int group = part.collection();
            if (bytes > remaining || part.records() > limits[group] - counts[group])
                throw new IOException("Publication exceeds byte or collection limit");
            if (part.terminal()) expected = sequence + 1;
            remaining -= bytes;
            counts[group] += part.records();
            parts.put(sequence, part);
        }
    }
}
