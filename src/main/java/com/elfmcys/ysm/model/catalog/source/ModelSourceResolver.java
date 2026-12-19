package com.elfmcys.ysm.model.catalog.source;

import com.elfmcys.ysm.format.AssetLoadException;
import com.elfmcys.ysm.format.parser.RawModelDiagnostic;
import com.elfmcys.ysm.format.parser.RawCompileResult;
import com.elfmcys.ysm.model.catalog.SpmModelImporter;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.catalog.GenericMeshModelImporter;
import com.elfmcys.ysm.model.catalog.CpmModelImporter;
import com.elfmcys.ysm.model.catalog.RawModelImporter;
import com.elfmcys.ysm.model.catalog.content.DirectContainerAdmission;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogIndexEntry;
import com.elfmcys.ysm.model.storage.ConvertedObjectStore;
import com.elfmcys.ysm.model.storage.ConvertedSourceIndex;
import com.elfmcys.ysm.model.storage.ConvertedSourceIndexStore;
import com.elfmcys.ysm.model.storage.ManagedContainer;
import com.elfmcys.ysm.natives.legacy.LegacyModelImportException;
import com.elfmcys.ysm.natives.legacy.LegacyModelImporter;
import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

public final class ModelSourceResolver {
    private static final String GENERIC_CACHE_PROFILE = ".generic-v4-native/";
    private static final String CPM_CACHE_PROFILE = ".cpm-v8-rig/";
    private final GenericMeshModelImporter genericImporter = new GenericMeshModelImporter();
    private final CpmModelImporter cpmImporter = new CpmModelImporter();
    private final RawModelImporter importer;
    private final LegacyModelImporter legacyImporter;
    private final ConvertedSourceIndexStore indexes;
    private final ConvertedObjectStore objects;

    public ModelSourceResolver(RawModelImporter importer,
                               ConvertedSourceIndexStore indexes,
                               ConvertedObjectStore objects) {
        this(importer, new LegacyModelImporter(), indexes, objects);
    }

    public ModelSourceResolver(RawModelImporter importer,
                               LegacyModelImporter legacyImporter,
                               ConvertedSourceIndexStore indexes,
                               ConvertedObjectStore objects) {
        this.importer = Objects.requireNonNull(importer, "importer");
        this.legacyImporter = Objects.requireNonNull(legacyImporter, "legacyImporter");
        this.indexes = Objects.requireNonNull(indexes, "indexes");
        this.objects = Objects.requireNonNull(objects, "objects");
    }

    public Resolution resolve(SourceObservation observation) throws CatalogBuildException {
        var location = new CatalogModelLocation(observation.key().root().rootKind(),
                observation.key().relativePath());
        if (observation.key().sourceKind() == ModelSourceKind.DIRECT_CONTAINER) {
            return validateDirect(observation, location);
        }
        if (observation.key().sourceKind() == ModelSourceKind.UNSUPPORTED_YSM) {
            throw new ModelSourceException("Unsupported .ysm container");
        }

        return resolvePackage(observation, location);
    }

    private Resolution resolveRawCompatibility(SourceObservation observation, CatalogModelLocation location)
            throws CatalogBuildException {
        var rawRelativePath = observation.key().root().rootKind().namespace()
                + "/" + observation.key().relativePath().value();
        try (var captured = importer.capture(observation.absolutePath())) {
            var indexed = indexes.find(rawRelativePath)
                    .filter(entry -> entry.modelId().equals(captured.modelId()));
            if (indexed.isPresent()) {
                var existing = objects.findIdentity(indexed.get());
                if (existing.isPresent()) {
                    var identity = existing.get();
                    var entry = new CatalogIndexEntry(identity,
                            location, objects.objectPath(identity.modelId(), identity.containerId()));
                    return new Resolution(entry, indexed, captured.diagnostics());
                }
            }

            Files.createDirectories(objects.temporaryRoot());
            var temporaryDirectory = Files.createTempDirectory(
                    objects.temporaryRoot(), "convert-");
            try {
                var compiled = importer.convert(captured, temporaryDirectory);
                var object = objects.commit(compiled, location);
                var entry = new ConvertedSourceIndex(object, rawRelativePath,
                        indexes.fullModVersion());
                var catalogEntry = new CatalogIndexEntry(
                        object, location,
                        objects.objectPath(object.modelId(), object.containerId()));
                return new Resolution(catalogEntry, Optional.of(entry),
                        compiled.diagnostics());
            } finally {
                deleteTree(temporaryDirectory);
            }
        } catch (ModelSourceException | CatalogInfrastructureException failure) {
            throw failure;
        } catch (IOException | SecurityException failure) {
            throw new CatalogInfrastructureException(
                    "Failed to access converted model storage", failure);
        } catch (RuntimeException failure) {
            throw new ModelSourceException("Failed to capture or convert raw model", failure);
        }
    }

