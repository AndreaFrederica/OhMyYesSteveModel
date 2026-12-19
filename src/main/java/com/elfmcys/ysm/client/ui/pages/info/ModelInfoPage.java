package com.elfmcys.ysm.client.ui.pages.info;

import com.cleanroommc.modularui.api.dom.MuiDocument;
import com.elfmcys.ysm.client.ui.UiResources;
import com.elfmcys.ysm.client.ui.pages.PanelDocument;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** UF document layout for model metadata, authors and external links. */
public final class ModelInfoPage extends PanelDocument {
    public enum Action {
        PREV, NEXT, LINK_0, LINK_1, BACK;
        public String key() { return name().toLowerCase(Locale.ROOT); }
    }

    public ModelInfoPage(MuiDocument doc, UnaryOperator<String> translate, Consumer<Action> dispatch) {
        super(doc, translate, Action.class, dispatch);
    }

    public static String template() { return UiResources.template("pages/info/index.xml"); }

    public void layout(int width, int height) {
        int panelW = 420;
        int panelH = 235;
        int x = (width - panelW) / 2;
        int y = (height - panelH) / 2;
        place("info", 0, 0, width, height);
        place("panel", x, y, panelW, panelH);
        place("authors-panel", x + 22, y + 12, 376, 130);
        place("tips-panel", x + 25, y + 150, 280, 70);
        place("tool-prev", x + 2, y + 25, 18, 100);
        place("tool-next", x + 25 + 75 * 5, y + 25, 18, 100);
        place("tool-link_0", x + 310, y + 150, 85, 20);
        place("tool-link_1", x + 310, y + 175, 85, 20);
        place("tool-back", x + 310, y + 200, 85, 20);
    }

    public void refresh(boolean hasPrev, boolean hasNext, List<String> linkLabels) {
        hidden("tool-prev", !hasPrev);
        hidden("tool-next", !hasNext);
        for (int i = 0; i < 2; i++) {
            boolean visible = i < linkLabels.size();
            hidden("tool-link_" + i, !visible);
            text("caption-link_" + i, visible ? "§f" + linkLabels.get(i) : "");
        }
        primary("tool-back", true);
        text("caption-back", "§f" + translate.apply("gui.yes_steve_model.model.return"));
    }
}
