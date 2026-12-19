package com.elfmcys.ysm.client.ui.pages.catalog;

import com.cleanroommc.modularui.api.dom.MuiDocument;
import com.elfmcys.ysm.client.ui.UiResources;
import com.elfmcys.ysm.client.ui.pages.PanelDocument;
import com.elfmcys.ysm.client.ui.store.ModelLibraryStore;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** Document bindings only. Preview leases and Minecraft objects stay outside the document. */
public final class CatalogPage extends PanelDocument {
    public enum Action { INFO, PREVIEW, FOLDER, DOWNLOAD, SETTINGS, IDS, ALL, AUTH, STAR, NOT_STAR, BACK, PREV, NEXT, DETAIL, CLOSE, PREVIOUS_TEXTURE, NEXT_TEXTURE;
        public boolean hasCaption() {
            return switch (this) {
                case ALL, AUTH, STAR, NOT_STAR, INFO, PREVIEW, DETAIL -> true;
                default -> false;
            };
        }

        public String key() { return name().toLowerCase(Locale.ROOT); }
    }

    public static final java.util.List<Action> RAIL = java.util.List.of(Action.FOLDER, Action.DOWNLOAD, Action.SETTINGS, Action.CLOSE);
    private boolean compactDetail;
    public CatalogPage(MuiDocument doc, UnaryOperator<String> translate, Consumer<Action> dispatch) {
        super(doc, translate, Action.class, dispatch);
    }

    public static String template() { return UiResources.template("pages/catalog/index.xml"); }
    private String label(String key) { return translate.apply("omysm.catalog." + key); }

    private boolean compactFilters;

    public boolean showsCaption(Action action) {
        return action.hasCaption() && !(compactFilters && switch (action) {
            case ALL, AUTH, STAR, NOT_STAR -> true;
            default -> false;
        });
    }

    public void layout(CatalogLayout layout, boolean detailOpen) {
        int m = layout.margin(), rail = layout.rail();
        var grid = layout.grid();
        var detail = layout.detail();
        int left = grid.x(), right = detail.x() + detail.w(), bottom = layout.height() - m;
        compactDetail = !layout.inline() && detailOpen;
        place("catalog", 0, 0, layout.width(), layout.height());
        place("rail", m, m, rail, bottom - m);
        for (int i = 0; i < RAIL.size(); i++) {
            var action = RAIL.get(i);
            int y = switch (action) {
                case SETTINGS -> bottom - 50;
                case CLOSE -> bottom - 26;
                default -> m + 2 + i * 24;
            };
            place("tool-" + action.key(), m + 2, y, rail - 4, 22);
        }
        compactFilters = right - left < (layout.inline() ? 282 : 354);
        int x = left;
        for (var filter : java.util.List.of(Action.ALL, Action.AUTH, Action.STAR, Action.NOT_STAR)) {
            int width = compactFilters ? 24 : switch (filter) {
                case ALL -> 44;
                case NOT_STAR -> 82;
                default -> 62;
            };
            place("tool-" + filter.key(), x, m, width, 20);
            x += width + 2;
        }
        place("tool-ids", right - 24, m, 24, 20);
        place("tool-detail", right - 94, m, 68, 20);
        hidden("tool-detail", layout.inline());
        int search = Math.min(244, (right - left) / 2);
        place("search", right - search, m + 24, search, 19);
        place("tool-back", left, m + 24, 28, 19);
        place("path", left + 32, m + 30, right - left - search - 48, 12);
        doc.getElementById("path").setAttribute("max-width", Integer.toString(right - left - search - 48));
        place("grid", left, grid.y(), grid.w(), grid.h());
        place("empty", left + 8, grid.y() + 10, grid.w() - 16, 12);
        place("player", detail.x(), detail.y(), detail.w(), detail.h());
        place("favorite", right - 20, detail.y(), 20, 20);
        place("footer", left, bottom - 23, right - left, 23);
        place("tool-previous_texture", detail.x() + 5, detail.y() + detail.h() - 24, 18, 19);
        place("tool-next_texture", right - 23, detail.y() + detail.h() - 24, 18, 19);
        place("tool-info", detail.x(), bottom - 20, 52, 20);
        place("tool-preview", detail.x() + 54, bottom - 20, detail.w() - 54, 20);
        int center = left + grid.w() / 2;
        place("tool-prev", center - 60, bottom - 20, 32, 20);
        place("counter", center - 16, bottom - 14, 46, 12);
        place("tool-next", center + 28, bottom - 20, 32, 20);
        for (String id : java.util.List.of("player", "favorite", "tool-info", "tool-preview", "tool-previous_texture", "tool-next_texture"))
            hidden(id, !layout.inline() && !compactDetail);
        for (String id : java.util.List.of("grid", "empty", "tool-prev", "counter", "tool-next"))
            hidden(id, compactDetail);
    }

    public void refresh(ModelLibraryStore store, String query, boolean showIds) {
        for (var action : Action.values()) {
            var key = action.key();
            boolean active = switch (action) {
                case ALL, AUTH, STAR, NOT_STAR -> store.category().name().equals(action.name());
                case IDS -> showIds;
                case DETAIL -> compactDetail;
                default -> false;
            };
            active("tool-" + key, active);
            text("caption-" + key, showsCaption(action) ? "§f" + label(key) : "");
        }
        var pack = store.currentPack();
        doc.getElementById("tool-back").setAttribute("hidden", Boolean.toString(pack.isEmpty() && query.isEmpty()));
        text("path", "§f" + (!query.isEmpty() ? label("search") : pack.isEmpty() ? label("library") : pack));
        text("counter", (store.page() + 1) + " / " + (store.maxPage() + 1));
        text("empty", store.cards().isEmpty() ? label("empty") : "");
    }
}
