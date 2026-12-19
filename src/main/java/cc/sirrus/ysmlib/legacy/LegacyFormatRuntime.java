package cc.sirrus.ysmlib.legacy;

import cc.sirrus.ysmlib.cpm.CpmDocument;
import cc.sirrus.ysmlib.cpm.CpmProvider;
import cc.sirrus.ysmlib.scene.ByteData;
import cc.sirrus.ysmlib.scene.io.ReadLimits;
import cc.sirrus.ysmlib.scene.mmd.*;
import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Host-independent facade for the format surface historically exposed by OhMyYSMLib V1.
 * YSM v1/v2/v3 are intentionally not duplicated here; those are supplied by spm-core.
 */
public final class LegacyFormatRuntime {
    private final PmxReader pmx = new PmxReader();
    private final PmdReader pmd = new PmdReader();
    private final VmdReader vmd = new VmdReader();
    private final VpdReader vpd = new VpdReader();
    private final PmmReader pmm = new PmmReader();
    private final CpmProvider cpm;

    public LegacyFormatRuntime() { this(new cc.sirrus.ysmlib.cpm.java.JavaCpmProvider()); }
    public LegacyFormatRuntime(CpmProvider cpm) { this.cpm = Objects.requireNonNull(cpm); }

    public PmxDocument readPmx(ByteData source, ReadLimits limits) throws IOException {
        return pmx.read(Objects.requireNonNull(source), Objects.requireNonNull(limits));
    }
    public PmdDocument readPmd(ByteData source, ReadLimits limits) throws IOException {
        return pmd.read(Objects.requireNonNull(source), Objects.requireNonNull(limits));
    }
    public VmdDocument readVmd(ByteData source, ReadLimits limits) throws IOException {
        return vmd.read(Objects.requireNonNull(source), Objects.requireNonNull(limits));
    }
    public VpdDocument readVpd(ByteData source, ReadLimits limits) throws IOException {
        return vpd.read(Objects.requireNonNull(source), Objects.requireNonNull(limits));
    }
    public PmmDocument readPmm(ByteData source, PmmModelResolver resolver, ReadLimits limits) throws IOException {
        return pmm.read(Objects.requireNonNull(source), Objects.requireNonNull(resolver), Objects.requireNonNull(limits));
    }

    public Optional<CpmDocument.Format> detectCpm(ByteData mainJson, ReadLimits limits) throws IOException {
        return cpm.detect(mainJson, limits);
    }
    public CpmDocument readCpm(Map<String, ByteData> files, ReadLimits limits) throws IOException {
        return cpm.read(files, limits);
    }
    public CpmProvider cpmProvider() { return cpm; }
}
