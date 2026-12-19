package com.elfmcys.ysm.client.renderer;

import cc.sirrus.ysmlib.scene.SceneModelFeatures;
import cc.sirrus.ysmlib.v2.ModelPlayer;
import net.minecraft.item.ItemStack;
import cc.sirrus.ysmlib.scene.SceneModelProfile;
import com.elfmcys.ysm.client.animation.GeneralItemContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.block.model.ItemCameraTransforms.TransformType;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.EnumHandSide;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;

import java.util.ArrayList;

final class SceneHeldItems {
    private SceneHeldItems() {}

    static int render(EntityLivingBase entity, GeneralMeshInstance scene, Matrix4f base, boolean first) {
        var profile = scene.profile();
        var held = profile.heldItems();
        if (!held.enabled()) return 0;
        if (first && held.firstPerson() == SceneModelProfile.FirstPersonItems.HIDDEN) return 3;
        if (first && held.firstPerson() != SceneModelProfile.FirstPersonItems.MODEL) return 0;
        int mask = 0;
        for (boolean left : new boolean[]{true, false}) {
            var item = heldItem(entity, left);
            try {
                var context = GeneralItemContext.of(entity, left, first);
                var attachment = profile.features().attachment(profile, context);
                var parts = new ArrayList<SceneModelFeatures.ItemPart>();
                parts.add(new SceneModelFeatures.ItemPart(attachment.socket(), attachment.display(), attachment.renderer()));
                parts.addAll(attachment.parts());
                for (var part : parts) {
                    var socket = scene.handSocket(part.socket());
                    if (socket.isEmpty()) continue;
                    if (!item.isEmpty() && part.display() != SceneModelFeatures.Display.NONE) {
                        var matrix = new Matrix4f(base).mul(new Matrix4f().set(socket.get().copy()));
                        draw(entity, item, matrix, display(part.display(), first, left), left);
                    }
                    mask |= left ? 1 : 2;
                }
            } catch (RuntimeException error) {
                scene.itemFailure(error);
            }
        }
        return mask;
    }

    static int render(EntityLivingBase entity, ModelPlayer player, long frame, Matrix4f base, boolean first) {
        int mask = 0;
        for (int bit = 1; bit <= 2; bit <<= 1) {
            boolean left = bit == 1;
            var item = heldItem(entity, left);
            if (item.isEmpty()) continue;
            try {
                var socket = player.handTransform(frame, left);
                if (socket.isEmpty()) continue;
                // Same grip correction as CustomPlayerItemInHandLayer, after the authored locator.
                var matrix = new Matrix4f(base).mul(new Matrix4f().set(socket.get()))
                        .translate(0, -.0625f, -.1f).rotateX((float) (-Math.PI / 2));
                draw(entity, item, matrix, display(SceneModelFeatures.Display.INHERIT, first, left), left);
                mask |= bit;
            } catch (RuntimeException failure) {
                com.elfmcys.ysm.YesSteveModel.LOGGER.debug("SPM held item submission failed", failure);
            }
        }
        return mask;
    }

    private static ItemStack heldItem(EntityLivingBase entity, boolean left) {
        return left == (entity.getPrimaryHand() == EnumHandSide.LEFT) ? entity.getHeldItemMainhand() : entity.getHeldItemOffhand();
    }

    private static void draw(EntityLivingBase entity, ItemStack item, Matrix4f matrix, TransformType display, boolean left) {
        GlStateManager.pushMatrix();
        try (var stack = MemoryStack.stackPush()) {
            GL11.glLoadMatrix(matrix.get(stack.mallocFloat(16)));
            Minecraft.getMinecraft().getItemRenderer().renderItemSide(entity, item, display, left);
        } finally {
            GlStateManager.popMatrix();
        }
    }

    private static TransformType display(SceneModelFeatures.Display display, boolean first, boolean left) {
        if (display == SceneModelFeatures.Display.FIXED) return TransformType.FIXED;
        if (display == SceneModelFeatures.Display.FIRST_PERSON || display == SceneModelFeatures.Display.INHERIT && first) {
            return left ? TransformType.FIRST_PERSON_LEFT_HAND : TransformType.FIRST_PERSON_RIGHT_HAND;
        }
        return left ? TransformType.THIRD_PERSON_LEFT_HAND : TransformType.THIRD_PERSON_RIGHT_HAND;
    }
}
