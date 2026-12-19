package com.elfmcys.ysm.client.gui;

import com.cleanroommc.modularui.api.IMuiScreen;
import com.cleanroommc.modularui.api.event.InputModifiers;
import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.cleanroommc.modularui.screen.UISettings;
import com.elfmcys.ysm.client.gui.button.UiIcon;
import com.elfmcys.ysm.client.ui.pages.PanelDocument;
import com.elfmcys.ysm.client.ui.pages.extra_player.ExtraPlayerPage;
import com.elfmcys.ysm.config.Config;
import com.elfmcys.ysm.config.ExtraPlayerScreenConfig;
import com.elfmcys.ysm.util.RenderUtil;
import com.elfmcys.ysm.util.TextMeasureUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.resources.I18n;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.input.Keyboard;

import java.io.IOException;
import java.util.List;

public class ExtraPlayerConfigScreen extends Screen implements IMuiScreen {
    private static final int RESET_KEY = Keyboard.KEY_R;
    private final DockScreen screen = new DockScreen();
    private int posX;
    private int posY;
    private float scale;
    private float yawOffset;
    private boolean isChangePos;
    private boolean isChangeScale;
    private boolean isChangeYaw;
    private int lastDragX;
    private int controlSize = 5;
    private int yawChangeButton = RIGHT_MOUSE_BUTTON;

    public ExtraPlayerConfigScreen() {
        super();
        this.posX = ExtraPlayerScreenConfig.PLAYER_POS_X;
        this.posY = ExtraPlayerScreenConfig.PLAYER_POS_Y;
        this.scale = ExtraPlayerScreenConfig.PLAYER_SCALE;
        this.yawOffset = ExtraPlayerScreenConfig.PLAYER_YAW_OFFSET;
        if (AndroidCompat.isAndroid()) {
            this.controlSize = 16;
            this.yawChangeButton = LEFT_MOUSE_BUTTON;
        }
        screen.getContext().setSettings(new UISettings());
        screen.construct(this);
    }

    @Override
    public @NotNull ModularScreen getScreen() {
        return screen;
    }

    @Override
    public void drawWorldBackground(int tint) {
        handleDrawBackground(tint, super::drawWorldBackground);
    }

    private final class DockScreen extends ModularScreen {
        private ExtraPlayerPage page;

        DockScreen() {
            super("ysm", new ModularPanel("omysm_extra_player").full());
        }

        @Override
        public void onOpen() {
            if (getDocument().getElementById("extra-player") == null) {
                page = new ExtraPlayerPage(getDocument(), I18n::format, ExtraPlayerConfigScreen.this::dispatch);
                UfPanelHost.install(this, ExtraPlayerPage.template(), PanelDocument.components(),
                        "pages/extra_player/style.css");
            }
            page.layout(width, height);
            refresh();
        }

        @Override
        public void onResize(int width, int height) {
            if (page != null && getDocument().getElementById("extra-player") != null) {
                page.layout(width, height);
            }
            super.onResize(width, height);
            refresh();
        }

        void refresh() {
            if (page != null && getDocument().getElementById("extra-player") != null) {
                page.refresh(ExtraPlayerScreenConfig.DISABLE_PLAYER_RENDER, posX, posY, scale, yawOffset);
            }
        }

        @Override
        public void drawScreen() {
            var context = getContext();
            drawOverlay(context.getPartialTicks());
            super.drawScreen();
            GlStateManager.disableLighting();
            GlStateManager.color(1, 1, 1, 1);
            int mx = context.getAbsMouseX(), my = context.getAbsMouseY();
            UfPanelHost.drawToolIcon(this, mc, ExtraPlayerPage.Action.TOGGLE.key(),
                    ExtraPlayerScreenConfig.DISABLE_PLAYER_RENDER ? UiIcon.CLOSE : UiIcon.CHECK, true, mx, my);
            UfPanelHost.drawToolIcon(this, mc, ExtraPlayerPage.Action.RESET.key(), UiIcon.RESET, true, mx, my);
            UfPanelHost.drawToolIcon(this, mc, ExtraPlayerPage.Action.DONE.key(), UiIcon.BACK, true, mx, my);
        }

        @Override
        public boolean onMousePressed(int button, InputModifiers modifiers) {
            int mx = getContext().getAbsMouseX(), my = getContext().getAbsMouseY();
            if (UfPanelHost.contains(UfPanelHost.area(this, "dock"), mx, my)) {
                return super.onMousePressed(button, modifiers);
            }
            if (beginDrag(mx, my, button)) {
                return true;
            }
            return super.onMousePressed(button, modifiers);
        }

        @Override
        public boolean onMouseDrag(int button, long elapsed, InputModifiers modifiers) {
            int mx = getContext().getAbsMouseX(), my = getContext().getAbsMouseY();
            if (updateDrag(mx, my, button)) {
                refresh();
                return true;
            }
            return super.onMouseDrag(button, elapsed, modifiers);
        }

        @Override
        public boolean onMouseRelease(int button, InputModifiers modifiers) {
            if (isChangePos || isChangeScale || isChangeYaw) {
                isChangePos = false;
                isChangeScale = false;
                isChangeYaw = false;
                return true;
            }
            return super.onMouseRelease(button, modifiers);
        }
    }

