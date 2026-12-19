package com.elfmcys.ysm.api.rendering.v0;

import org.lwjgl.opengl.GL11C;
import java.util.Objects;

/** Borrowed, nestable depth state for scene extensions and material passes. */
public final class SceneDepthContext {
    public enum Mode { DISABLED, READ_ONLY, READ_WRITE }
    private final java.util.ArrayDeque<State> stack = new java.util.ArrayDeque<>();

    public Scope open(Mode mode) {
        Objects.requireNonNull(mode, "mode");
        State state = State.capture();
        stack.push(state);
        try { apply(mode); return new Scope(this, state); }
        catch (RuntimeException | Error failure) { stack.pop(); state.restore(); throw failure; }
    }

    public void mode(Mode mode) {
        if (stack.isEmpty()) throw new IllegalStateException("No scene depth scope is open");
        apply(Objects.requireNonNull(mode, "mode"));
    }

    private static void apply(Mode mode) {
        if (mode == Mode.DISABLED) {
            GL11C.glDisable(GL11C.GL_DEPTH_TEST); GL11C.glDepthMask(false); return;
        }
        GL11C.glEnable(GL11C.GL_DEPTH_TEST); GL11C.glDepthFunc(GL11C.GL_LEQUAL);
        GL11C.glDepthMask(mode == Mode.READ_WRITE);
    }

    public static final class Scope implements AutoCloseable {
        private final SceneDepthContext owner; private final State state; private boolean closed;
        private Scope(SceneDepthContext owner, State state) { this.owner = owner; this.state = state; }
        @Override public void close() {
            if (closed) return; closed = true;
            if (owner.stack.isEmpty() || owner.stack.pop() != state)
                throw new IllegalStateException("Scene depth scopes must close in stack order");
            state.restore();
        }
    }

    private record State(boolean enabled, int func, boolean mask, double near, double far) {
        static State capture() {
            double[] range = new double[2];
            GL11C.glGetDoublev(GL11C.GL_DEPTH_RANGE, range);
            return new State(GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST),
                    GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC), GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK),
                    range[0], range[1]);
        }
        void restore() {
            if (enabled) GL11C.glEnable(GL11C.GL_DEPTH_TEST); else GL11C.glDisable(GL11C.GL_DEPTH_TEST);
            GL11C.glDepthFunc(func); GL11C.glDepthMask(mask); GL11C.glDepthRange(near, far);
        }
    }
}
