package cc.sirrus.ysmlib.v2.sync;

/** Monotonic session fence for rejecting asynchronous work from an older publication. */
public final class RevisionToken {
    private final long value;

    public RevisionToken() { this(0); }
    public RevisionToken(long value) {
        if (value < 0) throw new IllegalArgumentException("Revision must be non-negative");
        this.value = value;
    }
    public long value() { return value; }
    public RevisionToken next() {
        if (value == Long.MAX_VALUE) throw new IllegalStateException("Revision exhausted");
        return new RevisionToken(value + 1);
    }
    public boolean matches(RevisionToken other) { return other != null && value == other.value; }
    @Override public boolean equals(Object other) { return other instanceof RevisionToken token && value == token.value; }
    @Override public int hashCode() { return Long.hashCode(value); }
    @Override public String toString() { return "RevisionToken[" + value + "]"; }
}
