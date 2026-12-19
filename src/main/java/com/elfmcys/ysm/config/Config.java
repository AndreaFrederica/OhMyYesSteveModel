package com.elfmcys.ysm.config;

import net.minecraftforge.fml.relauncher.Side;
import java.nio.file.Path;

public final class Config {
    private static Path directory;
    private static boolean client;

    private Config() {}

    public static synchronized void init(Path configRoot, Side side) {
        if (directory != null) throw new IllegalStateException("Settings already initialized");
        client = side.isClient();
        Path target = configRoot.resolve("omysm");
        sync(target, client, false);
        directory = target;
    }

    public static synchronized void save() {
        if (directory == null) throw new IllegalStateException("Settings not initialized");
        sync(directory, client, true);
    }

    public static synchronized cc.sirrus.modernconfig.api.ConfigFile openClientSettings() {
        if (directory == null || !client) throw new IllegalStateException("Client settings unavailable");
        return SettingsStore.open(directory, true);
    }

    public static synchronized void reloadClientSettings() {
        if (directory == null || !client) throw new IllegalStateException("Client settings unavailable");
        sync(directory, true, false);
    }

    static void sync(Path target, boolean client, boolean writing) {
        try (var settings = new SettingsStore(target, client, writing)) {
            if (client) {
                ClientConfig.build(settings);
                ExtraPlayerScreenConfig.build(settings);
                LoadingStateScreenConfig.build(settings);
            } else ServerConfig.build(settings);
            settings.save();
        }
    }
}
