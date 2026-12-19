package com.elfmcys.ysm.model.catalog.source;

import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.storage.ModelHashing;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Objects;

public sealed interface SourceStamp permits SourceStamp.File, SourceStamp.RawDirectory {
    static boolean isBedrock(Path path) {
        var name = path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        return name.equals("geometry.json") || name.endsWith(".geo.json");
    }

    static File captureFile(Path path) throws IOException {
        return captureFile(path, new java.util.HashMap<>());
    }

    static File captureFile(Path path, java.util.Map<Path, RawDirectory> dependencyStamps) throws IOException {
        var attributes = Files.readAttributes(path, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.isSymbolicLink()) {
            throw new IOException("Model source is not a regular non-link file: " + path);
        }
        String key=Objects.toString(attributes.fileKey(), "") + "|mtime=" + attributes.lastModifiedTime();
        String name=path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        if(isBedrock(path) || java.util.List.of(".pmx",".pmd",".pmm",".vrm",".gltf",".glb",".fbx",".unitypackage",".zip",".yscene").stream().anyMatch(name::endsWith)) {
            Path profile=path.resolveSibling(path.getFileName()+".omysm.json");
            if(Files.exists(profile,LinkOption.NOFOLLOW_LINKS)) {
                var p=Files.readAttributes(profile,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                if(!p.isRegularFile() || p.isSymbolicLink()) throw new IOException("Model profile is not a regular non-link file: "+profile);
                key+="|profile="+p.size()+":"+p.lastModifiedTime()+":"+Objects.toString(p.fileKey(),"");
            }
            if(name.endsWith(".fbx") || name.endsWith(".unitypackage") || name.endsWith(".zip")) {
                Path mapping=path.resolveSibling(path.getFileName()+".fbxmap.json");
                if(Files.exists(mapping,LinkOption.NOFOLLOW_LINKS)) {
                    var m=Files.readAttributes(mapping,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                    if(!m.isRegularFile()||m.isSymbolicLink())throw new IOException("FBX mapping is not a regular non-link file: "+mapping);
                    key+="|fbxMapping="+m.size()+":"+m.lastModifiedTime()+":"+Objects.toString(m.fileKey(),"");
                }
            }
            if(name.endsWith(".fbx") || name.endsWith(".unitypackage") || name.endsWith(".zip")) {
                Path resources=path.resolveSibling(path.getFileName()+".resources.json");
                if(Files.exists(resources,LinkOption.NOFOLLOW_LINKS)) {
                    var r=Files.readAttributes(resources,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                    if(!r.isRegularFile()||r.isSymbolicLink())throw new IOException("FBX resource mapping is not a regular non-link file: "+resources);
                    key+="|fbxResources="+r.size()+":"+r.lastModifiedTime()+":"+Objects.toString(r.fileKey(),"");
                }
            }
            if (!name.endsWith(".unitypackage") && !name.endsWith(".zip") && !name.endsWith(".yscene")) {
                var parent = path.toAbsolutePath().normalize().getParent();
                if (name.endsWith(".pmm")) {
                    key += "|dependencies=" + captureDependencies(parent, true).metadataDigest();
                } else {
                    var stamp = dependencyStamps.get(parent);
                    if (stamp == null) {
                        stamp = captureDependencies(parent, false);
                        dependencyStamps.put(parent, stamp);
                    }
                    key += "|dependencies=" + stamp.metadataDigest();
                }
            }
        }
        return new File(attributes.size(), attributes.lastModifiedTime().toMillis(),key);
    }

    static RawDirectory captureDirectory(Path root) throws IOException {
        return captureDirectory(root, false);
    }

    /** Metadata only, matching the loose scene importer's dependency collection. */
    static RawDirectory captureDependencies(Path root) throws IOException {
        return captureDirectory(root, true, false);
    }

    static RawDirectory captureDependencies(Path root, boolean includeMmdModels) throws IOException {
        return captureDirectory(root, true, includeMmdModels);
    }

    static boolean isSceneDependency(Path file) {
        return isSceneDependency(file, false);
    }

    static boolean isSceneDependency(Path file, boolean includeMmdModels) {
        var name = file.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        if (includeMmdModels && (name.endsWith(".pmx") || name.endsWith(".pmd"))) return true;
        return java.util.List.of(".png", ".jpg", ".jpeg", ".bmp", ".tga", ".webp",
                ".spa", ".sph", ".dds", ".avif", ".ztx", ".bin", ".vmd", ".vpd", ".bvh", ".vrma", ".gltf", ".glb", ".fbxmap.json", ".resources.json")
                .stream().anyMatch(name::endsWith);
    }

    private static RawDirectory captureDirectory(Path root, boolean dependenciesOnly) throws IOException {
        return captureDirectory(root, dependenciesOnly, false);
    }

    private static RawDirectory captureDirectory(Path root, boolean dependenciesOnly, boolean includeMmdModels) throws IOException {
        var entries = new ArrayList<DirectoryEntry>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory,
                                                     BasicFileAttributes attributes)
                    throws IOException {
                rejectLink(directory, attributes);
                if (!dependenciesOnly && !directory.equals(root)) {
                    entries.add(DirectoryEntry.directory(relative(root, directory), attributes));
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                    throws IOException {
                rejectLink(file, attributes);
                if (!attributes.isRegularFile()) {
                    throw new IOException("Unsupported entry in raw model source: " + file);
                }
                if (!dependenciesOnly || (isSceneDependency(file, includeMmdModels) && !isModelSidecar(file))) {
                    entries.add(DirectoryEntry.file(relative(root, file), attributes));
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException error)
                    throws IOException {
                throw new IOException("Failed to observe raw model source entry: " + file, error);
            }
        });
        entries.sort(Comparator.comparing(DirectoryEntry::path));
        var bytes = new ByteArrayOutputStream();
        long totalBytes = 0;
        var fileCount = 0;
        try (var output = new DataOutputStream(bytes)) {
            for (var entry : entries) {
                output.writeUTF(entry.path);
                output.writeByte(entry.type);
                output.writeLong(entry.size);
                output.writeLong(entry.lastModifiedMillis);
                output.writeUTF(entry.fileKey);
                if (entry.type == 1) {
                    totalBytes = Math.addExact(totalBytes, entry.size);
                    fileCount++;
                }
            }
        }
        return new RawDirectory(ModelHashing.blake3(bytes.toByteArray()), fileCount, totalBytes);
    }

    /** Sidecars belong only to their adjacent model and must not invalidate
     * unrelated sibling models that share the same workspace directory. */
    private static boolean isModelSidecar(Path file) {
        var name = file.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        return name.endsWith(".fbxmap.json") || name.endsWith(".resources.json");
    }

    private static void rejectLink(Path path, BasicFileAttributes attributes) throws IOException {
        if (attributes.isSymbolicLink() || attributes.isOther()) {
            throw new IOException("Links and special entries are not allowed in model sources: " + path);
        }
    }

    private static String relative(Path root, Path path) {
        return root.relativize(path).toString().replace('\\', '/');
    }

    record File(long size, long lastModifiedMillis, String fileKey) implements SourceStamp {
        public File {
            if (size < 0) {
                throw new IllegalArgumentException("size must not be negative");
            }
            fileKey = Objects.requireNonNullElse(fileKey, "");
        }
    }

    record RawDirectory(Hash256 metadataDigest, int fileCount, long totalBytes)
            implements SourceStamp {
        public RawDirectory {
            Objects.requireNonNull(metadataDigest, "metadataDigest");
            if (fileCount < 0 || totalBytes < 0) {
                throw new IllegalArgumentException("directory counts must not be negative");
            }
        }
    }

    record DirectoryEntry(String path, int type, long size, long lastModifiedMillis,
                          String fileKey) {
        static DirectoryEntry file(String path, BasicFileAttributes attributes) {
            return new DirectoryEntry(path, 1, attributes.size(),
                    attributes.lastModifiedTime().toMillis(),
                    Objects.toString(attributes.fileKey(), "") + "|mtime=" + attributes.lastModifiedTime());
        }

        static DirectoryEntry directory(String path, BasicFileAttributes attributes) {
            // Windows can settle directory mtimes after child creation has completed.
            return new DirectoryEntry(path, 0, 0,
                    0,
                    Objects.toString(attributes.fileKey(), ""));
        }
    }
}
