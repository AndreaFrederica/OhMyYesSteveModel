package com.elfmcys.ysm.client.ui.pages.settings;

import cc.sirrus.modernconfig.schema.ConfigSchema;
import com.elfmcys.ysm.config.LoadingStateScreenConfig.Position;

/** ModernConfig owns the shared NFR-style layout, drafts, controls and save actions. */
public final class SettingsPage {
    private SettingsPage() {}

    private static final String LABEL = "gui.yes_steve_model.config.";
    public static final ConfigSchema SCHEMA = build();

    private static ConfigSchema build() {
        var schema = ConfigSchema.builder("ysm", "omysm.settings.title");
        var models = schema.category("models", "omysm.settings.models");
        flag(models, "general", "disclaimer_show", true);
        flag(models, "general", "disable_self_model");
        flag(models, "general", "disable_other_model");
        flag(models, "general", "disable_self_hands");
        flag(models, "general", "disable_projectile_model");
        flag(models, "general", "disable_vehicle_model");
        flag(models, "general", "show_model_id_first");
        models.endCategory();
        var effects = schema.category("effects", "omysm.settings.effects");
        flag(effects, "general", "disable_external_first_person_anim");
        flag(effects, "general", "use_compatibility_renderer");
        flag(effects, "general", "print_animation_roulette_msg");
        flag(effects, "loading_state_screen", "disable_loading_state_screen");
        effects.enumOption("loading_state_screen.loading_state_position", Position.class, Position.TOP_CENTER,
                "", LABEL + "loading_state_position", false);
        effects.doubleOption("general.sound_volume", 100, 0, 100, "", LABEL + "sound_volume", false);
        effects.doubleOption("general.cpm_remake_arm_angle", 15, -45, 45, "", LABEL + "cpm_remake_arm_angle", false);
        effects.doubleOption("general.cpm_legacy_arm_angle", 0, -45, 45, "", LABEL + "cpm_legacy_arm_angle", false);
        effects.endCategory();

        var screen = schema.category("screen", "omysm.settings.screen");
        flag(screen, "extra_player_render", "disable_player_render");
        screen.intOption("extra_player_render.player_pos_x", 10, 0, Integer.MAX_VALUE,
                "", LABEL + "player_pos_x", false);
        screen.intOption("extra_player_render.player_pos_y", 10, 0, Integer.MAX_VALUE,
                "", LABEL + "player_pos_y", false);
        screen.doubleOption("extra_player_render.player_scale", 40, 8, 360,
                "", LABEL + "player_scale", false);
        screen.doubleOption("extra_player_render.player_yaw_offset", 5,
                -360, 360, "", LABEL + "player_yaw_offset", false);
        screen.endCategory();

        var integration = schema.category("integration", "omysm.settings.integration");
        flag(integration, "integration", "sophisticated_backpack", true);
        flag(integration, "integration", "parcool", true);
        integration.endCategory();

        var network = schema.category("network", "omysm.settings.network");
        network.enumOption("network.session_mode", com.elfmcys.ysm.network.session.SessionMode.class,
                com.elfmcys.ysm.network.session.SessionMode.AUTO, "", LABEL + "session_mode", false);
        network.endCategory();
        return schema.build();
    }

    private static void flag(ConfigSchema.CategoryBuilder group, String section, String key) {
        flag(group, section, key, false);
    }

    private static void flag(ConfigSchema.CategoryBuilder group, String section, String key, boolean defaultValue) {
        group.boolOption(section + "." + key, defaultValue, "", LABEL + key, false);
    }
}
