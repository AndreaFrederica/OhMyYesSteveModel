package com.elfmcys.ysm.client.renderer;

import org.lwjgl.opengl.GL;

/** No RenderSystem on Cleanroom. LWJGL stores capabilities per current GL thread. */
final class SceneRenderThread {
    private SceneRenderThread() {}
    static void requireCurrent() {
        GL.getCapabilities();
    }
}
