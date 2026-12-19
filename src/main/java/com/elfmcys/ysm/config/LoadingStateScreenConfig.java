package com.elfmcys.ysm.config;


public class LoadingStateScreenConfig {
    public static boolean DISABLE_LOADING_STATE_SCREEN = false;
    public static Position LOADING_STATE_POSITION = Position.TOP_CENTER;

    static void build(SettingsStore settings) {


        DISABLE_LOADING_STATE_SCREEN = settings.flag("loading_state_screen.disable_loading_state_screen", DISABLE_LOADING_STATE_SCREEN,
                "Whether to disable loading state screen");

        LOADING_STATE_POSITION = settings.choice("loading_state_screen.loading_state_position", LOADING_STATE_POSITION,
                "Loading state screen position");

    }

    public enum Position {
        TOP_LEFT,
        TOP_CENTER,
        TOP_RIGHT,
        BOTTOM_LEFT,
        BOTTOM_CENTER,
        BOTTOM_RIGHT
    }
}
