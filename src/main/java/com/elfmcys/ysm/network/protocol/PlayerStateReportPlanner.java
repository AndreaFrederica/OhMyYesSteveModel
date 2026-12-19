package com.elfmcys.ysm.network.protocol;

import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.proto.network.AnimationState;
import com.elfmcys.ysm.proto.network.MolangVariable;
import com.elfmcys.ysm.proto.network.PlayerStateReport;
import com.elfmcys.ysm.proto.network.RoamingState;
import com.elfmcys.ysm.proto.network.StateWriteMode;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Owns client report observations and commits each eligible send opportunity. */
public final class PlayerStateReportPlanner {
    private static final int MAX_ANIMATION_ID_BYTES = 256;

    /**
     * The roaming section one report opportunity can express. It is absent while no namespace is
     * known: a FULL that omitted roaming still binds the report authority, and the applied model
     * names that namespace once it is available.
     */
    public record RoamingSample(Integer modelKey, Map<String, Float> values) {
        private static final RoamingSample ABSENT = new RoamingSample(null, Map.of());

        public RoamingSample {
            values = Map.copyOf(values);
        }

        public static RoamingSample absent() {
            return ABSENT;
        }

        public boolean present() {
            return modelKey != null;
        }
    }

    private PlayerStateReportPolicy policy;
    private boolean authorityKnown;
    private Hash256 authoritativeModelHash;
    private String authoritativeTexture = "";
    private Integer authoritativeRoamingKey;
    private boolean needsFull;
    private long lastOpportunityNanos;
    private long lastFullOpportunityNanos;
    private String animationId = "";
    private String observedAnimationId;
    private int observedRoamingKey;
    private Map<String, Float> observedRoaming = Map.of();

    public void beginSession(PlayerStateReportPolicy policy) {
        this.policy = Objects.requireNonNull(policy, "policy");
        authorityKnown = false;
        authoritativeModelHash = null;
        authoritativeTexture = "";
        authoritativeRoamingKey = null;
        needsFull = false;
        animationId = "";
        resetObservations();
    }

    public void endSession() {
        policy = null;
        authorityKnown = false;
        authoritativeModelHash = null;
        authoritativeTexture = "";
        authoritativeRoamingKey = null;
        needsFull = false;
        animationId = "";
        resetObservations();
    }

    public void restartReportLifetime() {
        animationId = "";
        if (authorityKnown) {
            needsFull = true;
            resetObservations();
        }
    }

    /** A failed send did not establish a baseline. Preserve the desired animation and rate limit. */
    public void reportFailed() {
        if (authorityKnown) needsFull = true;
    }

    public void setAnimation(String animationId) {
        this.animationId = animationId == null || animationId.isBlank()
                || animationId.getBytes(StandardCharsets.UTF_8).length
                > MAX_ANIMATION_ID_BYTES ? "" : animationId;
    }

    /**
     * Accepts the authority of an applied self FULL. A FULL whose roaming section is absent resets
     * that scope to empty; it therefore still binds the report authority, and until the applied
     * model names the namespace the planner only withholds that one section.
     */
    public boolean acceptAuthority(Hash256 modelHash, String textureId, Integer roamingKey) {
        if (policy == null) {
            return false;
        }
        textureId = Objects.requireNonNullElse(textureId, "");
        var changed = authorityKnown
                && (!Objects.equals(authoritativeModelHash, modelHash)
                || !authoritativeTexture.equals(textureId)
                || policy.requestedSections().contains(PlayerStateSection.ROAMING)
                && !Objects.equals(authoritativeRoamingKey, roamingKey));
        if (changed) {
            animationId = "";
        }
        authoritativeModelHash = modelHash;
        authoritativeTexture = textureId;
        authoritativeRoamingKey = roamingKey;
        if (!authorityKnown || changed) {
            authorityKnown = true;
            needsFull = true;
            resetObservations();
        }
        return true;
    }

    public Integer authoritativeRoamingKey() {
        return authoritativeRoamingKey;
    }

    public Optional<PlayerStateReport> observe(
            long nowNanos, int entityId, RoamingSample roaming) {
        if (policy == null || !authorityKnown) {
            return Optional.empty();
        }
        var minInterval = policy.minDeltaIntervalMillis() * 1_000_000L;
        if (lastOpportunityNanos != 0 && nowNanos - lastOpportunityNanos < minInterval) {
            return Optional.empty();
        }
        var fullInterval = policy.fullSnapshotIntervalMillis() * 1_000_000L;
        var full = needsFull || fullInterval != 0
                && nowNanos - lastFullOpportunityNanos >= fullInterval;
        var animationChanged = policy.requestedSections().contains(PlayerStateSection.ANIMATION)
                && (full || !animationId.equals(observedAnimationId));
        var sampled = policy.requestedSections().contains(PlayerStateSection.ROAMING)
                && roaming.present() ? roaming : null;
        var currentRoaming = sampled == null ? Map.<String, Float>of() : sampled.values();
        var roamingKeyChanged = sampled != null && sampled.modelKey() != observedRoamingKey;
        var roamingSection = sampled == null ? null : roamingDelta(sampled.modelKey(), currentRoaming,
                full || roamingKeyChanged ? Map.of() : observedRoaming);
        if (!full && !animationChanged && (roamingSection == null
                || !roamingKeyChanged && roamingSection.variables().isEmpty())) {
            return Optional.empty();
        }

        var report = PlayerStateReport.newBuilder()
                .setSubject(EntityRefEncoder.encode(entityId))
                .setMode(full ? StateWriteMode.STATE_WRITE_MODE_FULL
                        : StateWriteMode.STATE_WRITE_MODE_DELTA);
        if (animationChanged) {
            report.setAnimation(animationId.isEmpty()
                    ? AnimationState.newBuilder()
                    .setStopped(true).build()
                    : AnimationState.newBuilder()
                    .setAnimationId(animationId).build());
        }
        if (roamingSection != null
                && (full || roamingKeyChanged || !roamingSection.variables().isEmpty())) {
            report.setRoaming(roamingSection);
        }

        needsFull = false;
        lastOpportunityNanos = nowNanos;
        observedAnimationId = animationId;
        observedRoamingKey = sampled == null ? 0 : sampled.modelKey();
        observedRoaming = currentRoaming;
        if (full) {
            lastFullOpportunityNanos = nowNanos;
        }
        return Optional.of(report.build());
    }

    private void resetObservations() {
        lastOpportunityNanos = 0;
        lastFullOpportunityNanos = 0;
        observedAnimationId = null;
        observedRoamingKey = 0;
        observedRoaming = Map.of();
    }

    private static RoamingState roamingDelta(
            int modelKey, Map<String, Float> current, Map<String, Float> previous) {
        var result = RoamingState.newBuilder()
                .setModelKey(modelKey);
        current.forEach((name, value) -> {
            if (!value.equals(previous.get(name))) {
                result.addVariables(MolangVariable.newBuilder()
                        .setName(name).setValue(value).build());
            }
        });
        return result.build();
    }
}
