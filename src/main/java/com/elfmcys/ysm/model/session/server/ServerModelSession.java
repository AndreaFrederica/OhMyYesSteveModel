package com.elfmcys.ysm.model.session.server;

import cc.sirrus.ysmlib.v2.sync.AuthoritySession;
import cc.sirrus.ysmlib.v2.sync.RevisionToken;
import com.elfmcys.ysm.model.catalog.content.AssetRef;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogAccess;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogRecord;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogSnapshot;
import com.elfmcys.ysm.model.catalog.snapshot.ServerCatalog;
import com.elfmcys.ysm.model.catalog.source.CatalogRootKind;
import com.elfmcys.ysm.capability.ModelInfoCapability;
import com.elfmcys.ysm.model.domain.SceneActionId;
import com.elfmcys.ysm.format.schema.model.ModelSchema;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.domain.ModelPackDescriptor;
import com.elfmcys.ysm.model.session.server.state.Selection;
import com.elfmcys.ysm.network.protocol.PlayerStateReportPolicy;
import com.elfmcys.ysm.proto.network.PlayerStateReport;
import com.elfmcys.ysm.proto.network.StateWriteMode;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Authoritative catalog, grants, selection, and forced-selection mode for one player. */
public final class ServerModelSession {
    private final Supplier<CatalogSnapshot> offeredCatalog;
    private final boolean syncRoaming;
    private final PlayerStateReportPolicy playerStateReportPolicy;
    private AuthoritySnapshot authority;
    private final AuthoritySession<ReportAuthority> session;

    public ServerModelSession(Supplier<CatalogSnapshot> offeredCatalog, boolean syncRoaming) {
        this(offeredCatalog, syncRoaming, 1);
    }

    ServerModelSession(Supplier<CatalogSnapshot> offeredCatalog, boolean syncRoaming,
                       long firstPublicationId) {
        this.offeredCatalog = Objects.requireNonNull(offeredCatalog, "offeredCatalog");
        this.syncRoaming = syncRoaming;
        playerStateReportPolicy = PlayerStateReportPolicy.gameServer(syncRoaming);
        session = new AuthoritySession<>(firstPublicationId);
    }

    public synchronized boolean activate() {
        if (!pending()) return false;
        var initial = buildAuthority(Objects.requireNonNull(
                offeredCatalog.get(), "offered catalog"), Set.of(),
                new Selection.IntrinsicDefault(), false);
        if (!session.activate(reportAuthority(initial))) return false;
        authority = initial;
        return true;
    }

    public synchronized boolean decline() { return session.decline(); }
    public synchronized boolean pending() { return session.pending(); }
    public synchronized boolean active() { return session.active(); }
    public synchronized RevisionToken reportRevision() { return session.reportRevision(); }
    public RevisionToken metadataRevision() { return session.metadataRevision(); }
    public RevisionToken publicationRevision() { return session.publicationRevision(); }

    public boolean syncRoaming() {
        return syncRoaming;
    }

    public synchronized PlayerStateReportPolicy playerStateReportPolicy() {
        return playerStateReportPolicy;
    }

    public synchronized boolean acceptsPlayerStateReport(
            PlayerStateReport report) {
        var full = report.mode()
                == StateWriteMode.STATE_WRITE_MODE_FULL;
        return active() && playerStateReportPolicy.acceptsProjection(report)
                && session.acceptsReport(full);
    }

    public synchronized void commitPlayerStateReport(boolean full) {
        session.commitReport(full);
    }

    public synchronized long allocatePublicationId() {
        return session.allocatePublicationId();
    }

    public synchronized Set<Hash256> grants() {
        return authority == null ? Set.of() : authority.grants();
    }

    public synchronized Selection selection() {
        return authority == null ? new Selection.IntrinsicDefault() : authority.selection();
    }

    public synchronized AuthoritySnapshot authority() {
        if (authority == null) {
            throw new IllegalStateException("Session authority is not active");
        }
        return authority;
    }

