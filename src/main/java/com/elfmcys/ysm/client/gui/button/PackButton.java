package com.elfmcys.ysm.client.gui.button;

import com.elfmcys.ysm.YesSteveModel;
import com.elfmcys.ysm.model.resource.client.asset.ClientAssetBatch;
import com.elfmcys.ysm.model.service.ClientModelService;
import com.elfmcys.ysm.client.texture.CustomTexture;
import com.elfmcys.ysm.client.texture.CustomTextureManager;
import com.elfmcys.ysm.client.texture.TextureHolder;
import com.elfmcys.ysm.model.domain.ModelPackDescriptor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.util.ResourceLocation;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

public class PackButton extends CatalogCardButton implements AutoCloseable {
    private final static ResourceLocation ICON = new ResourceLocation(YesSteveModel.MOD_ID, "texture/default_pack_icon.png");

    private final String description;
    private @Nullable CustomTexture texture;
    private TextureHolder icon;
    private boolean closed;

    public PackButton(int x, int y, int width, int height, ModelPackDescriptor.LocalizedText labels,
                      @Nullable ModelPackDescriptor descriptor, ClientAssetBatch assets, Consumer<Button> onPress) {
        super(x, y, width, height, labels.name(), onPress);
        this.description = labels.description();
        if (descriptor != null && descriptor.coverHash() != null) {
            assets.packCover(descriptor)
                    .whenComplete((source, error) -> Minecraft.getMinecraft().addScheduledTask(() -> {
                        if (closed) {
                            return;
                        }
                        if (source != null) {
                            texture = ClientModelService.instance().createTexture(source);
                            icon = CustomTextureManager.register(texture, 10 * 20);
                        } else if (!isCancellation(error)) {
                            if (error == null) {
                                YesSteveModel.LOGGER.debug(
                                        "Failed to load model pack cover {}: unknown error",
                                        descriptor.hierarchy());
                            } else {
                                YesSteveModel.LOGGER.debug("Failed to load model pack cover {}",
                                        descriptor.hierarchy(), unwrap(error));
                            }
                        }
                    }));
        }
    }

    @Override
    public void renderWidget(Minecraft mc, int mouseX, int mouseY, float frameDeltaTime) {
        drawRect(x, y, x + width, y + height, isMouseOver() ? 0xD0484848 : 0xB0383838);
        GlStateManager.color(1, 1, 1, 1);
        GlStateManager.enableBlend();
        mc.getTextureManager().bindTexture(icon == null ? ICON : icon.id());
        drawModalRectWithCustomSizedTexture(x, y, 0, 0, width, height, width, height);
        GlStateManager.disableBlend();
        finishCard(mc, false, false);
    }

    public void renderComponentTooltip(GuiScreen screen, int pMouseX, int pMouseY) {
        if (StringUtils.isBlank(description)) {
            return;
        }
        List<String> mutableComponents = Collections.singletonList(description);
        if (this.isMouseOver()) {
            screen.drawHoveringText(mutableComponents, pMouseX, pMouseY);
        }
    }

    @Override
    public void close() {
        closed = true;
        if (texture != null) {
            CustomTextureManager.release(texture);
            texture = null;
        }
        icon = null;
    }

    private static boolean isCancellation(@Nullable Throwable error) {
        return unwrap(error) instanceof CancellationException;
    }

    private static Throwable unwrap(@Nullable Throwable error) {
        while ((error instanceof CompletionException || error instanceof ExecutionException)
                && error.getCause() != null) {
            error = error.getCause();
        }
        return error;
    }
}
