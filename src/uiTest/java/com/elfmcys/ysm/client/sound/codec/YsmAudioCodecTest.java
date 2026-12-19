package com.elfmcys.ysm.client.sound.codec;

import cc.sirrus.ysmlib.audio.SupportedAudioProbe;
import com.elfmcys.ysm.client.event.AudioCodecSetupEvent;
import com.elfmcys.ysm.client.sound.stream.AudioStreamProvider;
import com.elfmcys.ysm.client.sound.stream.CustomAudioStream;
import com.elfmcys.ysm.client.sound.stream.OpusAudioStream;
import com.elfmcys.ysm.client.sound.stream.VorbisAudioStream;
import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import paulscode.sound.FilenameURL;
import paulscode.sound.SoundSystemConfig;

import static org.junit.jupiter.api.Assertions.*;

class YsmAudioCodecTest {
    @Test void codecRegistersAndStreamsTaishoMaidCarSounds() throws Exception {
        AudioCodecSetupEvent.ensureCodecRegistered();
        var codec = SoundSystemConfig.getCodec(YsmAudioUrl.identifier());
        assertNotNull(codec, "YsmAudioCodec must resolve by FilenameURL extension");
        assertInstanceOf(YsmAudioCodec.class, codec);

        verifyStream("01_taisho_maid/sounds/car_idle.ogg", false);
        verifyStream("01_taisho_maid/sounds/car_run.ogg", false);
        verifyStream("14_momo/sounds/fly_on.ogg", true);
    }

    private static void verifyStream(String asset, boolean opus) throws Exception {
        byte[] raw;
        try (var in = Objects.requireNonNull(
                YsmAudioCodecTest.class.getResourceAsStream("/assets/ysm/builtin/wine_fox/" + asset))) {
            raw = in.readAllBytes();
        }
        var media = SupportedAudioProbe.inspect(ByteBuffer.wrap(raw)).media();
        AudioStreamProvider provider = new AudioStreamProvider() {
            @Override public @NotNull CompletableFuture<CustomAudioStream> openStream(boolean looping) {
                try {
                    var buf = ByteBuffer.wrap(raw);
                    return CompletableFuture.completedFuture(
                            opus ? new OpusAudioStream(buf, media) : new VorbisAudioStream(buf, media));
                } catch (Exception e) {
                    return CompletableFuture.failedFuture(e);
                }
            }
            @Override public void stop() {}
            @Override public CompletionStage<Void> stopped() { return new CompletableFuture<>(); }
        };

        var url = YsmAudioUrl.create(provider);
        var filenameUrl = new FilenameURL(url, YsmAudioUrl.identifier());
        var codec = SoundSystemConfig.getCodec(filenameUrl.getFilename());
        assertNotNull(codec);
        assertTrue(codec.initialize(filenameUrl.getURL()));
        assertTrue(codec.initialized());
        var all = codec.readAll();
        assertNotNull(all);
        assertEquals(media.frames() * 2L, all.audioData.length);
        assertEquals(media.sampleRate(), (long) all.audioFormat.getSampleRate());
        assertTrue(codec.endOfStream());
        codec.cleanup();
    }
}
