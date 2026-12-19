package cc.sirrus.ysmlib.v2.sync;

import cc.sirrus.ysmlib.v2.CanonicalAssetIdentity;
import java.util.*;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/** Single connection. Publications and activations are immutable; validation precedes commit. */
public final class PublicationSession<K,E,P,S,A> implements AutoCloseable {
    public enum Phase { LOCAL, NEGOTIATING, ACTIVE, INTRINSIC_DEFAULT_ONLY, CLOSED }
    public record Ticket<A>(RevisionToken revision, A snapshot) {}
    private record Offer(String version, boolean roaming) {}

    /** Host owns record validation and materialization, never the revision counter. */
    public interface Adapter<K,E,P,S,A> {
        Map<K,E> entries(P publication);
        P publication(A snapshot);
        Map<K,S> states(A snapshot);
        S pending(E entry);
        S rebind(E entry, S previous);
        boolean terminal(S state);
        boolean retryable(S state);
        A snapshot(P publication, Map<K,S> states);
    }

    private final Adapter<K,E,P,S,A> adapter;
    private final BiPredicate<E,E> equivalent;
    private final boolean local;
    private Phase phase;
    private Offer accepted;
    private boolean declined;
    private A current;
    private RevisionToken revision = new RevisionToken();

    public PublicationSession(boolean local, boolean channel, Adapter<K,E,P,S,A> adapter) {
        this(local, channel, adapter, Objects::equals);
    }

    /**
     * Construct a session with the authority's content-equivalence policy.
     *
     * Publication entries commonly contain mutable presentation metadata such
     * as path, access or display labels.  Those fields must not discard a
     * usable activation when the underlying model container is unchanged.  The
     * predicate only controls state rebinding; publication authority and
     * revision fences remain exact and are still validated by the session.
     */
    public PublicationSession(boolean local, boolean channel, Adapter<K,E,P,S,A> adapter,
                              BiPredicate<E,E> equivalent) {
        this.adapter = Objects.requireNonNull(adapter);
        this.equivalent = Objects.requireNonNull(equivalent);
        this.local = local;
        phase = local || !channel ? Phase.LOCAL : Phase.NEGOTIATING;
    }

    public synchronized Phase phase() { return phase; }
    public synchronized RevisionToken revision() { return revision; }
    public synchronized Optional<A> snapshot() { return Optional.ofNullable(current); }
    public synchronized Ticket<A> ticket() {
        requireActive();
        return new Ticket<>(revision, current);
    }
    /** Attach the current publication fence without allowing callers to mutate content identity. */
    public synchronized CanonicalAssetIdentity identityAtRevision(CanonicalAssetIdentity identity) {
        requireActive();
        return Objects.requireNonNull(identity).atRevision(revision.value());
    }

    public synchronized Optional<Boolean> hello(String version, boolean roaming, Predicate<String> compatible) {
        if (phase == Phase.CLOSED) return Optional.empty();
        if (local) {
            if (declined) return Optional.empty();
            declined = true;
            return Optional.of(false);
        }
        if (phase != Phase.NEGOTIATING && phase != Phase.ACTIVE) return Optional.empty();
        if (version == null || !compatible.test(version)) {
            fail();
            return Optional.empty();
        }
        var offer = new Offer(version, roaming);
        if (accepted != null && !accepted.equals(offer)) {
            fail();
            return Optional.empty();
        }
        if (phase == Phase.ACTIVE) return Optional.empty();
        accepted = offer;
        return Optional.of(true);
    }

    public synchronized void publish(P next, boolean full) {
        if (phase != Phase.ACTIVE && !(full && phase == Phase.NEGOTIATING && accepted != null))
            throw new IllegalStateException("Publication without negotiated baseline");
        Map<K,E> previous = current == null ? Map.of()
                : Map.copyOf(adapter.entries(adapter.publication(current)));
        Map<K,S> old = current == null ? Map.of() : Map.copyOf(adapter.states(current));
        var states = new LinkedHashMap<K,S>();
        Map.copyOf(adapter.entries(next)).forEach((key, entry) -> {
            S state = old.get(key);
            states.put(key, state != null && equivalent.test(previous.get(key), entry)
                    ? adapter.rebind(entry, state) : adapter.pending(entry));
        });
        commit(next, states);
    }

    /** Identity comparison is deliberate: equal counters in different sessions are not interchangeable. */
    public synchronized boolean activate(RevisionToken expected, A result) {
        if (phase != Phase.ACTIVE || revision != expected) return false;
        P authority = adapter.publication(current);
        var entries = Map.copyOf(adapter.entries(authority));
        var incoming = Map.copyOf(adapter.states(result));
        if (!authority.equals(adapter.publication(result)) ||
                !entries.keySet().equals(incoming.keySet()))
            throw new IllegalArgumentException("Activation authority mismatch");
        var states = new LinkedHashMap<K,S>();
        entries.forEach((key, entry) -> {
            S state = Objects.requireNonNull(incoming.get(key));
            if (!adapter.terminal(state)) throw new IllegalArgumentException("Nonterminal activation");
            states.put(key, adapter.rebind(entry, state));
        });
        commit(authority, states);
        return true;
    }

    public synchronized Set<K> retry(K target) {
        requireActive();
        var authority = adapter.publication(current);
        var states = new LinkedHashMap<>(Map.copyOf(adapter.states(current)));
        var retries = new LinkedHashSet<K>();
        Map.copyOf(adapter.entries(authority)).forEach((key, entry) -> {
            if ((target == null || target.equals(key)) && adapter.retryable(states.get(key))) {
                states.put(key, adapter.pending(entry));
                retries.add(key);
            }
        });
        if (!retries.isEmpty()) commit(authority, states);
        return Set.copyOf(retries);
    }

    private void requireActive() {
        if (phase != Phase.ACTIVE) throw new IllegalStateException("Inactive session: " + phase);
    }

    private void commit(P authority, Map<K,S> states) {
        var next = Objects.requireNonNull(adapter.snapshot(authority,
                Collections.unmodifiableMap(new LinkedHashMap<>(states))));
        revision = revision.next();
        current = next;
        phase = Phase.ACTIVE;
    }

    private void clear(Phase terminal) {
        if (phase == terminal) return;
        // A terminal transition invalidates tickets by phase as well as by
        // revision.  At the numeric ceiling there is no representable newer
        // token, so close/fail must still commit the terminal phase atomically
        // instead of throwing halfway through shutdown.
        if (revision.value() != Long.MAX_VALUE) {
            revision = revision.next();
        }
        accepted = null;
        current = null;
        phase = terminal;
    }

    public synchronized void fail() {
        if (phase == Phase.NEGOTIATING || phase == Phase.ACTIVE) clear(Phase.INTRINSIC_DEFAULT_ONLY);
    }
    @Override public synchronized void close() { clear(Phase.CLOSED); }
}
