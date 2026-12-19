package com.elfmcys.ysm.config;

import cc.sirrus.modernconfig.api.ConfigFile;
import cc.sirrus.modernconfig.api.ModernConfigApi;
import java.nio.file.Path;
import java.util.List;

/** One schema traversal for load or save; only ModernConfig touches disk. */
final class SettingsStore implements AutoCloseable {
    private final ConfigFile file;
    private final boolean writing;

    SettingsStore(Path directory, boolean client, boolean writing) {
        this.writing = writing;
        file = open(directory, client);
    }

    static ConfigFile open(Path directory, boolean client) {
        return ModernConfigApi.builder("ysm").directory(directory)
                .fileName(client ? "client.toml" : "server.toml").open();
    }

    private void bind(String key, Object value, String comment) {
        if (!file.contains(key)) file.define(key, value, comment);
        else if (writing) file.set(key, value);
    }

    boolean flag(String key, boolean value, String comment) {
        bind(key, value, comment);
        return file.getBoolean(key, value);
    }

    int integer(String key, int value, String comment, int min, int max) {
        bind(key, Math.clamp(value, min, max), comment);
        return file.getInt(key, value, min, max);
    }

    double decimal(String key, double value, String comment, double min, double max) {
        bind(key, Math.clamp(value, min, max), comment);
        return file.getDouble(key, value, min, max);
    }

    String text(String key, String value, String comment) {
        bind(key, value, comment);
        return file.getString(key, value);
    }

    String[] strings(String key, String[] value, String comment) {
        bind(key, List.of(value), comment);
        return file.getStringList(key, List.of(value)).toArray(String[]::new);
    }

    <E extends Enum<E>> E choice(String key, E value, String comment) {
        bind(key, value.name(), comment);
        return file.getEnum(key, value.getDeclaringClass(), value);
    }

    void save() { file.save(); }
    @Override public void close() { file.close(); }
}
