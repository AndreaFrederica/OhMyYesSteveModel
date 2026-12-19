package cc.sirrus.ysmlib.legacy.java;

import cc.sirrus.ysmlib.audio.SupportedAudioProbe;
import cc.sirrus.ysmlib.image.ImageProvider;
import cc.sirrus.ysmlib.legacy.LegacyImportProvider;
import dev.spm.core.api.*;
import dev.spm.core.format.ysm.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.*;

/** SPM owns both binary codecs. Only the projection to the host mixel schema lives here. */
public final class SpmLegacyImportProvider implements LegacyImportProvider {
  private static final int SOURCE_LIMIT = 66 << 20;
  private static final DecodePolicy POLICY = DecodePolicy.localModel();
  private final ImageProvider images;
  private final ResourceBudget budget = new ResourceBudget(POLICY.maxExpandedBytes());

  public SpmLegacyImportProvider(ImageProvider images) { this.images = Objects.requireNonNull(images); }

  @Override public int profile() { return 2; }

  @Override public Bundle importModel(ByteBuffer source) throws IOException {
    check(source.remaining() <= SOURCE_LIMIT, "Historical source too large");
    byte[] encoded = new byte[source.remaining()];
    source.duplicate().get(encoded);
    try (var payload = YsmEnvelopeCodec.decode(encoded, POLICY, budget, new CancellationToken())) {
      return importWire(payload.bytes(), encoded.length);
    }
  }

  @Override public Bundle importWire(byte[] wire, long size) throws IOException {
    check(size >= 0 && size <= SOURCE_LIMIT && wire.length <= (256 << 20), "Historical wire too large");
    // decodeForImport consumes the original animation tracks; mixel needs those tracks intact.
    try (var tree = YsmHistoricalCodec.decode(wire, POLICY, budget, new CancellationToken())) {
      var bridge = new Projection(tree.innerVersion(), images);
      return new HistoricalProjector().project(bridge.root(tree.root()), size);
    } catch (IllegalArgumentException | ClassCastException e) {
      throw new IOException("Invalid historical projection", e);
    }
  }

  private static void check(boolean ok, String message) throws IOException {
    if (!ok) throw new IOException(message);
  }

  private record Projection(int version, ImageProvider images) {
    WireNode root(HistoricalValue.Struct tree) throws IOException {
      var result = (WireNode) convert(tree, "");
      if (version < 19) result = legacy(result);
      else if (version < 27) {
        for (String field : List.of("vehicles", "projectiles")) {
          var targets = new ArrayList<WireNode>();
          result.<String, WireNode>map(field).forEach((key, value) ->
              targets.add(value.put("source_key", key).put("match", List.of(key))));
          result.put(field, targets);
        }
      }
      var id = HexFormat.of().parseHex(result.n("info").s("hash"));
      check(id.length == 16, "Invalid historical model identity");
      return result.put("version", version).put("modelId", Arrays.copyOf(id, 32));
    }

    private Object convert(HistoricalValue value, String role) throws IOException {
      if (value instanceof HistoricalValue.Presence p) return p.present() ? convert(p.value(), role) : null;
      if (value instanceof HistoricalValue.Text t) return t.value();
      if (value instanceof HistoricalValue.Bool b) return b.value();
      if (value instanceof HistoricalValue.Float32 f) return f.value();
      if (value instanceof HistoricalValue.Unsigned u) {
        if (u.width() == 32) return (int) u.bits();
        return u.bits();
      }
      if (value instanceof HistoricalValue.Binary b) return role.equals("sounds") ? sound(b.value()) : b.value();
      if (value instanceof HistoricalValue.Sequence seq) {
        var items = new ArrayList<>();
        for (var item : seq.values()) items.add(convert(item, role));
        return items;
      }
      if (value instanceof HistoricalValue.Mapping map) {
        var entries = new LinkedHashMap<Object, Object>();
        for (var e : map.entries()) {
          var key = convert(e.key(), "");
          var childRole = role.equals("gui") ? switch (key.toString()) {
            case "thumb-button" -> "thumbnail";
            case "thumb-icon" -> "icon";
            default -> "gui";
          } : role;
          var item = convert(e.value(), childRole);
          if (role.equals("sounds") && (item == null || !((WireNode)item).has(version < 19 ? "bytes" : "value"))) continue;
          if (role.equals("textures") && version < 3) {
            check(item != null, "Missing historical texture");
            item = new WireNode().put("uv", item);
          }
          check(!entries.containsKey(key), "Duplicate historical mapping key");
          entries.put(key, item);
        }
        return entries;
      }
      var struct = (HistoricalValue.Struct) value;
      var node = new WireNode();
      for (var field : struct.fields().entrySet()) {
        String name = field.getKey();
        node.put(name, convert(field.getValue(), name.equals("value") ? role : name));
      }
      if (node.has("bytes") && node.has("width")) return image(node, role);
      if (version == 5 && node.has("quads") && node.has("pivot")) {
        node.put("cubes", node.<WireNode>list("quads").stream()
            .map(q -> new WireNode().put("quads", List.of(q))).toList());
      }
      return node;
    }

