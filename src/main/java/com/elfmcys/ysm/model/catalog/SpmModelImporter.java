package com.elfmcys.ysm.model.catalog;

import cc.sirrus.ysmlib.YsmRuntime;
import cc.sirrus.ysmlib.v2.ModelLibrary;
import com.elfmcys.ysm.buffer.ArrayBuffer;
import com.elfmcys.ysm.format.parser.RawCompileResult;
import com.elfmcys.ysm.format.parser.SpmCatalogueInfo;
import com.elfmcys.ysm.format.schema.model.ModelFileWriter;
import com.elfmcys.ysm.format.schema.model.ModelSchema;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.storage.ModelHashing;
import com.elfmcys.ysm.natives.legacy.LegacyModelImporter;
import com.elfmcys.ysm.proto.mixel.manifest.Manifest;
import com.elfmcys.ysm.proto.mixel.manifest.asset.Common;
import com.elfmcys.ysm.proto.mixel.manifest.asset.RenderTarget;
import com.elfmcys.ysm.proto.mixel.manifest.asset.SourceVariantActions;
import com.elfmcys.ysm.proto.mixel.manifest.asset.RenderTargetKind;
import com.elfmcys.ysm.proto.mixel.manifest.info.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Distribute a closed source intact. Both the catalogue and the client import the same entry. */
public final class SpmModelImporter {
    private static final System.Logger LOG = System.getLogger(SpmModelImporter.class.getName());
    private static final long IMPORT_BUDGET = 512L << 20;
    private final String entry;
    private final byte[] bytes;
    private final Hash256 identity;

    private SpmModelImporter(String entry, byte[] bytes) throws IOException {
        checkSize(bytes.length);
        this.entry = entry;
        this.bytes = bytes;
        this.identity = identity(entry, bytes);
    }

    public static java.util.Optional<SpmModelImporter> captureRaw(Path path) throws IOException {
        var payload = YsmRuntime.models().captureRawYsm(path);
        if (payload.isEmpty()) return java.util.Optional.empty();
        String name = path.getFileName().toString();
        if (Files.isRegularFile(path)) {
            int extension = name.lastIndexOf('.');
            if (extension > 0) name = name.substring(0, extension);
        }
        return java.util.Optional.of(new SpmModelImporter(name + ".zip", payload.get()));
    }

