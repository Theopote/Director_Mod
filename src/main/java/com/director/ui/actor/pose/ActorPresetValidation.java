package com.director.ui.actor.pose;

import com.director.actor.Actor;
import com.director.actor.animation.*;
import com.director.actor.animation.asset.*;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.rig.skeleton.PoseLayer;
import com.director.actor.rig.skeleton.RigPoseComposer;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.timeline.model.entity.ActorPresetBinding;
import com.director.timeline.model.entity.EntitySpawnClip;

/** Every preset attachment entry validates the same reference and skeleton contract. */
public final class ActorPresetValidation {
    private ActorPresetValidation() {}

    private static String err(String key) {
        return ActorPropertyAdapterI18n.tr("gui.director.actor.preset.error." + key);
    }

    public static void require(Actor actor,EntitySpawnClip spawn,AnimationAssetLibrary library,String id) {
        if(spawn==null || id==null) throw new IllegalArgumentException(err("select_required"));
        requireAction(library, id);
        requireReference(actor, library, id, spawn.getBoneAnimationId());
        var rig=ActorRigCompatibility.resolveRig(actor).orElse(null);
        var primary = ActorPresetBinding.select(id, spawn.getPreset(), rig);
        requireDistinctOverride(primary, spawn.getSecondaryPreset(), id);
    }

    /**
     * Rejects a secondary preset that OVERRIDE-drives the same animation as the primary
     * on any non-empty channel mask (including partial bone sets). Additive / zero-weight
     * / empty-channel secondaries remain allowed.
     */
    public static void requireDistinctFullOverride(String primaryId, ActorPresetBinding secondary) {
        if (secondary == null || primaryId == null || !primaryId.equals(secondary.animationId())) return;
        var blend = secondary.blend();
        if (blend.mode() == PoseLayer.BlendMode.OVERRIDE && blend.weight() > 0f && blend.channels() != 0)
            throw new IllegalArgumentException(err("same_action_override"));
    }
    public static void requireDistinctOverride(ActorPresetBinding primary, ActorPresetBinding secondary, String primaryId) {
        if(primary!=null && secondary!=null && secondary.conflictsWith(primary))
            throw new IllegalArgumentException(err("overlap_bones"));
        if(primary==null) requireDistinctFullOverride(primaryId,secondary);
    }

    public static void requireAction(AnimationAssetLibrary library, String id) {
        var purpose = library.find(id).map(AnimationAsset::purpose)
                .orElseGet(() -> AnimationLibrary.getInstance().get(id).map(AnimationData::purpose).orElse(null));
        if (purpose == AnimationData.Purpose.STATIC_POSE)
            throw new IllegalArgumentException(err("static_pose_misplaced"));
    }

    public static void requireReference(Actor actor, AnimationAssetLibrary library, String id, String manualId) {
        if(id.equals(manualId)) throw new IllegalArgumentException(err("manual_collision"));
        var rig = ActorRigCompatibility.resolveRig(actor).orElse(null);
        var asset = library.find(id).orElse(null);
        boolean compatible = asset != null
                ? rig != null && ActorRigCompatibility.accepts(actor, asset.rigId())
                    && RigPoseComposer.sameLayout(rig, asset.rig())
                : ActorRigCompatibility.acceptsBuiltin(rig, id);
        if (!compatible) throw new IllegalArgumentException(err("incompatible"));
    }
}
