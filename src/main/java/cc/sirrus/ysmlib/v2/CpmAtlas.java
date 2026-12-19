package cc.sirrus.ysmlib.v2;

import cc.sirrus.ysmlib.cpm.CpmCompiledModel;
import cc.sirrus.ysmlib.scene.ByteData;
import java.awt.AlphaComposite;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.*;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/** Single-texture compatibility target. Only referenced physical files consume atlas space. */
final class CpmAtlas {
    private static final int EDGE = 8192, PIXELS = 16 * 1024 * 1024;
    record Tile(String path, int width, int height) {}
    record Region(int x, int y, int width, int height) {}
    final Map<String, Region> regions = new HashMap<>();
    int width, height;

    CpmAtlas(CpmCompiledModel model) throws IOException {
        var paths = new TreeSet<String>();
        for (var p : model.primitives()) paths.add(p.surface().path());
        if (paths.isEmpty()) paths.add("");
        var tiles = new ArrayList<Tile>();
        long pixels = 0;
        for (String path : paths) {
            Tile tile = path.isEmpty() ? new Tile(path, 1, 1) : read(model, path, null);
            pixels += (long) tile.width * tile.height;
            if (pixels > PIXELS) throw new IOException("CPM texture pixel budget exceeded");
            tiles.add(tile);
        }
        // Stable height-first shelves. Retry wider layouts if row padding exceeds the budget.
        tiles.sort(Comparator.comparingInt(Tile::height).reversed());
        int side = Math.max(tiles.stream().mapToInt(Tile::width).max().orElseThrow(), (int) Math.ceil(Math.sqrt(pixels)));
        while (!pack(tiles, side)) {
            if (side == EDGE) throw new IOException("CPM atlas exceeds texture budget");
            side = Math.min(EDGE, side * 2);
        }
    }

    private boolean pack(List<Tile> tiles, int side) {
        int x = 0, y = 0;
        width = height = 0;
        for (var t : tiles) {
            if (x + t.width > side) { x = 0; y = height; }
            height = Math.max(height, y + t.height);
            regions.put(t.path, new Region(x, y, t.width, t.height));
            x += t.width;
            width = Math.max(width, x);
            if (height > EDGE || (long) width * height > PIXELS) return false;
        }
        return true;
    }

    private Tile read(CpmCompiledModel model, String path, BufferedImage target) throws IOException {
        ByteData bytes = model.source().files().get(path);
        if (bytes == null) throw new IOException("Missing CPM texture: " + path);
        try (var input = new MemoryCacheImageInputStream(bytes.withReadOnlyArray(ByteArrayInputStream::new))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException("Unsupported CPM image: " + path);
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w <= 0 || h <= 0 || w > EDGE || h > EDGE) throw new IOException("Invalid CPM texture dimensions");
                if (target != null) {
                    var region = regions.get(path);
                    if (w != region.width || h != region.height) throw new IOException("CPM image dimensions changed");
                    var image = reader.read(0);
                    var g = target.createGraphics();
                    try {
                        g.setComposite(AlphaComposite.Src);
                        g.drawImage(image, region.x, region.y, null);
                    } finally { g.dispose(); image.flush(); }
                }
                return new Tile(path, w, h);
            } finally { reader.dispose(); }
        }
    }

    ByteData encode(CpmCompiledModel model) throws IOException {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        var bytes = new ByteArrayOutputStream();
        try (var out = new MemoryCacheImageOutputStream(bytes)) {
            for (String path : regions.keySet()) if (!path.isEmpty()) read(model, path, image);
            if (!ImageIO.write(image, "png", out)) throw new IOException("PNG encoder unavailable");
        } finally { image.flush(); }
        return ByteData.owned(bytes.toByteArray());
    }
}
