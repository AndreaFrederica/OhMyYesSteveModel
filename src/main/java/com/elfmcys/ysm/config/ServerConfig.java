package com.elfmcys.ysm.config;


public class ServerConfig {
    public static String DEFAULT_MODEL_PATH = "default";
    public static String DEFAULT_MODEL_TEXTURE = "default";
    public static boolean CAN_SWITCH_MODEL = true;
    // 禁止在玩家客户端 GUI 界面显示的模型相对路径
    public static String[] CLIENT_NOT_DISPLAY_MODEL_PATHS = {};
    // server_scheduler
    public static int THREAD_COUNT = 0;
    public static int BANDWIDTH_LIMIT = 5;
    public static int DISPATCH_SOFT_LIMIT = 24;
    public static int DISPATCH_HARD_LIMIT = 48;
    public static boolean RESTRICTED_AUTH = false;
    public static boolean LOW_BANDWIDTH_USAGE = false;

    static void build(SettingsStore settings) {
        DEFAULT_MODEL_PATH = settings.text("general.default_model_path", DEFAULT_MODEL_PATH,
                "The relative path of the default model when a player first enters the game");

        DEFAULT_MODEL_TEXTURE = settings.text("general.default_model_texture", DEFAULT_MODEL_TEXTURE,
                "The default model texture when a player first enters the game");

        CAN_SWITCH_MODEL = settings.flag("general.can_switch_model", CAN_SWITCH_MODEL,
                "Whether or not players are allowed to switch models");

        CLIENT_NOT_DISPLAY_MODEL_PATHS = settings.strings("general.client_not_display_model_paths", CLIENT_NOT_DISPLAY_MODEL_PATHS,
                """
                        Relative model paths that are not displayed on the client model selection screen
                        Example: ["model.mxc", "pack/private/legacy.ysm"]
                        """);

        THREAD_COUNT = settings.integer("server_scheduler.thread_count", THREAD_COUNT,
                "Concurrent level for processing models. Value 0 means AUTO.", 0, Math.max(2, Runtime.getRuntime().availableProcessors() - 1));

        BANDWIDTH_LIMIT = settings.integer("server_scheduler.bandwidth_limit", BANDWIDTH_LIMIT,
                "Global model distribution limit in Mbps. 0 means unlimited.", 0, 999);

        DISPATCH_SOFT_LIMIT = settings.integer("server_scheduler.dispatch_soft_limit", DISPATCH_SOFT_LIMIT,
                "Per-player queue size that enables one-fragment round-robin visits.", 1, 255);

        DISPATCH_HARD_LIMIT = settings.integer("server_scheduler.dispatch_hard_limit", DISPATCH_HARD_LIMIT,
                "Atomic per-player logical-packet admission cap.", 2, 256);

        RESTRICTED_AUTH = settings.flag("server_scheduler.restricted_auth", RESTRICTED_AUTH,
                "Restrict unauthorized auth-model icon and chunk downloads.");

        LOW_BANDWIDTH_USAGE = settings.flag("server_scheduler.low_bandwidth_usage", LOW_BANDWIDTH_USAGE,
                """
                        Suppress network synchronization of partial features to reduce bandwidth usage
                        Only effective when there are tons of players
                        """);

    }
}
