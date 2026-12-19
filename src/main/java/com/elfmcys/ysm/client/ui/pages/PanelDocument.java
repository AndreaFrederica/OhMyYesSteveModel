package com.elfmcys.ysm.client.ui.pages;

import com.cleanroommc.modularui.api.component.MuiComponentDescriptor;
import com.cleanroommc.modularui.api.component.MuiComponentRegistry;
import com.cleanroommc.modularui.api.dom.MuiDocument;
import com.elfmcys.ysm.client.ui.pages.catalog.CatalogLayout.Box;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** Shared UF bindings for model panel documents. */
public abstract class PanelDocument {
    protected final MuiDocument doc;
    protected final UnaryOperator<String> translate;

    protected <A extends Enum<A>> PanelDocument(MuiDocument doc, UnaryOperator<String> translate,
                                                Class<A> type, Consumer<A> dispatch) {
        this.doc = doc;
        this.translate = translate;
        doc.getActions().register("ysm:tool", event -> dispatch.accept(Enum.valueOf(type,
                event.getElement().getAttribute("data-action").toUpperCase(Locale.ROOT))));
    }

    public static MuiComponentRegistry components() {
        var registry = new MuiComponentRegistry();
        registry.register(MuiComponentDescriptor.builder("ysm:tool", "components/tool.xml").build());
        registry.register(MuiComponentDescriptor.builder("ysm:action-button", "components/action-button.xml").build());
        return registry;
    }

    protected final void text(String id, String value) {
        doc.getElementById(id).setAttribute("text", value);
    }

    protected final void hidden(String id, boolean hidden) {
        doc.getElementById(id).setAttribute("hidden", Boolean.toString(hidden));
    }

    protected final void className(String id, String cssClass) {
        doc.getElementById(id).setAttribute("class", cssClass);
    }

    protected final void active(String id, boolean selected) {
        className(id, selected ? "tool active" : "tool");
    }

    protected final void primary(String id, boolean highlighted) {
        className(id, highlighted ? "tool primary" : "tool");
    }

    protected final void place(String id, Box box) {
        place(id, box.x(), box.y(), box.w(), box.h());
    }

    protected final void place(String id, int x, int y, int width, int height) {
        var node = doc.getElementById(id);
        node.setAttribute("left", Integer.toString(x));
        node.setAttribute("top", Integer.toString(y));
        node.setAttribute("width", Integer.toString(width));
        node.setAttribute("height", Integer.toString(height));
    }
}
