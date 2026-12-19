package cc.sirrus.ysmlib.v2;

import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.api.ResourceBudget;
import dev.spm.core.format.common.ImportTransaction;
import dev.spm.core.format.ysm.HistoricalValue;
import dev.spm.core.format.ysm.HistoricalValue.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** Keep only catalogue fields before SPM consumes the streaming historical tree. */
final class HistoricalCatalogue {
    private long retained;
    private int fields;

    /** A free flag alone is not a redistribution licence. It is a necessary condition for
     * forwarding the original V3 bytes, not a replacement for server-side authorisation. */
    static void requirePublicSource(Struct root) throws ModelLibrary.ProjectionUnavailable {
        var properties = child(child(root, "info"), "properties");
        var export = root.fields().get("export");
        var order = root.fields().get("order_info");
        if (properties == null || !(properties.fields().get("free") instanceof Bool free && free.value())
                || (export != null && !(export instanceof Presence optional && !optional.present()))
                || (order != null && !(order instanceof Text text && text.value().isEmpty()))) {
            throw new ModelLibrary.ProjectionUnavailable("Historical source requires local-only conversion");
        }
    }

    static YsmManifest read(Struct root, ResourceBudget budget, ImportTransaction owner) throws IOException {
        var info = child(root, "info");
        var properties = child(info, "properties");
        var common = child(root, "common");
        // Do not publish the source-only player path if it would silently drop authored assets.
        if (populated(root, "sounds", "languages", "avatars", "vehicles", "projectiles")
                || populated(common, "sounds", "languages") || populated(info, "avatars", "gui")
                || populated(properties, "buttons", "classify", "gui_foreground", "gui_background")) {
            throw new ModelLibrary.ProjectionUnavailable("Historical pack needs additional host assets");
        }
        if (info == null) return null;
        var projection = new HistoricalCatalogue();
        var manifest = projection.project(properties, child(info, "metadata"));
        owner.retain(budget.reserve(projection.retained + 4096));
        return manifest;
    }

    private static Struct child(Struct parent, String key) {
        if (parent == null) return null;
        var value = parent.fields().get(key);
        if (value instanceof Presence optional) value = optional.present() ? optional.value() : null;
        return value instanceof Struct struct ? struct : null;
    }

    private static boolean populated(Struct parent, String... keys) {
        if (parent == null) return false;
        for (String key : keys) {
            var value = parent.fields().get(key);
            if (value instanceof Mapping map && !map.entries().isEmpty()
                    || value instanceof Sequence list && !list.values().isEmpty()
                    || value instanceof Text text && !text.value().isBlank()) return true;
        }
        return false;
    }

    private JsonString text(Text value) throws IOException {
        retained += 160L + 2L * value.value().length();
        if (++fields > 16384 || retained > (4L << 20)) throw new IOException("Historical catalogue too large");
        return new JsonString(value.value());
    }

    private void copy(Map<String, JsonValue> target, Struct source, String from, String to) throws IOException {
        if (source == null) return;
        var value = source.fields().get(from);
        if (value instanceof Text string) target.put(to, text(string));
        else if (value instanceof Bool bool) target.put(to, new JsonBoolean(bool.value()));
        else if (value instanceof Float32 number) {
            if (!Float.isFinite(number.value()) || number.value() <= 0) throw new IOException("Invalid historical scale");
            target.put(to, new JsonNumber(number.value()));
        } else if (value instanceof Mapping map) {
            var pairs = new LinkedHashMap<String, JsonValue>();
            for (var entry : map.entries()) {
                var key = text((Text) entry.key()).value();
                if (pairs.putIfAbsent(key, text((Text) entry.value())) != null)
                    throw new IOException("Duplicate historical catalogue key");
            }
            target.put(to, new JsonObject(pairs));
        }
    }

    private YsmManifest project(Struct properties, Struct metadata) throws IOException {
        var settings = new LinkedHashMap<String, JsonValue>();
        for (String key : new String[]{"height_scale", "width_scale", "default_texture"})
            copy(settings, properties, key, key);
        copy(settings, properties, "preview", "preview_animation");
        copy(settings, properties, "extra", "extra_animation");
        copy(settings, properties, "layers", "render_layers_first");
        copy(settings, properties, "culling", "all_cutout");
        copy(settings, properties, "no_rotation", "disable_preview_rotation");
        copy(settings, properties, "no_lighting", "gui_no_lighting");
        copy(settings, properties, "merge", "merge_multiline_expr");
        var meta = new LinkedHashMap<String, JsonValue>();
        copy(meta, metadata, "name", "name");
        copy(meta, metadata, "tips", "tips");
        copy(meta, metadata, "links", "link");
        var license = new LinkedHashMap<String, JsonValue>();
        copy(license, metadata, "license", "type");
        copy(license, metadata, "description", "desc");
        meta.put("license", new JsonObject(license));
        var authors = new ArrayList<JsonValue>();
        if (metadata != null && metadata.fields().get("authors") instanceof Sequence sequence) {
            for (HistoricalValue item : sequence.values()) {
                var author = new LinkedHashMap<String, JsonValue>();
                for (String key : new String[]{"name", "role", "comment", "contact"})
                    copy(author, (Struct) item, key, key);
                authors.add(new JsonObject(author));
            }
        }
        meta.put("authors", new JsonArray(authors));
        return new YsmManifest(new JsonObject(Map.of("properties", new JsonObject(settings), "metadata", new JsonObject(meta))));
    }
}
