package com.elfmcys.ysm.client.gui;

import com.cleanroommc.modularui.api.IMuiScreen;
import com.cleanroommc.modularui.api.UpOrDown;
import com.cleanroommc.modularui.api.event.InputModifiers;
import com.cleanroommc.modularui.drawable.Rectangle;
import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.cleanroommc.modularui.screen.UISettings;
import com.cleanroommc.modularui.widget.sizer.Area;
import com.elfmcys.ysm.client.animation.AnimationRegister;
import com.elfmcys.ysm.client.gui.button.CatalogTextureButton;
import com.elfmcys.ysm.client.gui.button.UiIcon;
import com.elfmcys.ysm.client.ui.pages.appearance.AppearanceLayout;
import com.elfmcys.ysm.client.ui.pages.appearance.AppearancePage;
import com.elfmcys.ysm.client.ui.pages.appearance.AppearancePage.Action;
import com.elfmcys.ysm.client.ui.pages.catalog.PreviewCamera;
import com.elfmcys.ysm.client.ui.services.ModelPanelController;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.resource.client.ModelRenderTarget;
import com.elfmcys.ysm.model.domain.ModelFileIdentity;
import com.elfmcys.ysm.network.forge.ClientSessionRuntime;
import com.elfmcys.ysm.util.GuiRenderUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.resources.I18n;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

public class PlayerTextureScreen extends Screen implements IMuiScreen {
    private static final String ANIMATION_ANNOTATIONS = "——";
    private final java.util.Map<String, String> sceneLabels = new java.util.LinkedHashMap<>();
    private static final Action[] TOOLS = Action.values();
    private final CustomGuiPlayerEntity[] texturePreviews = new CustomGuiPlayerEntity[4];
    protected final CustomGuiPlayerEntity previewEntity = new CustomGuiPlayerEntity();
    private final String displayName;
    protected final Hash256 modelHash;
    protected final String modelPath;
    private final ModelFileIdentity identity;
    private final ModelFileIdentity publication;
    private final PlayerModelScreen parent;
    private final List<String> textures;
    private final List<String> animations;
    private final List<CatalogTextureButton> textureButtons = new ArrayList<>();
    private final PreviewCamera camera = new PreviewCamera();
    private final AppearanceScreen screen = new AppearanceScreen();
    private AppearanceLayout layout;
    private String selectedTexture;
    private String animation = AnimationRegister.IDLE;
    private int texturePage, animationPage;
    private boolean showGround = true;

    public PlayerTextureScreen(PlayerModelScreen parent, Hash256 modelHash, ModelRenderTarget model) {
        super();
        for (int i = 0; i < texturePreviews.length; i++) {
            texturePreviews[i] = new CustomGuiPlayerEntity();
        }
        this.parent = parent;
        this.modelHash = modelHash;
        this.identity = model.identity();
        this.publication = ClientSessionRuntime.publicationIdentity(identity);
        var entry = ModelPanelController.accessibleEntry(modelHash);
        if (entry == null || !identity.equals(entry.displayRepresentation().identity()))
            throw new IllegalArgumentException("Inactive model: " + modelHash);
        this.modelPath = entry.displayPath();
        this.displayName = model.getDisplayName(modelPath);
        this.textures = ModelPanelController.textures(entry);
        var mesh = model.generalMeshResources();
        var spm = model.spmResources();
        this.selectedTexture = model.playerVariant();
        var player = Minecraft.getMinecraft().player;
        var active = player == null ? null : player.getCapability(com.elfmcys.ysm.capability.PlayerAnimatableCapabilityProvider.CAP, null);
        if (active != null && modelHash.equals(active.getModelHash()) && active.getModelRenderTarget() != null
                && identity.equals(active.getModelRenderTarget().identity())
                && textures.contains(active.getTextureName())) {
            selectedTexture = active.getTextureName();
        }
        texturePage = Math.max(0, textures.indexOf(selectedTexture)) / 4;
        if (mesh != null) {
            for (var clip : mesh.animations()) {
                sceneLabels.put(com.elfmcys.ysm.model.domain.SceneActionId.of(clip, true),
                        clip.name().isBlank() ? clip.sourcePath() : clip.name());
            }
        }
        this.animations = spm != null ? new ArrayList<>() : mesh == null ? new ArrayList<>(model.playerResources().animations().keySet())
                : new ArrayList<>(sceneLabels.keySet());
        this.animations.removeIf(name -> name.startsWith(ANIMATION_ANNOTATIONS));
        this.animations.sort(java.util.Comparator.comparing(id -> sceneLabels.getOrDefault(id, id)));
        if (spm != null) loadVariantAnimations(entry.displayRepresentation().view());
        else previewEntity.getPreviewInfo().setPreview(AnimationRegister.IDLE);
        previewEntity.updateModelAndTexture(modelHash, selectedTexture);
        screen.getContext().setSettings(new UISettings());
        screen.construct(this);
    }

    @Override public @NotNull ModularScreen getScreen() { return screen; }
    @Override public void drawWorldBackground(int tint) { handleDrawBackground(tint, super::drawWorldBackground); }
    @Override public boolean doesGuiPauseGame() { return false; }

