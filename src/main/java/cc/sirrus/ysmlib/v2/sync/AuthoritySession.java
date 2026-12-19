package cc.sirrus.ysmlib.v2.sync;

import cc.sirrus.ysmlib.v2.CanonicalAssetIdentity;
import java.util.Objects;

/** Server side of one connection. Full report baselines belong to the selected appearance,
 * not to every catalog notification. Publication IDs are unsigned and never wrap to zero. */
public final class AuthoritySession<T> implements AutoCloseable {
    private enum Phase { PENDING, ACTIVE, DECLINED, CLOSED }
    private Phase phase = Phase.PENDING;
    private long next;
    private boolean published;
    private boolean baseline;
    private T appearance;
    private RevisionToken reportRevision = new RevisionToken();
    private volatile RevisionToken metadataRevision = new RevisionToken();
    private volatile RevisionToken publicationRevision = new RevisionToken();

    public AuthoritySession(long first) {
        if (first <= 0) throw new IllegalArgumentException("Publication ID must be positive");
        next = first;
    }

    public synchronized boolean pending() { return phase == Phase.PENDING; }
    public synchronized boolean active() { return phase == Phase.ACTIVE; }
    public synchronized boolean decline() {
        if (!pending()) return false;
        phase = Phase.DECLINED;
        return true;
    }
    public synchronized boolean activate(T initial) {
        if (!pending()) return false;
        appearance = Objects.requireNonNull(initial);
        phase = Phase.ACTIVE;
        return true;
    }
    public synchronized long allocatePublicationId() {
        if (!active() || next <= 0)
            throw new IllegalStateException("Publication ID stream is exhausted or unavailable");
        long id = next;
        next = id == Long.MAX_VALUE ? 0 : id + 1;
        return id;
    }

    public synchronized void replace(T selection, boolean catalogCommit, boolean grantsChanged) {
        replace(selection, catalogCommit, grantsChanged, catalogCommit);
    }

    /** A metadata request is authorized by membership, independently of chunk grants. */
    public synchronized void replace(T selection, boolean catalogCommit, boolean grantsChanged, boolean entriesChanged) {
        if (!active()) throw new IllegalStateException("Inactive authority");
        if (entriesChanged && !catalogCommit) throw new IllegalArgumentException("Membership requires a catalog commit");
        boolean changed = !appearance.equals(Objects.requireNonNull(selection));
        var report = changed ? reportRevision.next() : reportRevision;
        var metadata = entriesChanged || !published && catalogCommit ? metadataRevision.next() : metadataRevision;
        var publication = catalogCommit || grantsChanged ? publicationRevision.next() : publicationRevision;
        publicationRevision = publication;
        metadataRevision = metadata;
        if (changed) baseline = false;
        reportRevision = report;
        appearance = selection;
        published |= catalogCommit;
    }

    public synchronized boolean published() { return published; }
    public RevisionToken metadataRevision() { return metadataRevision; }
    public RevisionToken publicationRevision() { return publicationRevision; }
    /** Server-authoritative publication revision for a content identity. */
    public synchronized CanonicalAssetIdentity identityAtPublicationRevision(CanonicalAssetIdentity identity) {
        if (!active()) throw new IllegalStateException("Inactive authority");
        return Objects.requireNonNull(identity).atRevision(publicationRevision.value());
    }
    public synchronized RevisionToken reportRevision() { return reportRevision; }
    public synchronized boolean acceptsReport(boolean full) { return active() && (full || baseline); }
    public synchronized void commitReport(boolean full) {
        if (!acceptsReport(full)) throw new IllegalStateException("Player-state report has no FULL baseline");
        baseline = true;
    }
    @Override public synchronized void close() {
        if (phase == Phase.CLOSED) return;
        // Advance every non-exhausted fence before committing CLOSED. At the
        // Long.MAX_VALUE ceiling, phase == CLOSED still invalidates the session
        // atomically instead of throwing halfway through teardown.
        var nextMetadata = metadataRevision.value() == Long.MAX_VALUE ? metadataRevision : metadataRevision.next();
        var nextReport = reportRevision.value() == Long.MAX_VALUE ? reportRevision : reportRevision.next();
        var nextPublication = publicationRevision.value() == Long.MAX_VALUE ? publicationRevision : publicationRevision.next();
        phase = Phase.CLOSED;
        appearance = null;
        published = baseline = false;
        metadataRevision = nextMetadata;
        reportRevision = nextReport;
        publicationRevision = nextPublication;
    }
}