    /** Server query projection over this connection's committed authority. */
    public synchronized ServerCatalog serverCatalog() {
        return new ServerCatalog(authority().catalog());
    }

    public synchronized void setGrants(Set<Hash256> next) {
        Objects.requireNonNull(next, "next");
        var current = authority();
        if (!current.catalog().byModelId().keySet().containsAll(next)
                || next.stream().map(current.catalog().byModelId()::get)
                        .anyMatch(ServerModelSession::isIntrinsicDefault)) {
            throw new IllegalArgumentException("Grant references a missing model");
        }
        var nextSelection = current.selection();
        var nextIgnoreGrants = current.ignoreGrants();
        if (nextSelection instanceof Selection.Model model
                && !canSelect(model.modelId(), current.catalog(), next)
                && !ignoresGrantsFor(model.modelId(), current)) {
            nextSelection = new Selection.IntrinsicDefault();
            nextIgnoreGrants = false;
        }
        replaceAuthority(new AuthoritySnapshot(current.catalog(), current.byContainer(), next,
                nextSelection, nextIgnoreGrants));
    }

    public synchronized SelectionResult select(Selection requested) {
        Objects.requireNonNull(requested, "requested");
        if (!active()) {
            return SelectionResult.INVALID_REQUEST;
        }
        var current = authority();
        if (requested instanceof Selection.IntrinsicDefault) {
            selectIntrinsicDefault(current);
            return SelectionResult.ACCEPTED;
        }
        var selected = (Selection.Model) requested;
        var record = current.catalog().byModelId().get(selected.modelId());
        if (record == null) {
            selectIntrinsicDefault(current);
            return SelectionResult.NOT_FOUND;
        }
        if (!canSelect(selected.modelId(), current.catalog(), current.grants())
                && !ignoresGrantsFor(selected.modelId(), current)) {
            selectIntrinsicDefault(current);
            return SelectionResult.UNAUTHORIZED;
        }
        if (!hasTexture(record, selected.textureId())) {
            selectIntrinsicDefault(current);
            return SelectionResult.INVALID_REQUEST;
        }
        var nextIgnoreGrants = current.ignoreGrants();
        if (current.selection() instanceof Selection.Model previous
                && !previous.modelId().equals(selected.modelId())) {
            nextIgnoreGrants = false;
        }
        replaceAuthority(new AuthoritySnapshot(current.catalog(), current.byContainer(),
                current.grants(), requested, nextIgnoreGrants));
        return SelectionResult.ACCEPTED;
    }

    public synchronized SelectionResult selectForced(Selection.Model requested,
                                                       boolean ignoreGrants) {
        Objects.requireNonNull(requested, "requested");
        if (!active()) {
            return SelectionResult.INVALID_REQUEST;
        }
        var current = authority();
        var record = current.catalog().byModelId().get(requested.modelId());
        if (record == null) {
            return SelectionResult.NOT_FOUND;
        }
        if (!ignoreGrants && !canSelect(requested.modelId(), current.catalog(),
                current.grants())) {
            return SelectionResult.UNAUTHORIZED;
        }
        if (!hasTexture(record, requested.textureId())) {
            return SelectionResult.INVALID_REQUEST;
        }
        replaceAuthority(new AuthoritySnapshot(current.catalog(), current.byContainer(),
                current.grants(), requested, ignoreGrants));
        return SelectionResult.ACCEPTED;
    }

    public synchronized boolean canRequest(Hash256 modelId, AssetRef.Kind kind,
                                           boolean restrictedAuth) {
        if (!active() || !session.published()) {
            return false;
        }
        var current = authority();
        var record = current.catalog().byModelId().get(modelId);
        if (record == null) {
            return false;
        }
        // The intrinsic default is resident on both sides and is deliberately
        // outside the remote publication/resource protocol.  Rejecting it
        // here prevents a client from turning the local fallback into a
        // server transfer request.
        if (isIntrinsicDefault(record)) {
            return false;
        }
        if (record.entry().access() == CatalogAccess.PUBLIC
                || current.grants().contains(modelId) || !restrictedAuth) {
            return true;
        }
        return kind == AssetRef.Kind.PREVIEW || kind == AssetRef.Kind.ICON
                || kind == AssetRef.Kind.CHUNK && ignoresGrantsFor(modelId, current);
    }

