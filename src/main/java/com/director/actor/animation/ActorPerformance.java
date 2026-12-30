package com.director.actor.animation;

import com.director.actor.animation.asset.*;
import com.director.actor.rig.skeleton.*;
import java.util.*;

/** Bake a short performance to ordinary rotation keys, leaving path motion untouched. */
public enum ActorPerformance {
    GREETING("nod","wave"),
    BRIEFING("point","explain","nod"),
    CELEBRATION("cheer","wave","cheer"),
    FAREWELL("wave","bow"),
    APPLAUSE("clap"),
    WATCH("look_around","listen"),
    REACT("startle","point"),
    FESTIVAL("wave","cheer"),
    LABOR("hammer","hammer","wipe_brow"),
    DIG("shovel","inspect"),
    DELIVERY("lift_box","set_down","wipe_brow"),
    WAKE_UP("stretch","breathe"),
    WAITING("check_wrist","look_around","sigh"),
    PUZZLED("scratch_head","shrug"),
    REUNION("welcome","laugh"),
    DISAPPOINTED("shake_head","dejected","sigh"),
    PANIC("startle","cower","catch_breath"),
    GUIDE("beckon","show_way"),
    SENTRY("halt","salute"),
    COUNTER("guard","dodge","jab"),
    RETALIATE("recoil","angry","power_swing");

    private static final AnimationLibrary BUILTINS=new AnimationLibrary(true);
    private static final float TRANSITION=.2f;
    private final List<String> steps;

    ActorPerformance(String... steps) { this.steps=List.of(steps); }

    public List<String> motionIds() { return steps; }

    public record Recipe(ActorPerformance preset,float amplitude,int repeats,boolean mirror,int seed,
                         float fadeIn,float fadeOut) {
        public Recipe {
            Objects.requireNonNull(preset);
            if (!(amplitude>=.1f && amplitude<=1.5f) || repeats<1 || repeats>8 ||
                    !(fadeIn>=0 && fadeIn<=2 && fadeOut>=0 && fadeOut<=2) || seed<0 || seed>9999)
                throw new IllegalArgumentException("表演参数超出范围");
        }

        /** Same accumulation order as baking so the preview can check exact clip boundaries. */
        public float duration() {
            float time=0;
            for (int cycle=0;cycle<repeats;cycle++) {
                for (int i=0;i<preset.steps.size();i++) {
                    time+=i==0 ? fadeIn : TRANSITION;
                    time+=BUILTINS.get(preset.steps.get(i)).orElseThrow().getDuration();
                }
                time+=fadeOut;
            }
            return time;
        }

        public AnimationAsset bake(String id,String name,RigDefinition rig) {
            return preset.generate(id,name,rig,this);
        }
    }

    public AnimationAsset bake(String id,String name,RigDefinition rig,float amplitude,int repeats) {
        return new Recipe(this,amplitude,repeats,false,0,TRANSITION,TRANSITION).bake(id,name,rig);
    }

    private AnimationAsset generate(String id,String name,RigDefinition rig,Recipe recipe) {
        var random=new Random(recipe.seed());
        if (rig!=HumanoidRig.DEFINITION && rig!=ArticulatedPlayerRig.DEFINITION)
            throw new IllegalArgumentException("表演需要标准人形或关节玩家骨骼");
        var actions=steps.stream().map(key->BUILTINS.get(key)
                .orElseThrow(()->new IllegalArgumentException("缺少内置动作 "+key))).toList();
        var bones=new LinkedHashSet<String>();
        for (var action:actions) bones.addAll(action.controlledBones());
        var rest=new RigPose(rig);
        var asset=new AnimationAsset(id,name,rig,1,AnimationLoopMode.ONCE);
        asset.setRecipe(recipe);
        asset.setCategory("Performance");
        asset.setPurpose(AnimationData.Purpose.PERFORMANCE);
        float time=0;
        write(asset,bones,rest,rest,time,recipe.amplitude(),recipe.mirror());
        for (int cycle=0;cycle<recipe.repeats();cycle++) {
            boolean first=true;
            for (var action:actions) {
                time+=first ? recipe.fadeIn() : TRANSITION;
                first=false;
                float amplitude=recipe.amplitude()*(recipe.seed()==0 ? 1f : .82f+.18f*random.nextFloat());
                for (var key:action.getKeyframes()) {
                    var pose=LegacyHumanoidPoseAdapter.rotations(action.sampleAt(key.getTime()),rig,action.controlledBones());
                    write(asset,bones,rest,pose,time+key.getTime(),amplitude,recipe.mirror());
                }
                time+=action.getDuration();
            }
            time+=recipe.fadeOut();
            if (recipe.fadeOut()>0 || (cycle+1<recipe.repeats() && recipe.fadeIn()>0)) write(asset,bones,rest,rest,time,recipe.amplitude(),recipe.mirror());
        }
        asset.setDuration(time);
        return asset;
    }

    private static void write(AnimationAsset asset,Set<String> bones,RigPose rest,RigPose pose,float time,float amplitude,boolean mirror) {
        for (String bone:bones) {
            var rotation=rest.localTransform(bone).rotation().slerp(pose.localTransform(bone).rotation(),amplitude).normalize();
            String target=bone;
            if (mirror) {
                target=switch (bone) {
                    case HumanoidRig.RIGHT_ARM -> HumanoidRig.LEFT_ARM;
                    case HumanoidRig.LEFT_ARM -> HumanoidRig.RIGHT_ARM;
                    case HumanoidRig.RIGHT_LEG -> HumanoidRig.LEFT_LEG;
                    case HumanoidRig.LEFT_LEG -> HumanoidRig.RIGHT_LEG;
                    default -> bone;
                };
                rotation.y=-rotation.y;
                rotation.z=-rotation.z;
            }
            asset.getOrCreateBoneTrack(target).rotation().put(time,rotation,InterpolationMode.SMOOTH);
        }
    }
}