    private final class AppearanceScreen extends ModularScreen {
        private AppearancePage page;

        AppearanceScreen() {
            super("ysm", new ModularPanel("omysm_appearance").full()
                    .background(new Rectangle().color(0x8814181E))
                    .hoverBackground(new Rectangle().color(0x8814181E)));
        }

        @Override public void onOpen() {
            if (getDocument().getElementById("appearance") == null) {
                page = new AppearancePage(getDocument(), key -> I18n.format(key),
                        PlayerTextureScreen.this::dispatch, PlayerTextureScreen.this::play);
                UfPanelHost.install(this, AppearancePage.template(), AppearancePage.components(),
                        "pages/appearance/style.css");
            }
            page.layout(layout);
        }

        @Override public void onResize(int width, int height) {
            int first = layout == null ? 0 : animationPage * layout.rows();
            layout = AppearanceLayout.fit(width, height);
            animationPage = first / layout.rows();
            camera.reset();
            if (page != null && getDocument().getElementById("appearance") != null) page.layout(layout);
            super.onResize(width, height);
            rebuildTextures();
            refresh();
        }

        private Area area(String id) {
            return UfPanelHost.area(this, id);
        }

        @Override public void drawScreen() {
            super.drawScreen();
            GlStateManager.disableLighting();
            GlStateManager.color(1, 1, 1, 1);
            var context = getContext();
            var scene = layout.scene();
            ModelViewport.preview(scene, camera, previewEntity, context.getPartialTicks(), showGround);
            GuiRenderUtil.drawScrollingString(mc.fontRenderer, displayName, scene.x() + 2, 6,
                    scene.x() + scene.w() - 74, 28, 0xFFF0F0F0, true);
            int mx = context.getAbsMouseX(), my = context.getAbsMouseY();
            for (var action : TOOLS) {
                var icon = switch (action) {
                    case PREV, PREVIOUS_TEXTURE -> UiIcon.LEFT;
                    case NEXT, NEXT_TEXTURE -> UiIcon.RIGHT;
                    default -> UiIcon.valueOf(action.name());
                };
                UfPanelHost.drawToolIcon(this, mc, action.key(), icon, false, mx, my);
            }
        }

        @Override public void drawForeground() {
            super.drawForeground();
            int mx = getContext().getAbsMouseX(), my = getContext().getAbsMouseY();
            for (var action : TOOLS) {
                if (UfPanelHost.hoveredTool(this, action.key(), mx, my)) {
                    drawHoveringText(List.of(I18n.format(action.label())), mx, my);
                    return;
                }
            }
            for (int i = 0; i < layout.rows(); i++) {
                int index = animationPage * layout.rows() + i;
                if (index >= animations.size()) break;
                var a = area("animation-" + i);
                if (!isMouseWithin(mx, my, a.x(), a.y(), a.w(), a.h())) continue;
                String name = animations.get(index), key = animationKey(name) + ".desc";
                var lines = new ArrayList<String>();
                if (I18n.hasKey(animationKey(name))) lines.add(I18n.format(animationKey(name)));
                if (I18n.hasKey(key)) lines.add("§6" + I18n.format(key));
                lines.add("§7" + I18n.format("gui.yes_steve_model.texture.button.animation_name", name));
                drawHoveringText(lines, mx, my);
                return;
            }
        }

        @Override public boolean onMousePressed(int button, InputModifiers modifiers) {
            int mx = getContext().getAbsMouseX(), my = getContext().getAbsMouseY();
            if (camera.press(button, mx, my, layout.scene())) return true;
            if (button == 0) for (var card : textureButtons) {
                if (card.mousePressed(mc, mx, my)) {
                    card.playPressSound(mc.getSoundHandler());
                    card.onPress();
                    return true;
                }
            }
            return super.onMousePressed(button, modifiers);
        }

        @Override public boolean onMouseDrag(int button, long elapsed, InputModifiers modifiers) {
            return camera.drag(button, getContext().getAbsMouseX(), getContext().getAbsMouseY(), layout.scene())
                    || super.onMouseDrag(button, elapsed, modifiers);
        }

        @Override public boolean onMouseRelease(int button, InputModifiers modifiers) {
            return camera.release(button) || super.onMouseRelease(button, modifiers);
        }

        @Override public boolean onMouseScroll(UpOrDown direction, int amount, InputModifiers modifiers) {
            int mx = getContext().getAbsMouseX(), my = getContext().getAbsMouseY();
            if (layout.scene().contains(mx, my)) camera.scroll(direction.modifier);
            else if (layout.motions().contains(mx, my)) dispatch(direction.isUp() ? Action.PREV : Action.NEXT);
            else if (layout.textures().contains(mx, my)) dispatch(direction.isUp() ? Action.PREVIOUS_TEXTURE : Action.NEXT_TEXTURE);
            else return super.onMouseScroll(direction, amount, modifiers);
            return true;
        }
    }

