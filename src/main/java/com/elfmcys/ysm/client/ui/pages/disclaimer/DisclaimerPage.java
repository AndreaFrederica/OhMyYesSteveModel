package com.elfmcys.ysm.client.ui.pages.disclaimer;

import com.cleanroommc.modularui.api.dom.MuiDocument;
import com.elfmcys.ysm.client.ui.UiResources;
import com.elfmcys.ysm.client.ui.pages.PanelDocument;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** UF modal document for the first-launch disclaimer screen. */
public final class DisclaimerPage extends PanelDocument {
    public enum Action {
        READ, CLOSE;
        public String key() { return name().toLowerCase(Locale.ROOT); }
    }

    public DisclaimerPage(MuiDocument doc, UnaryOperator<String> translate, Consumer<Action> dispatch) {
        super(doc, translate, Action.class, dispatch);
    }

    public static String template() { return UiResources.template("pages/disclaimer/index.xml"); }

    public void layout(int width, int height, int textHeight) {
        int cardW = Math.min(432, Math.max(320, width - 24));
        int cardH = Math.min(height - 24, Math.max(140, textHeight + 86));
        int cardX = (width - cardW) / 2;
        int cardY = (height - cardH) / 2;
        place("disclaimer", 0, 0, width, height);
        place("card", cardX, cardY, cardW, cardH);
        int innerW = cardW - 32;
        place("tool-read", cardX + 16, cardY + cardH - 58, innerW, 20);
        place("tool-close", cardX + 16, cardY + cardH - 32, innerW, 22);
    }

    public void refresh(boolean read) {
        active("tool-read", read);
        primary("tool-close", read);
        text("caption-read", "§f" + translate.apply("gui.yes_steve_model.disclaimer.read"));
        text("caption-close", "§f" + translate.apply("gui.yes_steve_model.disclaimer.close"));
    }
}
