package com.elfmcys.ysm.client.ui;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** Only resolve packaged UI resources belonging to this mod. */
public final class UiResources {
    private UiResources() {}

    public static InputStream open(String owner, String path) {
        if (!owner.equals("ysm") || !path.matches("[a-z0-9_/-]+\\.(xml|css)")) return null;
        return UiResources.class.getResourceAsStream("/assets/ysm/ui/" + path);
    }

    public static String template(String path) {
        try (var input = Objects.requireNonNull(open("ysm", path))) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    public static String stylesheet(String... pageStylesheets) {
        var combined = new StringBuilder(template("theme/base.css"));
        for (var path : pageStylesheets) {
            if (path != null && !path.isEmpty()) {
                combined.append('\n').append(template(path));
            }
        }
        return combined.toString();
    }
}
