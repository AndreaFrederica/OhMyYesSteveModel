package com.elfmcys.ysm.qa;

import com.cleanroommc.modularui.drawable.GuiDraw;
import com.cleanroommc.modularui.drawable.Stencil;
import com.cleanroommc.modularui.screen.rendering.LayerStyle;
import com.cleanroommc.modularui.screen.viewport.GuiContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/** GPU readback on the actual UF framebuffer, not a CPU approximation. */
final class LayerProbe {
    private static int scale;
    static void run(GuiContext context) {
        scale = new ScaledResolution(Minecraft.getMinecraft()).getScaleFactor();
        int parent = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        var half = LayerStyle.NONE.opacity(.5f);
        GuiDraw.drawRect(0, 0, 100, 24, 0xff000000);
        context.drawLayer(half, 0, 0, 24, 24, () -> {
            GuiDraw.drawRect(0, 0, 16, 24, 0xffff0000);
            GuiDraw.drawRect(8, 0, 16, 24, 0xff0000ff);
        });
        expect(4, 128, 0, 0);
        expect(12, 0, 0, 128);
        context.drawLayer(half, 24, 0, 12, 24, () -> context.drawLayer(half, 24, 0, 12, 24,
                () -> GuiDraw.drawRect(24, 0, 12, 24, 0xffffffff)));
        expect(30, 64, 64, 64);
        context.drawLayer(LayerStyle.NONE.filter("invert(1) brightness(50%)"), 36, 0, 12, 24,
                () -> GuiDraw.drawRect(36, 0, 12, 24, 0xffff0000));
        expect(42, 0, 128, 128);
        context.drawLayer(LayerStyle.NONE.filter("blur(2px)"), 48, 0, 24, 24,
                () -> GuiDraw.drawRect(48, 0, 12, 24, 0xffffffff));
        int blurred = rgb(60)[0];
        if (blurred < 50 || blurred > 150) throw new AssertionError("Blur edge: " + blurred);
        Stencil.apply(72, 0, 6, 24, context);
        try {
            context.drawLayer(LayerStyle.NONE.isolate(true), 72, 0, 12, 24,
                    () -> GuiDraw.drawRect(72, 0, 12, 24, 0xff00ff00));
        } finally { Stencil.remove(); }
        expect(74, 0, 255, 0);
        expect(81, 0, 0, 0);
        context.drawLayer(half, 84, 0, 12, 24, () -> {
            GuiDraw.drawRect(84, 0, 12, 24, 0x80ff0000);
            GuiDraw.drawRect(84, 0, 12, 24, 0x800000ff);
        });
        expect(90, 32, 0, 64);
        try {
            context.drawLayer(half, 0, 0, 24, 24, () -> { throw new IllegalStateException("probe"); });
        } catch (IllegalStateException e) {
            if (!"probe".equals(e.getMessage())) throw e;
        }
        if (parent != GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING)) throw new AssertionError("Leaked layer");
        comparison(context);
        System.out.println("UF layer probe passed: opacity, alpha overlap, nesting, ordered filters, blur=" + blurred + ", stencil, exception");
    }

    private static void comparison(GuiContext context) {
        Minecraft mc = Minecraft.getMinecraft();
        var effects = new LayerStyle[]{LayerStyle.NONE.isolate(true), LayerStyle.NONE.opacity(.5f),
                LayerStyle.NONE.filter("grayscale(100%)"), LayerStyle.NONE.filter("blur(2px)"),
                LayerStyle.NONE.filter("hue-rotate(135deg) saturate(135%)"), LayerStyle.NONE.filter("sepia(95%) contrast(120%)")};
        String[] labels = {"Original", "Group 50%", "Grayscale", "Blur 2px", "Hue + saturation", "Sepia + contrast"};
        GuiDraw.drawRect(0, 0, 384, 206, 0xff151922);
        for (int i = 0; i < effects.length; i++) {
            int x = 8 + (i % 3) * 125, y = 8 + (i / 3) * 99;
            GuiDraw.drawRect(x, y, 116, 76, 0xff292e3b);
            context.drawLayer(effects[i], x, y, 116, 76, () -> {
                GuiDraw.drawRect(x + 12, y + 10, 54, 43, 0xffe65772);
                GuiDraw.drawRect(x + 37, y + 23, 50, 43, 0xff48b8eb);
                GuiDraw.drawRect(x + 70, y + 11, 32, 32, 0xb0ffc348);
            });
            com.cleanroommc.modularui.utils.Platform.setupDrawFont();
            mc.fontRenderer.drawString(labels[i], x + 4, y + 81, 0xffe6eaf3);
        }
        var image = net.minecraft.util.ScreenShotHelper.createScreenshot(mc.displayWidth, mc.displayHeight, mc.getFramebuffer());
        try {
            javax.imageio.ImageIO.write(image.getSubimage(0, 0, Math.min(image.getWidth(), 384 * scale),
                    Math.min(image.getHeight(), 206 * scale)), "png", new java.io.File("layer-comparison.png"));
        } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
    }

    private static int[] rgb(int x) {
        var rgba = BufferUtils.createByteBuffer(4);
        GL11.glReadPixels(x * scale, Minecraft.getMinecraft().displayHeight - 12 * scale, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, rgba);
        return new int[]{rgba.get(0) & 255, rgba.get(1) & 255, rgba.get(2) & 255};
    }

    private static void expect(int x, int r, int g, int b) {
        int[] actual = rgb(x);
        if (Math.abs(actual[0] - r) > 3 || Math.abs(actual[1] - g) > 3 || Math.abs(actual[2] - b) > 3)
            throw new AssertionError("Layer at " + x + ": " + java.util.Arrays.toString(actual) + " expected " + r + "," + g + "," + b);
    }
}