    /**
     * Validates the mutable capability against this player's committed
     * authority, rather than the process-wide catalog.  A server can replace
     * its global catalog while an older player session is still finishing a
     * report; accepting the global lookup here would let that report cross
     * the session publication boundary.
     */
    public synchronized boolean acceptsCurrentCapability(ModelInfoCapability capability) {
        Objects.requireNonNull(capability, "capability");
        if (!active() || authority == null) return false;
        Hash256 modelId = capability.getModelId();
        if (modelId == null) return authority.selection() instanceof Selection.IntrinsicDefault;
        var record = authority.catalog().byModelId().get(modelId);
        if (record == null || !hasTexture(record, capability.getSelectTexture())) return false;
        if (authority.selection() instanceof Selection.Model selected
                && (!selected.modelId().equals(modelId)
                || !selected.textureId().equals(capability.getSelectTexture()))) return false;
        return canSelect(modelId, authority.catalog(), authority.grants())
                || ignoresGrantsFor(modelId, authority)
                || record.location().rootKind() == CatalogRootKind.BUILTIN
                && record.location().path().value().equals("default");
    }

    /** Checks animation identifiers against the same committed record used for
     * selection. The process-wide catalog is deliberately not consulted. */
    public synchronized boolean allowsAnimation(ModelInfoCapability capability,
                                                String animationId) {
        Objects.requireNonNull(capability, "capability");
        if (animationId == null || animationId.isBlank()
                || animationId.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 256
                || !acceptsCurrentCapability(capability)) return false;
        var modelId = capability.getModelId();
        if (modelId == null) return false;
        var record = authority.catalog().byModelId().get(modelId);
        if (record == null) return false;
        var view = record.binding().content().modelFile();
        if (view == null) return false;
        if (view.schema() == ModelSchema.SPM_SOURCE) {
            return view.getPlayer().allowsClip(capability.getSelectTexture(), animationId);
        }
        var settings = view.getManifest().info().settings();
        for (var animation : settings.extraAnimation()) {
            if (animationId.equals(animation.key()) || view.schema() == ModelSchema.GENERAL_MESH
                    && !animation.key().isEmpty()
                    && animation.key().equals(SceneActionId.base(animationId))) return true;
        }
        for (var classification : settings.extraAnimationClassify()) {
            for (var animation : classification.extraAnimation()) {
                if (animationId.equals(animation.key()) || view.schema() == ModelSchema.GENERAL_MESH
                        && !animation.key().isEmpty()
                        && animation.key().equals(SceneActionId.base(animationId))) return true;
            }
        }
        return false;
    }

    /** Used while the initial authority is being assembled as well as after publication. */
    public synchronized boolean containsModel(Hash256 modelId) {
        return authorityCatalog().byModelId().containsKey(modelId);
    }

    /** Asset lookup never falls back to the live global catalog. */
    public synchronized Optional<CatalogRecord> findModel(Hash256 modelId) {
        return !session.published() ? Optional.empty()
                : Optional.ofNullable(authority().catalog().byModelId().get(modelId));
    }

    /** Metadata lookup is exact and private to committed server authority. */
    public synchronized Optional<CatalogRecord> findPublished(Hash256 containerId) {
        return !session.published() ? Optional.empty()
                : Optional.ofNullable(authority().byContainer().get(containerId));
    }

    public synchronized Optional<ModelPackDescriptor> findPack(
            String hierarchy) {
        if (!session.published()) {
            return Optional.empty();
        }
        return authority().catalog().packs().stream()
                .filter(pack -> pack.hierarchy().equals(hierarchy)).findFirst();
    }

