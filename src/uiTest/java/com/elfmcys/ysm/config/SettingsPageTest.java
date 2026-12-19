package com.elfmcys.ysm.config;

import com.elfmcys.ysm.client.ui.pages.settings.SettingsPage;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SettingsPageTest {
    @Test void sharedControlsUseExistingClientKeys(@TempDir Path root) {
        var schema = SettingsPage.SCHEMA;
        assertEquals(5, schema.categories().size());
        assertEquals(23, schema.categories().stream().mapToInt(c -> c.options().size()).sum());
        Config.sync(root, true, false);
        try (var file = SettingsStore.open(root, true)) {
            for (var category : schema.categories()) for (var option : category.options()) {
                assertTrue(file.contains(option.key()), option.key());
                assertNotNull(option.readFrom(file), option.key());
            }
            assertEquals(0, schema.option("general.sound_volume").min().intValue());
            assertEquals(100, schema.option("general.sound_volume").max().intValue());
            assertEquals(-45, schema.option("general.cpm_remake_arm_angle").min().intValue());
            assertEquals(45, schema.option("general.cpm_remake_arm_angle").max().intValue());
            assertEquals(-45, schema.option("general.cpm_legacy_arm_angle").min().intValue());
            assertEquals(45, schema.option("general.cpm_legacy_arm_angle").max().intValue());
            assertEquals(LoadingStateScreenConfig.Position.class,
                    schema.option("loading_state_screen.loading_state_position").enumClass());
        }
    }
}