    public MaterializedResolution resolveMaterialized(SourceObservation observation)
            throws CatalogBuildException, IOException {
        if (observation.key().sourceKind() == ModelSourceKind.DIRECT_CONTAINER) {
            var location = new CatalogModelLocation(observation.key().root().rootKind(),
                    observation.key().relativePath());
            try {
                var content = ManagedContainer.openDirect(
                        observation.absolutePath(), location);
                try {
                    DirectContainerAdmission.requirePublishable(content);
                    return new MaterializedResolution(new CatalogIndexEntry(
                            content.representation().identity(), location,
                            observation.absolutePath()), content,
                            Optional.empty(), List.of());
                } catch (IOException | RuntimeException | Error failure) {
                    content.representation().close();
                    throw failure;
                }
            } catch (AssetLoadException failure) {
                if (failure.reason() == AssetLoadException.Reason.ACCESS) {
                    throw new CatalogInfrastructureException(
                            "Failed to access direct model container", failure);
                }
                throw new ModelSourceException(
                        "Direct model container is invalid", failure);
            } catch (FileSystemException | SecurityException failure) {
                throw new CatalogInfrastructureException(
                        "Failed to access direct model container", failure);
            } catch (IOException failure) {
                throw new ModelSourceException(
                        "Direct model container is invalid", failure);
            } catch (RuntimeException failure) {
                throw new ModelSourceException(
                        "Direct model container is invalid", failure);
            }
        }
        var resolved = resolve(observation);
        var content = ManagedContainer.openIndexed(resolved.entry());
        try {
            return new MaterializedResolution(resolved.entry(), content,
                    resolved.convertedIndexEntry(), resolved.diagnostics());
        } catch (RuntimeException | Error failure) {
            content.representation().close();
            throw failure;
        }
    }

