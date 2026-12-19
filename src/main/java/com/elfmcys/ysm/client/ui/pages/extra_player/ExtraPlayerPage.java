package com.elfmcys.ysm.client.ui.pages.extra_player;

import com.cleanroommc.modularui.api.dom.MuiDocument;
import com.elfmcys.ysm.client.ui.UiResources;
import com.elfmcys.ysm.client.ui.pages.PanelDocument;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** UF floating dock for interactive extra-player HUD placement. */
public final class ExtraPlayerPage extends PanelDocument {
    public enum Action {
        TOGGLE, RESET, DONE;
        public String key() { return name().toLowerCase(Locale.ROOT); }
    }

    public ExtraPlayerPage(MuiDocument doc, UnaryOperator<String> translate, Consumer<Action> dispatch) {
        super(doc, translate, Action.class, dispatch);
    }

    public static String template() { return UiResources.template("pages/extra_player/index.xml"); }

    public void layout(int width, int height) {
        int dockWidth = Math.min(372, Math.max(260, width - 24));
        int dockHeight = 46;
        int dockX = (width - dockWidth) / 2;
        int dockY = Math.max(8, height - dockHeight - 10);
        place("extra-player", 0, 0, width, height);
        place("dock", dockX, dockY, dockWidth, dockHeight);
        place("readout", dockX + 8, dockY + 6, dockWidth - 16, 12);
        int buttonY = dockY + 21;
        int gap = 6;
        int toggleWidth = Math.max(110, dockWidth - 156);
        int resetWidth = 68;
        int doneWidth = dockWidth - 16 - toggleWidth - resetWidth - gap * 2;
        place("tool-toggle", dockX + 8, buttonY, toggleWidth, 20);
        place("tool-reset", dockX + 8 + toggleWidth + gap, buttonY, resetWidth, 20);
        place("tool-done", dockX + 8 + toggleWidth + resetWidth + gap * 2, buttonY, doneWidth, 20);
    }

    public void refresh(boolean hiddenRender, int posX, int posY, float scale, float yawOffset) {
        active("tool-toggle", hiddenRender);
        primary("tool-done", true);
        text("caption-toggle", "§f" + translate.apply("gui.yes_steve_model.hide_or_show"));
        text("caption-reset", "§f" + translate.apply("controls.reset"));
        text("caption-done", "§f" + translate.apply("gui.yes_steve_model.model.return"));
        text("readout", String.format(Locale.ROOT, "X:%d  Y:%d  |  Scale:%.1f  |  Yaw:%.0f°",
                posX, posY, scale, yawOffset));
    }
}
