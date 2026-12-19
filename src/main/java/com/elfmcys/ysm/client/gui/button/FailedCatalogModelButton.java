package com.elfmcys.ysm.client.gui.button;

import com.elfmcys.ysm.model.catalog.client.entry.ClientFailedCatalogEntry;
import com.elfmcys.ysm.util.ModelIdUtil;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.util.text.TextFormatting;

/** Disabled path-only card for a publication entry whose metadata did not activate. */
public final class FailedCatalogModelButton extends CatalogCardButton {
    private final ClientFailedCatalogEntry entry;

    public FailedCatalogModelButton(int x, int y, int width, int height, ClientFailedCatalogEntry entry) {
        super(x, y, width, height,
                ModelIdUtil.getFileNameFromPath(entry.displayPath()),
                ignored -> { });
        this.entry = entry;
        enabled = false;
    }

    @Override
    public void renderWidget(Minecraft mc, int mouseX, int mouseY,
                             float partialTick) {
        this.drawGradientRect(x, y, x + width, y + height,
                0xFF2E2E2E, 0xFF2E2E2E);
        this.drawCenteredString(mc.fontRenderer,
                "!", x + width / 2,
                y + (height - 20) / 2, 0xFFE57373);
        finishCard(mc, false, false);
    }

    public void renderTooltip(GuiScreen screen, int mouseX, int mouseY) {
        if (!isMouseOver()) {
            return;
        }
        screen.drawHoveringText(List.of(
                TextFormatting.GRAY + entry.displayPath(),
                TextFormatting.RED + entry.error()),
                mouseX, mouseY);
    }
}