    private static String animationKey(String name) {
        return "gui.yes_steve_model.texture.button." + name.replace(':', '.');
    }

    private int lastAnimationPage() { return Math.max(0, (animations.size() - 1) / layout.rows()); }
    private int lastTexturePage() { return Math.max(0, (textures.size() - 1) / texturePreviews.length); }

    private void refresh() {
        int first = animationPage * layout.rows();
        var names = animations.subList(first, Math.min(first + layout.rows(), animations.size()));
        var labels = names.stream().map(name -> {
            var key = animationKey(name);
            String label = sceneLabels.getOrDefault(name, I18n.hasKey(key) ? I18n.format(key) : name);
            int limit = layout.motions().w() - 16;
            if (mc.fontRenderer.getStringWidth(label) <= limit) return label;
            return mc.fontRenderer.trimStringToWidth(label, limit - mc.fontRenderer.getStringWidth("...")) + "...";
        }).toList();
        screen.page.refresh(labels, names.indexOf(animation), showGround,
                (animationPage + 1) + " / " + (lastAnimationPage() + 1),
                (texturePage + 1) + " / " + (lastTexturePage() + 1));
    }

    private boolean currentAppearance() {
        return publication.equals(ClientSessionRuntime.publicationIdentity(identity))
                && ModelPanelController.accessible(identity);
    }

    @Override public void updateScreen() {
        if (mc.currentScreen != this) return;
        if (mc.player == null || mc.world == null) mc.displayGuiScreen(null);
        else if (!currentAppearance()) mc.displayGuiScreen(parent);
    }

    private void play(int slot) {
        if (!currentAppearance()) return;
        int index = animationPage * layout.rows() + slot;
        if (slot < 0 || slot >= layout.rows() || index >= animations.size()) return;
        animation = animations.get(index);
        if (!sceneLabels.isEmpty()) previewEntity.sceneClip(animation);
        else previewEntity.getPreviewInfo().playPreview(animation);
        refresh();
    }

    private void dispatch(Action action) {
        switch (action) {
            case BACK -> { mc.displayGuiScreen(parent); return; }
            case GROUND -> showGround = !showGround;
            case RESET -> camera.reset();
            case STOP -> {
                animation = AnimationRegister.IDLE;
                if (!sceneLabels.isEmpty()) previewEntity.sceneClip("");
                else previewEntity.getPreviewInfo().setPreview(animation);
            }
            case PREV, NEXT -> animationPage = Math.clamp(animationPage + (action == Action.NEXT ? 1 : -1), 0, lastAnimationPage());
            case PREVIOUS_TEXTURE, NEXT_TEXTURE -> {
                int next = Math.clamp(texturePage + (action == Action.NEXT_TEXTURE ? 1 : -1), 0, lastTexturePage());
                if (next == texturePage) return;
                texturePage = next;
                rebuildTextures();
            }
        }
        refresh();
    }

    private void rebuildTextures() {
        closeTextures();
        for (int slot = 0; slot < texturePreviews.length; slot++) {
            int index = texturePage * texturePreviews.length + slot;
            if (index >= textures.size()) break;
            var card = new CatalogTextureButton(layout.texture(slot), modelHash, modelPath, textures.get(index),
                    texturePreviews[slot], this::selectTexture);
            card.selected(selectedTexture);
            textureButtons.add(card);
            addButton(card);
        }
    }

    private void loadVariantAnimations(com.elfmcys.ysm.format.schema.model.ModelFileView view) {
        var clips = view.getPlayer().variantClips(selectedTexture);
        animations.clear();
        clips.stream().filter(id -> !id.startsWith(ANIMATION_ANNOTATIONS)).sorted().forEach(animations::add);
        animationPage = 0;
        animation = PreviewAnimationInfo.defaultClip(
                view.getManifest().info().settings().previewAnimation().orElse(""), clips);
        previewEntity.getPreviewInfo().setPreview(animation);
    }

    protected void selectTexture(Hash256 hash, String path, String texture, @Nullable ModelRenderTarget renderTarget) {
        if (!publication.equals(ClientSessionRuntime.publicationIdentity(identity))) return;
        var entry = ModelPanelController.accessibleEntry(hash);
        if (entry == null || !identity.equals(entry.displayRepresentation().identity())
                || renderTarget != null && !identity.equals(renderTarget.identity())
                || !entry.displayRepresentation().view().playerVariants().contains(texture)) return;
        selectedTexture = texture;
        var view = entry.displayRepresentation().view();
        if (view.schema() == com.elfmcys.ysm.format.schema.model.ModelSchema.SPM_SOURCE) {
            loadVariantAnimations(view);
            refresh();
        }
        textureButtons.forEach(card -> card.selected(texture));
        previewEntity.updateModelAndTexture(hash, texture);
        ModelPanelController.select(hash, texture);
    }

    private void closeTextures() {
        buttonList.removeAll(textureButtons);
        textureButtons.forEach(CatalogTextureButton::close);
        textureButtons.clear();
    }

    @Override public void onGuiClosed() {
        closeTextures();
        previewEntity.reset();
        super.onGuiClosed();
    }
}
