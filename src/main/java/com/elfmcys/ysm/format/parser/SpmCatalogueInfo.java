package com.elfmcys.ysm.format.parser;

import cc.sirrus.ysmlib.v2.ModelLibrary;
import cc.sirrus.ysmlib.v2.YsmManifest;
import com.elfmcys.ysm.buffer.ArrayBuffer;
import com.elfmcys.ysm.format.schema.model.ModelFileWriter;
import com.elfmcys.ysm.natives.image.Image;
import com.elfmcys.ysm.proto.mixel.common.StringPair;
import com.elfmcys.ysm.proto.mixel.manifest.info.*;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/** Project only the catalogue wire fields. No second JSON parser, model tree or texture lookup. */
public final class SpmCatalogueInfo {
    private final ModelLibrary.Imported model;
    private final ModelFileWriter writer;
    private final RawImageCompressor compressor = new RawImageCompressor();
    private final Map<String, com.elfmcys.ysm.proto.mixel.common.Image> avatars = new HashMap<>();
    private long remainingPixels = 24_000_000;
    private int remainingBytes = 32 << 20;

    private SpmCatalogueInfo(ModelLibrary.Imported model, ModelFileWriter writer) {
        this.model = model;
        this.writer = writer;
    }

    /** Return whether an authored thumbnail was supplied; otherwise generate a bind-pose preview. */
    public static boolean write(ModelLibrary.Imported model, YsmManifest source, ModelFileWriter writer,
                                Info.Builder info, Settings.Builder settings, ModelSettings.Builder player,
                                Metadata.Builder metadata) throws IOException {
        var images = new SpmCatalogueInfo(model, writer);
        player.setHeightScale(source.scale("height_scale")).setWidthScale(source.scale("width_scale"))
                .setRenderLayersFirst(source.flag("render_layers_first")).setForceCulling(source.flag("all_cutout"))
                .setGuiNoLighting(source.flag("gui_no_lighting")).setMergeMultilineExpr(source.flag("merge_multiline_expr"));
        settings.setPreviewAnimation(source.setting("preview_animation"))
                .setDisablePreviewRotation(source.flag("disable_preview_rotation"));
        source.extraAnimations((key, value) -> settings.addExtraAnimation(pair(key, value)));
        if (!source.metadata("name").isBlank()) metadata.setName(source.metadata("name"));
        metadata.setTips(source.metadata("tips"));
        String license = source.license("type");
        metadata.setLicense(License.newBuilder().setType(license.isBlank() ? "All Rights Reserved" : license)
                .setDesc(source.license("desc")).build());
        source.links((key, value) -> metadata.addLinks(pair(key, value)));
        for (int i = 0; i < source.authorCount(); i++) {
            var author = Author.newBuilder().setName(source.author(i, "name")).setRole(source.author(i, "role"))
                    .setComment(source.author(i, "comment"));
            source.contacts(i, (key, value) -> author.addContacts(pair(key, value)));
            String avatar = source.author(i, "avatar");
            if (!avatar.isBlank()) {
                var image = images.avatars.get(avatar);
                if (image == null) images.read(avatar, RawImageCompressor.AUTHOR_AVATAR,
                        value -> images.avatars.put(avatar, images.blob(value)));
                author.setAvatar(images.avatars.get(avatar));
            }
            metadata.addAuthors(author.build());
        }
        images.read(source.setting("gui_foreground"), RawImageCompressor.GUI_IMAGE,
                value -> settings.setGuiForeground(images.blob(value)));
        images.read(source.setting("gui_background"), RawImageCompressor.GUI_IMAGE,
                value -> settings.setGuiBackground(images.blob(value)));
        if (images.read(source.setting("icon"), RawImageCompressor.MODEL_ICON, writer::setIcon))
            info.setIconSource(PreviewSource.PREVIEW_SOURCE_RAW);
        if (!images.read(source.setting("thumbnail"), RawImageCompressor.MODEL_THUMBNAIL, writer::setThumbnail)) return false;
        info.setThumbnailSource(PreviewSource.PREVIEW_SOURCE_RAW);
        return true;
    }

    private static StringPair pair(String key, String value) {
        return StringPair.newBuilder().setKey(key).setValue(value).build();
    }

    private com.elfmcys.ysm.proto.mixel.common.Image blob(Image image) {
        return com.elfmcys.ysm.proto.mixel.common.Image.newBuilder().setBlobId(writer.addImageBlob(image))
                .setFormat(image.format().name()).setWidth(image.width()).setHeight(image.height()).setFrameCount(1).build();
    }

    private boolean read(String path, RawImageCompressor.Policy policy, Consumer<Image> sink) throws IOException {
        if (path.isBlank()) return false;
        try (var input = model.open(path)) {
            var bytes = input.readNBytes(Math.min(remainingBytes, 16 << 20));
            if (input.read() != -1) throw new IOException("Catalogue image byte limit exceeded");
            remainingBytes -= bytes.length;
            try (var buffer = ArrayBuffer.borrow(bytes); var image = Image.probe(buffer)) {
                long pixels = (long) image.width() * image.height();
                if (pixels <= 0 || pixels > remainingPixels) throw new IOException("Catalogue image pixel limit exceeded");
                remainingPixels -= pixels;
                try (var encoded = compressor.compress(image, policy, path)) { sink.accept(encoded); }
            }
        }
        return true;
    }
}
