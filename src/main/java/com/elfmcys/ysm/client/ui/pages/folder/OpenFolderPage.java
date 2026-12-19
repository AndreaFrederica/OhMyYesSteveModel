package com.elfmcys.ysm.client.ui.pages.folder;

import com.cleanroommc.modularui.api.dom.MuiDocument;
import com.elfmcys.ysm.client.ui.UiResources;
import com.elfmcys.ysm.client.ui.pages.PanelDocument;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** UF modal document for opening the custom models folder. */
public final class OpenFolderPage extends PanelDocument {
    public enum Action {
        OPEN, BACK;
        public String key() { return name().toLowerCase(Locale.ROOT); }
    }

    public OpenFolderPage(MuiDocument doc, UnaryOperator<String> translate, Consumer<Action> dispatch) {
        super(doc, translate, Action.class, dispatch);
    }

    public static String template() { return UiResources.template("pages/folder/index.xml"); }

    public void layout(int width, int height) {
        int cardW = Math.min(432, Math.max(320, width - 24));
        int cardH = 196;
        int cardX = (width - cardW) / 2;
        int cardY = (height - cardH) / 2;
        place("folder", 0, 0, width, height);
        place("card", cardX, cardY, cardW, cardH);
        int buttonY = cardY + cardH - 32;
        int buttonW = (cardW - 36) / 2;
        place("tool-open", cardX + 12, buttonY, buttonW, 22);
        place("tool-back", cardX + 24 + buttonW, buttonY, buttonW, 22);
    }

    public void refresh() {
        primary("tool-open", true);
        text("caption-open", "§f" + translate.apply("gui.yes_steve_model.open_model_folder.open"));
        text("caption-back", "§f" + translate.apply("gui.yes_steve_model.model.return"));
    }
}
