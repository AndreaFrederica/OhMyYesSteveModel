package com.elfmcys.ysm.model.catalog.source;

import com.elfmcys.ysm.format.container.AssetContainerConstant;
import com.elfmcys.ysm.format.legacy.LegacyYsmHeader;
import com.elfmcys.ysm.model.domain.ModelPath;
import com.elfmcys.ysm.model.domain.ModelScanError;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.Map;

/** Deterministic source discovery shared by runtime scanning and build-time builtin indexing. */
public final class ModelSourceDiscovery {
    private static final Set<String> FILE_EXTENSIONS = Set.of(
            ".bbmodel", ".geo.json", ".figura", ".v3d", ".mxc", ".ysm", ".zip", ".7z", ".pmx", ".pmd", ".pmm", ".fbx",
            ".gltf", ".glb", ".vrm", ".unitypackage", ".yscene");
    private static final Set<String> GENERIC_EXTENSIONS = Set.of(
            ".pmx", ".pmd", ".pmm", ".fbx", ".gltf", ".glb", ".vrm", ".yscene");

    private ModelSourceDiscovery() {
    }

    public static RootInventoryState inventory(ModelCatalogSource source) {
        var configured = source.path().toAbsolutePath().normalize();
        CatalogRootIdentity identity = new CatalogRootIdentity(
                source.rootKind(), configured, "");
        try {
            if (source.createIfMissing()) {
                Files.createDirectories(configured);
            }
            var canonical = configured.toRealPath();
            var attributes = Files.readAttributes(canonical, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isDirectory()) {
                throw new IOException("Model root is not a directory: " + configured);
            }
            identity = new CatalogRootIdentity(source.rootKind(), canonical,
                    Objects.toString(attributes.fileKey(), ""));

            var discovered = discover(canonical);
            if (!discovered.failures().isEmpty()) {
                var failure = discovered.failures().get(0);
                throw new IOException("Model root traversal is incomplete at " + failure.path(),
                        failure.error());
            }

            var models = new LinkedHashMap<ModelSourceKey, SourceObservation>();
            var dependencyStamps = new java.util.HashMap<Path, SourceStamp.RawDirectory>();
            for (var path : discovered.models()) {
                var real = requireInside(canonical, path);
                var kind = sourceKind(real);
                var relative = ModelPath.relativeTo(canonical, real);
                var key = new ModelSourceKey(identity, relative, kind);
                var stamp = Files.isDirectory(real, LinkOption.NOFOLLOW_LINKS)
                        ? SourceStamp.captureDirectory(real) : SourceStamp.captureFile(real, dependencyStamps);
                var estimatedBytes = stamp instanceof SourceStamp.File file
                        ? file.size() : ((SourceStamp.RawDirectory) stamp).totalBytes();
                models.put(key, new SourceObservation(key, real, stamp, estimatedBytes));
            }

            var packs = new LinkedHashMap<ModelPackSourceKey, PackObservation>();
            for (var directory : discovered.packDirectories()) {
                var real = requireInside(canonical, directory);
                var manifest = real.resolve("ysm-pack.json");
                if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                var hierarchy = real.equals(canonical)
                        ? "" : ModelPath.relativeTo(canonical, real).value() + "/";
                var key = new ModelPackSourceKey(identity, hierarchy);
                var cover = real.resolve("ysm-pack.png");
                packs.put(key, new PackObservation(key, real,
                        SourceStamp.captureFile(manifest),
                        Files.isRegularFile(cover, LinkOption.NOFOLLOW_LINKS)
                                ? SourceStamp.captureFile(cover) : null));
            }
            return new RootInventoryState.Complete(identity, models, packs);
        } catch (IOException | RuntimeException error) {
            return new RootInventoryState.Incomplete(identity,
                    ModelScanError.infrastructure(source.rootKind(), configured.toString(),
                            "ROOT_INVENTORY_INCOMPLETE", error));
        }
    }

