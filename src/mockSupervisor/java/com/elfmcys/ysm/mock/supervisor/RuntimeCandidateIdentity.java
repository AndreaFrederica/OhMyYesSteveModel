package com.elfmcys.ysm.mock.supervisor;

import com.google.gson.JsonParser;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.HexFormat;
import java.util.jar.JarFile;

record RuntimeCandidateIdentity(String revision, String runtimeLibrarySha256,
                                String manifestPath, String manifestSha256) {
    private static final String LOCK = "META-INF/ysmlib/spm-core.lock.json";

    static RuntimeCandidateIdentity load(Path library) throws IOException {
        String digest = sha256(library);
        try (var jar = new JarFile(library.toFile())) {
            for (String entry : new String[]{"cc/sirrus/ysmlib/YsmRuntime.class",
                    "cc/sirrus/ysmlib/v2/ModelLibrary.class", LOCK}) {
                if (jar.getEntry(entry) == null || jar.getEntry(entry).getSize() <= 0)
                    throw new IOException("Missing V2 entry " + entry);
            }
            try (var input = jar.getInputStream(jar.getEntry(LOCK))) {
                byte[] lock = input.readNBytes(1048577);
                if (lock.length > 1048576) throw new IOException("Oversized spm-core lock");
                var revision = JsonParser.parseString(new String(lock, StandardCharsets.UTF_8))
                        .getAsJsonObject().get("sourceRevision").getAsString();
                if (!revision.matches("[0-9a-f]{40}")) throw new IOException("Invalid spm-core revision");
                var candidate = new RuntimeCandidateIdentity(revision, digest, library.toRealPath() + "!/" + LOCK,
                        HexFormat.of().formatHex(hash().digest(lock)));
                candidate.verifyRuntimeLibrary(library);
                return candidate;
            } catch (RuntimeException invalid) {
                throw new IOException("Invalid V2 runtime lock", invalid);
            }
        }
    }

    void verifyRuntimeLibrary(Path library) throws IOException {
        if (!runtimeLibrarySha256.equals(sha256(library))) throw new IOException("V2 runtime changed");
    }

    private static MessageDigest hash() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static String sha256(Path file) throws IOException {
        var hash = hash();
        try (var input = new DigestInputStream(Files.newInputStream(file), hash)) {
            input.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(hash.digest());
    }
}
