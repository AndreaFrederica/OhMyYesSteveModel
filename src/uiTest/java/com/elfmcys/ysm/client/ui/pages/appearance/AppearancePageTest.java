package com.elfmcys.ysm.client.ui.pages.appearance;

import com.cleanroommc.modularui.api.dom.MuiDocument;
import com.cleanroommc.modularui.api.event.ActionEvent;
import com.cleanroommc.modularui.api.navigation.NavigationAction;
import com.cleanroommc.modularui.markup.MuiDocumentCompiler;
import com.elfmcys.ysm.client.ui.UiResources;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AppearancePageTest {
    @Test void responsiveViewportAndFourCardsStayInsideTheirPanels() {
        for (int width : new int[]{320, 400, 512, 960, 1440}) for (int height : new int[]{240, 270, 320, 640}) {
            var layout = AppearanceLayout.fit(width, height);
            assertTrue(layout.scene().w() >= 100);
            assertTrue(layout.scene().x() + layout.scene().w() < layout.textures().x());
            assertTrue(layout.rows() * 19 + 52 <= layout.motions().h());
            for (int i = 0; i < 4; i++) {
                var card = layout.texture(i);
                assertTrue(layout.textures().contains(card.x(), card.y()));
                assertTrue(card.x() + card.w() < width - 6);
                assertTrue(card.y() + card.h() <= height - 32);
            }
        }
    }

    @Test void compileAndDispatchActionsAndRows() {
        var doc = new MuiDocument();
        try {
            var tools = new ArrayList<AppearancePage.Action>();
            var rows = new ArrayList<Integer>();
            var page = new AppearancePage(doc, key -> key, tools::add, rows::add);
            new MuiDocumentCompiler(AppearancePage.components(), UiResources::open).compile("ysm", AppearancePage.template(), doc);
            page.layout(AppearanceLayout.fit(320, 240));
            page.refresh(List.of("idle", "walk"), 1, true, "1 / 2", "1 / 1");
            assertEquals("true", doc.getElementById("animation-2").getAttribute("hidden"));
            assertEquals("tool active", doc.getElementById("animation-1").getAttribute("class"));
            for (var action : AppearancePage.Action.values())
                doc.getElementById("tool-" + action.key()).dispatchEvent(new ActionEvent(NavigationAction.ACTIVATE));
            assertEquals(List.of(AppearancePage.Action.values()), tools);
            doc.getElementById("animation-1").dispatchEvent(new ActionEvent(NavigationAction.ACTIVATE));
            assertEquals(List.of(1), rows);
        } finally { doc.close(); }
    }
}
