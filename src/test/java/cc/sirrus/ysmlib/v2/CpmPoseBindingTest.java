package cc.sirrus.ysmlib.v2;

import cc.sirrus.ysmlib.YsmRuntime;
import cc.sirrus.ysmlib.cpm.CpmDocument;
import cc.sirrus.ysmlib.cpm.CpmPoseSession;
import cc.sirrus.ysmlib.scene.ByteData;
import cc.sirrus.ysmlib.scene.io.ReadLimits;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CpmPoseBindingTest {
    private static ByteData json(String text) { return ByteData.owned(text.getBytes(StandardCharsets.UTF_8)); }

    private static CpmDocument modern(String bones) throws IOException {
        return YsmRuntime.cpm().read(Map.of("model.json", json("""
                {"name":"Probe","skeleton":{"type":"biped"},"parts":[{"name":"part"}]}
                """), "part.json", json("""
                {"format_version":"1.12.0","minecraft:geometry":[{"description":{
                 "identifier":"geometry.test","texture_width":64,"texture_height":64},"bones":[%s]}]}
                """.formatted(bones))), ReadLimits.DEFAULT);
    }

    @Test void authoredAndHostBonesHaveDisjointTargetsAndHostAxesRoundTrip() throws Exception {
        var document = modern("""
                {"name":"Head","pivot":[1,2,3]}, {"name":"__cpm_Head"},
                {"name":"Head_c","pivot":[3,5,7]}, {"name":"body"}
                """);
        var compiled = YsmRuntime.models().compileCpm(document);
        try (var player = YsmRuntime.cpm().createPoseSession(document).orElseThrow()) {
            assertEquals("Head", player.renderBoneName("head"));
            assertEquals("___cpm_Head", player.renderBoneName("Head"));
            assertFalse(player.hostBones().containsKey("body"));
            var child = compiled.bones().stream().filter(b -> b.name().equals("Head_c")).findFirst().orElseThrow();
            assertEquals(player.renderBoneName("Head"), compiled.bones().get(child.parent()).name());
            player.setHostPose(Map.of("head", new CpmPoseSession.BonePose(null,
                    new double[]{Math.toRadians(10), Math.toRadians(25), Math.toRadians(-5)}, null, true, null, 1, false)));
            var pose = player.tick(1, Map.of());
            assertArrayEquals(new double[]{10,25,-5}, pose.get("head").rotation(), 1e-6);
            assertArrayEquals(new double[]{2,3,4}, pose.get("Head_c").position(), 1e-6);
        }
    }

    @Test void implicitAttachmentCycleIsRejectedBeforeCompilation() {
        assertThrows(IOException.class, () -> modern("""
                {"name":"root","parent":"root_c"},{"name":"root_c"}
                """));
    }

    @Test void legacySamplesLiveInputsWithoutAdvancingTickVariablesTwice() throws Exception {
        var document = YsmRuntime.cpm().read(Map.of("model.json", json("""
                {"modelId":"probe","modelName":"Probe","tickVars":{"counter":["float",0,"counter+1"]},
                 "bones":[{"id":"Head","position":["partial","counter",0]}]}
                """)), ReadLimits.DEFAULT);
        try (var player = YsmRuntime.cpm().createPoseSession(document).orElseThrow()) {
            assertArrayEquals(new double[]{.25,1,0}, player.tick(2.25, Map.of("partial",.25)).get("__cpm_Head").position());
            assertArrayEquals(new double[]{.75,1,0}, player.tick(2.75, Map.of("partial",.75)).get("__cpm_Head").position());
            assertArrayEquals(new double[]{.25,2,0}, player.tick(3.25, Map.of("partial",.25)).get("__cpm_Head").position());
        }
    }
}
