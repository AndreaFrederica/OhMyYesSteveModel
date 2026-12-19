package com.elfmcys.ysm.qa;

import com.cleanroommc.modularui.api.event.ActionEvent;
import com.cleanroommc.modularui.api.navigation.NavigationAction;
import com.cleanroommc.modularui.widgets.textfield.TextFieldWidget;
import com.elfmcys.ysm.capability.PlayerAnimatableCapabilityProvider;
import com.elfmcys.ysm.client.gui.PlayerModelScreen;
import com.elfmcys.ysm.client.gui.ConfigScreen;
import com.elfmcys.ysm.client.gui.PlayerTextureScreen;
import com.elfmcys.ysm.config.ClientConfig;
import com.elfmcys.ysm.client.ui.pages.appearance.AppearanceLayout;
import com.elfmcys.ysm.client.ui.services.ModelPanelController;
import com.cleanroommc.modularui.screen.WorldTestPointer;
import com.cleanroommc.modularui.api.widget.IWidget;
import cc.sirrus.modernconfig.ui.widget.ContentButton;
import cc.sirrus.modernconfig.ui.widget.SettingsActions;
import com.elfmcys.ysm.client.gui.button.CatalogModelButton;
import com.elfmcys.ysm.client.gui.button.PackButton;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.service.ClientModelService;
import com.elfmcys.ysm.model.session.client.ClientModelSession;
import com.elfmcys.ysm.network.forge.ClientSessionRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.util.ScreenShotHelper;
import net.minecraft.world.GameType;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.relauncher.Side;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/** Only loaded by runWorldTest. Exercise the real integrated server, card click and renderer. */
@Mod(modid = "ysm_world_test", name = "OMYSM World Test", version = "1", dependencies = "required-after:ysm")
@Mod.EventBusSubscriber(modid = "ysm_world_test", value = Side.CLIENT)
public final class ModelWorldTest {
    private static int elapsed;
    private static int ticks;
    private static boolean launched;
    private static Hash256 initial;
    private static Hash256 expected, multiModel;
    private static String originalTexture, fifthTexture;

    private static boolean originalFlag;
    private static int initialScale;
    private static BufferedImage originalPreview, lastPreview;

    private static void scale(Minecraft mc, int scale) {
        mc.gameSettings.guiScale = scale;
        var size = new net.minecraft.client.gui.ScaledResolution(mc);
        mc.currentScreen.onResize(mc, size.getScaledWidth(), size.getScaledHeight());
    }

    private static java.util.stream.Stream<IWidget> widgets(IWidget root) {
        return java.util.stream.Stream.concat(java.util.stream.Stream.of(root),
                root.getChildren().stream().flatMap(ModelWorldTest::widgets));
    }

    private static void press(ConfigScreen config, IWidget widget) {
        var screen = config.getScreen();
        var a = widget.getArea();
        WorldTestPointer.move(screen, a.x() + a.w() / 2, a.y() + a.h() / 2);
        if (!screen.onMousePressed(0)) throw new AssertionError("Ignored settings click " + widget);
        if (Minecraft.getMinecraft().currentScreen == config) screen.onMouseRelease(0);
    }

    private static final class Panel extends PlayerModelScreen {
        void assertVisible(String id, boolean expected) {
            var node = getScreen().getDocument().getElementById(id);
            var widget = getScreen().getDocumentController().resolveWidget(node.getHandle());
            if (widget.isEnabled() != expected) throw new AssertionError("Visibility mismatch: " + id);
        }

        long modelCount() { return buttonList.stream().filter(CatalogModelButton.class::isInstance).count(); }

        void activate(String action) {
            var button = getScreen().getDocument().getElementById("tool-" + action);
            button.dispatchEvent(new ActionEvent(NavigationAction.ACTIVATE));
        }

        void search(String value) {
            var element = getScreen().getDocument().getElementById("search");
            var field = (TextFieldWidget) getScreen().getDocumentController().resolveWidget(element.getHandle());
            field.getStringValue().setStringValue(value);
            field.setText(value);
        }

        void click(int x, int y) {
            WorldTestPointer.move(getScreen(), x, y);
            if (!getScreen().onMousePressed(0)) throw new AssertionError("Card click ignored");
            getScreen().onMouseRelease(0);
        }

