package com.elfmcys.ysm.mock.classpath;

import cc.sirrus.ysmlib.YsmRuntime;
import com.elfmcys.ysm.mock.evidence.EvidenceJson;
import java.nio.file.Files;
import java.nio.file.Path;

public final class MockModelRuntime {
    private MockModelRuntime() {}

    public static String initialize(Path library) throws Exception {
        var loaded = Path.of(YsmRuntime.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        if (!Files.isRegularFile(library) || !Files.isSameFile(loaded, library))
            throw new IllegalStateException("Unexpected OhMyYSMLib source " + loaded);
        YsmRuntime.scenes();
        return EvidenceJson.sha256(Files.readAllBytes(loaded));
    }
}
