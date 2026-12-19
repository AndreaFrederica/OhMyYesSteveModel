package com.elfmcys.ysm.model.catalog.snapshot;

import com.elfmcys.ysm.model.catalog.content.ContentBinding;
import com.elfmcys.ysm.model.catalog.content.ModelContent;
import com.elfmcys.ysm.model.catalog.source.CatalogModelLocation;
import com.elfmcys.ysm.model.catalog.source.CatalogRootKind;

import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.domain.HierarchyPath;
import com.elfmcys.ysm.model.domain.ModelPackDescriptor;
import com.elfmcys.ysm.model.domain.ModelScanReport;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Immutable authoritative current-content map. */
public record CatalogSnapshot(Map<Hash256, CatalogRecord> byModelId,
                              Map<HierarchyPath, Hash256> byPath,
                              Map<CatalogModelLocation, Hash256> byLocation,
                              List<ModelPackDescriptor> packs,
                              ModelScanReport report) {
    public CatalogSnapshot(Map<Hash256, CatalogRecord> byModelId,
                           List<ModelPackDescriptor> packs,
                           ModelScanReport report) {
        this(validate(byModelId), paths(byModelId), locations(byModelId), List.copyOf(packs),
                Objects.requireNonNull(report, "report"));
    }

    public CatalogSnapshot {
        byModelId = validate(byModelId);
        var expectedPaths = paths(byModelId);
        if (!expectedPaths.equals(byPath)) {
            throw new IllegalArgumentException("Catalog path index does not match its content map");
        }
        var expectedLocations = locations(byModelId);
        if (!expectedLocations.equals(byLocation)) {
            throw new IllegalArgumentException(
                    "Catalog location index does not match its content map");
        }
        byModelId = Map.copyOf(byModelId);
        byPath = Map.copyOf(expectedPaths);
        byLocation = Map.copyOf(expectedLocations);
        packs = List.copyOf(packs);
        Objects.requireNonNull(report, "report");
    }

    public static CatalogSnapshot empty() {
        return new CatalogSnapshot(Map.of(), List.of(), ModelScanReport.empty());
    }

    /** Retains the one process-resident model while dropping every optional view. */
    public CatalogSnapshot intrinsicDefaultOnly() {
        return new CatalogSnapshot(intrinsicDefaultRecords(), List.of(), report);
    }

    /** Adds only the process-resident default from another side-local snapshot. */
    public CatalogSnapshot withIntrinsicDefaultFrom(CatalogSnapshot source) {
        Objects.requireNonNull(source, "source");
        // The resident default is side-local authority.  Put it first, then
        // add publication records only when their model id is absent; a
        // remote publication must never shadow the local default through a
        // model-id collision or malformed publication.
        var records = new LinkedHashMap<Hash256, CatalogRecord>(
                source.intrinsicDefaultRecords());
        byModelId.forEach(records::putIfAbsent);
        return new CatalogSnapshot(records, packs, report);
    }

    public Optional<ContentBinding> binding(Hash256 modelId) {
        var record = byModelId.get(modelId);
        return record == null ? Optional.empty() : Optional.of(record.binding());
    }

    public Optional<Hash256> resolve(CatalogModelLocation location) {
        return Optional.ofNullable(byLocation.get(location));
    }

    public Optional<Hash256> resolve(HierarchyPath path) {
        return Optional.ofNullable(byPath.get(path));
    }

    /**
     * Releases content owned only by this snapshot.  Catalog transitions may
     * retain the exact same content object, so identity (not model id) is used
     * to avoid closing a representation still owned by the successor.
     * Callers must invoke this only after the transition has been delivered.
     */
    public void closeContentsReplacedBy(CatalogSnapshot successor) {
        Objects.requireNonNull(successor, "successor");
        closeContentsReplacedBy(successor, CatalogSnapshot.empty());
    }

    /** Same as {@link #closeContentsReplacedBy(CatalogSnapshot)}, while also
     * retaining content owned by a side-local baseline outside the successor. */
    public void closeContentsReplacedBy(CatalogSnapshot successor,
                                        CatalogSnapshot additionallyRetained) {
        Objects.requireNonNull(successor, "successor");
        Objects.requireNonNull(additionallyRetained, "additionallyRetained");
        Set<ModelContent> retained = Collections.newSetFromMap(new IdentityHashMap<>());
        successor.byModelId.values().forEach(record -> retained.add(record.binding().content()));
        additionallyRetained.byModelId.values()
                .forEach(record -> retained.add(record.binding().content()));
        Set<ModelContent> closed = Collections.newSetFromMap(new IdentityHashMap<>());
        byModelId.values().forEach(record -> {
            var content = record.binding().content();
            if (!retained.contains(content) && closed.add(content)) {
                try {
                    content.representation().close();
                } catch (Throwable ignored) {
                    // A catalog replacement must release every other entry;
                    // one broken close cannot strand the remaining resources.
                }
            }
        });
    }

    private Map<Hash256, CatalogRecord> intrinsicDefaultRecords() {
        var records = new LinkedHashMap<Hash256, CatalogRecord>();
        byModelId.forEach((modelId, record) -> {
            if (record.location().rootKind() == CatalogRootKind.BUILTIN
                    && record.location().path().value().equals("default")) {
                records.put(modelId, record);
            }
        });
        return records;
    }

    private static Map<Hash256, CatalogRecord> validate(
            Map<Hash256, CatalogRecord> records) {
        Objects.requireNonNull(records, "byModelId");
        var result = new LinkedHashMap<Hash256, CatalogRecord>();
        records.forEach((modelId, record) -> {
            Objects.requireNonNull(modelId, "modelId");
            Objects.requireNonNull(record, "record");
            if (!modelId.equals(record.binding().modelId())) {
                throw new IllegalArgumentException("Catalog key does not match its binding");
            }
            if (!modelId.equals(record.entry().modelId())) {
                throw new IllegalArgumentException("Catalog key does not match its entry");
            }
            result.put(modelId, record);
        });
        return result;
    }

    private static Map<HierarchyPath, Hash256> paths(
            Map<Hash256, CatalogRecord> records) {
        var result = new LinkedHashMap<HierarchyPath, Hash256>();
        records.forEach((modelId, record) -> {
            if (result.putIfAbsent(record.entry().path(), modelId) != null) {
                throw new IllegalArgumentException(
                        "Duplicate catalog hierarchy path: " + record.entry().path());
            }
        });
        return result;
    }

    private static Map<CatalogModelLocation, Hash256> locations(
            Map<Hash256, CatalogRecord> records) {
        var result = new LinkedHashMap<CatalogModelLocation, Hash256>();
        records.forEach((modelId, record) -> {
            if (result.putIfAbsent(record.location(), modelId) != null) {
                throw new IllegalArgumentException(
                        "Duplicate catalog location: " + record.location());
            }
        });
        return result;
    }
}
