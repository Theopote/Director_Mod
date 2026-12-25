package com.director.actor.runtime;

import java.util.*;

/** Immutable feedback for exactly one timeline edit context and sample time. */
public record ActorPoseFeedback(float time, long revision, Map<ActorPoseSources.Channel, String> sources,
                                List<String> diagnostics, String gaze, boolean gazeApplied, float gazeWeight,
                                String grip, boolean gripApplied, float gripWeight,
                                ActorCoordinationFeedback coordination) {
    public ActorPoseFeedback {
        sources = Map.copyOf(sources);
        diagnostics = List.copyOf(diagnostics);
        Objects.requireNonNull(gaze);
        Objects.requireNonNull(grip);
    }

    /** Compatibility constructor used before grip attribution is filled in. */
    public ActorPoseFeedback(float time, long revision, Map<ActorPoseSources.Channel, String> sources,
                             List<String> diagnostics, String gaze, boolean gazeApplied, float gazeWeight,
                             ActorCoordinationFeedback coordination) {
        this(time, revision, sources, diagnostics, gaze, gazeApplied, gazeWeight,
                "道具握持未启用", false, 0f, coordination);
    }

    public boolean matches(float currentTime, long currentRevision) {
        return Float.compare(time, currentTime) == 0 && revision == currentRevision;
    }

    public ActorPoseFeedback withGaze(String message, boolean applied, float weight) {
        return new ActorPoseFeedback(time, revision, sources, diagnostics, message, applied, weight,
                grip, gripApplied, gripWeight, coordination);
    }

    public ActorPoseFeedback withGrip(String message, boolean applied, float weight) {
        return new ActorPoseFeedback(time, revision, sources, diagnostics, gaze, gazeApplied, gazeWeight,
                message, applied, weight, coordination);
    }

    public String source(String bone, int channel) {
        String lower = sources.getOrDefault(new ActorPoseSources.Channel(bone, channel), "基础动作／模型默认姿态");
        if (gazeApplied && channel == 2 && "head".equals(bone))
            return gazeWeight >= 1 ? "注视约束" : String.format(Locale.ROOT, "注视约束（混合 %.0f%%）＋%s", gazeWeight * 100, lower);
        if (gripApplied && channel == 2 && isArmBone(bone))
            return gripWeight >= 1 ? "道具握持约束"
                    : String.format(Locale.ROOT, "道具握持（混合 %.0f%%）＋%s", gripWeight * 100, lower);
        return lower;
    }

    private static boolean isArmBone(String bone) {
        return "left_arm".equals(bone) || "right_arm".equals(bone)
                || "left_forearm".equals(bone) || "right_forearm".equals(bone);
    }
}
