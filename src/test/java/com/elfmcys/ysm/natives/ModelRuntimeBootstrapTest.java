package com.elfmcys.ysm.natives;

import com.elfmcys.ysm.util.ModelRuntimeBootstrap;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Modifier;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ModelRuntimeBootstrapTest {
    @Test void hostDoesNotDeclareJniEntrypoints() {
        for (var method : ModelRuntimeBootstrap.class.getDeclaredMethods()) {
            assertFalse(Modifier.isNative(method.getModifiers()), method::toString);
        }
    }
}
