package cc.sirrus.ysmlib.v2;

import dev.spm.core.api.*;
import dev.spm.core.format.ysm.YsmArchiveCodec;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class ImportSmoke {
    @org.junit.jupiter.api.Test
    public void roundTripAndRejectCorruption() throws Exception {
        var library = cc.sirrus.ysmlib.YsmRuntime.models();
        var geometry = """
            {"format_version":"1.12.0","minecraft:geometry":[{
              "description":{"identifier":"geometry.probe","texture_width":16,"texture_height":16},
              "bones":[{"name":"root","pivot":[0,0,0],"cubes":[{"origin":[0,0,0],"size":[2,2,2],"uv":[0,0]}]}]}]}
            """.getBytes(UTF_8);
        var files = Map.of(new ResourceKey("main.json"), geometry, new ResourceKey("arm.json"), geometry,
            new ResourceKey("probe.png"), new byte[]{1}, new ResourceKey("ysm.json"), """
            {"files":{"player":{"model":{"main":"main.json","arm":"arm.json"},"texture":["probe.png"]}}}
            """.getBytes(UTF_8));
        for (int version : new int[]{1, 2}) {
            var session = new ModelLibrary.Session(16 << 20);
            var budget = new ResourceBudget(16 << 20);
            var token = new CancellationToken();
            try (var archive = YsmArchiveCodec.encode(version, files, DecodePolicy.conservative(), budget, token);
                 var result = library.loadArchive("test.ysm", archive.bytes(), session)) {
                if (result.variantKeys().isEmpty()) throw new AssertionError(result.diagnostics());
                System.out.println("YSM V" + version + " imported: " + result.variantKeys().size() + " variants");
            }
            if (budget.used() != 0 || session.usedBytes() != 0) throw new AssertionError("Leaked bytes: " + budget.used());
            try {
                library.loadArchive("broken.ysm", new byte[]{1,2,3}, session).close();
                throw new AssertionError("Accepted corrupt archive");
            } catch (java.io.IOException expected) {
                if (budget.used() != 0 || session.usedBytes() != 0) throw new AssertionError("Failed import leaked bytes");
            }
        }
    }
}


