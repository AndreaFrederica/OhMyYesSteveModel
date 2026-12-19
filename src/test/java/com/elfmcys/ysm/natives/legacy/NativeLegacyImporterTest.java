package com.elfmcys.ysm.natives.legacy;

import org.junit.jupiter.api.Test;
import java.lang.reflect.Modifier;
import static org.junit.jupiter.api.Assertions.assertFalse;

class NativeLegacyImporterTest {
    @Test void hostDoesNotDeclareJniEntrypoints() {
        for (var method : LegacyModelImporter.class.getDeclaredMethods()) {
            assertFalse(Modifier.isNative(method.getModifiers()), method::toString);
        }
    }
}