        void dragPreview(int button, int dx, int dy) {
            var screen = getScreen();
            var node = screen.getDocument().getElementById("player");
            var area = screen.getDocumentController().resolveWidget(node.getHandle()).getArea();
            int x = area.x() + area.w() / 2, y = area.y() + area.h() / 2;
            WorldTestPointer.move(screen, x, y);
            if (!screen.onMousePressed(button)) throw new AssertionError("Preview press ignored");
            WorldTestPointer.move(screen, x + dx, y + dy);
            if (button != 2 && !screen.onMouseDrag(button, 50)) throw new AssertionError("Preview drag ignored");
            if (!screen.onMouseRelease(button)) throw new AssertionError("Preview release ignored");
        }

        void enterPack() {
            var folder = buttonList.stream().filter(PackButton.class::isInstance).findFirst().orElseThrow();
            click(folder.x + 15, folder.y + 30);
        }

        CatalogModelButton onlyModel() {
            if (modelCount() != 1) throw new AssertionError("Expected one search result, got " + modelCount());
            return buttonList.stream().filter(CatalogModelButton.class::isInstance)
                    .map(CatalogModelButton.class::cast).findFirst().orElseThrow();
        }

        void hoverOnlyModel() {
            var card = onlyModel();
            WorldTestPointer.move(getScreen(), card.x + 20, card.y + 30);
        }

