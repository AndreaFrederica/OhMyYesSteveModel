package cc.sirrus.ysmlib.v2;

import dev.spm.core.api.DecodePolicy;
import dev.spm.core.api.ModelSourceKind;
import dev.spm.core.api.ResourceKey;
import dev.spm.core.format.common.PackageClassifier;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;

/** ZIP discovery is based on directory metadata; payload validation belongs to the importer. */
final class SpmZipDiscovery {
    private SpmZipDiscovery() {}

    static ModelSourceKind classify(byte[] source, DecodePolicy policy) throws IOException {
        try (var zip = open(source, policy)) {
            return PackageClassifier.classify(entries(zip, policy).keySet());
        }
    }

    static byte[] read(ZipFile zip, ZipArchiveEntry entry, Runnable checkpoint) throws IOException {
        long size = entry.getSize();
        if (!zip.canReadEntryData(entry) || size < 0 || size >= Integer.MAX_VALUE)
            throw new IOException("Unsupported ZIP entry");
        var data = new byte[(int) size];
        var crc = new java.util.zip.CRC32();
        try (var stream = zip.getInputStream(entry)) {
            for (int offset = 0; offset < data.length;) {
                checkpoint.run();
                int count = stream.read(data, offset, Math.min(8192, data.length - offset));
                if (count <= 0) throw new IOException("Incomplete ZIP entry: " + entry.getName());
                crc.update(data, offset, count);
                offset += count;
            }
            if (stream.read() != -1 || crc.getValue() != entry.getCrc())
                throw new IOException("ZIP size or CRC mismatch: " + entry.getName());
        }
        return data;
    }

    static ZipFile open(byte[] source, DecodePolicy policy) throws IOException {
        if (source.length > policy.maxInputBytes()) throw new IOException("ZIP input limit exceeded");
        var channel = new SeekableInMemoryByteChannel(source);
        try {
            return ZipFile.builder().setSeekableByteChannel(channel).setUseUnicodeExtraFields(false).get();
        } catch (IOException | RuntimeException | Error failure) {
            channel.close();
            throw failure;
        }
    }

    static Map<ResourceKey, ZipArchiveEntry> entries(ZipFile zip, DecodePolicy policy) throws IOException {
        return entries(zip, policy, false);
    }

    static Map<ResourceKey, ZipArchiveEntry> entries(ZipFile zip, DecodePolicy policy, boolean strict) throws IOException {
        var names = new LinkedHashMap<String, ZipArchiveEntry>();
        var entries = zip.getEntries();
        {
            int count = 0;
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (++count > policy.maxEntries()) throw new IOException("ZIP entry limit exceeded");
                if (strict && entry.isUnixSymlink()) throw new IOException("Link in model archive");
                if (entry.isDirectory()) continue;
                String name;
                byte[] raw = entry.getRawName();
                try {
                    name = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
                } catch (CharacterCodingException malformedUtf8) {
                    if (entry.getGeneralPurposeBit().usesUTF8ForNames()) throw malformedUtf8;
                    name = Charset.forName("GBK").newDecoder().decode(ByteBuffer.wrap(raw)).toString();
                }
                name = name.replace('\\', '/');
                while (name.startsWith("./")) name = name.substring(2);
                while (name.endsWith("/")) name = name.substring(0, name.length() - 1);
                if (name.getBytes(StandardCharsets.UTF_8).length > policy.maxStringBytes())
                    throw new IOException("ZIP entry name limit exceeded");
                if (!name.isEmpty() && names.putIfAbsent(name, entry) != null)
                    throw new IOException("Duplicate ZIP entry: " + name);
            }
        }

        String root = null;
        for (String name : names.keySet()) {
            int slash = name.indexOf('/');
            if (slash <= 0 || (root != null && !root.equals(name.substring(0, slash)))) {
                root = null;
                break;
            }
            root = name.substring(0, slash);
        }
        var keys = new LinkedHashMap<ResourceKey, ZipArchiveEntry>();
        for (String name : names.keySet()) {
            try {
                var key = new ResourceKey(name);
                keys.put(strict || root == null ? key : new ResourceKey(name.substring(root.length() + 1)), names.get(name));
            } catch (IllegalArgumentException invalidName) {
                if (strict) throw new IOException("Invalid model resource path", invalidName);
                // Unaddressable paths are never offered as model entry points.
            }
        }
        return keys;
    }
}
