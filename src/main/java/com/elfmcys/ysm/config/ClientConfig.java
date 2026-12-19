package com.elfmcys.ysm.config;

import com.elfmcys.ysm.network.session.SessionMode;

public class ClientConfig {
    // general
    public static boolean DISCLAIMER_SHOW = true;
    public static boolean PRINT_ANIMATION_ROULETTE_MSG = false;
    public static boolean DISABLE_SELF_MODEL = false;
    public static boolean DISABLE_OTHER_MODEL = false;
    public static boolean DISABLE_SELF_HANDS = false;
    public static boolean DISABLE_PROJECTILE_MODEL = false;
    public static boolean DISABLE_VEHICLE_MODEL = false;
    public static boolean DISABLE_EXTERNAL_FIRST_PERSON_ANIM = false;
    public static boolean USE_COMPATIBILITY_RENDERER = false;
    public static double SOUND_VOLUME = 100.0;
    public static double CPM_REMAKE_ARM_ANGLE = 15.0;
    public static double CPM_LEGACY_ARM_ANGLE = 0.0;
    public static boolean SHOW_MODEL_ID_FIRST = false;
    // network
    public static SessionMode NETWORK_SESSION_MODE = SessionMode.AUTO;
    // Integration
    public static boolean ENABLE_SOPHISTICATED_BACKPACK_COMPAT = true;
    public static boolean ENABLE_PARCOOL_COMPAT = true;

    static void build(SettingsStore settings) {


        DISCLAIMER_SHOW = settings.flag("general.disclaimer_show", DISCLAIMER_SHOW,
                "Whether to display disclaimer GUI");

        PRINT_ANIMATION_ROULETTE_MSG = settings.flag("general.print_animation_roulette_msg", PRINT_ANIMATION_ROULETTE_MSG,
                "Whether to print animation roulette play message");

        DISABLE_SELF_MODEL = settings.flag("general.disable_self_model", DISABLE_SELF_MODEL,
                "Prevents rendering of self player's model");

        DISABLE_OTHER_MODEL = settings.flag("general.disable_other_model", DISABLE_OTHER_MODEL,
                "Prevents rendering of other player's model");

        DISABLE_SELF_HANDS = settings.flag("general.disable_self_hands", DISABLE_SELF_HANDS,
                "Prevents rendering of self player's hand");

        DISABLE_PROJECTILE_MODEL = settings.flag("general.disable_projectile_model", DISABLE_PROJECTILE_MODEL,
                "Prevents rendering of projectile model");

        DISABLE_VEHICLE_MODEL = settings.flag("general.disable_vehicle_model", DISABLE_VEHICLE_MODEL,
                "Prevents rendering of vehicle model");

        DISABLE_EXTERNAL_FIRST_PERSON_ANIM = settings.flag("general.disable_external_first_person_anim", DISABLE_EXTERNAL_FIRST_PERSON_ANIM,
                "Disable first person animation from other mods.");

        USE_COMPATIBILITY_RENDERER = settings.flag("general.use_compatibility_renderer", USE_COMPATIBILITY_RENDERER,
                "If rendering errors occur, try turning on this.");

        SOUND_VOLUME = settings.decimal("general.sound_volume", SOUND_VOLUME,
                "The amount of volume when the animation is played.", 0.0, 100.0);

        CPM_REMAKE_ARM_ANGLE = settings.decimal("general.cpm_remake_arm_angle", CPM_REMAKE_ARM_ANGLE,
                "Default outward arm angle offset (degrees) for CPM Remake models (0 = vanilla vertical, 15-18 = YSM A-pose).",
                -45.0, 45.0);

        CPM_LEGACY_ARM_ANGLE = settings.decimal("general.cpm_legacy_arm_angle", CPM_LEGACY_ARM_ANGLE,
                "Additional outward arm angle offset (degrees) for CPM Legacy models (0 = model default, negative = tuck in, positive = spread out).",
                -45.0, 45.0);

        SHOW_MODEL_ID_FIRST = settings.flag("general.show_model_id_first", SHOW_MODEL_ID_FIRST,
                "Whether to display model ID first in the model selection screen, instead of the model name filled in by the model author.");

        NETWORK_SESSION_MODE = settings.choice("network.session_mode", NETWORK_SESSION_MODE,
                """
                        AUTO uses the game-server YSM session when its channel is present.
                        LOCAL declines the server session and keeps the local catalog.
                        """);


        ENABLE_SOPHISTICATED_BACKPACK_COMPAT = settings.flag("integration.sophisticated_backpack", ENABLE_SOPHISTICATED_BACKPACK_COMPAT,
                null);
        ENABLE_PARCOOL_COMPAT = settings.flag("integration.parcool", ENABLE_PARCOOL_COMPAT,
                null);
    }
}