    private WireNode image(WireNode node, String role) throws IOException {
      byte[] bytes = node.bytes("bytes");
      int w = node.i("width"), h = node.i("height");
      var format = ImageProvider.Format.values()[node.has("encoding") ? node.i("encoding") - 1 : 0];
      var info = new ImageProvider.Info(format, w, h);
      if (format == ImageProvider.Format.RGBA)
        check(bytes.length == info.pixelBytes(), "Invalid raw image size");
      else
        check(
            images.probe(ByteBuffer.wrap(bytes)).equals(info), "Historical image metadata mismatch");
      if (format == ImageProvider.Format.RGBA || format == ImageProvider.Format.PNG) {
        byte[] pixels =
            format == ImageProvider.Format.RGBA ? bytes : images.decode(ByteBuffer.wrap(bytes), info);
        int maxW = w, maxH = h;
        switch (role) {
          case "gui" -> {
            maxW = 260;
            maxH = 450;
          }
          case "avatars" -> {
            maxW = 320;
            maxH = 320;
          }
          case "icon" -> {
            maxW = 192;
            maxH = 192;
          }
          case "thumbnail" -> {
            maxW = 156;
            maxH = 270;
          }
        }
        var encoded = images.encode(ByteBuffer.wrap(pixels), w, h, maxW, maxH);
        info = encoded.info();
        bytes = encoded.bytes();
        check(images.probe(ByteBuffer.wrap(bytes)).equals(info), "Image encode round trip failed");
      }
      return new WireNode()
          .put("bytes", bytes)
          .put("width", info.width())
          .put("height", info.height())
          .put("encoding", info.format().name());
    }

    private WireNode sound(byte[] bytes) throws IOException {
      var inspected = SupportedAudioProbe.inspect(ByteBuffer.wrap(bytes));
      if (!inspected.playable()) {
        if (inspected.disposition() == SupportedAudioProbe.Disposition.CORRUPT_SUPPORTED)
          throw new IOException("Corrupt historical audio");
        return null;
      }
      var m = inspected.media();
      return new WireNode()
          .put("bytes", bytes)
          .put("encoding", m.encoding().name())
          .put("channels", m.channels())
          .put("rate", m.sampleRate())
          .put("samples", m.frames());
    }

    private String textureName(String name) {
      if (version != 1) return name;
      if (name.equals("arrow.png")) return "/ARROW\\";
      return name.endsWith(".png") ? name.substring(0, name.length() - 4) : name;
    }

    private static <K> Map<K, WireNode> wrapMap(Map<K, ?> source, Map<K, String> hashes) {
      var result = new LinkedHashMap<K, WireNode>();
      source.forEach(
          (k, v) -> {
            if (v != null)
              result.put(k, new WireNode().put("value", v).put("hash", hashes.getOrDefault(k, "")));
          });
      return result;
    }

