package com.director.actor.runtime;

import com.director.actor.rig.skeleton.HumanoidRig;
import com.director.actor.rig.skeleton.RigPose;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.timeline.playback.entity.EntitySample;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lightweight, read-only control-source tips for authoring UI.
 * Never re-evaluates poses; only formats already-captured {@link ActorPoseFeedback}.
 */
public final class ActorControlAttribution {
    /** Below this speed, path gait is considered stopped — no gait-conflict tip. */
    static final float GAIT_SPEED_EPS = 0.05f;

    private ActorControlAttribution() {}

    public static String rootLabel(EntitySample.RootControl root) {
        if (root == null) root = EntitySample.RootControl.SPAWN;
        return ActorPropertyAdapterI18n.tr("gui.director.actor.control.root." + root.name().toLowerCase(Locale.ROOT));
    }

    public static String rootLabel(ActorPoseFeedback feedback) {
        if (feedback == null || feedback.coordination() == null) return rootLabel(EntitySample.RootControl.SPAWN);
        return rootLabel(feedback.coordination().motion().rootControl());
    }

    /**
     * Read-only summary of what currently drives an actor's root position (Phase 2.8-F.3 / F-UX-03).
     * Consumes already-captured {@link ActorPoseFeedback} — never re-evaluates root motion in UI.
     */
    public record RootControlSummary(EntitySample.RootControl control, String label, String explanationKey) {
        public boolean hasExplanation() { return explanationKey != null && !explanationKey.isEmpty(); }
    }

    public static RootControlSummary rootControlSummary(ActorPoseFeedback feedback, boolean hasOwnRoute) {
        EntitySample.RootControl control = (feedback == null || feedback.coordination() == null
                || feedback.coordination().motion() == null
                || feedback.coordination().motion().rootControl() == null)
                ? EntitySample.RootControl.SPAWN
                : feedback.coordination().motion().rootControl();
        String label = rootLabel(control);
        String explanationKey = "";
        if (control == EntitySample.RootControl.RELATION) {
            explanationKey = hasOwnRoute
                    ? "gui.director.actor.control.tip.root_relation_overrides_route"
                    : "gui.director.actor.control.tip.root_relation";
        }
        return new RootControlSummary(control, label, explanationKey);
    }

    /** Tips relevant to the currently selected bone (empty when quiet / no conflict). */
    public static List<String> tipsForBone(ActorPoseFeedback feedback, String boneId) {
        List<String> tips = new ArrayList<>(2);
        if (feedback == null || boneId == null) return tips;
        if (HumanoidRig.HEAD.equals(boneId) && feedback.gazeApplied()) {
            tips.add(ActorPropertyAdapterI18n.tr("gui.director.actor.control.tip.head_lookat"));
        }
        if ((HumanoidRig.LEFT_ARM.equals(boneId) || HumanoidRig.RIGHT_ARM.equals(boneId)
                || "left_forearm".equals(boneId) || "right_forearm".equals(boneId))
                && feedback.gripApplied()) {
            tips.add(ActorPropertyAdapterI18n.tr("gui.director.actor.control.tip.arm_grip"));
        }
        return tips;
    }

    /** Spawn/layer tips when a full-body OVERRIDE preset fights gait or root is relation-owned. */
    public static List<String> tipsForSpawn(ActorPoseFeedback feedback) {
        List<String> tips = new ArrayList<>(3);
        if (feedback == null) return tips;
        var motion = feedback.coordination() == null ? null : feedback.coordination().motion();
        if (motion != null && motion.rootControl() == EntitySample.RootControl.RELATION) {
            tips.add(ActorPropertyAdapterI18n.tr("gui.director.actor.control.tip.root_relation"));
        }
        if (motion != null && motion.routeId() != null
                && Float.isFinite(motion.speed()) && motion.speed() > GAIT_SPEED_EPS
                && fullBodyPresetOverridesGait(feedback)) {
            tips.add(ActorPropertyAdapterI18n.tr("gui.director.actor.control.tip.preset_over_gait"));
        }
        if (feedback.gazeApplied()) {
            tips.add(ActorPropertyAdapterI18n.tr("gui.director.actor.control.tip.head_lookat"));
        }
        if (feedback.gripApplied()) {
            tips.add(ActorPropertyAdapterI18n.tr("gui.director.actor.control.tip.arm_grip"));
        }
        return tips;
    }

    /**
     * True only when an OVERRIDE preset at near-full weight actually covers <b>both</b> legs
     * (rotation), which would fight path gait. Upper-body Wave (arm only) must return false.
     * ADDITIVE / partial weight / empty channels never count as full gait override.
     */
    static boolean fullBodyPresetOverridesGait(ActorPoseFeedback feedback) {
        if (feedback == null || feedback.coordination() == null) return false;
        for (var stage : feedback.coordination().stages()) {
            if (stage.kind() != ActorPoseStage.Kind.PRESET && stage.kind() != ActorPoseStage.Kind.SECONDARY_PRESET)
                continue;
            if (stage.state() != ActorPoseStage.State.APPLIED) continue;
            if (stage.detailCode() != ActorPoseStage.Detail.OVERRIDE) continue;
            if (!(stage.weight() >= 0.999f)) continue;
            if (coversBothLegs(stage)) return true;
        }
        return false;
    }

    /** Both left and right leg rotation channels authored under this OVERRIDE stage. */
    static boolean coversBothLegs(ActorPoseStage stage) {
        boolean left = false, right = false;
        for (var ch : stage.channels()) {
            if (ch.channel() != RigPose.ROTATION) continue;
            if (HumanoidRig.LEFT_LEG.equals(ch.bone()) || "left_shin".equals(ch.bone())) left = true;
            if (HumanoidRig.RIGHT_LEG.equals(ch.bone()) || "right_shin".equals(ch.bone())) right = true;
        }
        return left && right;
    }

    public static String channelLabel(int channel) {
        if (channel == RigPose.TRANSLATION) return ActorPropertyAdapterI18n.tr("gui.director.actor.control.channel.translation");
        if (channel == RigPose.ROTATION) return ActorPropertyAdapterI18n.tr("gui.director.actor.control.channel.rotation");
        if (channel == RigPose.SCALE) return ActorPropertyAdapterI18n.tr("gui.director.actor.control.channel.scale");
        return Integer.toString(channel);
    }
}
