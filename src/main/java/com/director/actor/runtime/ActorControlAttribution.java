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
    private ActorControlAttribution() {}

    public static String rootLabel(EntitySample.RootControl root) {
        if (root == null) root = EntitySample.RootControl.SPAWN;
        return ActorPropertyAdapterI18n.tr("gui.director.actor.control.root." + root.name().toLowerCase(Locale.ROOT));
    }

    public static String rootLabel(ActorPoseFeedback feedback) {
        if (feedback == null || feedback.coordination() == null) return rootLabel(EntitySample.RootControl.SPAWN);
        return rootLabel(feedback.coordination().motion().rootControl());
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
        if (motion != null && motion.routeId() != null && fullBodyPresetOverridesGait(feedback)) {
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

    /** True when a PRESET stage applied OVERRIDE at full weight on all bones (likely covers gait limbs). */
    static boolean fullBodyPresetOverridesGait(ActorPoseFeedback feedback) {
        if (feedback.coordination() == null) return false;
        for (var stage : feedback.coordination().stages()) {
            if (stage.kind() != ActorPoseStage.Kind.PRESET && stage.kind() != ActorPoseStage.Kind.SECONDARY_PRESET)
                continue;
            if (stage.state() != ActorPoseStage.State.APPLIED) continue;
            if (stage.detailCode() != ActorPoseStage.Detail.OVERRIDE) continue;
            if (!(stage.weight() >= 0.999f)) continue;
            boolean armsOrLegs = stage.channels().stream().anyMatch(ch ->
                    HumanoidRig.LEFT_LEG.equals(ch.bone()) || HumanoidRig.RIGHT_LEG.equals(ch.bone())
                            || HumanoidRig.LEFT_ARM.equals(ch.bone()) || HumanoidRig.RIGHT_ARM.equals(ch.bone()));
            if (armsOrLegs) return true;
        }
        return false;
    }

    public static String channelLabel(int channel) {
        if (channel == RigPose.TRANSLATION) return ActorPropertyAdapterI18n.tr("gui.director.actor.control.channel.translation");
        if (channel == RigPose.ROTATION) return ActorPropertyAdapterI18n.tr("gui.director.actor.control.channel.rotation");
        if (channel == RigPose.SCALE) return ActorPropertyAdapterI18n.tr("gui.director.actor.control.channel.scale");
        return Integer.toString(channel);
    }
}
