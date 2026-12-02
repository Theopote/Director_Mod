package com.director.ui.actor.pose;

import com.director.actor.Actor;
import com.director.actor.animation.*;
import com.director.actor.animation.asset.*;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.rig.skeleton.PoseLayer;
import com.director.actor.rig.skeleton.RigPoseComposer;
import com.director.timeline.model.entity.ActorPresetBinding;
import com.director.timeline.model.entity.EntitySpawnClip;

/** Every preset attachment entry validates the same reference and skeleton contract. */
public final class ActorPresetValidation {
    private ActorPresetValidation() {}
    public static void require(Actor actor,EntitySpawnClip spawn,AnimationAssetLibrary library,String id) {
        if(spawn==null || id==null) throw new IllegalArgumentException("请选择演员片段和动作");
        requireAction(library, id);
        requireReference(actor, library, id, spawn.getBoneAnimationId());
        var rig=ActorRigCompatibility.resolveRig(actor).orElse(null);
        requireDistinctOverride(ActorPresetBinding.select(id,null,rig), spawn.getSecondaryPreset(), id);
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
            throw new IllegalArgumentException(
                    "第二预设与主动作相同且为覆盖混合时会抢夺同一骨骼通道。请改用叠加、清空通道，或选择另一个动作。");
    }
    public static void requireDistinctOverride(ActorPresetBinding primary, ActorPresetBinding secondary, String primaryId) {
        if(primary!=null && secondary!=null && secondary.conflictsWith(primary))
            throw new IllegalArgumentException("主预设与第二预设使用同一动作覆盖相同骨骼和通道。请调整作用域、混合方式或动作。");
        if(primary==null) requireDistinctFullOverride(primaryId,secondary);
    }

    public static void requireAction(AnimationAssetLibrary library, String id) {
        var purpose = library.find(id).map(AnimationAsset::purpose)
                .orElseGet(() -> AnimationLibrary.getInstance().get(id).map(AnimationData::purpose).orElse(null));
        if (purpose == AnimationData.Purpose.STATIC_POSE)
            throw new IllegalArgumentException("静态姿态请在「姿态」中应用到当前帧。");
    }

    public static void requireReference(Actor actor, AnimationAssetLibrary library, String id, String manualId) {
        if(id.equals(manualId)) throw new IllegalArgumentException("这是本片段的手工修正动画，不能同时作为预设；请先复制动画或选择其他动作。");
        var rig = ActorRigCompatibility.resolveRig(actor).orElse(null);
        var asset = library.find(id).orElse(null);
        boolean compatible = asset != null
                ? rig != null && ActorRigCompatibility.accepts(actor, asset.rigId())
                    && RigPoseComposer.sameLayout(rig, asset.rig())
                : ActorRigCompatibility.acceptsBuiltin(rig, id);
        if (!compatible) throw new IllegalArgumentException("动作不存在或与演员骨架不兼容");
    }
}
