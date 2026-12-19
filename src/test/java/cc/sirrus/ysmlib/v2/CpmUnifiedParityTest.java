package cc.sirrus.ysmlib.v2;

import cc.sirrus.ysmlib.YsmRuntime;
import cc.sirrus.ysmlib.cpm.CpmPoseSession;
import cc.sirrus.ysmlib.scene.ByteData;
import cc.sirrus.ysmlib.scene.io.ReadLimits;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Verifies exact geometry and pose-matrix parity between old CpmBake/JavaModelState and unified SPM ModelDocument. */
class CpmUnifiedParityTest {
    private static final ReadLimits LIMITS = new ReadLimits(16 << 20, 100_000, 1 << 20);
    private static final byte[] IDENTITY = new byte[32];

    private static ByteData png(int width, int height) throws Exception {
        var img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, 0xFFFF8844);
        var out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return ByteData.owned(out.toByteArray());
    }

    @Test
    void legacyCpmMatchesOldBakeAndModelState() throws Exception {
        String modelJson = """
                {
                  "modelId": "parity_legacy",
                  "modelName": "Parity Legacy",
                  "bones": [
                    {
                      "id": "hat",
                      "parent": "head",
                      "position": [1.5, -2.0, 0.5],
                      "rotation": [15, -30, 10],
                      "scale": [1.2, 0.8, 1.0],
                      "texture": "tex.png",
                      "textureSize": [64, 64],
                      "boxes": [
                        { "coordinates": [-4, 0, -4, 8, 6, 8], "textureOffset": [0, 0] }
                      ],
                      "quads": [
                        { "coordinates": [-2, 6, 0, 4, 4], "textureOffset": [16, 0] }
                      ]
                    },
                    {
                      "id": "hidden_part",
                      "parent": "hat",
                      "texture": "tex.png",
                      "textureSize": [64, 64],
                      "boxes": [
                        { "coordinates": [-1, 0, -1, 2, 2, 2], "textureOffset": [0, 16] }
                      ]
                    }
                  ]
                }
                """;
        var doc = YsmRuntime.cpm().read(Map.of(
                "model.json", ByteData.owned(modelJson.getBytes(StandardCharsets.UTF_8)),
                "tex.png", png(64, 64)), LIMITS);
        var poses = new LinkedHashMap<String, CpmPoseSession.BonePose>();
        poses.put("Head", new CpmPoseSession.BonePose(
                new double[]{0, 0, 0}, new double[]{20, -15, 5}, new double[]{1, 1, 1},
                true, new double[]{1, 1, 1}, 1.0, false));
        poses.put("hat", new CpmPoseSession.BonePose(
                new double[]{1.5, -2.0, 0.5}, new double[]{15, -30, 10}, new double[]{1.2, 0.8, 1.0},
                true, new double[]{0.9, 0.7, 0.5}, 0.85, true));
        poses.put("hidden_part", new CpmPoseSession.BonePose(
                new double[]{0, 0, 0}, new double[]{0, 0, 0}, new double[]{1, 1, 1},
                false, new double[]{1, 1, 1}, 1.0, false));

        var report = CpmParityVerifier.verify(doc, IDENTITY, poses, 1e-4f);
        assertTrue(report.equivalent(), "Legacy CPM parity mismatches: " + report.mismatches());
        assertTrue(report.vertexCount() > 0);
    }

    @Test
    void remakeCpmMatchesOldBakeAndModelState() throws Exception {
        String modelJson = """
                {
                  "name": "Parity Remake",
                  "default_scale": 1.1,
                  "skeleton": { "type": "biped" },
                  "parts": [
                    { "name": "body", "texture": "tex.png", "double_face": true }
                  ]
                }
                """;
        String bodyPart = """
                {
                  "format_version": "1.12.0",
                  "minecraft:geometry": [{
                    "description": { "identifier": "geometry.body", "texture_width": 64, "texture_height": 64 },
                    "bones": [
                      { "name": "body", "pivot": [0, 24, 0], "cubes": [
                        { "origin": [-4, 12, -2], "size": [8, 12, 4], "uv": [16, 16] }
                      ]},
                      { "name": "body_acc", "parent": "body", "pivot": [0, 20, -2], "cubes": [
                        { "origin": [-3, 14, -4], "size": [6, 8, 2], "uv": [0, 0] }
                      ]}
                    ]
                  }]
                }
                """;
        var doc = YsmRuntime.cpm().read(Map.of(
                "model.json", ByteData.owned(modelJson.getBytes(StandardCharsets.UTF_8)),
                "body.json", ByteData.owned(bodyPart.getBytes(StandardCharsets.UTF_8)),
                "tex.png", png(64, 64)), LIMITS);
        var poses = new LinkedHashMap<String, CpmPoseSession.BonePose>();
        poses.put("body", new CpmPoseSession.BonePose(
                new double[]{0.5, 1.0, -0.5}, new double[]{5, 12, -3}, new double[]{1, 1, 1},
                true, new double[]{1, 1, 1}, 1.0, false));
        poses.put("body_acc", new CpmPoseSession.BonePose(
                new double[]{2.0, -3.5, 1.25}, new double[]{-18, 35, 12}, new double[]{1.1, 0.9, 1.25},
                true, new double[]{0.8, 0.9, 1.0}, 1.0, false));

        var report = CpmParityVerifier.verify(doc, IDENTITY, poses, 1e-4f);
        assertTrue(report.equivalent(), "Remake CPM parity mismatches: " + report.mismatches());
        assertTrue(report.vertexCount() > 0);
    }
}