    private Resolution validateDirect(SourceObservation observation,
                                      CatalogModelLocation location)
            throws CatalogBuildException {
        try {
            var content = ManagedContainer.openDirect(observation.absolutePath(), location);
            try {
                DirectContainerAdmission.requirePublishable(content);
                return new Resolution(new CatalogIndexEntry(
                        content.representation().identity(), location, observation.absolutePath()),
                        Optional.empty(), List.of());
            } finally {
                content.representation().close();
            }
        } catch (AssetLoadException failure) {
            if (failure.reason() == AssetLoadException.Reason.ACCESS) {
                throw new CatalogInfrastructureException(
                        "Failed to access direct model container", failure);
            }
            throw new ModelSourceException("Direct model container is invalid", failure);
        } catch (FileSystemException | SecurityException failure) {
            throw new CatalogInfrastructureException(
                    "Failed to access direct model container", failure);
        } catch (IOException failure) {
            throw new ModelSourceException("Direct model container is invalid", failure);
        } catch (RuntimeException failure) {
            throw new ModelSourceException("Direct model container is invalid", failure);
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                    throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException failure)
                    throws IOException {
                if (failure != null) {
                    throw failure;
                }
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    public void replaceIndex(Set<String> rootNamespaces,
                             Collection<ConvertedSourceIndex> entries)
            throws CatalogInfrastructureException {
        try {
            indexes.replaceScopes(rootNamespaces, entries);
        } catch (IOException failure) {
            throw new CatalogInfrastructureException(
                    "Failed to replace converted-source index", failure);
        }
    }

    public record Resolution(CatalogIndexEntry entry,
                             Optional<ConvertedSourceIndex> convertedIndexEntry,
                             List<RawModelDiagnostic> diagnostics) {
        public Resolution {
            Objects.requireNonNull(entry, "entry");
            Objects.requireNonNull(convertedIndexEntry, "convertedIndexEntry");
            diagnostics = List.copyOf(diagnostics);
        }
    }

    public record MaterializedResolution(
            CatalogIndexEntry entry, ManagedContainer content,
            Optional<ConvertedSourceIndex> convertedIndexEntry,
            List<RawModelDiagnostic> diagnostics) {
        public MaterializedResolution {
            Objects.requireNonNull(entry, "entry");
            Objects.requireNonNull(content, "content");
            Objects.requireNonNull(convertedIndexEntry, "convertedIndexEntry");
            diagnostics = List.copyOf(diagnostics);
        }
    }

    @FunctionalInterface
    private interface PackageWriter {
        RawCompileResult write(Path directory) throws IOException;
    }

    private Resolution resolvePackage(SourceObservation observation, CatalogModelLocation location)
            throws CatalogBuildException {
        var kind = observation.key().sourceKind();
        var path = observation.absolutePath();
        var rawRelativePath = rawRelativePath(observation);
        try {
            final Hash256 hash;
            final PackageWriter writer;
            switch (kind) {
                case CURRENT_RAW_DIRECTORY, CURRENT_RAW_ARCHIVE -> {
                    // Builtin models are contract-bound to builtin-index.json
                    // (hashed and default-animation-filtered by ModelParser).
                    if (location.rootKind() == CatalogRootKind.BUILTIN) {
                        return resolveRawCompatibility(observation, location);
                    }
                    final Optional<SpmModelImporter> source;
                    try {
                        source = SpmModelImporter.captureRaw(path);
                    } catch (FileSystemException failure) {
                        throw failure;
                    } catch (IOException invalid) {
                        throw new ModelSourceException("Invalid raw YSM source", invalid);
                    }
                    if (source.isEmpty()) return resolveRawCompatibility(observation, location);
                    hash = source.get().modelHash();
                    writer = source.get()::convert;
                    rawRelativePath = observation.key().root().rootKind().namespace()
                            + "/.spm-raw-v2/" + observation.key().relativePath().value();
                }
                case SPM_SOURCE, LEGACY_ARCHIVE -> {
                    final SpmModelImporter source;
                    try {
                        source = kind == ModelSourceKind.LEGACY_ARCHIVE
                                ? new SpmModelImporter(path, LegacyModelImporter.MAX_SOURCE_BYTES) : SpmModelImporter.capturePack(path);
                    } catch (FileSystemException failure) {
                        throw failure;
                    } catch (IOException invalid) {
                        throw new ModelSourceException("Invalid or unstable SPM source", invalid);
                    }
                    hash = source.modelHash();
                    if (kind == ModelSourceKind.LEGACY_ARCHIVE) {
                        // Compatibility projection preserves the archive's embedded model id, so
                        // bind the conversion index itself to this exact source snapshot.
                        rawRelativePath = observation.key().root().rootKind().namespace()
                                + "/.spm-v3-v3/" + legacyImporter.profile() + "/" + hash + "/" + observation.key().relativePath().value();
                        writer = directory -> source.convertHistorical(directory, legacyImporter);
                    } else writer = source::convert;
                }
                case CPM_RAW_DIRECTORY, CPM_RAW_ARCHIVE -> {
                    var source = cpmImporter.capture(path);
                    hash = new Hash256(source.identity());
                    rawRelativePath = observation.key().root().rootKind().namespace()
                            + "/" + CPM_CACHE_PROFILE + observation.key().relativePath().value();
                    writer = directory -> cpmImporter.convert(source, directory);
                }
                case GENERIC_RAW_FILE, GENERIC_UNITY_PACKAGE, GENERIC_WORKSPACE_ARCHIVE -> {
                    var source = genericImporter.capture(path);
                    hash = source.modelHash();
                    writer = directory -> genericImporter.convert(source, directory);
                }
                default -> throw new IllegalArgumentException("Unexpected package kind: " + kind);
            }
            var indexed = indexes.find(rawRelativePath).filter(entry ->
                    kind == ModelSourceKind.LEGACY_ARCHIVE || entry.modelId().equals(hash));
            if (indexed.isPresent()) {
                var existing = objects.findIdentity(indexed.get());
                if (existing.isPresent()) {
                    var identity = existing.get();
                    return new Resolution(new CatalogIndexEntry(identity, location,
                            objects.objectPath(identity.modelId(), identity.containerId())), indexed, List.of());
                }
            }
            Files.createDirectories(objects.temporaryRoot());
            var directory = Files.createTempDirectory(objects.temporaryRoot(), "package-");
            try {
                final RawCompileResult compiled;
                try {
                    compiled = writer.write(directory);
                } catch (LegacyModelImportException failure) {
                    throw new ModelSourceException("V3 compatibility conversion failed with status " + failure.statusCode(), failure);
                } catch (FileSystemException failure) {
                    throw failure;
                } catch (IOException failure) {
                    throw new ModelSourceException("Invalid " + kind + " package", failure);
                }
                var object = objects.commit(compiled, location);
                var entry = new ConvertedSourceIndex(object, rawRelativePath, indexes.fullModVersion());
                return new Resolution(new CatalogIndexEntry(object, location,
                        objects.objectPath(object.modelId(), object.containerId())), Optional.of(entry), compiled.diagnostics());
            } finally {
                deleteTree(directory);
            }
        } catch (CatalogBuildException failure) {
            throw failure;
        } catch (IOException | SecurityException failure) {
            throw new CatalogInfrastructureException("Failed to access " + kind + " storage", failure);
        } catch (RuntimeException failure) {
            throw new ModelSourceException("Failed to import " + kind, failure);
        }
    }

    private static String rawRelativePath(SourceObservation observation) {
        var namespace = observation.key().root().rootKind().namespace();
        if (observation.key().sourceKind() == ModelSourceKind.SPM_SOURCE) {
            return namespace + "/.spm-source-v4/" + observation.key().relativePath().value();
        }
        if (observation.key().sourceKind() == ModelSourceKind.GENERIC_RAW_FILE
                || observation.key().sourceKind() == ModelSourceKind.GENERIC_UNITY_PACKAGE
                || observation.key().sourceKind() == ModelSourceKind.GENERIC_WORKSPACE_ARCHIVE) {
            return namespace + "/" + GENERIC_CACHE_PROFILE
                    + observation.key().relativePath().value();
        }
        if (observation.key().sourceKind() == ModelSourceKind.CPM_RAW_DIRECTORY
                || observation.key().sourceKind() == ModelSourceKind.CPM_RAW_ARCHIVE) {
            // v13: one shared CPM geometry for body and first-person arms.
            return namespace + "/.cpm-v14/" + observation.key().relativePath().value();
        }
        return namespace + "/" + observation.key().relativePath().value();
    }
}