    /** Atomically commits server authority before any matching notification is attempted. */
    public synchronized CatalogTransition commitCatalog(CatalogSnapshot catalog) {
        return commitCatalog(catalog, grants());
    }

    /** Atomically commits server authority before any matching notification is attempted. */
    public synchronized CatalogTransition commitCatalog(
            CatalogSnapshot catalog, Set<Hash256> requestedGrants) {
        Objects.requireNonNull(catalog, "catalog");
        Objects.requireNonNull(requestedGrants, "requestedGrants");
        var previous = authority();
        var nextGrants = requestedGrants.stream()
                .filter(catalog.byModelId()::containsKey)
                .filter(modelId -> !isIntrinsicDefault(catalog.byModelId().get(modelId)))
                .collect(Collectors.toUnmodifiableSet());
        var next = buildAuthority(catalog, nextGrants, previous.selection(),
                previous.ignoreGrants());
        session.replace(reportAuthority(next), true, !previous.grants().equals(next.grants()),
                !samePublishedEntries(previous, next));
        authority = next;
        return new CatalogTransition(previous, next);
    }

    /** Compare exactly the fields sent in a catalog entry, not local backing object identity. */
    public static boolean samePublishedEntries(AuthoritySnapshot before, AuthoritySnapshot after) {
        if (before.catalog() == after.catalog()) return true;
        var previous = before.catalog().byModelId().entrySet().stream()
                .filter(entry -> !isIntrinsicDefault(entry.getValue()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                        (left, right) -> left, LinkedHashMap::new));
        var current = after.catalog().byModelId().entrySet().stream()
                .filter(entry -> !isIntrinsicDefault(entry.getValue()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                        (left, right) -> left, LinkedHashMap::new));
        if (previous.size() != current.size()) return false;
        for (var item : previous.entrySet()) {
            var next = current.get(item.getKey());
            var old = item.getValue();
            if (next == null || !old.entry().path().equals(next.entry().path())
                    || old.entry().access() != next.entry().access()) return false;
            var a = old.binding().content().representation();
            var b = next.binding().content().representation();
            if (a != b && (a == null || b == null || !a.identity().equals(b.identity()))) return false;
        }
        return true;
    }

    /** The built-in default is server-local authority, never a remote grant or wire entry. */
    public static boolean isIntrinsicDefault(CatalogRecord record) {
        return record != null
                && record.location().rootKind() == CatalogRootKind.BUILTIN
                && record.location().path().value().equals("default");
    }

    public synchronized boolean hasPublishedCatalog() {
        return session.published();
    }

    public synchronized void close() {
        session.close();
        authority = null;
    }

    private CatalogSnapshot authorityCatalog() {
        return authority == null ? Objects.requireNonNull(
                offeredCatalog.get(), "offered catalog") : authority.catalog();
    }

    private static AuthoritySnapshot buildAuthority(CatalogSnapshot catalog,
                                                    Set<Hash256> grants,
                                                    Selection selection,
                                                    boolean ignoreGrants) {
        var byContainer = new LinkedHashMap<Hash256, CatalogRecord>();
        catalog.byModelId().values().forEach(record -> {
            var representation = record.binding().content().representation();
            if (representation == null) {
                return;
            }
            var containerId = representation.containerId();
            if (byContainer.putIfAbsent(containerId, record) != null) {
                throw new IllegalArgumentException(
                        "Published catalog reuses a container identity");
            }
        });
        var nextSelection = selection;
        var nextIgnoreGrants = ignoreGrants;
        if (nextSelection instanceof Selection.Model selected) {
            var record = catalog.byModelId().get(selected.modelId());
            if (record == null
                    || !canSelect(selected.modelId(), catalog, grants) && !nextIgnoreGrants
                    || !hasTexture(record, selected.textureId())) {
                nextSelection = new Selection.IntrinsicDefault();
                nextIgnoreGrants = false;
            }
        }
        return new AuthoritySnapshot(catalog, byContainer, grants, nextSelection,
                nextIgnoreGrants);
    }

