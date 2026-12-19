package cc.sirrus.ysmlib.v2;

import cc.sirrus.ysmlib.YsmRuntime;
import cc.sirrus.ysmlib.render.Geometry;
import cc.sirrus.ysmlib.scene.ByteData;
import cc.sirrus.ysmlib.scene.io.ReadLimits;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CpmBakeTest {
    private static ByteData json(String text) { return ByteData.owned(text.getBytes(StandardCharsets.UTF_8)); }

    private static ByteData png(int width, int height) throws IOException {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), "png", bytes);
        return ByteData.owned(bytes.toByteArray());
    }

    private static Geometry.Cube cube(CpmBake bake, String name) {
        return bake.model().bones().stream().filter(b -> b.name().equals(name)).findFirst().orElseThrow().cubes().get(0);
    }

    @Test void sharedImageDoesNotMergePartUvSpacesOrFaceFlags() throws Exception {
        String part = """
                {"format_version":"1.12.0","minecraft:geometry":[{"description":{
                "identifier":"geometry.test","texture_width":%d,"texture_height":64},"bones":[
                {"name":"%s","pivot":[2,3,4],"cubes":[{"origin":[3,2,4],"size":[4,1,0],"uv":[8,0]}]}]}]}
                """;
        var doc = YsmRuntime.cpm().read(Map.of("model.json", json("""
                {"name":"Probe","skeleton":{"type":"biped"},"parts":[
                {"name":"a","texture":"skin.png"},{"name":"b","texture":"skin","double_face":true}]}
                """), "a.json", json(part.formatted(32,"a")), "b.json", json(part.formatted(64,"b")),
                "skin.png", png(128,64), "unused.png", json("not an image")), ReadLimits.DEFAULT);
        var bake = YsmRuntime.models().bakeCpm(doc);
        assertEquals(2, bake.model().transformMode());
        assertEquals(128, bake.width());
        assertEquals(64, bake.height());
        var a = cube(bake,"a"); var b = cube(bake,"b");
        assertEquals(1, a.faces().size());
        assertEquals(2, b.faces().size());
        assertEquals(-5f/16, a.positions().get(0).x());
        assertEquals(.25f, a.faces().get(0).uv().get(0).x());
        assertEquals(.125f, b.faces().get(0).uv().get(0).x());
    }

    @Test void inheritedLegacyQuadUsesOffsetAndRejectsOversizeBeforeDecode() throws Exception {
        var model = json("""
                {"modelId":"probe","modelName":"Probe","bones":[
                {"id":"base","texture":"tex.skin","textureSize":[32,16]},
                {"id":"card","parent":"base","quads":[{"coordinates":[0,0,0,4,2],"textureOffset":[8,4]}]}]}
                """);
        var doc = YsmRuntime.cpm().read(Map.of("model.json", model,"textures/skin.png",png(64,32)), ReadLimits.DEFAULT);
        var bake = YsmRuntime.models().bakeCpm(doc);
        assertEquals(1, bake.model().transformMode());
        var quad = cube(bake,"card");
        assertEquals(4, quad.positions().size());
        var face = quad.faces().get(0);
        var v = quad.positions();
        var i = face.indices();
        var a = v.get(i.get(0));
        assertTrue(v.get(i.get(1)).sub(a).cross(v.get(i.get(2)).sub(a)).dot(face.normal()) > 0);
        assertEquals(new Geometry.V2(.375f,.25f),face.uv().get(0));
        var large = YsmRuntime.cpm().read(Map.of("model.json", model,"skin.png",png(8193,1)), ReadLimits.DEFAULT);
        assertThrows(IOException.class, () -> YsmRuntime.models().bakeCpm(large));
    }
}
