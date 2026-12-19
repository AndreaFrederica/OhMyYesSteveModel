package cc.sirrus.ysmlib.v2;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ModelPackImportTest {
    private static final byte[] GEOMETRY = """
            {"format_version":"1.12.0","minecraft:geometry":[{
              "description":{"identifier":"geometry.probe","texture_width":16,"texture_height":16},
              "bones":[{"name":"root","pivot":[0,0,0],
                        "cubes":[{"origin":[0,0,0],"size":[2,2,2],"uv":[0,0]}]}]}]}
            """.getBytes(StandardCharsets.UTF_8);

    @Test void capturePublishesOnlyTheSameDeclaredResourcesAcrossContainers(@TempDir Path temp) throws IOException {
        var library = new ModelLibrary();
        var root = Files.createDirectory(temp.resolve("source"));
        var files = java.util.Map.of("ysm.json", """
                {"properties":{"icon":"icon.png","height_scale":0.85,"disable_preview_rotation":true},
                 "metadata":{"name":"Example player","license":{"type":"Example license"},
                 "authors":[{"name":"Example","avatar":"avatar.png","contact":{"site":"homepage"}},"Other"]},
                 "files":{"player":{"model":{"main":"main.json"},"texture":["textures/skin.png"]}}}
                """.getBytes(StandardCharsets.UTF_8), "main.json", GEOMETRY, "textures/skin.png", new byte[]{1},
                "icon.png", new byte[]{2}, "avatar.png", new byte[]{3}, "private.txt", new byte[]{4});
        var seven = temp.resolve("source.7z");
        var zip = temp.resolve("source.zip");
        try (var out = new SevenZOutputFile(seven.toFile()); var zipped = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (var file : files.entrySet()) {
                var path = root.resolve(file.getKey());
                Files.createDirectories(path.getParent());
                Files.write(path, file.getValue());
                var entry = new SevenZArchiveEntry();
                entry.setName("wrapped/" + file.getKey());
                out.putArchiveEntry(entry);
                out.write(file.getValue());
                out.closeArchiveEntry();
                zipped.putNextEntry(new ZipEntry(entry.getName()));
                zipped.write(file.getValue());
                zipped.closeEntry();
            }
        }
        byte[] captured = library.captureRawYsm(root).orElseThrow();
        assertArrayEquals(captured, library.captureRawYsm(seven).orElseThrow());
        assertArrayEquals(captured, library.captureRawYsm(zip).orElseThrow());
        try (var model = library.loadArchive("source.zip", captured, new ModelLibrary.Session(16 << 20))) {
            var manifest = model.ysmManifest().orElseThrow();
            assertEquals("Example player", manifest.metadata("name"));
            assertEquals("Example license", manifest.license("type"));
            assertEquals(0.85f, manifest.scale("height_scale"));
            assertEquals(0.7f, manifest.scale("width_scale"));
            assertTrue(manifest.flag("disable_preview_rotation"));
            assertEquals(2, manifest.authorCount());
            assertEquals("Other", manifest.author(1, "name"));
            var contacts = new java.util.HashMap<String, String>();
            manifest.contacts(0, contacts::put);
            assertEquals(java.util.Map.of("site", "homepage"), contacts);
            for (String name : java.util.List.of("icon.png", "avatar.png", "textures/skin.png")) {
                try (var stream = model.open(name)) { assertArrayEquals(files.get(name), stream.readAllBytes()); }
            }
            assertThrows(IOException.class, () -> model.open("private.txt"));
        }
        Files.writeString(root.resolve("private.txt"), "changed");
        assertArrayEquals(captured, library.captureRawYsm(root).orElseThrow());
        Files.write(root.resolve("textures/skin.png"), new byte[]{5});
        assertFalse(java.util.Arrays.equals(captured, library.captureRawYsm(root).orElseThrow()));
        Files.delete(root.resolve("icon.png"));
        assertThrows(IOException.class, () -> library.captureRawYsm(root));
    }

    @Test void keepUnsupportedAssetsLocalButNeverDowngradeBrokenInput(@TempDir Path root) throws IOException {
        var library = new ModelLibrary();
        Files.write(root.resolve("main.json"), GEOMETRY);
        Files.write(root.resolve("probe.png"), new byte[]{1});
        var manifest = root.resolve("ysm.json");
        Files.writeString(manifest, """
                {"files":{"sound_path":"sounds/","player":{"model":{"main":"main.json"},"texture":["probe.png"]}}}
                """);
        assertTrue(library.captureRawYsm(root).isEmpty());
        Files.writeString(manifest, "{");
        assertThrows(IOException.class, () -> library.captureRawYsm(root));
    }

    @Test void importsTheSameRawYsmCatalogueFromMapAndWrappedZip() throws IOException {
        var library = new ModelLibrary();
        var session = new ModelLibrary.Session(16 << 20);
        var files = java.util.Map.of("ysm.json", """
                {"files":{"player":{"model":{"main":"main.json","arm":"arm.json"},"texture":["probe.png"]}}}
                """.getBytes(StandardCharsets.UTF_8), "main.json", GEOMETRY, "arm.json", GEOMETRY,
                "probe.png", new byte[]{1});
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry("Example/" + file.getKey()));
                zip.write(file.getValue());
                zip.closeEntry();
            }
        }
        var archive = bytes.toByteArray();
        assertEquals("YSM_MANIFEST", library.classify("example.zip", archive, session));
        try (var fromMap = library.load("example", "ysm.json", files, session);
             var fromZip = library.loadArchive("example.zip", archive, session)) {
            assertFalse(fromMap.variantKeys().isEmpty());
            assertEquals(fromMap.variantKeys(), fromZip.variantKeys());
            assertEquals(fromMap.preferredVariantKey(), fromZip.preferredVariantKey());
            try (var texture = fromZip.open("probe.png")) {
                assertArrayEquals(files.get("probe.png"), texture.readAllBytes());
            }
        }
        assertEquals(0, session.usedBytes());
    }

    @Test void ysmSkinsSelectMaterialsNotExtraDocuments() throws IOException {
        var session = new ModelLibrary.Session(16 << 20);
        var files = java.util.Map.of("ysm.json", """
                {"properties":{"default_texture":"winter"},"files":{"player":{
                 "model":{"main":"main.json","arm":"hands.json"},"texture":["summer.png","winter.png"]}}}
                """.getBytes(StandardCharsets.UTF_8), "main.json", GEOMETRY, "hands.json", GEOMETRY,
                "summer.png", new byte[]{1}, "winter.png", new byte[]{2});
        try (var model = new ModelLibrary().load("probe", "ysm.json", files, session)) {
            assertEquals(java.util.List.of("winter", "summer"), model.playerSelections());
            String body = model.playerDocumentKey("summer");
            assertEquals(model.preferredVariantKey(), body);
            assertEquals(body, model.playerDocumentKey("winter"));
            assertThrows(IllegalArgumentException.class, () -> model.playerDocumentKey("player/arm"));
            for (String part : java.util.List.of(body, model.firstPersonKey(body).orElseThrow())) {
                for (String skin : model.playerSelections()) {
                    var calls = new java.util.concurrent.atomic.AtomicInteger();
                    model.upload(part, skin, (slot, keys, reader, p, n, uv, bones, colors, glow, indices, w, bind) -> {
                        assertEquals(java.util.List.of(skin + ".png"), keys);
                        try (var image = reader.open(keys.get(0))) {
                            assertEquals(skin.equals("winter") ? 2 : 1, image.read());
                        }
                        calls.incrementAndGet();
                    });
                    assertTrue(calls.get() > 0);
                }
            }
        }
        assertEquals(0, session.usedBytes());
    }

    @Test void handAttachmentsFollowCurrentPaletteAndAuthoredRotation() throws IOException {
        var session = new ModelLibrary.Session(16 << 20);
        var geometry = """
                {"format_version":"1.12.0","minecraft:geometry":[{
                  "description":{"identifier":"geometry.hands","texture_width":16,"texture_height":16},
                  "bones":[{"name":"root","pivot":[0,0,0],
                    "locators":{"RightHandLocator":{"offset":[-8,16,0],"rotation":[0,0,90]}},
                    "cubes":[{"origin":[0,0,0],"size":[2,2,2],"uv":[0,0]}]},
                    {"name":"LeftItem","parent":"root","pivot":[8,16,0]}]}]}
                """.getBytes(StandardCharsets.UTF_8);
        try (var model = new ModelLibrary().loadArchive("hands.geo.json", geometry, session);
             var player = model.player(model.preferredVariantKey())) {
            assertTrue(player.handTransform(1, false).isEmpty());
            player.draw(1, 0, java.util.Map.of(), (poses, normals, shown, colors, glow) -> {});
            var right = player.handTransform(1, false).orElseThrow();
            assertEquals(.5f, right[12], .0001f);
            assertEquals(1f, right[13], .0001f);
            assertEquals(0f, right[0], .0001f);
            assertEquals(1f, right[1], .0001f);
            assertEquals(-.5f, player.handTransform(1, true).orElseThrow()[12], .0001f);
            assertTrue(player.handTransform(2, false).isEmpty());
        }
        assertEquals(0, session.usedBytes());
    }

    @Test void authoredControllerAndHostActionShareTheEntityPalette() throws IOException {
        var session = new ModelLibrary.Session(16 << 20);
        var files = java.util.Map.of("ysm.json", """
                {"files":{"player":{"model":{"main":"main.json"},"texture":["skin.png"],
                "animation":{"main":"animations.json"},"animation_controllers":["controller.json"]}}}
                """.getBytes(StandardCharsets.UTF_8), "main.json", GEOMETRY, "skin.png", new byte[]{1},
                "animations.json", """
                {"animations":{
                  "raised":{"loop":true,"animation_length":1,"bones":{"root":{"position":[0,16,0]}}},
                  "once":{"loop":false,"animation_length":0.1,"bones":{"root":{"position":[0,24,0]}}},
                  "action":{"loop":true,"animation_length":1,"bones":{"root":{"position":[0,32,0]}}}}}
                """.getBytes(StandardCharsets.UTF_8), "controller.json", """
                {"animation_controllers":{"movement":{"states":{
                   "default":{"transitions":[{"moving":"q.is_moving"}]},
                   "moving":{"animations":["raised"],"transitions":[{"default":"!q.is_moving"}]}}}}}
                """.getBytes(StandardCharsets.UTF_8));
        try (var model = new ModelLibrary().load("probe", "ysm.json", files, session);
             var world = model.player(model.preferredVariantKey());
             var preview = model.player(model.preferredVariantKey())) {
            assertTrue(model.firstPersonKey(model.preferredVariantKey()).isEmpty());
            var moving = java.util.Map.of("is_moving", 1.0);
            world.draw(0, 0, moving, (m,n,v,c,g) -> assertEquals(1f, m[13], .0001f));
            preview.draw(0, 0, java.util.Map.of("is_moving", 0.0), (m,n,v,c,g) -> assertEquals(0f, m[13], .0001f));
            world.restart("action", 0);
            world.draw(1, 1_000_000, moving, (m,n,v,c,g) -> assertEquals(1f, m[13], .0001f));
            world.draw(2, 20_000_000, moving, (m,n,v,c,g) -> assertEquals(2f, m[13], .0001f));
            assertFalse(world.finished("action"));
            world.restart("once", 0);
            world.advance(3, 40_000_000, moving, "");
            world.draw(3, 40_000_000, moving, (m,n,v,c,g) -> assertEquals(1.5f, m[13], .0001f));
            for (int i = 4; i <= 64; i++) world.advance(i, i * 20_000_000L, moving, "");
            assertTrue(world.finished("once"));
            world.restart("once", 0);
            world.advance(65, 1_300_000_000L, moving, "");
            assertFalse(world.finished("once"));
        }
        assertEquals(0, session.usedBytes());
    }

    @Test void importsWrappedBedrockPackAndReleasesSessionCredits() throws IOException {
        var library = new ModelLibrary();
        var session = new ModelLibrary.Session(16 << 20);
        var archive = pack("Example/player.geo.json");
        assertEquals("BEDROCK_PACK", library.classify("example.zip", archive, session));
        assertEquals(0, session.usedBytes());

        try (var imported = library.loadArchive("example.zip", archive, session)) {
            var batches = new java.util.concurrent.atomic.AtomicInteger();
            imported.preview(imported.preferredVariantKey(), (material, keys, reader, positions, normals, uvs, indices) -> {
                assertTrue(indices.length > 0);
                batches.incrementAndGet();
            });
            assertTrue(batches.get() > 0);
        }
        assertEquals(0, session.usedBytes());
    }

    @Test void rejectsDuplicateNormalizedNamesAndReleasesSessionCredits() throws IOException {
        var library = new ModelLibrary();
        var session = new ModelLibrary.Session(16 << 20);
        var archive = pack("Example/player.geo.json", "./Example/player.geo.json");
        assertThrows(IOException.class, () -> library.loadArchive("example.zip", archive, session));
        assertEquals(0, session.usedBytes());
    }

    @Test void importsGltfWithPackageRelativeExternalBuffer() throws IOException {
        var library = new ModelLibrary();
        var session = new ModelLibrary.Session(16 << 20);
        var geometry = java.nio.ByteBuffer.allocate(36).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (float coordinate : new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0}) geometry.putFloat(coordinate);
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("Example/models/player.gltf"));
            zip.write("""
                    {"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0]}],
                     "nodes":[{"mesh":0}],"meshes":[{"primitives":[{"attributes":{"POSITION":0}}]}],
                     "buffers":[{"uri":"buffers/positions.bin","byteLength":36}],
                     "bufferViews":[{"buffer":0,"byteLength":36,"target":34962}],
                     "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3",
                                   "min":[0,0,0],"max":[1,1,0]}]}
                    """.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("Example/models/buffers/positions.bin"));
            zip.write(geometry.array());
            zip.closeEntry();
        }

        var archive = bytes.toByteArray();
        assertEquals("GLTF_GLB", library.classify("example.zip", archive, session));
        var triangles = new java.util.concurrent.atomic.AtomicInteger();
        try (var imported = library.loadArchive("example.zip", archive, session)) {
            imported.preview(imported.preferredVariantKey(), (material, keys, reader, positions, normals, uvs, indices) -> {
                assertEquals(9, positions.length);
                triangles.addAndGet(indices.length / 3);
            });
            assertEquals(1, triangles.get());
        }
        assertEquals(0, session.usedBytes());
    }

    private static byte[] pack(String... names) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (String name : names) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(GEOMETRY);
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
