package com.elfmcys.ysm.client.ui.pages.appearance;

import com.cleanroommc.modularui.api.component.MuiComponentDescriptor;
import com.cleanroommc.modularui.api.component.MuiComponentRegistry;
import com.cleanroommc.modularui.api.dom.MuiDocument;
import com.elfmcys.ysm.client.ui.UiResources;
import com.elfmcys.ysm.client.ui.pages.PanelDocument;
import com.elfmcys.ysm.client.ui.pages.catalog.CatalogLayout.Box;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.UnaryOperator;

public final class AppearancePage extends PanelDocument {
    public enum Action {
        BACK, GROUND, RESET, STOP, PREV, NEXT, PREVIOUS_TEXTURE, NEXT_TEXTURE;
        public String key() { return name().toLowerCase(Locale.ROOT); }
        public String label() {
            return switch (this) {
                case GROUND, RESET, STOP -> "gui.yes_steve_model.model." + key();
                default -> "omysm.catalog." + key();
            };
        }
    }

    public AppearancePage(MuiDocument doc, UnaryOperator<String> translate, Consumer<Action> dispatch, IntConsumer select) {
        super(doc, translate, Action.class, dispatch);
        doc.getActions().register("ysm:animation", event -> select.accept(Integer.parseInt(
                event.getElement().getAttribute("data-slot"))));
    }

    public static String template() { return UiResources.template("pages/appearance/index.xml"); }
    public static MuiComponentRegistry components() {
        var registry = PanelDocument.components();
        registry.register(MuiComponentDescriptor.builder("ysm:animation", "components/animation.xml").build());
        return registry;
    }

    public void layout(AppearanceLayout layout) {
        var left = layout.motions();
        var scene = layout.scene();
        var right = layout.textures();
        place("appearance", new Box(0, 0, right.x() + right.w() + 6, right.h() + 12));
        place("motions", left);
        place("textures", right);
        place("scene", scene);
        place("tool-back", new Box(left.x() + 2, 8, 20, 20));
        place("motion-title", new Box(left.x() + 25, 14, left.w() - 26, 12));
        text("motion-title", translate.apply("omysm.appearance.animations"));
        place("texture-title", new Box(right.x() + 6, 14, right.w() - 12, 12));
        text("texture-title", translate.apply("omysm.catalog.texture_count"));
        int edge = scene.x() + scene.w();
        place("tool-stop", new Box(edge - 22, 6, 22, 22));
        place("tool-reset", new Box(edge - 46, 6, 22, 22));
        place("tool-ground", new Box(edge - 70, 6, 22, 22));
        pager(left, "prev", "next", "motion-counter");
        pager(right, "previous_texture", "next_texture", "texture-counter");
        for (int i = 0; i < AppearanceLayout.MAX_ROWS; i++) {
            place("animation-" + i, new Box(left.x() + 3, left.y() + 26 + i * 19, left.w() - 6, 18));
            doc.getElementById("label-" + i).setAttribute("max-width", Integer.toString(left.w() - 16));
        }
    }

    private void pager(Box panel, String prev, String next, String counter) {
        int y = panel.y() + panel.h() - 23;
        place("tool-" + prev, new Box(panel.x() + 3, y, 20, 20));
        place("tool-" + next, new Box(panel.x() + panel.w() - 23, y, 20, 20));
        place(counter, new Box(panel.x() + panel.w() / 2 - 12, y + 6, 32, 12));
    }

    public void refresh(List<String> labels, int selected, boolean ground, String motionPage, String texturePage) {
        text("motion-counter", motionPage);
        text("texture-counter", texturePage);
        active("tool-ground", ground);
        for (int i = 0; i < AppearanceLayout.MAX_ROWS; i++) {
            var row = doc.getElementById("animation-" + i);
            row.setAttribute("hidden", Boolean.toString(i >= labels.size()));
            row.setAttribute("class", i == selected ? "tool active" : "tool");
            text("label-" + i, i < labels.size() ? "§f" + labels.get(i) : "");
        }
    }
}
