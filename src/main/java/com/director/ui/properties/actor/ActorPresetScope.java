package com.director.ui.properties.actor;

import com.director.actor.rig.skeleton.*;
import com.director.timeline.model.entity.ActorPresetBinding;

/** Presentation labels for shared rig-domain scopes. */
public enum ActorPresetScope {
    FULL(PoseScope.FULL), UPPER(PoseScope.UPPER), LOWER(PoseScope.LOWER);
    private final PoseScope scope;
    ActorPresetScope(PoseScope scope) { this.scope=scope; }
    public boolean supported(RigDefinition rig) { return scope.supported(rig); }
    public boolean matches(ActorPresetBinding binding,RigDefinition rig) { return scope.matches(binding.blend(),rig); }
    public ActorPresetBinding apply(ActorPresetBinding binding,RigDefinition rig) {
        return new ActorPresetBinding(binding.animationId(),binding.loop(),binding.speed(),scope.apply(binding.blend(),rig));
    }
    public static String currentLabel(ActorPresetBinding binding,RigDefinition rig) {
        String key=FULL.matches(binding,rig)?"full":UPPER.matches(binding,rig)?"upper":
                LOWER.matches(binding,rig)?"lower":"custom";
        return com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.preset.scope_"+key);
    }
    public static ActorPresetBinding restoreChannelsAndBones(ActorPresetBinding binding) {
        var blend=binding.blend();
        return new ActorPresetBinding(binding.animationId(),binding.loop(),binding.speed(),new PoseBlendSettings(
                blend.mode(),blend.weight(),RigPose.ALL_CHANNELS,true,java.util.Set.of(),blend.fadeIn(),blend.fadeOut()));
    }
    public static boolean isLeg(String bone) { return PoseScope.isLeg(bone); }
}