    private static boolean canSelect(Hash256 modelId, CatalogSnapshot catalog,
                                     Set<Hash256> grants) {
        var record = catalog.byModelId().get(modelId);
        return record != null && (record.entry().access() == CatalogAccess.PUBLIC
                || grants.contains(modelId));
    }

    private static boolean hasTexture(CatalogRecord record, String textureId) {
        if (record == null || record.binding().content().modelFile() == null) {
            return true;
        }
        return record.binding().content().modelFile().playerVariants()
                .contains(textureId);
    }

    private static boolean ignoresGrantsFor(Hash256 modelId, AuthoritySnapshot authority) {
        return authority.ignoreGrants()
                && authority.selection() instanceof Selection.Model selected
                && selected.modelId().equals(modelId);
    }

    private void selectIntrinsicDefault(AuthoritySnapshot current) {
        replaceAuthority(new AuthoritySnapshot(current.catalog(), current.byContainer(),
                current.grants(), new Selection.IntrinsicDefault(), false));
    }

    private void replaceAuthority(AuthoritySnapshot next) {
        boolean forcedAccessChanged = authority.ignoreGrants() != next.ignoreGrants()
                || next.ignoreGrants() && !authority.selection().equals(next.selection());
        session.replace(reportAuthority(next), false,
                forcedAccessChanged || !authority.grants().equals(next.grants()));
        authority = next;
    }

    private static ReportAuthority reportAuthority(AuthoritySnapshot snapshot) {
        if (snapshot.selection() instanceof Selection.Model selected) {
            return new ReportAuthority(selected.modelId(), selected.textureId());
        }
        var intrinsicDefault = snapshot.catalog().byModelId().values().stream()
                .filter(record -> record.location().rootKind()
                        == CatalogRootKind.BUILTIN)
                .filter(record -> record.location().path().value().equals("default"))
                .sorted(java.util.Comparator.comparing(CatalogRecord::location))
                .map(record -> record.entry().modelId())
                .findFirst().orElse(null);
        return new ReportAuthority(intrinsicDefault, "");
    }

    private record ReportAuthority(Hash256 modelId, String textureId) {
    }

    public record AuthoritySnapshot(CatalogSnapshot catalog,
                                    Map<Hash256, CatalogRecord> byContainer,
                                    Set<Hash256> grants,
                                    Selection selection,
                                    boolean ignoreGrants) {
        public AuthoritySnapshot {
            Objects.requireNonNull(catalog, "catalog");
            byContainer = Map.copyOf(byContainer);
            grants = Set.copyOf(grants);
            Objects.requireNonNull(selection, "selection");
            if (!catalog.byModelId().keySet().containsAll(grants)) {
                throw new IllegalArgumentException(
                        "Grant references a missing publication entry");
            }
            if (selection instanceof Selection.Model selected) {
                var record = catalog.byModelId().get(selected.modelId());
                if (record == null || record.entry().access() == CatalogAccess.AUTHORIZED
                        && !grants.contains(selected.modelId()) && !ignoreGrants) {
                    throw new IllegalArgumentException(
                            "Selection is not eligible in server authority");
                }
            } else if (ignoreGrants) {
                throw new IllegalArgumentException(
                        "Intrinsic default cannot ignore grants");
            }
        }
    }

    public record CatalogTransition(AuthoritySnapshot previous,
                                    AuthoritySnapshot current) {
        public CatalogTransition {
            Objects.requireNonNull(previous, "previous");
            Objects.requireNonNull(current, "current");
        }
    }

    public enum SelectionResult {
        ACCEPTED,
        UNAUTHORIZED,
        NOT_FOUND,
        INVALID_REQUEST
    }
}
