package com.elfmcys.ysm.client.ui.pages.catalog;

import com.cleanroommc.modularui.api.dom.MuiDocument;
import com.cleanroommc.modularui.api.event.ActionEvent;
import com.cleanroommc.modularui.api.navigation.NavigationAction;
import com.cleanroommc.modularui.markup.MuiDocumentCompiler;
import com.elfmcys.ysm.client.ui.UiResources;
import com.elfmcys.ysm.client.ui.store.ModelLibraryStore;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CatalogPageTest {
    @Test void compileAndDispatchEveryTool() {
        var doc = new MuiDocument();
        try {
            var actions = new ArrayList<CatalogPage.Action>();
            var page = new CatalogPage(doc, key -> key, actions::add);
            new MuiDocumentCompiler(CatalogPage.components(), UiResources::open).compile("ysm", CatalogPage.template(), doc);
            page.layout(CatalogLayout.fit(512, 320), false);
            var store = new ModelLibraryStore();
            page.refresh(store, "", false);
            assertEquals("true", doc.getElementById("tool-back").getAttribute("hidden"));
            assertEquals("mui:text-field", doc.getElementById("search").getTagName());
            assertEquals("true", doc.getElementById("player").getAttribute("hidden"));
            page.layout(CatalogLayout.fit(512, 320), true);
            assertEquals("true", doc.getElementById("grid").getAttribute("hidden"));
            page.layout(CatalogLayout.fit(960, 540), false);
            assertEquals("false", doc.getElementById("player").getAttribute("hidden"));
            assertEquals("false", doc.getElementById("grid").getAttribute("hidden"));
            store.category(ModelLibraryStore.Category.STAR);
            page.refresh(store, "fox", true);
            assertEquals("false", doc.getElementById("tool-back").getAttribute("hidden"));
            assertEquals("1 / 1", doc.getElementById("counter").getAttribute("text"));
            assertEquals("omysm.catalog.empty", doc.getElementById("empty").getAttribute("text"));
            for (var action : CatalogPage.Action.values()) {
                String caption = doc.getElementById("caption-" + action.key()).getAttribute("text");
                assertEquals(action.hasCaption() ? "§fomysm.catalog." + action.key() : "", caption);
                doc.getElementById("tool-" + action.key()).dispatchEvent(new ActionEvent(NavigationAction.ACTIVATE));
            }
            assertEquals(List.of(CatalogPage.Action.values()), actions);
        } finally {
            doc.close();
        }
    }
}
