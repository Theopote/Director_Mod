package com.director.timeline.model.entity;

import com.director.actor.rig.skeleton.PoseBlendSettings;
import com.director.actor.rig.skeleton.PoseLayer;
import java.util.Objects;

/** A preset reference owned by a Spawn, with no visible timeline clip or asset ownership. */
public record ActorPresetBinding(String animationId, boolean loop, float speed, PoseBlendSettings blend) {
    public ActorPresetBinding {
        if(animationId==null || animationId.isBlank()) throw new IllegalArgumentException("Preset ID must not be blank");
        if(!Float.isFinite(speed) || speed<.01f || speed>4) throw new IllegalArgumentException("Preset speed must be 0.01–4");
        Objects.requireNonNull(blend);
    }

    public boolean fullyOverridesSameAction(String primaryId) {
        return animationId.equals(primaryId) && blend.mode() == PoseLayer.BlendMode.OVERRIDE
                && blend.weight() > 0f && blend.channels() != 0;
    }
    /**
     * True when two OVERRIDE layers fight for the same bones/channels.
     * Animation ids may differ — cross-action bone fights must still conflict
     * so the secondary picker can fall back to ADDITIVE.
     */
    public boolean conflictsWith(ActorPresetBinding other) {
        if (other == null
                || blend.mode() != PoseLayer.BlendMode.OVERRIDE
                || other.blend().mode() != PoseLayer.BlendMode.OVERRIDE
                || blend.weight() <= 0
                || other.blend().weight() <= 0
                || (blend.channels() & other.blend().channels()) == 0) {
            return false;
        }
        if (blend.allBones() || other.blend().allBones()) return true;
        return blend.boneIds().stream().anyMatch(other.blend().boneIds()::contains);
    }
    /** A new selection gets its own loop default; prior loop flags must not leak between purposes. */
    public static ActorPresetBinding select(String id,ActorPresetBinding previous) {
        return select(id, previous, null);
    }
    public static ActorPresetBinding select(String id,ActorPresetBinding previous,
                                           com.director.actor.rig.skeleton.RigDefinition rig) {
        if(id==null) return null;
        if(previous!=null && id.equals(previous.animationId())) return previous;
        var asset=com.director.actor.animation.asset.AnimationAssetLibrary.getInstance().find(id).orElse(null);
        var purpose=asset!=null?asset.purpose():
                com.director.actor.animation.AnimationLibrary.getInstance().get(id)
                        .map(com.director.actor.animation.AnimationData::purpose).orElse(null);
        boolean loop=asset!=null?asset.loopMode()!=com.director.actor.animation.asset.AnimationLoopMode.ONCE:
                purpose != null && purpose.defaultLoop();
        var blend=PoseBlendSettings.DEFAULT;
        if(purpose==com.director.actor.animation.AnimationData.Purpose.PERFORMANCE && rig!=null
                && com.director.actor.rig.skeleton.PoseScope.UPPER.supported(rig))
            blend=com.director.actor.rig.skeleton.PoseScope.UPPER.apply(blend,rig);
        return new ActorPresetBinding(id,loop,1,blend);
    }
}
