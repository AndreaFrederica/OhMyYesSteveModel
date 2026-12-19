package com.elfmcys.ysm.client.ui.pages.catalog;

/** SPM-style logical-pixel layout. The grid and its paging capacity always change together. */
public record CatalogLayout(int width, int height, int margin, int rail, Box grid, Box detail,
                            int columns, int rows, int cardWidth, int cardHeight, boolean inline) {
    public record Box(int x, int y, int w, int h) {
        public boolean contains(int mx, int my) { return mx >= x && my >= y && mx < x+w && my < y+h; }
    }

    public static CatalogLayout fit(int width, int height) {
        int margin = width < 560 ? 6 : width < 800 ? 7 : 8;
        int rail = width < 560 ? 28 : width < 800 ? 30 : 36;
        int left = margin + rail + 8, top = margin + 48;
        int content = width - left - margin - 4, body = height - top - margin - 26;
        boolean inline = content >= 560 && body >= 190;
        int detailWidth = inline ? Math.max(128, content / 4) : content;
        int available = inline ? content - detailWidth - 4 : content;
        int cols = Math.clamp((available + 4) / 68, 1, 9);
        int rows = Math.clamp((body + 4) / 115, 1, 3);
        int cw = Math.min(81, Math.min((available + 4) / cols - 4, ((body + 4) / rows - 4) * 162 / 280));
        int ch = Math.round(cw * 280f / 162);
        return new CatalogLayout(width, height, margin, rail, new Box(left, top, available, body),
                new Box(left + content - detailWidth, top, detailWidth, body), cols, rows, cw, ch, inline);
    }

    public int capacity() { return rows * columns; }

    public Box card(int slot) {
        if (slot < 0 || slot >= capacity()) throw new IndexOutOfBoundsException(slot);
        return new Box(grid.x + slot % columns * (cardWidth + 4), grid.y + slot / columns * (cardHeight + 4),
                cardWidth, cardHeight);
    }
}
