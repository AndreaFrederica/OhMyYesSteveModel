package com.elfmcys.ysm.client.animation;

import cc.sirrus.ysmlib.scene.SceneModelFeatures;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.item.*;
import net.minecraft.block.*;
import net.minecraft.util.EnumHandSide;
import net.minecraft.util.EnumHand;
import java.util.*;
import cc.sirrus.ysmlib.v2.HumanoidPoseQueries;

public final class GeneralItemContext {
    private GeneralItemContext() {}
    public static SceneModelFeatures.ItemContext of(EntityLivingBase entity, boolean left, boolean firstPerson) {
        boolean main = left == (entity.getPrimaryHand() == EnumHandSide.LEFT);
        var hand = main ? EnumHand.MAIN_HAND : EnumHand.OFF_HAND;
        var stack = entity.getHeldItem(hand);
        var item = stack.getItem();
        var categories = new HashSet<String>();
        if (!stack.isEmpty()) categories.add("item");
        String blockId = "";
        if (item instanceof ItemBlock blockItem) {
            categories.add("block");
            var block = blockItem.getBlock();
            blockId = Objects.toString(block.getRegistryName(), "");
            if (block instanceof BlockTorch) categories.add("torch");
            if (block instanceof BlockStairs) categories.add("stairs");
            if (block instanceof BlockSlab) categories.add("slab");
            if (block instanceof BlockFence) categories.add("fence");
            if (block instanceof BlockFenceGate) categories.add("fence_gate");
            if (block instanceof BlockWall) categories.add("wall");
            if (block instanceof BlockDoor) categories.add("door");
            if (block instanceof BlockTrapDoor) categories.add("trapdoor");
            if (block instanceof BlockBed) categories.add("bed");
            if (block instanceof BlockChest) categories.add("chest");
            if (block instanceof BlockShulkerBox) categories.add("shulker_box");
            if (block instanceof BlockFalling) categories.add("falling_block");
            if (block instanceof BlockBush) categories.add("plant");
            if (block instanceof BlockLeaves) categories.add("leaves");
            if (block instanceof BlockGlass) categories.add("glass");
            if (block instanceof BlockSign) categories.add("sign");
            if (block instanceof BlockSkull) categories.add("skull");
        }
        if (item instanceof ItemSword) categories.add("sword");
        if (item instanceof ItemTool) categories.add("tool");
        if (item instanceof ItemPickaxe) categories.add("pickaxe");
        if (item instanceof ItemAxe) categories.add("axe");
        if (item instanceof ItemSpade) categories.add("shovel");
        if (item instanceof ItemHoe) categories.add("hoe");
        if (item instanceof ItemBow) categories.add("bow");
        if (item instanceof ItemShield) categories.add("shield");
        if (item instanceof ItemFishingRod) categories.add("fishing_rod");
        if (item instanceof ItemFood) categories.add("food");
        if (stack.getItemUseAction() == EnumAction.DRINK) categories.add("drink");
        var state = entity.isHandActive() && entity.getActiveHand() == hand ? SceneModelFeatures.ItemState.USING :
                entity.isSwingInProgress && entity.swingingHand == hand ? SceneModelFeatures.ItemState.SWINGING :
                SceneModelFeatures.ItemState.IDLE;
        return new SceneModelFeatures.ItemContext(Objects.toString(item.getRegistryName(), "minecraft:air"),
                Set.of(), categories, left, main, firstPerson, state, stack.getItemUseAction().name(), blockId, Set.of());
    }

