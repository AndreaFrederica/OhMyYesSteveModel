package com.cleanroommc.modularui.screen;

/** QA-only access to the same hit-test refresh used by UF before dispatching a click. */
public final class WorldTestPointer {
    private WorldTestPointer() {}

    public static void move(ModularScreen screen, int x, int y) {
        screen.updatePointerForInput(x, y);
    }
}
