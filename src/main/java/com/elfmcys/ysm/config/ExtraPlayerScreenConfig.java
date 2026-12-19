package com.elfmcys.ysm.config;


public class ExtraPlayerScreenConfig {
    public static boolean DISABLE_PLAYER_RENDER = false;
    public static int PLAYER_POS_X = 10;
    public static int PLAYER_POS_Y = 10;
    public static float PLAYER_SCALE = 40;
    public static float PLAYER_YAW_OFFSET = 5;

    static void build(SettingsStore settings) {


        DISABLE_PLAYER_RENDER = settings.flag("extra_player_render.disable_player_render", DISABLE_PLAYER_RENDER,
                "Whether to display player");

        PLAYER_POS_X = settings.integer("extra_player_render.player_pos_x", PLAYER_POS_X,
                "Player position x in screen", 0, Integer.MAX_VALUE);

        PLAYER_POS_Y = settings.integer("extra_player_render.player_pos_y", PLAYER_POS_Y,
                "Player position y in screen", 0, Integer.MAX_VALUE);

        PLAYER_SCALE = (float) settings.decimal("extra_player_render.player_scale", PLAYER_SCALE,
                "Player scale in screen", 8.0, 360.0);

        PLAYER_YAW_OFFSET = (float) settings.decimal("extra_player_render.player_yaw_offset", PLAYER_YAW_OFFSET,
                "Player yaw offset in screen", -Float.MAX_VALUE, Float.MAX_VALUE);

    }
}
