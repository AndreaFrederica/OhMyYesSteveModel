package com.elfmcys.ysm.model.catalog;

import cc.sirrus.ysmlib.YsmRuntime;
import cc.sirrus.ysmlib.v2.ModelLibrary.CpmAsset;
import cc.sirrus.ysmlib.v2.CpmBake;
import com.elfmcys.ysm.buffer.ArrayBuffer;
import com.elfmcys.ysm.format.parser.RawCompileResult;
import com.elfmcys.ysm.format.schema.model.ModelFileWriter;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.resource.client.render.RuntimeGeometryMapper;
import com.elfmcys.ysm.natives.image.Image;
import com.elfmcys.ysm.proto.mixel.asset.model.ModelData;
import com.elfmcys.ysm.proto.mixel.asset.strings.StringData;
import com.elfmcys.ysm.proto.mixel.manifest.Manifest;
import com.elfmcys.ysm.proto.mixel.manifest.asset.Common;
import com.elfmcys.ysm.proto.mixel.manifest.asset.PBRTextureSet;
import com.elfmcys.ysm.proto.mixel.manifest.asset.RenderTarget;
import com.elfmcys.ysm.proto.mixel.manifest.asset.RenderTargetKind;
import com.elfmcys.ysm.proto.mixel.manifest.info.Info;
import com.elfmcys.ysm.proto.mixel.manifest.info.Metadata;
import com.elfmcys.ysm.proto.mixel.manifest.info.ModelSettings;
import com.elfmcys.ysm.proto.mixel.manifest.info.ModelStats;
import com.elfmcys.ysm.proto.mixel.manifest.info.Properties;
import com.elfmcys.ysm.proto.mixel.manifest.info.Settings;
import com.elfmcys.ysm.util.ProtoUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

/**
 * Converts a CPM source directory to the regular YSM player container.
 */
public final class CpmModelImporter {
    public CpmAsset capture(Path source) throws IOException {
        return YsmRuntime.models().captureCpm(source);
    }

    public RawCompileResult convert(CpmAsset captured, Path outputDirectory) throws IOException {
        Objects.requireNonNull(captured, "captured");
        Objects.requireNonNull(outputDirectory, "outputDirectory");
        var hash = new Hash256(captured.identity());
        var bake = captured.bake();
        Files.createDirectories(outputDirectory);
        var staged = outputDirectory.resolve("cpm.mxc");
        var name = captured.metadata().name().isBlank()
                ? "CPM model" : captured.metadata().name();
        try (var writer = new ModelFileWriter();
             var output = Files.newByteChannel(staged, StandardOpenOption.CREATE,
                     StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            var modelData = ModelData.newBuilder();
            var projection = RuntimeGeometryMapper.skeleton(
                    bake.model(), bake.width(), bake.height(), bake.locators());
            var stats = ModelStats.newBuilder().setBones(projection.bones())
                    .setCubes(projection.cubes()).setFaces(projection.faces());
            var geoBytes = ProtoUtil.serializeToArray(projection.model());
            modelData.putGeoModels(RuntimeGeometryMapper.CPM_SKELETON, ByteBuffer.wrap(geoBytes));
            var target = RenderTarget.newBuilder().setTargetId("player")
                    .setKind(RenderTargetKind.RENDER_TARGET_KIND_PLAYER)
                    .setSettings(ModelSettings.newBuilder()
                            .setHeightScale(bake.scale())
                            .setWidthScale(bake.scale()).build())
                    .setStats(stats.build());
            var defaultTexture = addAtlasTexture(writer, target, bake);
            target.setBlobId(writer.addProtoBlob(modelData.build(), 16));

            var properties = Properties.newBuilder().setModelId(ByteBuffer.wrap(hash.bytes()))
                    .setOriginVer(captured.origin()).setFree(false).build();
            var metadata = Metadata.newBuilder().setName(name)
                    .setLicense(com.elfmcys.ysm.proto.mixel.manifest.info.License.newBuilder()
                            .setType("CPM source; model license not declared").setDesc(
                                    "Parser/runtime attribution is bundled; verify the model author's license before redistribution.").build());
            if (!captured.metadata().authors().isEmpty()) {
                metadata.addAuthors(com.elfmcys.ysm.proto.mixel.manifest.info.Author.newBuilder()
                        .setName(String.join(", ", captured.metadata().authors())).build());
            }
            var info = Info.newBuilder().setProperties(properties)
                    .setSettings(Settings.newBuilder().setDefaultTexture(defaultTexture).build())
                    .setMetadata(metadata.build()).build();
            var strings = writer.addProtoBlob(StringData.newBuilder().build(), 16);
            var manifest = Manifest.newBuilder().setInfo(info)
                    .setCommonAssets(Common.newBuilder().setStringsBlobId(strings).build())
                    .addRenderTargets(target.build()).build();
            writer.setManifest(manifest);
            var sourceArchive = captured.archive();
            try (var source = ArrayBuffer.borrow(sourceArchive)) {
                writer.setCpmSource(source, 16);
            }
            writer.write(output);
        }
        return new RawCompileResult(hash, staged);
    }

    private static String addAtlasTexture(ModelFileWriter writer, RenderTarget.Builder target,
                                          CpmBake bake) throws IOException {
        try (var data = ArrayBuffer.borrow(bake.png().copy());
             var image = Image.probe(data)) {
            int id = writer.addImageBlob(image);
            target.putTextures("cpm_atlas", PBRTextureSet.newBuilder().setUv(
                    com.elfmcys.ysm.proto.mixel.common.Image.newBuilder().setBlobId(id)
                            .setFormat(image.format().name()).setWidth(image.width())
                            .setHeight(image.height()).setFrameCount(1).build()).build());
            return "cpm_atlas";
        } catch (RuntimeException invalidImage) {
            throw new IOException("Invalid CPM texture atlas", invalidImage);
        }
    }
}