    /** Re-observes exact files and affected model/subtree owners, never a leaf's parent tree. */
    public static RootInventoryState inventoryChanged(ModelCatalogSource source,
                                                      RootInventoryState.Complete previous,
                                                      Set<Path> changedPaths) {
        if (previous == null || changedPaths == null || changedPaths.isEmpty()) {
            return inventory(source);
        }
        var configured = source.path().toAbsolutePath().normalize();
        try {
            var canonical = configured.toRealPath();
            var rootAttributes = Files.readAttributes(canonical, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            var identity = new CatalogRootIdentity(source.rootKind(), canonical,
                    Objects.toString(rootAttributes.fileKey(), ""));
            if (!identity.equals(previous.root())) return inventory(source);
            if (!rootAttributes.isDirectory()) throw new IOException("Model root is not a directory");

            var scopes = new java.util.LinkedHashSet<Path>();
            var packScopes = new java.util.LinkedHashSet<Path>();
            for (var rawChanged : changedPaths) {
                var changed = rawChanged.toAbsolutePath().normalize();
                if (changed.startsWith(configured) && !configured.equals(canonical)) {
                    changed = canonical.resolve(configured.relativize(changed));
                }
                if (canonical.startsWith(changed)) return inventory(source);
                if (!changed.startsWith(canonical) || isEditorTemporaryFile(changed)) continue;
                final var changedPath = changed;
                var rawOwner = previous.sources().values().stream()
                        .filter(observation -> observation.stamp() instanceof SourceStamp.RawDirectory)
                        .map(SourceObservation::absolutePath)
                        .filter(changedPath::startsWith)
                        .max(Comparator.comparingInt(Path::getNameCount)).orElse(null);
                if (rawOwner != null) {
                    scopes.add(rawOwner);
                    continue;
                }
                var name = changed.getFileName().toString();
                if (name.equals("ysm.json") || name.equals("main.json") || name.equals("model.json") || isPackMarker(name)) {
                    scopes.add(changed.getParent());
                } else if (name.endsWith(".omysm.json")) {
                    var modelName = name.substring(0, name.length() - ".omysm.json".length());
                    var model = changed.resolveSibling(modelName);
                    if (isArchive(model)) scopes.add(model);
                } else if (name.endsWith(".fbxmap.json")) {
                    var modelName = name.substring(0, name.length() - ".fbxmap.json".length());
                    var model = changed.resolveSibling(modelName);
                    if (isArchive(model)) scopes.add(model);
                } else if (name.endsWith(".resources.json")) {
                    var modelName = name.substring(0, name.length() - ".resources.json".length());
                    var model = changed.resolveSibling(modelName);
                    if (isArchive(model)) scopes.add(model);
                } else {
                    // This may be a deleted directory: retaining the exact path still
                    // removes all previously known descendants without opening siblings.
                    scopes.add(changed);
                }
                if (name.equals("ysm-pack.json") || name.equals("ysm-pack.png")) {
                    packScopes.add(changed.getParent());
                }
                boolean modelSidecar = name.endsWith(".fbxmap.json") || name.endsWith(".resources.json");
                if (!modelSidecar && (SourceStamp.isSceneDependency(changed) || Files.isDirectory(changed,
                        LinkOption.NOFOLLOW_LINKS) || previous.sources().values().stream()
                        .anyMatch(observation -> observation.absolutePath().startsWith(changedPath)))) {
                    // Loose scenes collect dependencies below their model directory.
                    // Restrict invalidation to owners that can include this path.
                    previous.sources().values().stream()
                            .filter(observation -> observation.key().sourceKind()
                                    == ModelSourceKind.GENERIC_RAW_FILE || SourceStamp.isBedrock(observation.absolutePath()))
                            .filter(observation -> !observation.absolutePath().toString()
                                    .toLowerCase(Locale.ROOT).endsWith(".yscene"))
                            .map(SourceObservation::absolutePath)
                            .filter(model -> changedPath.startsWith(model.getParent()))
                            .forEach(scopes::add);
                }
            }
            var reduced = new ArrayList<Path>();
            scopes.stream().sorted(Comparator.comparingInt(Path::getNameCount)).forEach(scope -> {
                if (reduced.stream().noneMatch(scope::startsWith)) reduced.add(scope);
            });
            var models = new LinkedHashMap<>(previous.sources());
            var packs = new LinkedHashMap<>(previous.packs());
            var dependencyStamps = new java.util.HashMap<Path, SourceStamp.RawDirectory>();
            for (var scope : reduced) {
                models.entrySet().removeIf(entry -> entry.getValue().absolutePath().startsWith(scope));
                packs.entrySet().removeIf(entry -> entry.getValue().directory().startsWith(scope));
                final BasicFileAttributes attributes;
                try {
                    attributes = Files.readAttributes(scope, BasicFileAttributes.class,
                            LinkOption.NOFOLLOW_LINKS);
                } catch (java.nio.file.NoSuchFileException missing) {
                    continue;
                }
                if (attributes.isSymbolicLink() || attributes.isOther()) {
                    throw new IOException("Links and special entries are not allowed: " + scope);
                }
                var real = requireInside(canonical, scope);
                if (attributes.isRegularFile()) {
                    if (isArchive(real)) addModel(identity, real, models, dependencyStamps);
                    continue;
                }
                if (isRawDirectory(real) || isCpmDirectory(real) || isSpmDirectory(real)) {
                    addModel(identity, real, models, dependencyStamps);
                    continue;
                }
                var discovered = discover(real);
                if (!discovered.failures().isEmpty()) {
                    var failure = discovered.failures().get(0);
                    throw new IOException("Model subtree traversal is incomplete at "
                            + failure.path(), failure.error());
                }
                for (var model : discovered.models()) {
                    addModel(identity, requireInside(canonical, model), models, dependencyStamps);
                }
                packScopes.addAll(discovered.packDirectories());
            }
            for (var directory : packScopes) addPack(identity, directory, packs);
            return new RootInventoryState.Complete(identity, models, packs);
        } catch (IOException | RuntimeException error) {
            return new RootInventoryState.Incomplete(previous.root(),
                    ModelScanError.infrastructure(source.rootKind(), configured.toString(),
                            "ROOT_INVENTORY_INCOMPLETE", error));
        }
    }

    static boolean isEditorTemporaryFile(Path path) {
        var name = path.getFileName().toString();
        return name.startsWith(".omysm-") && name.endsWith(".tmp");
    }

    private static void addPack(CatalogRootIdentity identity, Path directory,
                                Map<ModelPackSourceKey, PackObservation> packs) throws IOException {
        var canonical = identity.canonicalAbsoluteRoot();
        var hierarchy = directory.equals(canonical) ? ""
                : ModelPath.relativeTo(canonical, directory).value() + "/";
        var key = new ModelPackSourceKey(identity, hierarchy);
        packs.remove(key);
        var manifest = directory.resolve("ysm-pack.json");
        if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)) return;
        var real = requireInside(canonical, directory);
        var cover = real.resolve("ysm-pack.png");
        packs.put(key, new PackObservation(key, real, SourceStamp.captureFile(manifest),
                Files.isRegularFile(cover, LinkOption.NOFOLLOW_LINKS)
                        ? SourceStamp.captureFile(cover) : null));
    }

    private static void addModel(CatalogRootIdentity identity, Path real,
                                 Map<ModelSourceKey, SourceObservation> models,
                                 Map<Path, SourceStamp.RawDirectory> dependencyStamps)
            throws IOException {
        var kind = sourceKind(real);
        var relative = ModelPath.relativeTo(identity.canonicalAbsoluteRoot(), real);
        var key = new ModelSourceKey(identity, relative, kind);
        var stamp = Files.isDirectory(real, LinkOption.NOFOLLOW_LINKS)
                ? SourceStamp.captureDirectory(real) : SourceStamp.captureFile(real, dependencyStamps);
        var estimatedBytes = stamp instanceof SourceStamp.File file
                ? file.size() : ((SourceStamp.RawDirectory) stamp).totalBytes();
        models.put(key, new SourceObservation(key, real, stamp, estimatedBytes));
    }

    private static RootInventoryState.Complete complete(CatalogRootIdentity identity,
                                                         Path canonical,
                                                         Map<ModelSourceKey, SourceObservation> models,
                                                         Map<ModelPackSourceKey, PackObservation> packs) {
        return new RootInventoryState.Complete(identity, models, packs);
    }

    public static SourceObservation observe(ModelSourceKey expectedKey, Path path)
            throws IOException {
        var real = requireInside(expectedKey.root().canonicalAbsoluteRoot(), path);
        var actualKind = sourceKind(real);
        if (actualKind != expectedKey.sourceKind()) {
            throw new IOException("Model source kind changed while loading: " + path);
        }
        var stamp = Files.isDirectory(real, LinkOption.NOFOLLOW_LINKS)
                ? SourceStamp.captureDirectory(real) : SourceStamp.captureFile(real);
        var estimatedBytes = stamp instanceof SourceStamp.File file
                ? file.size() : ((SourceStamp.RawDirectory) stamp).totalBytes();
        return new SourceObservation(expectedKey, real, stamp, estimatedBytes);
    }

    public static Result discover(Path root) throws IOException {
        var models = new ArrayList<Path>();
        var packDirectories = new ArrayList<Path>();
        var failures = new ArrayList<Failure>();

        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                if (attributes.isSymbolicLink() || attributes.isOther()) {
                    failures.add(new Failure(directory,
                            new IOException("Links and special directories are not allowed")));
                    return FileVisitResult.SKIP_SUBTREE;
                }
                if (!directory.equals(root) && (isRawDirectory(directory) || isCpmDirectory(directory) || isSpmDirectory(directory))) {
                    models.add(directory);
                    return FileVisitResult.SKIP_SUBTREE;
                }
                packDirectories.add(directory);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (attributes.isSymbolicLink() || attributes.isOther()) {
                    failures.add(new Failure(file,
                            new IOException("Links and special files are not allowed")));
                } else if (attributes.isRegularFile() && isArchive(file)) {
                    models.add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException error) {
                failures.add(new Failure(file, error));
                return FileVisitResult.CONTINUE;
            }
        });

        Comparator<Path> byRelativePath = Comparator.comparing(
                path -> normalizedRelative(root, path));
        models.sort(byRelativePath);
        packDirectories.sort(byRelativePath);
        failures.sort(Comparator.comparing(failure -> normalizedRelative(root, failure.path())));
        return new Result(models, packDirectories, failures);
    }

    private static final Set<String> PACK_MARKERS = Set.of("avatar.json", "avatar.nbt", "v3d.json");

    private static boolean isPackMarker(String name) { return PACK_MARKERS.contains(name); }

    private static boolean isSpmDirectory(Path directory) {
        return PACK_MARKERS.stream().anyMatch(name ->
                Files.isRegularFile(directory.resolve(name), LinkOption.NOFOLLOW_LINKS));
    }

    private static boolean isRawDirectory(Path directory) {
        return Files.isRegularFile(directory.resolve("ysm.json"), LinkOption.NOFOLLOW_LINKS)
                || Files.isRegularFile(directory.resolve("main.json"), LinkOption.NOFOLLOW_LINKS);
    }

    private static boolean isCpmDirectory(Path directory) {
        return Files.isRegularFile(directory.resolve("model.json"), LinkOption.NOFOLLOW_LINKS);
    }

    private static boolean isArchive(Path file) {
        var name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.equals("geometry.json") || FILE_EXTENSIONS.stream().anyMatch(name::endsWith);
    }

    private static ModelSourceKind sourceKind(Path source) throws IOException {
        if (Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) {
            if (!isRawDirectory(source) && isSpmDirectory(source)) return ModelSourceKind.SPM_SOURCE;
            return isCpmDirectory(source) ? ModelSourceKind.CPM_RAW_DIRECTORY
                    : ModelSourceKind.CURRENT_RAW_DIRECTORY;
        }
        var name = source.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".mxc")) {
            return ModelSourceKind.DIRECT_CONTAINER;
        }
        if (name.endsWith(".unitypackage")) {
            return ModelSourceKind.GENERIC_UNITY_PACKAGE;
        }
        if (name.endsWith(".bbmodel") || SourceStamp.isBedrock(source) || name.endsWith(".figura") || name.endsWith(".v3d")) {
            return ModelSourceKind.SPM_SOURCE;
        }
        if (name.endsWith(".zip")) {
            try {
                switch (cc.sirrus.ysmlib.YsmRuntime.models().classifyZip(source)) {
                    case "YSM_MANIFEST", "YSM_LEGACY_ARCHIVE" -> { return ModelSourceKind.CURRENT_RAW_ARCHIVE; }
                    case "FIGURA_AVATAR", "FIGURA_NBT",
                         "BBMODEL_PROJECT", "BBMODEL_PACK", "BEDROCK_PACK", "V3D_PACKAGE" -> {
                        return ModelSourceKind.SPM_SOURCE;
                    }
                }
            } catch (IOException | IllegalArgumentException ignored) {
                // A damaged pack must not invalidate the entire root inventory.
            }
            if (isCpmArchive(source)) return ModelSourceKind.CPM_RAW_ARCHIVE;
            if (isGenericWorkspaceArchive(source)) return ModelSourceKind.GENERIC_WORKSPACE_ARCHIVE;
        }
        if (GENERIC_EXTENSIONS.stream().anyMatch(name::endsWith)) {
            return ModelSourceKind.GENERIC_RAW_FILE;
        }
        if (name.endsWith(".ysm")) {
            try {
                if (hasCurrentContainerMagic(source)) {
                    return ModelSourceKind.DIRECT_CONTAINER;
                }
                return switch (LegacyYsmHeader.probe(source)) {
                    case V1_RAW, V2_RAW -> ModelSourceKind.SPM_SOURCE;
                    case V3_ENCRYPTED -> ModelSourceKind.LEGACY_ARCHIVE;
                    case UNSUPPORTED -> ModelSourceKind.UNSUPPORTED_YSM;
                };
            } catch (IOException invalid) {
                return ModelSourceKind.UNSUPPORTED_YSM;
            }
        }
        return ModelSourceKind.CURRENT_RAW_ARCHIVE;
    }

    private static boolean isCpmArchive(Path source) {
        try (var zip = new java.util.zip.ZipFile(source.toFile())) {
            return zip.stream().anyMatch(entry -> !entry.isDirectory()
                    && (entry.getName().replace('\\', '/').equalsIgnoreCase("model.json")
                    || entry.getName().replace('\\', '/').toLowerCase(Locale.ROOT).endsWith("/model.json")));
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }

    private static boolean isGenericWorkspaceArchive(Path source) {
        try (var zip = new java.util.zip.ZipFile(source.toFile())) {
            return zip.stream().anyMatch(entry -> !entry.isDirectory()
                    && isGenericArchiveModel(entry.getName()));
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }

    private static boolean isGenericArchiveModel(String value) {
        var name = value.replace('\\', '/').toLowerCase(Locale.ROOT);
        return name.endsWith(".fbx") || name.endsWith(".gltf") || name.endsWith(".glb")
                || name.endsWith(".vrm") || name.endsWith(".pmx") || name.endsWith(".pmd") || name.endsWith(".pmm");
    }

    private static boolean hasCurrentContainerMagic(Path source) throws IOException {
        try (var input = Files.newInputStream(source)) {
            return Arrays.equals(input.readNBytes(AssetContainerConstant.HEAD.length),
                    AssetContainerConstant.HEAD);
        }
    }

    private static Path requireInside(Path root, Path candidate) throws IOException {
        var real = candidate.toRealPath();
        if (!real.startsWith(root)) {
            throw new IOException("Model source escapes its root: " + candidate);
        }
        return real;
    }

    private static String normalizedRelative(Path root, Path path) {
        try {
            return root.relativize(path).toString().replace('\\', '/');
        } catch (IllegalArgumentException ignored) {
            return path.toString().replace('\\', '/');
        }
    }

    public record Result(List<Path> models, List<Path> packDirectories, List<Failure> failures) {
        public Result {
            models = List.copyOf(models);
            packDirectories = List.copyOf(packDirectories);
            failures = List.copyOf(failures);
        }
    }

    public record Failure(Path path, IOException error) {
    }
}