        void chooseOtherModel() {
            var card = buttonList.stream().filter(CatalogModelButton.class::isInstance)
                    .map(CatalogModelButton.class::cast).filter(c -> !c.modelHash().equals(initial))
                    .findFirst().orElseThrow();
            expected = card.modelHash();
            System.out.println("World test selecting " + expected + " " + card.getMessage());
            click(card.x + 20, card.y + 30);
        }
    }

    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent event) throws IOException {
        if (event.phase != TickEvent.Phase.END) return;
        var mc = Minecraft.getMinecraft();
        if (++elapsed > 1800) throw new AssertionError("World test timed out at " + mc.currentScreen);
        if (!launched) {
            if (!(mc.currentScreen instanceof GuiMainMenu)) return;
            if (!Loader.isModLoaded("ysm_runtime")) throw new AssertionError("V2 not loaded");
            // A background QA window must not suspend the integrated server during catalog sync.
            mc.gameSettings.pauseOnLostFocus = false;
            launched = true;
            mc.launchIntegratedServer("OMYSM_QA_FLAT", "OMYSM_QA_FLAT",
                    new WorldSettings(321L, GameType.CREATIVE, false, false, WorldType.FLAT));
            return;
        }
        if (mc.player == null || mc.world == null) return;
        if (ClientSessionRuntime.state().orElse(null) != ClientModelSession.State.ACTIVE) return;
        var player = Objects.requireNonNull(mc.player.getCapability(PlayerAnimatableCapabilityProvider.CAP, null));
        // ACTIVE means protocol negotiation finished, not that asynchronous materialization finished.
        if (ticks == 79) {
            var catalog = ClientModelService.instance().catalog();
            int count = catalog.catalog().byModelId().size();
            if (count < 27 || player.getModelHash() == null || player.getModelRenderTarget() == null) {
                if (elapsed % 40 == 0) System.out.println("Waiting for catalog: " + count + "/27; failures=" + catalog.failed().size()
                        + "; screen=" + mc.currentScreen + "; paused=" + mc.isGamePaused()
                        + "; published=" + ClientSessionRuntime.session().remoteSnapshot().orElseThrow().entries().size());
                return;
            }
        }
        if (ticks == 540 && ((Panel) mc.currentScreen).onlyModel().renderTarget() == null) return;
        switch (++ticks) {
            case 80 -> {
                initial = Objects.requireNonNull(player.getModelHash());
                mc.displayGuiScreen(new Panel());
                ((Panel) mc.currentScreen).getScreen().getContext().postRenderCallbacks.add(DepthProbe::run);
            }
            case 82 -> {
                if (!DepthProbe.passed) throw new AssertionError("Depth probe did not run");
                originalFlag = ClientConfig.DISABLE_SELF_MODEL;
                ((Panel) mc.currentScreen).activate("settings");
            }
            case 86, 93 -> {
                var config = (ConfigScreen) mc.currentScreen;
                var tabs = widgets(config.getScreen().getMainPanel())
                        .filter(cc.sirrus.modernconfig.ui.widget.SettingsTabs.class::isInstance).findFirst();
                if (tabs.isPresent()) {
                    var children = tabs.get().getChildren();
                    press(config, children.get(children.size() - (ticks == 86 ? 4 : 5)));
                }
            }
            case 91 -> {
                var config = (ConfigScreen) mc.currentScreen;
                if (widgets(config.getScreen().getMainPanel()).noneMatch(cc.sirrus.modernconfig.ui.widget.DecimalSlider.class::isInstance))
                    throw new AssertionError("Missing animation volume slider");
                screenshot(mc, "effects");
            }
            case 96, 108, 120 -> {
                var config = (ConfigScreen) mc.currentScreen;
                var root = config.getScreen().getMainPanel();
                if (ticks == 96) screenshot(mc, "settings");
                press(config, widgets(root).filter(ContentButton.class::isInstance).skip(1).findFirst().orElseThrow());
                boolean baseline = ticks == 120 ? !originalFlag : originalFlag;
                if (ClientConfig.DISABLE_SELF_MODEL != baseline) throw new AssertionError("Draft leaked");
                var actions = widgets(root).filter(SettingsActions.class::isInstance).findFirst().orElseThrow();
                press(config, actions.getChildren().get(ticks == 96 ? 0 : ticks == 108 ? 1 : 2));
                if (ClientConfig.DISABLE_SELF_MODEL != (ticks == 108 ? !originalFlag : originalFlag))
                    throw new AssertionError("Settings action failed: " + ticks);
            }
            case 102 -> ((Panel) mc.currentScreen).activate("settings");
            case 128 -> ((Panel) mc.currentScreen).search("misc/1_alex");
            case 134 -> {
                var panel = (Panel) mc.currentScreen;
                var cards = panel.modelCount();
                if (cards != 1) throw new AssertionError("Expected one search result: " + cards);
                panel.activate("back");
                panel.activate("auth");
                panel.activate("next");
            }
            case 174 -> {
                var panel = (Panel) mc.currentScreen;
                var counter = panel.getScreen().getDocument().getElementById("counter").getAttribute("text");
                if (!counter.startsWith("2 / ")) throw new AssertionError("Unexpected page: " + counter);
                screenshot(mc, "page-two");
                panel.activate("all");
            }
            case 195 -> {
                ((Panel) mc.currentScreen).assertVisible("tool-back", false);
                ((Panel) mc.currentScreen).assertVisible("tool-preview", false);
                screenshot(mc, "root");
                ((Panel) mc.currentScreen).enterPack();
            }
            case 255 -> {
                screenshot(mc, "pack");
                if (!initial.equals(player.getModelHash())) throw new AssertionError("Browsing changed the model");
                ((Panel) mc.currentScreen).chooseOtherModel();
            }
            case 350 -> {
                var panel = (Panel) mc.currentScreen;
                screenshot(mc, "selected");
                panel.activate("detail");
            }
            case 365 -> {
                var panel = (Panel) mc.currentScreen;
                if (panel.modelCount() != 0) throw new AssertionError("Cards under compact preview");
                panel.assertVisible("tool-preview", true);
                panel.assertVisible("tool-next", false);
                originalPreview = lastPreview = screenshot(mc, "compact-detail");
                panel.dragPreview(0, 90, -15);
            }
            case 373 -> {
                verifyGesture(mc, "compact-rotated");
                ((Panel) mc.currentScreen).dragPreview(1, 36, 5);
            }
            case 381 -> {
                verifyGesture(mc, "compact-panned");
                var panel = (Panel) mc.currentScreen;
                WorldTestPointer.move(panel.getScreen(), panel.width / 2, panel.height / 2);
                if (!panel.getScreen().onMouseScroll(com.cleanroommc.modularui.api.UpOrDown.UP, 1))
                    throw new AssertionError("Preview scroll ignored");
            }
            case 389 -> {
                verifyGesture(mc, "compact-dragged");
                ((Panel) mc.currentScreen).dragPreview(2, 0, 0);
            }
            case 397 -> {
                verifyGesture(mc, "compact-reset");
                double residual = changedFraction(originalPreview, lastPreview);
                if (residual > .05) throw new AssertionError("Preview did not reset: " + residual);
                originalPreview = lastPreview = null;
                ((Panel) mc.currentScreen).activate("detail");
            }
            case 407 -> {
                var panel = (Panel) mc.currentScreen;
                if (panel.modelCount() == 0) throw new AssertionError("Lost pack after preview");
                initialScale = mc.gameSettings.guiScale;
                scale(mc, 1);
            }
            case 455 -> {
                var appearance = (PlayerTextureScreen) mc.currentScreen;
                screenshot(mc, "appearance-wide");
                scale(mc, initialScale);
                appearanceAction(appearance, "tool-ground");
            }
            case 470 -> {
                var appearance = (PlayerTextureScreen) mc.currentScreen;
                screenshot(mc, "appearance");
                appearanceAction(appearance, "animation-0");
                if (!"tool active".equals(appearance.getScreen().getDocument().getElementById("animation-0").getAttribute("class")))
                    throw new AssertionError("Animation not selected");
                appearanceAction(appearance, "tool-next");
            }
            case 482 -> {
                var appearance = (PlayerTextureScreen) mc.currentScreen;
                if (!appearance.getScreen().getDocument().getElementById("motion-counter").getAttribute("text").startsWith("2 / "))
                    throw new AssertionError("Animation pagination ignored");
                screenshot(mc, "appearance-next");
                appearanceAction(appearance, "tool-prev");
                appearanceAction(appearance, "tool-stop");
                appearanceAction(appearance, "tool-reset");
                appearanceAction(appearance, "tool-back");
            }
            case 500 -> {
                var panel = (Panel) mc.currentScreen;
                panel.assertVisible("tool-detail", true);
                originalTexture = player.getTextureName();
                panel.search("wine_fox/04_kongfu");
            }
            case 515 -> {
                var panel = (Panel) mc.currentScreen;
                var card = panel.onlyModel();
                multiModel = card.modelHash();
                var entry = ClientModelService.instance().catalog().find(multiModel).orElseThrow();
                var textures = ModelPanelController.textures(entry);
                if (textures.size() != 6) throw new AssertionError("Not the six-texture fixture: " + textures);
                fifthTexture = textures.get(4);
                // Keep the QA pointer on the card through the normal hover dwell and async materialization.
                panel.getScreen().getContext().postRenderCallbacks.add(context -> {
                    if (ticks >= 515 && ticks <= 540) panel.hoverOnlyModel();
                });
            }
            case 541 -> {
                var panel = (Panel) mc.currentScreen;
                panel.hoverOnlyModel();
                if (!panel.getScreen().onMousePressed(1) || !(mc.currentScreen instanceof PlayerTextureScreen))
                    throw new AssertionError("Right click did not open the six-texture model");
            }
            case 570 -> {
                var appearance = (PlayerTextureScreen) mc.currentScreen;
                if (!expected.equals(player.getModelHash())) throw new AssertionError("Preview selected the model");
                checkTexturePage(appearance, 1);
                screenshot(mc, "appearance-textures-first");
                appearanceAction(appearance, "tool-next_texture");
            }
            case 595 -> {
                var appearance = (PlayerTextureScreen) mc.currentScreen;
                checkTexturePage(appearance, 2);
                screenshot(mc, "appearance-textures");
                var box = AppearanceLayout.fit(appearance.width, appearance.height).texture(0);
                var screen = appearance.getScreen();
                WorldTestPointer.move(screen, box.x() + box.w() / 2, box.y() + box.h() / 2);
                if (!screen.onMousePressed(0)) throw new AssertionError("Texture click ignored");
                screen.onMouseRelease(0);
            }
            case 655 -> {
                var target = player.getModelRenderTarget();
                if (target == null || !multiModel.equals(player.getModelHash()) || !multiModel.equals(target.modelHash())
                        || !fifthTexture.equals(player.getTextureName())) throw new AssertionError("Texture selection did not reach renderer: " + fifthTexture);
                System.out.println("Six-texture selection: " + multiModel + " / " + player.getTextureName());
                screenshot(mc, "appearance-textures-selected");
                appearanceAction((PlayerTextureScreen) mc.currentScreen, "tool-back");
            }
            case 675 -> ((Panel) mc.currentScreen).activate("detail");
            case 695 -> ((Panel) mc.currentScreen).activate("preview");
            case 710 -> {
                var appearance = (PlayerTextureScreen) mc.currentScreen;
                checkTexturePage(appearance, 2);
                appearanceAction(appearance, "tool-back");
                ModelPanelController.select(expected, originalTexture);
            }
            case 760 -> {
                if (player.getModelRenderTarget() == null || !originalTexture.equals(player.getTextureName()))
                    throw new AssertionError("Original texture not restored");
                mc.displayGuiScreen(null);
                mc.gameSettings.thirdPersonView = 2;
            }
            case 440, 790 -> {
                var target = player.getModelRenderTarget();
                if (!expected.equals(player.getModelHash()) || target == null || !expected.equals(target.modelHash())) {
                    throw new AssertionError("Expected " + expected + ", selected " + player.getModelHash()
                            + ", rendered " + (target == null ? null : target.modelHash()));
                }
                if (ticks == 440) {
                    var panel = (Panel) mc.currentScreen;
                    if (panel.modelCount() == 0 || !"false".equals(panel.getScreen().getDocument()
                            .getElementById("player").getAttribute("hidden")))
                        throw new AssertionError("Wide layout missing preview or cards");
                    panel.assertVisible("tool-detail", false);
                    panel.assertVisible("tool-preview", true);
                    screenshot(mc, "wide");
                    panel.activate("preview");
                } else {
                    screenshot(mc, "third-person");
                    mc.gameSettings.thirdPersonView = 0;
                    Files.writeString(Path.of("selection.ok"), initial + " -> " + expected);
                    mc.shutdown();
                }
            }
        }
    }

    private static void checkTexturePage(PlayerTextureScreen appearance, int page) {
        String counter = appearance.getScreen().getDocument().getElementById("texture-counter").getAttribute("text");
        if (!(page + " / 2").equals(counter)) throw new AssertionError("Unexpected texture page: " + counter);
    }

    private static void appearanceAction(PlayerTextureScreen appearance, String id) {
        var screen = appearance.getScreen();
        var node = screen.getDocument().getElementById(id);
        var area = screen.getDocumentController().resolveWidget(node.getHandle()).getArea();
        WorldTestPointer.move(screen, area.x() + area.w() / 2, area.y() + area.h() / 2);
        if (!screen.onMousePressed(0)) throw new AssertionError("Appearance click ignored: " + id);
        if (Minecraft.getMinecraft().currentScreen == appearance) screen.onMouseRelease(0);
    }

    private static void verifyGesture(Minecraft mc, String name) throws IOException {
        var next = screenshot(mc, name);
        double changed = changedFraction(lastPreview, next);
        System.out.println("Preview " + name + " changed fraction: " + changed);
        if (changed < .02) throw new AssertionError("Preview did not respond: " + name);
        lastPreview = next;
    }

    // Compare the central model area only, excluding controls, HUD and most of the world.
    private static double changedFraction(BufferedImage a, BufferedImage b) {
        int w = a.getWidth(), h = a.getHeight(), changed = 0, total = 0;
        for (int y = h / 4; y < h * 7 / 10; y++) {
            for (int x = w / 3; x < w * 3 / 4; x++) {
                int before = a.getRGB(x, y), after = b.getRGB(x, y);
                int delta = 0;
                for (int shift = 0; shift <= 16; shift += 8)
                    delta += Math.abs((before >> shift & 255) - (after >> shift & 255));
                if (delta > 60) changed++;
                total++;
            }
        }
        return (double) changed / total;
    }

    private static BufferedImage screenshot(Minecraft mc, String name) throws IOException {
        var image = ScreenShotHelper.createScreenshot(mc.displayWidth, mc.displayHeight, mc.getFramebuffer());
        if (!ImageIO.write(image, "png", Path.of(name + ".png").toFile())) throw new IOException("PNG unavailable");
        return image;
    }
}