    private void dispatch(ExtraPlayerPage.Action action) {
        switch (action) {
            case TOGGLE -> {
                ExtraPlayerScreenConfig.DISABLE_PLAYER_RENDER = !ExtraPlayerScreenConfig.DISABLE_PLAYER_RENDER;
                screen.refresh();
            }
            case RESET -> {
                reset();
                screen.refresh();
            }
            case DONE -> mc.displayGuiScreen(null);
        }
    }

    private void drawOverlay(float frameDeltaTime) {
        int startX = this.posX;
        int startY = this.posY;
        int endX = (int) (startX + this.scale);
        int endY = (int) (startY + this.scale * 2);

        GlStateManager.pushMatrix();
        GlStateManager.translate(0, 0, -500 - (50 * this.scale / 40));

        this.drawVerticalLine(width / 2 - 1, -2, height + 2, 0x9fffffff);
        this.drawHorizontalLine(-2, width + 2, height / 2 - 1, 0x9fffffff);

        this.drawVerticalLine(10, -2, height + 2, 0x9fffffff);
        this.drawVerticalLine(width - 10, -2, height + 2, 0x9fffffff);
        this.drawHorizontalLine(-2, width + 2, 10, 0x9fffffff);
        this.drawHorizontalLine(-2, width + 2, height - 10, 0x9fffffff);

        this.drawVerticalLine(startX, startY, endY, 0xffff0000);
        this.drawVerticalLine(endX, startY, endY, 0xffff0000);
        this.drawHorizontalLine(startX, endX, startY, 0xffff0000);
        this.drawHorizontalLine(startX, endX, endY, 0xffff0000);

        this.drawGradientRect(startX, startY, endX, endY, 0x4fffffff, 0x4fffffff);
        this.drawGradientRect(startX - this.controlSize, startY - this.controlSize,
                startX + this.controlSize, startY + this.controlSize, 0xFF00FF9F, 0xFF00FF9F);
        this.drawGradientRect(endX - this.controlSize, endY - this.controlSize,
                endX + this.controlSize, endY + this.controlSize, 0xFF00009F, 0xFF00009F);

        int y = 15;
        String component = I18n.format("gui.yes_steve_model.extra_player_render.tips");
        List<String> split = TextMeasureUtil.split(this.fontRenderer, component, 500);
        for (String line : split) {
            int w = fontRenderer.getStringWidth(line);
            this.drawString(fontRenderer, line, width - 15 - w, y, 0xFFFFFF);
            y += 10;
        }

        GlStateManager.popMatrix();

        if (mc.player != null && !ExtraPlayerScreenConfig.DISABLE_PLAYER_RENDER) {
            RenderUtil.renderExtraPlayerEntity(mc.player, this.posX, this.posY,
                    this.scale, this.yawOffset, -500, frameDeltaTime);
        }
    }

    private boolean beginDrag(int mouseX, int mouseY, int button) {
        boolean xIn = this.posX - this.controlSize < mouseX && mouseX < this.posX + this.controlSize;
        boolean yIn = this.posY - this.controlSize < mouseY && mouseY < this.posY + this.controlSize;
        if (button == LEFT_MOUSE_BUTTON && xIn && yIn) {
            this.isChangePos = true;
            return true;
        }
        int endX = (int) (this.posX + this.scale);
        int endY = (int) (this.posY + this.scale * 2);
        boolean xIn2 = endX - this.controlSize < mouseX && mouseX < endX + this.controlSize;
        boolean yIn2 = endY - this.controlSize < mouseY && mouseY < endY + this.controlSize;
        if (button == LEFT_MOUSE_BUTTON && xIn2 && yIn2) {
            this.isChangeScale = true;
            return true;
        }
        if (button == this.yawChangeButton) {
            this.isChangeYaw = true;
            this.lastDragX = mouseX;
            return true;
        }
        return false;
    }

    private boolean updateDrag(int mouseX, int mouseY, int button) {
        if (isChangeScale) {
            double scale1 = mouseX - this.posX;
            double scale2 = (double) (mouseY - this.posY) / 2;
            this.scale = (float) Math.clamp(Math.min(scale1, scale2), 8, 360);
            return true;
        }
        if (isChangePos) {
            this.posX = Math.max(0, mouseX);
            this.posY = Math.max(0, mouseY);
            return true;
        }
        if (isChangeYaw && button == this.yawChangeButton) {
            int deltaX = mouseX - this.lastDragX;
            this.lastDragX = mouseX;
            this.yawOffset += (float) (deltaX * 2);
            return true;
        }
        return false;
    }

    @Override
    public void keyTyped(char typedChar, int keyCode) throws IOException {
        if (keyCode == RESET_KEY && isAltKeyDown()) {
            this.reset();
            screen.refresh();
            return;
        }
        super.keyTyped(typedChar, keyCode);
    }

    private void reset() {
        this.posX = 10;
        this.posY = 10;
        this.scale = 40;
        this.yawOffset = 5;
    }

    private void persist() {
        ExtraPlayerScreenConfig.PLAYER_POS_X = this.posX;
        ExtraPlayerScreenConfig.PLAYER_POS_Y = this.posY;
        ExtraPlayerScreenConfig.PLAYER_SCALE = this.scale;
        ExtraPlayerScreenConfig.PLAYER_YAW_OFFSET = this.yawOffset;
        Config.save();
    }

    @Override
    public void onGuiClosed() {
        persist();
        super.onGuiClosed();
    }

    @Override
    public void onResize(@NotNull Minecraft mc, int width, int height) {
        persist();
        super.onResize(mc, width, height);
    }
}
