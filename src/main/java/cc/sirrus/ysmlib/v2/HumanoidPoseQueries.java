package cc.sirrus.ysmlib.v2;

import dev.spm.core.scene.procedural.HeldItemKind;

/**
 * Stable host boundary for the flat humanoid input consumed by V2.
 *
 * <p>The host must not expose Forge or Minecraft classes to the library.  These
 * keys and ordinal values are therefore the only wire-like part of the adapter;
 * the values are decoded immediately into spm-core's procedural input.</p>
 */
public final class HumanoidPoseQueries {
    private HumanoidPoseQueries() {}


    public static final String MAIN_ARM_RIGHT = "spm_main_arm_right";
    public static final String MAIN_ITEM = "spm_main_item";
    public static final String LEFT_ITEM = "spm_left_item";
    public static final String RIGHT_ITEM = "spm_right_item";
    public static final String LEFT_CHARGED = "spm_left_charged";
    public static final String RIGHT_CHARGED = "spm_right_charged";
    public static final String USE_HAND = "spm_use_hand";
    public static final String USING_ITEM = "spm_using_item";
    public static final String USE_TICKS = "spm_use_ticks";
    public static final String SWING_HAND = "spm_swing_hand";
    public static final String SWING_TICKS = "spm_swing_ticks";
    public static final String SWING_PROGRESS = "spm_swing_progress";

    // Must match spm-core HeldItemKind. Keep the mapping in one public adapter boundary.
    public static final int ITEM_NONE = 0;
    public static final int ITEM_BOW = 1;
    public static final int ITEM_CROSSBOW = 2;
    public static final int ITEM_SHIELD = 3;
    public static final int ITEM_SPEAR = 4;
    public static final int ITEM_TRIDENT = 5;
    public static final int ITEM_LANCE = 6;
    public static final int ITEM_SWORD = 7;
    public static final int ITEM_PICKAXE = 8;
    public static final int ITEM_AXE = 9;
    public static final int ITEM_SHOVEL = 10;
    public static final int ITEM_HOE = 11;
    public static final int ITEM_MACE = 12;
    public static final int ITEM_OTHER = 13;

    static {
        // The Forge 1.12 adapter cannot expose shaded spm-core types directly,
        // so fail fast if the core taxonomy ever changes its ordinal contract.
        if (HeldItemKind.NONE.ordinal() != ITEM_NONE
                || HeldItemKind.BOW.ordinal() != ITEM_BOW
                || HeldItemKind.CROSSBOW.ordinal() != ITEM_CROSSBOW
                || HeldItemKind.SHIELD.ordinal() != ITEM_SHIELD
                || HeldItemKind.SPEAR.ordinal() != ITEM_SPEAR
                || HeldItemKind.TRIDENT.ordinal() != ITEM_TRIDENT
                || HeldItemKind.LANCE.ordinal() != ITEM_LANCE
                || HeldItemKind.SWORD.ordinal() != ITEM_SWORD
                || HeldItemKind.PICKAXE.ordinal() != ITEM_PICKAXE
                || HeldItemKind.AXE.ordinal() != ITEM_AXE
                || HeldItemKind.SHOVEL.ordinal() != ITEM_SHOVEL
                || HeldItemKind.HOE.ordinal() != ITEM_HOE
                || HeldItemKind.MACE.ordinal() != ITEM_MACE
                || HeldItemKind.OTHER.ordinal() != ITEM_OTHER) {
            throw new ExceptionInInitializerError("spm-core HeldItemKind ordinal contract changed");
        }
    }
}
