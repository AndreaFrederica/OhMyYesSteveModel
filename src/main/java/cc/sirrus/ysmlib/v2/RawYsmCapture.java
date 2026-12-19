package cc.sirrus.ysmlib.v2;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.JsonArray;
import dev.spm.core.api.ModelDocument.JsonObject;
import dev.spm.core.api.ModelDocument.JsonString;
import dev.spm.core.format.ysm.YsmModelAdapter;
import java.io.*;
import java.util.*;

/** Record the adapter's read set, not the contents of the user's model folder. */
final class RawYsmCapture extends ModelPackCapture<Optional<byte[]>> {
    private final YsmModelAdapter adapter;

    RawYsmCapture(YsmModelAdapter adapter) {
        super(DecodePolicy.conservative(), () -> false, false);
        this.adapter = adapter;
    }

    @Override Optional<byte[]> project() throws IOException {
        var entry = new ResourceKey("ysm.json");
        if (!keys().contains(entry)) entry = new ResourceKey("main.json");
        if (!keys().contains(entry)) throw new IOException("No root YSM manifest or geometry");
        var catalog = ResourceCatalog.of(keys(), key -> new ByteArrayInputStream(read(key)));
        var request = new ImportRequest(new ModelSource("raw-capture", entry, catalog), FormatHint.YSM,
                policy, new ResourceBudget(512L << 20), new CancellationToken());
        try (var result = adapter.importModel(request)) {
            for (var part : result.models()) {
                if (!part.key().equals("player/main") && !part.key().equals("player/arm")) return Optional.empty();
                var document = part.asset().document();
                if (part.key().equals("player/main")) {
                    if (!(document.metadata().get("ysm") instanceof JsonObject ysm)
                            || !(ysm.get("manifest") instanceof JsonObject manifest)) throw new IOException("Missing YSM manifest");
                    if (!playerOnly(manifest)) return Optional.empty();
                    if (manifest.get("properties") instanceof JsonObject properties)
                        for (String key : List.of("icon", "thumbnail", "gui_foreground", "gui_background")) image(properties, key);
                    if (manifest.get("metadata") instanceof JsonObject metadata && metadata.get("authors") instanceof JsonArray authors)
                        for (var value : authors.values()) if (value instanceof JsonObject author) image(author, "avatar");
                }
                for (var material : document.materials()) for (var key : material.resources()) read(key);
            }
        } catch (ModelImportException failure) {
            if (failure.diagnostic().code() == ImportErrorCode.UNSUPPORTED_FEATURE) return Optional.empty();
            throw failure;
        }
        return Optional.of(zip());
    }

    private static boolean playerOnly(JsonObject manifest) {
        if (!(manifest.get("files") instanceof JsonObject files) || !(files.get("player") instanceof JsonObject player)
                || !(player.get("model") instanceof JsonObject models)) return false;
        for (String key : List.of("sound_path", "function_path", "language_path"))
            for (var obj : List.of(files, player)) if (obj.get(key) instanceof JsonString path && !path.value().isBlank()) return false;
        return Set.of("main", "arm").containsAll(models.keySet());
    }

    private void image(JsonObject object, String key) throws IOException {
        if (object.get(key) instanceof JsonString path && !path.value().isBlank()) read(new ResourceKey(path.value()));
    }

}
