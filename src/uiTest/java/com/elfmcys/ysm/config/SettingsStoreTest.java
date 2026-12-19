package com.elfmcys.ysm.config;

import java.nio.file.*;
import com.elfmcys.ysm.network.session.SessionMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SettingsStoreTest {
    @Test void typedRestartAndIsolation(@TempDir Path dir) throws Exception {
        var volume = ClientConfig.SOUND_VOLUME;
        var mode = ClientConfig.NETWORK_SESSION_MODE;
        var filter = ServerConfig.CLIENT_NOT_DISPLAY_MODEL_PATHS;
        var yaw = ExtraPlayerScreenConfig.PLAYER_YAW_OFFSET;
        try {
            Config.sync(dir, true, false);
            assertFalse(Files.exists(dir.resolve("server.toml")));
            ClientConfig.SOUND_VOLUME = 72.5;
            ClientConfig.NETWORK_SESSION_MODE = SessionMode.LOCAL;
            ExtraPlayerScreenConfig.PLAYER_YAW_OFFSET = -25f;
            Config.sync(dir, true, true);
            ClientConfig.SOUND_VOLUME = 0;
            ClientConfig.NETWORK_SESSION_MODE = SessionMode.AUTO;
            ExtraPlayerScreenConfig.PLAYER_YAW_OFFSET = 0;
            Config.sync(dir, true, false);
            assertEquals(72.5, ClientConfig.SOUND_VOLUME);
            assertEquals(SessionMode.LOCAL, ClientConfig.NETWORK_SESSION_MODE);
            assertEquals(-25f, ExtraPlayerScreenConfig.PLAYER_YAW_OFFSET);
            ServerConfig.CLIENT_NOT_DISPLAY_MODEL_PATHS = new String[]{"中文", "b"};
            Config.sync(dir, false, true);
            ServerConfig.CLIENT_NOT_DISPLAY_MODEL_PATHS = new String[0];
            Config.sync(dir, false, false);
            assertArrayEquals(new String[]{"中文", "b"}, ServerConfig.CLIENT_NOT_DISPLAY_MODEL_PATHS);
            assertFalse(Files.readString(dir.resolve("client.toml")).contains("server_scheduler"));
            assertFalse(Files.readString(dir.resolve("server.toml")).contains("sound_volume"));
        } finally {
            ClientConfig.SOUND_VOLUME = volume;
            ClientConfig.NETWORK_SESSION_MODE = mode;
            ServerConfig.CLIENT_NOT_DISPLAY_MODEL_PATHS = filter;
            ExtraPlayerScreenConfig.PLAYER_YAW_OFFSET = yaw;
        }
    }
}
