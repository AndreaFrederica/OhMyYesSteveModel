package cc.sirrus.ysmlib.codec.java;

import cc.sirrus.ysmlib.codec.HashProvider;
import java.nio.ByteBuffer;
import org.bouncycastle.crypto.digests.Blake3Digest;

public final class JavaHashProvider implements HashProvider {
    @Override public String id() { return "java-blake3"; }

    @Override public byte[] blake3(ByteBuffer input) {
        return blake3Parts(java.util.List.of(input));
    }

    @Override public byte[] blake3Parts(Iterable<ByteBuffer> parts) {
        var digest = new Blake3Digest(256);
        byte[] block = null;
        for (var input : parts) {
            var bytes = input.duplicate();
            if (bytes.hasArray()) {
                digest.update(bytes.array(), bytes.arrayOffset() + bytes.position(), bytes.remaining());
            } else {
                if (block == null) block = new byte[8192];
                while (bytes.hasRemaining()) {
                    int count = Math.min(block.length, bytes.remaining());
                    bytes.get(block, 0, count); digest.update(block, 0, count);
                }
            }
        }
        byte[] result = new byte[32]; digest.doFinal(result, 0); return result;
    }
}
