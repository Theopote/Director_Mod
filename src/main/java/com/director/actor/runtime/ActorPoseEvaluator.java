package com.director.actor.runtime;

import com.director.actor.ActorType;
import com.director.actor.rig.*;
import com.director.actor.rig.skeleton.*;
import com.director.timeline.playback.entity.EntitySample;
import java.util.*;

/** Shared pure composition/leg-constraint stage. All assets and editor drafts are explicit inputs. */
public final class ActorPoseEvaluator {
    private ActorPoseEvaluator() {}
    public record Layer(RigPose pose,PoseBlendSettings settings,float envelope) {
        public Layer { pose=Objects.requireNonNull(pose).copy();Objects.requireNonNull(settings);settings.effectiveWeight(envelope); }
        @Override public RigPose pose() {return pose.copy();}
        // Runtime attribution only reads this frozen input; public callers still receive copies.
        RigPose sourceSnapshot() { return pose; }
    }
    public record Diagnostic(String stage,RigPoseComposer.Diagnostic detail) {}
    /** Pose is owned by the caller; layer inputs and samples are never modified. */
    public record Result(RigPose pose,Map<String,Float> authoredWeights,List<Diagnostic> diagnostics,Map<ActorPoseSources.Channel,String> sources,List<ActorPoseStage> stages,RigPose authoringInput) {
        public Result {authoredWeights=Map.copyOf(authoredWeights);diagnostics=List.copyOf(diagnostics);sources=Map.copyOf(sources);stages=List.copyOf(stages);}
    }
    public static Result evaluate(ActorType type,ActorRigProfile profile,RigDefinition rig,Pose base,
                                  EntitySample sample,Layer preset,Layer manual,LimbBendMode bendMode) {
        return evaluate(type, profile, rig, base, sample, preset, null, manual, bendMode);
    }

    public static Result evaluate(ActorType type, ActorRigProfile profile, RigDefinition rig, Pose base,
                                  EntitySample sample, Layer preset, Layer secondary, Layer manual, LimbBendMode bendMode) {
        // A Spawn preset may be carried in the primary sampler slot when no manual layer exists.
        if(sample.animationIsPreset && preset==null && manual!=null) {preset=manual;manual=null;}
        var stages=new ArrayList<ActorPoseStage>();
        RigPose pose=LegacyMobPoseAdapter.convert(base,rig);
        var sources=new ActorPoseSources();
        var before=ActorPoseSources.capture(pose);
        if(type==ActorType.PLAYER) {
            ActorRouteGait.applyJoints(pose,sample,profile,!(sample.poseOverrideEnabled && sample.poseOverrideArms),!(sample.poseOverrideEnabled && sample.poseOverrideLegs));
            sources.changed(before,pose,"基础步态／关节动作");
            before=ActorPoseSources.capture(pose);
            ActorRouteTurnPose.apply(pose,sample);
            sources.changed(before,pose,"路径端点转身／换脚");
        }
        var weights=new HashMap<String,Float>();var diagnostics=new ArrayList<Diagnostic>();
        int beforePreset = diagnostics.size();
        pose=applyLayer(pose,preset,"preset-layer",weights,diagnostics);
        boolean presetAccepted = diagnostics.size() == beforePreset;
        if(presetAccepted) sources.layer(preset,"动作预设");
        stages.add(stage(ActorPoseStage.Kind.PRESET,preset,
                presetAccepted?null:diagnostics.getLast().detail().reason()));
        if (secondary != null) {
            int beforeSecondary = diagnostics.size();
            pose = applyLayer(pose, secondary, "secondary-preset-layer", weights, diagnostics);
            boolean accepted = diagnostics.size() == beforeSecondary;
            if (accepted) sources.layer(secondary, "第二动作预设");
            stages.add(stage(ActorPoseStage.Kind.SECONDARY_PRESET, secondary,
                    accepted ? null : diagnostics.getLast().detail().reason()));
        }
        applyQuickPose(pose,sample);
        if(sample.poseOverrideEnabled) {
            var quick=new RigPose(rig);
            applyQuickPose(quick,sample);
            sources.layer(quick,PoseBlendSettings.DEFAULT,1,"快速姿态");
            stages.add(HumanoidTopology.matches(rig)?ActorPoseStage.layer(ActorPoseStage.Kind.QUICK,quick,PoseBlendSettings.DEFAULT,1,null):
                    ActorPoseStage.status(ActorPoseStage.Kind.QUICK,ActorPoseStage.State.UNSUPPORTED,ActorPoseStage.Detail.UNSUPPORTED_QUICK));
        } else stages.add(ActorPoseStage.status(ActorPoseStage.Kind.QUICK,ActorPoseStage.State.ABSENT,ActorPoseStage.Detail.QUICK_ABSENT));
        int previousDiagnostics=diagnostics.size();
        var authoringInput=pose.copy();
        pose=applyLayer(pose,manual,"pose-layer",weights,diagnostics);
        if(diagnostics.size()==previousDiagnostics) sources.layer(manual,"手工骨骼关键帧");
        stages.add(stage(ActorPoseStage.Kind.MANUAL,manual,diagnostics.size()==previousDiagnostics?null:diagnostics.getLast().detail().reason()));
        pose.setLimbBendMode(bendMode);
        before=ActorPoseSources.capture(pose);
        boolean contact=supportsFootContact(type,pose.rig());
        if(contact) ActorRouteFootContact.apply(pose,sample,profile,weights);
        sources.changed(before,pose,"路径脚底接触修正",true);
        stages.add(ActorPoseStage.contact(before,pose,contact));
        return new Result(pose,weights,diagnostics,sources.snapshot(),stages,authoringInput);
    }
    /** Foot contact only when the actor type matches the rig's locomotor family. */
    static boolean supportsFootContact(ActorType type, RigDefinition rig) {
        if (type == null || rig == null || rig.legs().isEmpty()) return false;
        return switch (type) {
            case PLAYER -> HumanoidTopology.matches(rig);
            case ZOMBIE, SKELETON -> HumanoidRig.DEFINITION.id().equals(rig.id()) || HumanoidTopology.matches(rig);
            case VILLAGER -> VillagerRig.DEFINITION.id().equals(rig.id());
            case COW, SHEEP -> QuadrupedRig.DEFINITION.id().equals(rig.id());
            case CUSTOM -> true;
        };
    }

