package com.elfmcys.ysm.qa;

import com.cleanroommc.modularui.screen.rendering.DepthMode;
import com.cleanroommc.modularui.screen.viewport.GuiContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

/** Read the actual GUI depth attachment. Run at the end of a flat pass, once. */
final class DepthProbe {
    static boolean passed;

    static void run(GuiContext context) {
        if (passed) return;
        boolean test = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean mask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        int func = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
        double clear = GL11.glGetDouble(GL11.GL_DEPTH_CLEAR_VALUE);
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        context.draw3D(0, 0, 12, 12, () -> {
            check(1);
            fill(.375);
            context.drawDepth(DepthMode.PRESERVE_3D, 0, 0, 6, 6, () -> check(.375));
            context.draw3D(20, 20, 1, 1, () -> { throw new AssertionError("Outside parent clip"); });
            for (int i = 0; i < 2; i++) {
                try {
                    context.draw3D(0, 0, 6, 6, () -> {
                        check(1);
                        fill(.75);
                        GlStateManager.depthMask(false);
                        GlStateManager.disableDepth();
                        throw new IllegalStateException("probe");
                    });
                } catch (IllegalStateException e) {
                    if (!"probe".equals(e.getMessage())) throw e;
                }
                check(.375);
            }
        });
        if (test != GL11.glIsEnabled(GL11.GL_DEPTH_TEST) || mask != GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK)
                || func != GL11.glGetInteger(GL11.GL_DEPTH_FUNC) || clear != GL11.glGetDouble(GL11.GL_DEPTH_CLEAR_VALUE)
                || scissor != GL11.glIsEnabled(GL11.GL_SCISSOR_TEST)) throw new AssertionError("Leaked depth/scissor state");
        LayerProbe.run(context);
        passed = true;
        System.out.println("UF depth probe passed: nested isolation, reuse, preserve, clipping and exceptions");
    }

    private static void fill(double value) {
        GlStateManager.clearDepth(value);
        GlStateManager.clear(GL11.GL_DEPTH_BUFFER_BIT);
        check(value);
    }

    private static void check(double expected) {
        var pixel = BufferUtils.createFloatBuffer(1);
        GL11.glReadPixels(1, Minecraft.getMinecraft().displayHeight - 2, 1, 1, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, pixel);
        if (!GL11.glIsEnabled(GL11.GL_DEPTH_TEST) || !GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK)
                || Math.abs(pixel.get(0) - expected) > .0001) throw new AssertionError("Depth expected " + expected + " got " + pixel.get(0));
    }
}
