package cc.sirrus.ysmlib.v2.sync;

import java.nio.ByteBuffer;
import java.util.TreeMap;

/** One bounded transfer member. Owner serializes access; incoming network memory is never retained. */
public final class FragmentAssembly {
    public enum Address { SEQUENCE, BYTE_OFFSET }
    private record Part(byte[] payload, boolean terminal) {}
    private final TreeMap<Long, Part> parts = new TreeMap<>();
    private final Address address;
    private final int maxRecords;
    private final long bound;
    private final boolean exact;
    private int bytes;
    private long terminalEnd = -1;

    public FragmentAssembly(Address address, int maxRecords, long maxBytes, boolean exact) {
        if (maxRecords <= 0 || maxBytes < 0 || maxBytes > Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid fragment bounds");
        this.address = java.util.Objects.requireNonNull(address);
        this.maxRecords = maxRecords;
        this.bound = maxBytes;
        this.exact = exact;
    }

    /** Reject conflicts, overlaps and retroactive truncation before copying. Retransmits cost no extra bytes. */
    public boolean accept(long position, boolean terminal, ByteBuffer source, long remainingBudget) {
        int size = source.remaining();
        if (position < 0 || size == 0) return false;
        boolean indexed = address == Address.SEQUENCE;
        long extent = indexed ? 1 : size;
        if (position > (indexed ? maxRecords : bound) - extent) return false;
        long end = position + extent;
        Part prior = parts.get(position);
        if (prior != null) return prior.terminal == terminal && source.equals(ByteBuffer.wrap(prior.payload));
        if (parts.size() >= maxRecords || size > bound - bytes || size > remainingBudget) return false;
        if (terminalEnd >= 0 && (terminal || end > terminalEnd)) return false;
        if (terminal && (parts.ceilingKey(position) != null || (!indexed && exact && end != bound))) return false;
        if (!indexed) {
            var left = parts.lowerEntry(position);
            var right = parts.higherKey(position);
            if (left != null && left.getKey() + left.getValue().payload.length > position) return false;
            if (right != null && end > right) return false;
        }
        byte[] payload = new byte[size];
        source.duplicate().get(payload);
        parts.put(position, new Part(payload, terminal));
        bytes += size;
        if (terminal) terminalEnd = end;
        return true;
    }

    public int received() { return bytes; }

    public boolean complete() {
        // All parts are disjoint and within [0, terminalEnd); equal coverage implies no gaps.
        return terminalEnd >= 0 && (!exact || bytes == bound)
                && (address == Address.SEQUENCE ? parts.size() : bytes) == terminalEnd;
    }

    public byte[] assemble() {
        if (!complete()) throw new IllegalStateException("Incomplete transfer");
        var result = ByteBuffer.allocate(bytes);
        for (Part part : parts.values()) result.put(part.payload);
        return result.array();
    }
}