    private WireNode legacy(WireNode source) throws IOException {
      var geos = source.<Integer, WireNode>map("geos");
      var animations = source.<Integer, WireNode>map("animations");
      var controllers = source.<WireNode>list("controllers");
      var controllerHashes = source.<String, String>map("controller_hashes");
      var textures = source.<String, WireNode>map("textures");
      var textureHashes = source.<String, WireNode>map("texture_hashes");
      var geoHashes = source.<Integer, String>map("geo_hashes");
      var animationHashes = source.<Integer, String>map("animation_hashes");
      var sounds = source.<String, WireNode>map("sounds");
      var soundHashes = source.<String, String>map("sound_hashes");
      var functions = source.<String, String>map("functions");
      var functionHashes = source.<String, String>map("function_hashes");
      var languages = source.<String, Map<String, String>>map("languages");
      var languageHashes = source.<String, String>map("language_hashes");
      var avatars = source.<String, WireNode>map("avatars");
      String identity = source.s("identity");
      var info = source.has("info") ? source.n("info") : null;
      var player = new WireNode();
      var root = new WireNode().put("player", player);
      var projectiles = new ArrayList<WireNode>();
      var arrow = new WireNode().put("source_key", "arrow").put("match", List.of("arrow"));
      var wrappedGeos = wrapMap(geos, geoHashes);
      if (geos.containsKey(3)) {
        projectiles.add(arrow);
        if (wrappedGeos.containsKey(3)) arrow.put("geo", wrappedGeos.remove(3));
      }
      var wrappedAnimations = wrapMap(animations, animationHashes);
      if (wrappedAnimations.containsKey(5)) {
        if (projectiles.isEmpty()) projectiles.add(arrow);
        arrow.put("animation", wrappedAnimations.remove(5));
      }
      player.put("geos", wrappedGeos).put("animations", wrappedAnimations);
      check(controllers.size() == controllerHashes.size(), "Controller names and values differ");
      var namedControllers = new LinkedHashMap<String, WireNode>();
      int c = 0;
      for (var e : controllerHashes.entrySet()) {
        var v = controllers.get(c++);
        if (v != null)
          namedControllers.put(e.getKey(), new WireNode().put("hash", e.getValue()).put("value", v));
      }
      player.put("controllers", namedControllers);
      var normalizedTextures = new LinkedHashMap<String, WireNode>();
      for (var e : textures.entrySet()) {
        String name = textureName(e.getKey());
        var t = e.getValue();
        var hashes = textureHashes.get(name);
        if (hashes == null && version == 1)
          for (var h : textureHashes.entrySet())
            if (textureName(h.getKey()).equals(name)) {
              hashes = h.getValue();
              break;
            }
        if (hashes == null) hashes = new WireNode();
        var texture =
            new WireNode()
                .put("uv", new WireNode().put("hash", hashes.s("uv")).put("value", t.n("uv")))
                .put(
                    "pbr",
                    wrapMap(t.<Integer, WireNode>map("pbr"), hashes.<Integer, String>map("pbr")));
        if (name.equals("/ARROW\\")) {
          if (projectiles.isEmpty()) projectiles.add(arrow);
          arrow.put("texture", texture);
        } else {
          check(!normalizedTextures.containsKey(name), "Duplicate normalized texture");
          normalizedTextures.put(name, texture);
        }
      }
      player.put("textures", normalizedTextures);
      root.put("projectiles", projectiles)
          .put(
              "common",
              new WireNode()
                  .put("sounds", wrapMap(sounds, soundHashes))
                  .put("functions", wrapMap(functions, functionHashes))
                  .put("languages", wrapMap(languages, languageHashes)));
      if (info == null) {
        info = new WireNode();
        var main = wrappedGeos.getOrDefault(1, new WireNode()).n("value").n("properties");
        var props =
            new WireNode()
                .put("height_scale", main.has("height_scale") ? main.f("height_scale") : .7f)
                .put("width_scale", main.has("width_scale") ? main.f("width_scale") : .7f);
        if (!normalizedTextures.isEmpty())
          props.put("default_texture", normalizedTextures.keySet().iterator().next());
        var extras = new LinkedHashMap<String, String>();
        if (main.has("extra_info")) {
          var extra = main.n("extra_info");
          var authors =
              extra.<String>list("authors").stream().map(a -> new WireNode().put("name", a)).toList();
          info.put(
              "metadata",
              new WireNode()
                  .put("name", extra.s("name"))
                  .put("tips", extra.s("tips"))
                  .put("license", extra.s("license"))
                  .put("authors", authors));
          props.put("free", extra.b("free"));
          int i = 0;
          for (String label : extra.<String>list("extra")) extras.put("extra" + (i++), label);
        } else for (int i = 0; i < 8; i++) extras.put("extra" + i, "");
        info.put("properties", props.put("extra", extras));
      }
      info.put("hash", identity).put("avatars", avatars);
      return root.put("info", info);
    }
  }
}
