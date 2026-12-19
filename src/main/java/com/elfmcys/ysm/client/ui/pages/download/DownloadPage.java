package com.elfmcys.ysm.client.ui.pages.download;

import com.cleanroommc.modularui.api.dom.MuiDocument;
import com.elfmcys.ysm.client.ui.UiResources;
import com.elfmcys.ysm.client.ui.pages.PanelDocument;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** UF placeholder page for model downloads. */
public final class DownloadPage extends PanelDocument {
    public enum Action {
        BACK;
        public String key() { return name().toLowerCase(Locale.ROOT); }
    }

    public DownloadPage(MuiDocument doc, UnaryOperator<String> translate, Consumer<Action> dispatch) {
        super(doc, translate, Action.class, dispatch);
    }

    public static String template() { return UiResources.template("pages/download/index.xml"); }

    public void layout(int width, int height) {
        int cardW = Math.min(420, Math.max(280, width - 24));
        int cardH = Math.min(235, Math.max(140, height - 24));
        int x = (width - cardW) / 2;
        int y = (height - cardH) / 2;
        place("download", 0, 0, width, height);
        place("card", x, y, cardW, cardH);
        place("tool-back", x + 10, y + 10, 84, 20);
        place("status", x + 16, y + cardH / 2 - 6, cardW - 32, 16);
    }

    public void refresh(String status) {
        text("caption-back", "§f" + translate.apply("gui.yes_steve_model.model.return"));
        text("status", status);
    }
}
