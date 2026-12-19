package cc.sirrus.ysmlib.v2;

import dev.spm.core.api.ModelDocument.JsonArray;
import dev.spm.core.api.ModelDocument.JsonBoolean;
import dev.spm.core.api.ModelDocument.JsonNumber;
import dev.spm.core.api.ModelDocument.JsonObject;
import dev.spm.core.api.ModelDocument.JsonString;
import dev.spm.core.api.ModelDocument.JsonValue;
import java.util.function.BiConsumer;

/** Read-only view of authored catalogue fields. The underlying values belong to the SPM document. */
public final class YsmManifest {
    private final JsonObject root;

    YsmManifest(JsonObject root) { this.root = root; }

    private static JsonValue field(JsonValue parent, String key) {
        return parent instanceof JsonObject object ? object.get(key) : null;
    }

    private static String text(JsonValue value) {
        return value instanceof JsonString string ? string.value() : "";
    }

    private static void pairs(JsonValue value, BiConsumer<String, String> consumer) {
        if (value instanceof JsonObject object) {
            for (int i = 0; i < object.size(); i++) {
                if (object.value(i) instanceof JsonString string) consumer.accept(object.key(i), string.value());
            }
        }
    }

    private JsonValue property(String key) { return field(root.get("properties"), key); }
    public String setting(String key) { return text(property(key)); }
    public boolean flag(String key) { return property(key) instanceof JsonBoolean flag && flag.value(); }
    public float scale(String key) {
        if (!(property(key) instanceof JsonNumber number)) return 0.7f;
        float value = (float) number.value();
        if (!Float.isFinite(value) || value <= 0) throw new IllegalArgumentException("Invalid YSM scale: " + key);
        return value;
    }
    public String metadata(String key) { return text(field(root.get("metadata"), key)); }
    public String license(String key) { return text(field(field(root.get("metadata"), "license"), key)); }
    public void links(BiConsumer<String, String> consumer) { pairs(field(root.get("metadata"), "link"), consumer); }
    public void extraAnimations(BiConsumer<String, String> consumer) { pairs(property("extra_animation"), consumer); }
    private JsonArray authors() {
        return field(root.get("metadata"), "authors") instanceof JsonArray authors ? authors : null;
    }
    public int authorCount() {
        var authors = authors();
        return authors == null ? 0 : authors.values().size();
    }
    public String author(int index, String key) {
        var author = authors().values().get(index);
        if (author instanceof JsonString && key.equals("name")) return text(author);
        return text(field(author, key));
    }
    public void contacts(int index, BiConsumer<String, String> consumer) {
        pairs(field(authors().values().get(index), "contact"), consumer);
    }
}
