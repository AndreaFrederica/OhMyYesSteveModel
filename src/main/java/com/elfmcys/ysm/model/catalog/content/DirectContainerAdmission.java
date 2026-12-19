package com.elfmcys.ysm.model.catalog.content;

import com.elfmcys.ysm.format.schema.model.ModelFileConstant;
import com.elfmcys.ysm.format.schema.model.ModelSchema;
import com.elfmcys.ysm.model.storage.PreviewStore;
import com.elfmcys.ysm.proto.mixel.manifest.info.PreviewSource;

import java.io.IOException;
import java.util.Objects;

/** Source policy applied only when a current container is supplied as a finished artifact. */
public final class DirectContainerAdmission {
    private DirectContainerAdmission() {
    }

    public static void requirePublishable(ModelContent content) throws IOException {
        requireEmbeddedPreview(content);
        var view = content.modelFile();
        if (view.schema() == ModelSchema.SPM_SOURCE) {
            // A supplied container did not necessarily pass through our current catalogue writer.
            // Restore from the actual blob before admitting it to the server publication index.
            try (var ignored = view.getPlayer().openModel(() -> false, content.chunks(), content.modelId())) {
                // Validation owns no render resources and must not pin the asset after admission.
            }
        }
    }

    public static void requireEmbeddedPreview(ModelContent content) throws IOException {
        Objects.requireNonNull(content, "content");
        var view = content.modelFile();
        if (view.getThumbnailPreviewSource() == PreviewSource.PREVIEW_SOURCE_UNSPECIFIED) {
            throw new IOException("Direct model container has no embedded preview");
        }
        var chunk = view.getFileView().getAssetView().getChunkInfo(
                ModelFileConstant.THUMB_BUTTON_CHUNK_NAME);
        if (chunk == null) {
            throw new IOException("Direct model container preview is unavailable");
        }
        var source = view.thumbnailSource(content.chunks());
        if (source == null) {
            throw new IOException("Direct model container preview is unavailable");
        }
        PreviewStore.read(source, chunk.size());
    }
}
