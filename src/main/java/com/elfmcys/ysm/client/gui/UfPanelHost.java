package com.elfmcys.ysm.client.gui;

import com.cleanroommc.modularui.api.component.MuiComponentRegistry;
import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.cleanroommc.modularui.style.MuiCssStylesheetParser;
import com.cleanroommc.modularui.widget.sizer.Area;
import com.elfmcys.ysm.client.gui.button.UiIcon;
import com.elfmcys.ysm.client.ui.UiResources;
import net.minecraft.client.Minecraft;

import java.util.Objects;

/** Shared Minecraft-side UF document mounting, widget lookup and icon drawing helpers. */
public final class UfPanelHost {
    private UfPanelHost() {}

    public static void install(ModularScreen screen, String template, MuiComponentRegistry components,
                               String... stylesheets) {
        screen.setStylesheet(MuiCssStylesheetParser.parse(UiResources.stylesheet(stylesheets)));
        screen.installCompiledDocument("ysm", template, components, UiResources::open);
    }

    public static IWidget widget(ModularScreen screen, String id) {
        var element = Objects.requireNonNull(screen.getDocument().getElementById(id), id);
        return Objects.requireNonNull(screen.getDocumentController().resolveWidget(element.getHandle()), id);
    }

    public static Area area(ModularScreen screen, String id) {
        return widget(screen, id).getArea();
    }

    public static boolean contains(Area area, int mouseX, int mouseY) {
        return mouseX >= area.x() && mouseX < area.x() + area.w()
                && mouseY >= area.y() && mouseY < area.y() + area.h();
    }

    public static void drawToolIcon(ModularScreen screen, Minecraft mc, String actionKey,
                                    UiIcon icon, boolean showsCaption, int mouseX, int mouseY) {
        var widget = widget(screen, "tool-" + actionKey);
        if (!widget.isEnabled()) return;
        var area = widget.getArea();
        boolean hover = contains(area, mouseX, mouseY);
        int size = showsCaption ? 14 : 16;
        int offset = showsCaption ? 3 : (area.w() - size) / 2;
        icon.draw(mc, area.x() + offset, area.y() + (area.h() - size) / 2, size,
                hover && !showsCaption ? 0xFF8585 : 0xF2F4F8);
    }

    public static boolean hoveredTool(ModularScreen screen, String actionKey, int mouseX, int mouseY) {
        var widget = widget(screen, "tool-" + actionKey);
        return widget.isEnabled() && contains(widget.getArea(), mouseX, mouseY);
    }
}
