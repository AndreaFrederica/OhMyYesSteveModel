package com.elfmcys.ysm.client.gui;

import cc.sirrus.modernconfig.api.ConfigFile;
import cc.sirrus.modernconfig.ui.screen.ModernConfigScreen;
import com.cleanroommc.modularui.drawable.Rectangle;
import com.cleanroommc.modularui.screen.GuiScreenWrapper;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.cleanroommc.modularui.screen.UISettings;
import com.elfmcys.ysm.client.ui.pages.settings.SettingsPage;
import com.elfmcys.ysm.config.Config;
import net.minecraft.client.gui.GuiScreen;
import org.jetbrains.annotations.Nullable;

public final class ConfigScreen extends GuiScreenWrapper {
    private final ConfigFile file;

    public ConfigScreen(@Nullable GuiScreen parent) {
        this(parent, Config.openClientSettings());
    }

    private ConfigScreen(@Nullable GuiScreen parent, ConfigFile file) {
        super(createScreen(parent, file));
        this.file = file;
    }

    private static ModularScreen createScreen(@Nullable GuiScreen parent, ConfigFile file) {
        try {
            var screen = ModernConfigScreen.create(SettingsPage.SCHEMA, file, Config::reloadClientSettings, parent);
            // Keep HUD text and the hotbar from showing through the search field and footer.
            screen.getMainPanel().background(new Rectangle().color(0xFF15191F));
            screen.getContext().setSettings(new UISettings());
            return screen;
        } catch (RuntimeException | Error e) {
            file.close();
            throw e;
        }
    }

    @Override public void onGuiClosed() {
        try { super.onGuiClosed(); }
        finally { file.close(); }
    }
}
