package cc.sirrus.ysmlib.v2;

import cc.sirrus.ysmlib.cpm.*;
import cc.sirrus.ysmlib.cpm.CpmCompiledModel.Primitive;
import cc.sirrus.ysmlib.cpm.CpmCompiledModel.Vec3;
import cc.sirrus.ysmlib.render.Geometry.*;
import cc.sirrus.ysmlib.scene.ByteData;
import java.io.IOException;
import java.util.*;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Static input for the native player renderer. Script poses stay per entity, never in the cache. */
public record CpmBake(Model model, Map<String, String> locators, float scale,
                      int width, int height, ByteData png) {
    private static final V3 ZERO = new V3(0, 0, 0);
    private static final String[] SIDES = {"west", "east", "north", "south", "up", "down"};
    private static final List<List<Integer>> CORNERS = List.of(List.of(3,2,0,1), List.of(6,7,5,4),
            List.of(2,6,4,0), List.of(7,3,1,5), List.of(3,7,6,2), List.of(0,4,5,1));
    private static final V3[] NORMAL = {new V3(-1,0,0), new V3(1,0,0), new V3(0,0,-1),
            new V3(0,0,1), new V3(0,1,0), new V3(0,-1,0)};

    public CpmBake {
        locators = Map.copyOf(locators);
        if (!Float.isFinite(scale) || scale <= 0) throw new IllegalArgumentException("Invalid CPM scale");
    }

    static CpmBake build(CpmCompiledModel source) throws IOException {
        var atlas = new CpmAtlas(source);
        var layout = layout(source, atlas);
        return new CpmBake(layout.model(), layout.locators(), layout.scale(), layout.width(), layout.height(),
                atlas.encode(source));
    }

    /** Canonical geometry with atlas coordinates. No pixel decoding or PNG encoding on reload. */
    public record Layout(Model model, Map<String, String> locators, float scale, int width, int height) {
        public Layout {
            locators = Map.copyOf(locators);
            if (!Float.isFinite(scale) || scale <= 0) throw new IllegalArgumentException("Invalid CPM scale");
        }
    }

    static Layout layout(CpmCompiledModel source) throws IOException {
        return layout(source, new CpmAtlas(source));
    }

    private static Layout layout(CpmCompiledModel source, CpmAtlas atlas) throws IOException {
        boolean modern = source.source() instanceof CpmDocument.Remake;
        var groups = new ArrayList<List<Cube>>();
        for (var bone : source.bones()) groups.add(new ArrayList<>());
        for (var p : source.primitives()) {
            if (p.bone() < 0 || p.bone() >= groups.size()) throw new IOException("Missing CPM bone");
            groups.get(p.bone()).add(cube(p, source.bones().get(p.bone()).pivot(), modern, atlas));
        }
        var rawAuthored = new HashSet<String>();
        if (source.source() instanceof CpmDocument.Remake remake) {
            for (var part : remake.parts()) for (var model : part.geometry().models())
                for (var bone : model.bones()) rawAuthored.add(bone.name());
        }
        var canonicalHosts = Set.of("Root", "MAllBody", "AllBody", "UpBody", "UpperBody", "Arm",
                "LeftArm", "LeftForeArm", "LeftHand", "RightArm", "RightForeArm", "RightHand", "AllHead", "MHead", "Head",
                "DownBody", "Leg", "LeftLeg", "LeftLowerLeg", "LeftFoot", "RightLeg", "RightLowerLeg", "RightFoot");
        var nonBipedHosts = Set.of("body", "head", "left_front_leg", "right_front_leg", "left_back_leg", "right_back_leg");
        var bones = new ArrayList<Bone>();
        var names = new HashSet<String>();
        for (var b : source.bones()) {
            names.add(b.name());
            // Modern authored bones receive their parent-relative rest transform from the pose session;
            // synthetic host skeleton bones keep their Bedrock pivot so vanilla locomotion rotates around it.
            String parent = b.parent() < 0 ? null : source.bones().get(b.parent()).name();
            boolean modernHost = modern && (canonicalHosts.contains(b.name())
                    || (!rawAuthored.contains(b.name()) && nonBipedHosts.contains(b.name())));
            V3 pivot = modern
                    ? (modernHost ? reflect(b.pivot()) : ZERO)
                    : reflect(b.pivot());
            bones.add(new Bone(b.name(), parent, pivot,
                    modern ? ZERO : angles(b.rotation(), false), groups.get(b.index())));
        }
        var locators = new LinkedHashMap<String, String>();
        for (var binding : source.locators()) {
            String name = locatorName(binding.group());
            if (name == null || !names.contains(binding.bone())) continue;
            if (binding.group().startsWith("first_person_")) {
                locators.put(binding.bone(), name);
            } else if ("Head".equals(name) && names.contains("Head")) {
                // Canonical Head bone already owns head-tracking; tagging head_c
                // with locator "Head" causes CustomHumanoidEntity.codeAnimation
                // to apply headPitch/netHeadYaw twice (to Head and its child head_c).
                continue;
            } else if (!names.add(name)) {
                locators.put(binding.bone(), name);
            } else {
                bones.add(new Bone(name, binding.bone(), ZERO, ZERO, List.of()));
            }
        }
        return new Layout(new Model(bones, modern ? 2 : 1), locators,
                modern ? (float) source.defaultScale() : 1f, atlas.width, atlas.height);
    }

    private static V3 reflect(Vec3 v) { return new V3((float) -v.x(), (float) v.y(), (float) v.z()); }

    private static V3 angles(Vec3 v, boolean modern) {
        return new V3((float) Math.toRadians(-v.x()),
                (float) Math.toRadians(-v.y()),
                (float) Math.toRadians(v.z()));
    }

    private static V3 rotate(Quaternionf q, V3 v) throws IOException {
        var r = q.transform(new Vector3f(v.x(), v.y(), v.z()));
        if (!r.isFinite()) throw new IOException("Non-finite CPM geometry");
        return new V3(r.x, r.y, r.z);
    }

    private static Cube cube(Primitive p, Vec3 bone, boolean modern, CpmAtlas atlas) throws IOException {
        var o = p.origin(); var s = p.size(); var c = p.pivot();
        boolean plane = p.kind() == CpmCompiledModel.Kind.QUAD;
        double x = modern ? bone.x() - o.x() - s.x() : o.x();
        double y = modern ? o.y() - bone.y() : o.y();
        double z = modern ? o.z() - bone.z() : o.z();
        var pivot = modern ? new V3((float)(bone.x()-c.x()), (float)(c.y()-bone.y()),
                (float)(c.z()-bone.z())) : new V3((float) c.x(), (float) c.y(), (float) c.z());
        var r = angles(p.rotation(), modern);
        var rotation = new Quaternionf().rotationZYX(r.z(), r.y(), r.x());
        var vertices = new ArrayList<V3>(plane ? 4 : 8);
        double d = p.inflate();
        for (int i = 0; i < 8; i += plane ? 2 : 1) {
            var point = new V3((float)(x + ((i & 4) == 0 ? -d : s.x()+d)),
                    (float)(y + ((i & 2) == 0 ? -d : s.y()+d)),
                    (float)(z + (plane ? 0 : (i & 1) == 0 ? -d : s.z()+d)));
            vertices.add(rotate(rotation, point.sub(pivot)).add(pivot).mul(1f/16));
        }
        var faces = new ArrayList<Face>(6);
        double dx = Math.abs(s.x()), dy = Math.abs(s.y()), dz = Math.abs(s.z());
        var region = atlas.regions.get(p.surface().path());
        if (plane) {
            var rect = new Rect(offset(p, 0), offset(p, 1), dx, dy, p.mirror());
            var normal = vertices.get(2).sub(vertices.get(0)).cross(vertices.get(1).sub(vertices.get(0))).normalized();
            faces.add(new Face(List.of(0,2,3,1), rect.uv(p, region, atlas), normal));
        } else {
            for (int i = 0; i < 6; i++) {
                Rect rect;
                if (p.uv() instanceof CpmValue.ObjectValue sides) {
                    if (!(sides.fields().get(SIDES[i]) instanceof CpmValue.ObjectValue face)) continue;
                    var start = face.fields().get("uv"); var size = face.fields().get("uv_size");
                    if (start == null || size == null) continue;
                    rect = new Rect(number(start,0), number(start,1), number(size,0), number(size,1), false);
                } else {
                    double depth = i < 2 ? dx : i < 4 ? dz : dy;
                    if ((i < 2 && (dy == 0 || dz == 0)) || (i >= 2 && i < 4 && (dx == 0 || dy == 0))
                            || (i >= 4 && (dx == 0 || dz == 0))) continue;
                    if (depth == 0 && (i & 1) != 0 && !p.surface().doubleFace()) continue;
                    double u = offset(p,0), v = offset(p,1);
                    // Right-side-up box UV layout (+Y up); east face reverses U.
                    rect = switch (i) {
                        case 0 -> new Rect(u+dz, v+dz, -dz, dy, false);
                        case 1 -> new Rect(u+2*dz+dx, v+dz, -dz, dy, true);
                        case 2 -> new Rect(u+dz+dx, v+dz, -dx, dy, false);
                        case 3 -> new Rect(u+2*dz+2*dx, v+dz, -dx, dy, false);
                        case 4 -> new Rect(u+dz+dx, v, -dx, dz, false);
                        default -> new Rect(u+dz+2*dx, v+dz, -dx, -dz, false);
                    };
                }
                int side = p.mirror() && (i < 2 || i >= 4) ? i ^ 1 : i;
                faces.add(new Face(CORNERS.get(side), rect.uv(p, region, atlas), rotate(rotation, NORMAL[side])));
            }
        }
        return new Cube(vertices, faces);
    }

    private record Rect(double u, double v, double w, double h, boolean flip) {
        List<V2> uv(Primitive p, CpmAtlas.Region tile, CpmAtlas atlas) throws IOException {
            double sx = (double) tile.width() / p.surface().width();
            double sy = (double) tile.height() / p.surface().height();
            float a = (float)((tile.x() + (flip ? u : u+w)*sx) / atlas.width);
            float b = (float)((tile.x() + (flip ? u+w : u)*sx) / atlas.width);
            float top = (float)((tile.y() + v*sy) / atlas.height);
            float bottom = (float)((tile.y() + (v+h)*sy) / atlas.height);
            if (!Float.isFinite(a) || !Float.isFinite(b) || !Float.isFinite(top) || !Float.isFinite(bottom))
                throw new IOException("Non-finite CPM UV");
            return List.of(new V2(a,top), new V2(b,top), new V2(b,bottom), new V2(a,bottom));
        }
    }

    private static double offset(Primitive p, int i) throws IOException {
        if (p.uv() instanceof CpmValue.ArrayValue a && a.values().size() >= 2) return number(a,i);
        return p.textureOffset().size() >= 2 ? p.textureOffset().get(i) : 0;
    }

    private static double number(CpmValue value, int index) throws IOException {
        if (value instanceof CpmValue.ArrayValue a && a.values().size() > index
                && a.values().get(index) instanceof CpmValue.NumberValue n) {
            try { return Double.parseDouble(n.value()); }
            catch (NumberFormatException ex) { throw new IOException("Invalid CPM UV", ex); }
        }
        throw new IOException("Missing CPM UV component");
    }

    private static String locatorName(String group) {
        return switch (group) {
            case "first_person_left" -> "LeftArm";
            case "first_person_right" -> "RightArm";
            case "first_person_background" -> "Background";
            case "item_left", "held_item_left", "chestplate_left_arm" -> "LeftHandLocator";
            case "item_right", "held_item_right", "chestplate_right_arm" -> "RightHandLocator";
            case "cape", "elytra" -> "ElytraLocator";
            case "parrot_left", "shoulder_parrot_left" -> "LeftShoulderLocator";
            case "parrot_right", "shoulder_parrot_right" -> "RightShoulderLocator";
            case "helmet", "skull", "head_wearing" -> "Head";
            default -> null;
        };
    }

}
