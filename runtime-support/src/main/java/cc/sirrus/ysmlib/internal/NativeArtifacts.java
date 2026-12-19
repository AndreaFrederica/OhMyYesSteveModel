package cc.sirrus.ysmlib.internal;

import cc.sirrus.ysmlib.v2.storage.AtomicObjectStore;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/** Resolves only library-owned accelerators, never model-supplied resources. */
public final class NativeArtifacts {
    private NativeArtifacts() {}

    public static Path find(String capability) {
        switch (capability) {
            case "skinning", "physics", "fbx", "tangents" -> {}
            default -> throw new IllegalArgumentException("Unknown native capability: " + capability);
        }
        String override = System.getProperty("ysm.runtime." + capability + "Library", "");
        if (!override.isBlank()) return Path.of(override);
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String platform = os.startsWith("windows") ? "windows" : os.startsWith("mac") ? "macos" : os.startsWith("linux") ? "linux" : null;
        String arch = switch (System.getProperty("os.arch", "").toLowerCase(Locale.ROOT)) {
            case "amd64", "x86_64" -> "x64";
            case "aarch64", "arm64" -> "arm64";
            default -> null;
        };
        if (platform == null || arch == null) return null;
        String target = platform + "-" + arch;
        String name = System.mapLibraryName("ysmlib_" + capability);
        String rootOverride = System.getProperty("ysm.runtime.nativeDir", "");
        if (!rootOverride.isBlank()) {
            return Path.of(rootOverride, target, name);
        }
        String resource = "/META-INF/ysmlib/natives/" + target + "/" + name;
        try (var manifest = NativeArtifacts.class.getResourceAsStream(resource + ".sha256")) {
            if (manifest == null) return null;
            String hash = new String(manifest.readNBytes(67), StandardCharsets.US_ASCII).strip();
            if (!hash.matches("[0-9a-f]{64}")) throw new IOException("Invalid native digest");
            Path root = Path.of("ysmlib", "natives", "bundled").toAbsolutePath().normalize();
            Path path = root.resolve(target).resolve(hash).resolve(name);
            new AtomicObjectStore(root).materializeReplacing("natives", target + "/" + hash + "/" + name,
                    path, candidate -> hash.equals(digest(candidate)), staging -> {
                        try (var binary = NativeArtifacts.class.getResourceAsStream(resource)) {
                            if (binary == null) throw new IOException("Missing bundled binary: " + name);
                            Files.copy(binary, staging);
                        }
                    });
            return path;
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot install bundled native library " + name, failure);
        }
    }

    private static String digest(Path file) throws IOException {
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            for (int n; (n = input.read(buffer)) != -1;) digest.update(buffer, 0, n);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
