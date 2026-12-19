package com.elfmcys.ysm.client.sound.stream;

import cc.sirrus.ysmlib.audio.SupportedAudioProbe;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

class PortableAudioTest {
    @Test void opus() throws Exception { decode("14_momo/sounds/fly_on.ogg", true); }
    @Test void vorbis() throws Exception { decode("18_wedding/sounds/motor.ogg", false); }

    private void decode(String path, boolean opus) throws Exception {
        try (var in = Objects.requireNonNull(getClass().getResourceAsStream("/assets/ysm/builtin/wine_fox/" + path))) {
            var bytes = ByteBuffer.wrap(in.readAllBytes());
            var media = SupportedAudioProbe.inspect(bytes).media();
            CustomAudioStream stream = opus ? new OpusAudioStream(bytes, media) : new VorbisAudioStream(bytes, media);
            try (stream) {
                assertEquals(1, stream.getFormat().getChannels());
                assertEquals(media.sampleRate(), (long) stream.getFormat().getSampleRate());
                long decoded = 0;
                for (var pcm = stream.read(513); pcm.hasRemaining(); pcm = stream.read(513)) {
                    assertTrue(pcm.isDirect());
                    assertEquals(0, pcm.remaining() % 2);
                    decoded += pcm.remaining();
                    assertTrue(decoded <= media.frames() * 2);
                }
                assertEquals(media.frames() * 2, decoded);
                assertFalse(stream.read(1).hasRemaining());
            }
            assertTrue(stream.isClosed());
            assertFalse(stream.read(512).hasRemaining());
        }
    }
}