    public static SpmModelImporter capturePack(Path path) throws IOException {
        if (Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
            return new SpmModelImporter(path.getFileName() + ".zip", YsmRuntime.models().captureDirectoryPack(path));
        var name = path.getFileName().toString();
        var lower = name.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".geo.json") || lower.equals("geometry.json")) {
            var pack = YsmRuntime.models().captureBedrock(path);
            if (pack.isPresent()) return new SpmModelImporter(name + ".zip", pack.get());
        }
        return new SpmModelImporter(path);
    }

    public SpmModelImporter(Path path) throws IOException {
        this(path, IMPORT_BUDGET);
    }

    public SpmModelImporter(Path path, long sourceLimit) throws IOException {
        entry = path.getFileName().toString();
        var length = Files.size(path);
        checkSize(length);
        if (length > sourceLimit) throw new IOException("Source exceeds local profile limit");
        try (var stream = Files.newInputStream(path)) {
            bytes = stream.readNBytes((int) length);
            if (bytes.length != length || stream.read() != -1) throw new IOException("SPM source changed during capture");
        }
        identity = identity(entry, bytes);
    }

    public static void checkSize(long length) throws IOException {
        if (length <= 0 || length > IMPORT_BUDGET) throw new IOException("Invalid SPM source size: " + length);
    }

    public static void checkEntry(String entry) throws IOException {
        if (entry.isBlank() || entry.contains("/") || entry.contains("\\") || entry.indexOf(0) >= 0)
            throw new IOException("Invalid SPM source entry");
    }

    private static Hash256 identity(String entry, byte[] bytes) throws IOException {
        checkEntry(entry);
        return ModelHashing.blake3(("omysm/spm-source-v2\0" + entry + "\0" + ModelHashing.blake3(bytes))
                .getBytes(StandardCharsets.UTF_8));
    }

    public Hash256 modelHash() { return identity; }

    private static List<String> variants(ModelLibrary.Imported model) throws IOException {
        var keys = model.playerSelections();
        if (keys.isEmpty() || keys.stream().anyMatch(String::isBlank) || keys.stream().distinct().count() != keys.size())
            throw new IOException("Invalid SPM variant list");
        return keys;
    }

    public static boolean allowedClip(String clip) {
        return !clip.isBlank() && !clip.equals("#return") && clip.getBytes(StandardCharsets.UTF_8).length <= 256;
    }

    private static List<String> clips(ModelLibrary.Imported model, String key, HashMap<String, List<String>> byDocument) {
        return byDocument.computeIfAbsent(model.playerDocumentKey(key), document ->
                model.previewClips(document).stream().filter(SpmModelImporter::allowedClip).toList());
    }

    public static ModelLibrary.Imported restore(String entry, byte[] bytes, Hash256 expected,
                                                List<SourceVariantActions> declared, BooleanSupplier cancelled) throws IOException {
        checkSize(bytes.length);
        if (cancelled.getAsBoolean()) throw new CancellationException();
        if (!expected.equals(identity(entry, bytes))) throw new IOException("SPM source identity mismatch");
        var model = YsmRuntime.models().loadArchive(entry, bytes, ModelLibrary.Session.publication(IMPORT_BUDGET), cancelled);
        try {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            var keys = variants(model);
            if (keys.size() != declared.size()) throw new IOException("SPM variant count mismatch");
            var byDocument = new HashMap<String, List<String>>();
            for (int i = 0; i < keys.size(); i++) {
                if (cancelled.getAsBoolean()) throw new CancellationException();
                var variant = declared.get(i);
                if (!keys.get(i).equals(variant.variantKey()) || !clips(model, keys.get(i), byDocument).equals(variant.clips()))
                    throw new IOException("SPM source variants or clips do not match manifest");
            }
            return model;
        } catch (IOException | RuntimeException | Error failure) {
            model.close();
            throw failure;
        }
    }

    /** Local V3 only. Peer restore never promotes an input to the local conversion policy. */
    public RawCompileResult convertHistorical(Path directory, LegacyModelImporter compatibility) throws IOException {
        try (var model = YsmRuntime.models().loadArchive(entry, bytes, ModelLibrary.Session.publication(IMPORT_BUDGET))) {
            // The source player renderer cannot yet own replacement targets. Keep their payloads intact.
            var parts = model.variantKeys();
            if (parts.contains("player/main") && parts.stream().allMatch(key -> key.equals("player/main") || key.equals("player/arm"))) {
                return write(directory, model);
            }
        } catch (ModelLibrary.ProjectionUnavailable unsupported) {
            LOG.log(System.Logger.Level.DEBUG, "Local V3 compatibility projection for " + entry, unsupported);
        }
        return compatibility.stage(ByteBuffer.wrap(bytes), directory);
    }

    public RawCompileResult convert(Path directory) throws IOException {
        try (var model = YsmRuntime.models().loadArchive(entry, bytes, ModelLibrary.Session.publication(IMPORT_BUDGET))) {
            return write(directory, model);
        }
    }

    private RawCompileResult write(Path directory, ModelLibrary.Imported model) throws IOException {
        var path = directory.resolve("source.mxc");
        try (var writer = new ModelFileWriter(ModelSchema.SPM_SOURCE);
             var data = ArrayBuffer.borrow(bytes);
             var output = Files.newByteChannel(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            var info = Info.newBuilder();
            var target = RenderTarget.newBuilder();
            var keys = variants(model);
            var byDocument = new HashMap<String, List<String>>();
            for (String key : keys) {
                var actions = SourceVariantActions.newBuilder().setVariantKey(key);
                clips(model, key, byDocument).forEach(actions::addClips);
                target.addVariants(actions.build());
            }
            var settings = Settings.newBuilder().setDefaultTexture(keys.getFirst());
            var player = ModelSettings.newBuilder().setHeightScale(1).setWidthScale(1);
            var metadata = Metadata.newBuilder().setName(entry);
            int blob = writer.addBlob(data, 0);
            var authored = model.ysmManifest();
            boolean hasThumbnail = authored.isPresent() && SpmCatalogueInfo.write(model, authored.get(), writer,
                    info, settings, player, metadata);
            if (!hasThumbnail) try (var thumbnail = SpmThumbnail.render(model, model.preferredVariantKey())) {
                writer.setThumbnail(thumbnail);
                info.setThumbnailSource(PreviewSource.PREVIEW_SOURCE_GENERATED);
            } catch (IOException unavailable) {
                LOG.log(System.Logger.Level.WARNING, "Cannot generate SPM thumbnail for " + entry, unavailable);
            }
            target.setTargetId("player")
                    .setKind(RenderTargetKind.RENDER_TARGET_KIND_PLAYER)
                    .setBlobId(blob).setSourceEntry(entry)
                    .setSettings(player.build())
                    .setStats(ModelStats.newBuilder().build());
            info.setProperties(Properties.newBuilder()
                            .setModelId(ByteBuffer.wrap(identity.bytes())).setFree(false).setOriginVer("spm-source").build())
                    .setSettings(settings.build()).setMetadata(metadata.build());
            writer.setManifest(Manifest.newBuilder().setInfo(info.build()).setCommonAssets(Common.newBuilder().build())
                    .addRenderTargets(target.build()).build());
            writer.write(output);
        }
        return new RawCompileResult(identity, path);
    }
}