    /**
     * Adds the host-independent SPM humanoid pose input to a scene query map.
     *
     * <p>The SPM player deliberately receives a flat query map so the core never
     * depends on Forge's {@code EntityLivingBase}/{@code ItemStack} types.  Keep
     * all 1.12 hand and item classification here, next to the existing item
     * attachment classifier, instead of duplicating it in the renderer.</p>
     */
    public static void putProceduralQueries(EntityLivingBase entity, Map<String, Double> queries, float partialTicks) {
        boolean mainArmRight = entity.getPrimaryHand() != EnumHandSide.LEFT;
        int main = classify(entity.getHeldItemMainhand());
        int off = classify(entity.getHeldItemOffhand());
        int left = mainArmRight ? off : main;
        int right = mainArmRight ? main : off;
        queries.put(HumanoidPoseQueries.MAIN_ARM_RIGHT, mainArmRight ? 1d : 0d);
        queries.put(HumanoidPoseQueries.MAIN_ITEM, (double) main);
        queries.put(HumanoidPoseQueries.LEFT_ITEM, (double) left);
        queries.put(HumanoidPoseQueries.RIGHT_ITEM, (double) right);
        queries.put(HumanoidPoseQueries.LEFT_CHARGED, charged(entity, true) ? 1d : 0d);
        queries.put(HumanoidPoseQueries.RIGHT_CHARGED, charged(entity, false) ? 1d : 0d);

        EnumHand active = entity.isHandActive() ? entity.getActiveHand() : null;
        EnumHandSide useSide = active == null ? null : physicalSide(entity, active);
        queries.put(HumanoidPoseQueries.USE_HAND, sideCode(useSide));
        queries.put(HumanoidPoseQueries.USING_ITEM, entity.isHandActive() ? 1d : 0d);
        if (active != null) {
            ItemStack stack = entity.getHeldItem(active);
            int remaining = entity.getItemInUseCount();
            queries.put(HumanoidPoseQueries.USE_TICKS, (double) Math.max(0, stack.getMaxItemUseDuration() - remaining));
        } else {
            queries.put(HumanoidPoseQueries.USE_TICKS, 0d);
        }

        EnumHandSide swingSide = entity.isSwingInProgress ? physicalSide(entity, entity.swingingHand) : null;
        queries.put(HumanoidPoseQueries.SWING_HAND, sideCode(swingSide));
        queries.put(HumanoidPoseQueries.SWING_TICKS, (double) Math.max(0, entity.swingProgressInt));
        queries.put(HumanoidPoseQueries.SWING_PROGRESS, (double) entity.getSwingProgress(partialTicks));
    }

    private static double sideCode(EnumHandSide side) {
        return side == EnumHandSide.LEFT ? -1d : side == EnumHandSide.RIGHT ? 1d : 0d;
    }

    private static EnumHandSide physicalSide(EntityLivingBase entity, EnumHand hand) {
        boolean main = hand == EnumHand.MAIN_HAND;
        boolean left = main == (entity.getPrimaryHand() == EnumHandSide.LEFT);
        return left ? EnumHandSide.LEFT : EnumHandSide.RIGHT;
    }

    // Keep these numeric values in the same order as spm-core's HeldItemKind.
    private static int classify(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return HumanoidPoseQueries.ITEM_NONE;
        Item item = stack.getItem();
        // 1.12 has no vanilla crossbow/trident classes, but compatibility mods
        // commonly register their modern items under these stable paths.
        String id = item.getRegistryName() == null ? "" : item.getRegistryName().getPath().toLowerCase(Locale.ROOT);
        if (id.contains("crossbow")) return HumanoidPoseQueries.ITEM_CROSSBOW;
        if (id.contains("trident")) return HumanoidPoseQueries.ITEM_TRIDENT;
        if (id.contains("spear")) return HumanoidPoseQueries.ITEM_SPEAR;
        if (id.contains("lance")) return HumanoidPoseQueries.ITEM_LANCE;
        if (id.contains("mace")) return HumanoidPoseQueries.ITEM_MACE;
        if (item instanceof ItemBow) return HumanoidPoseQueries.ITEM_BOW;
        if (item instanceof ItemShield) return HumanoidPoseQueries.ITEM_SHIELD;
        if (item instanceof ItemSword) return HumanoidPoseQueries.ITEM_SWORD;
        if (item instanceof ItemPickaxe) return HumanoidPoseQueries.ITEM_PICKAXE;
        if (item instanceof ItemAxe) return HumanoidPoseQueries.ITEM_AXE;
        if (item instanceof ItemSpade) return HumanoidPoseQueries.ITEM_SHOVEL;
        if (item instanceof ItemHoe) return HumanoidPoseQueries.ITEM_HOE;
        return HumanoidPoseQueries.ITEM_OTHER;
    }

    private static boolean charged(EntityLivingBase entity, boolean left) {
        EnumHand hand = left == (entity.getPrimaryHand() == EnumHandSide.LEFT)
                ? EnumHand.MAIN_HAND : EnumHand.OFF_HAND;
        ItemStack stack = entity.getHeldItem(hand);
        return classify(stack) == HumanoidPoseQueries.ITEM_CROSSBOW && stack.hasTagCompound()
                && stack.getTagCompound().getBoolean("Charged");
    }
}