    private static ActorPoseStage stage(ActorPoseStage.Kind kind,Layer layer,String rejection) {
        return ActorPoseStage.layer(kind,layer==null?null:layer.pose,layer==null?PoseBlendSettings.DEFAULT:layer.settings,
                layer==null?0:layer.envelope,rejection);
    }
    private static RigPose applyLayer(RigPose base,Layer layer,String stage,Map<String,Float> weights,List<Diagnostic> diagnostics) {
        if(layer==null) return base;
        var result=RigPoseComposer.compose(base,List.of(layer.settings().layer(layer.pose,layer.envelope())));
        for(var diagnostic:result.diagnostics()) diagnostics.add(new Diagnostic(stage,diagnostic));
        if (result.diagnostics().isEmpty()) {
            for (int i = 0; i < layer.pose.rig().boneCount(); i++) {
                if (!layer.settings().contributes(layer.pose, i, layer.envelope())) continue;
                String bone = layer.pose.rig().bone(i).id();
                int channels = layer.pose.authoredChannels(i) & layer.settings().channels();
                if ((channels & RigPose.ROTATION) != 0 || ((channels & RigPose.TRANSLATION) != 0
                        && base.rig().legs().stream().anyMatch(leg -> bone.equals(leg.footBone())))) {
                    weights.merge(bone, layer.settings().effectiveWeight(layer.envelope()), Math::max);
                }
            }
        }
        return result.pose();
    }
    static void applyQuickPose(RigPose pose,EntitySample s) {
        if(!s.poseOverrideEnabled || !HumanoidTopology.matches(pose.rig())) return;
        if(s.poseOverrideBody) rotate(pose,HumanoidRig.BODY,s.poseBodyPitch,s.poseBodyYaw,s.poseBodyRoll);
        if(s.poseOverrideHead) rotate(pose,HumanoidRig.HEAD,s.poseHeadPitch,s.poseHeadYaw,0);
        if(s.poseOverrideArms) {
            rotate(pose,HumanoidRig.LEFT_ARM,s.poseLeftArmPitch,s.poseLeftArmYaw,s.poseLeftArmRoll);
            rotate(pose,HumanoidRig.RIGHT_ARM,s.poseRightArmPitch,s.poseRightArmYaw,s.poseRightArmRoll);
        }
        if(s.poseOverrideLegs) {
            rotate(pose,HumanoidRig.LEFT_LEG,s.poseLeftLegPitch,0,0);
            rotate(pose,HumanoidRig.RIGHT_LEG,s.poseRightLegPitch,0,0);
        }
    }
    private static void rotate(RigPose pose,String bone,float pitch,float yaw,float roll) {
        int index=pose.rig().requireBoneIndex(bone);
        pose.setLocalTransform(index,pose.localTransform(index).withRotation(new org.joml.Quaternionf().rotateXYZ(pitch,yaw,roll)),RigPose.ROTATION);
    }
}
