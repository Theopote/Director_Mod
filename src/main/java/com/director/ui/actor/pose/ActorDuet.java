package com.director.ui.actor.pose;

import com.director.actor.ActorRegistryManager;
import com.director.actor.animation.AnimationData;
import com.director.actor.animation.AnimationLibrary;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.rig.skeleton.PoseBlendSettings;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.timeline.commands.*;
import java.util.*;

/** Schedule alternating cues on a shared clock, then commit both tracks as one edit. */
final class ActorDuet {
    enum Scene {
        HELLO("wave","nod","wave","nod"),
        TALK("point","nod","point","nod"),
        GOODBYE("bow","wave","wave","bow");
        final List<String> actions;
        Scene(String... ids) { actions=List.of(ids); }
    }

    record Recipe(Scene scene,float speed,float pause,boolean secondFirst,boolean gaze) {
        private static final String FORMAT="director:duet:1";
        Recipe {
            if (scene==null || !(speed>=.25f && speed<=4 && pause>=0 && pause<=2))
                throw new IllegalArgumentException("双人表演参数无效");
        }
        String encode() {
            return String.join("|",FORMAT,scene.name(),Float.toString(speed),Float.toString(pause),
                    secondFirst?"B":"A",gaze?"1":"0");
        }
        static Recipe decode(String raw) {
            if (raw==null || raw.length()>160) throw new IllegalArgumentException("双人表演配方无效");
            String[] fields=raw.strip().split("[|]",-1);
            if (fields.length!=6 || !FORMAT.equals(fields[0]) || !Set.of("A","B").contains(fields[4])
                    || !Set.of("0","1").contains(fields[5])) throw new IllegalArgumentException("双人表演配方无效");
            return new Recipe(Scene.valueOf(fields[1]),Float.parseFloat(fields[2]),Float.parseFloat(fields[3]),
                    fields[4].equals("B"),fields[5].equals("1"));
        }
    }

    record Cue(boolean second,AnimationData motion,float start,float end) {}
    record Plan(List<Cue> cues,float start,float end,float speed,boolean gaze) {}

    static Plan plan(Scene scene,float start,float speed,float pause,boolean secondFirst,boolean gaze) {
        if (!(start>=0 && speed>=.25f && speed<=4 && pause>=0 && pause<=2))
            throw new IllegalArgumentException("双人表演参数无效");
        var cues=new ArrayList<Cue>();
        float cursor=start;
        for (int i=0;i<scene.actions.size();i++) {
            String id=scene.actions.get(i);
            var data=AnimationLibrary.getInstance().get(id)
                    .filter(d->d.getSource()==AnimationData.AnimationSource.BUILT_IN)
                    .orElseThrow(()->new IllegalArgumentException("缺少内置动作 "+id));
            float end=cursor+data.getDuration()/speed;
            if (!(end>cursor && Float.isFinite(end))) throw new IllegalArgumentException("无效的时间范围");
            // Dialogue: A explains, B nods and replies, A acknowledges.
            boolean second=i==1 || i==2;
            cues.add(new Cue(secondFirst^second,data,cursor,end));
            cursor=end+pause;
        }
        return new Plan(List.copyOf(cues),start,cues.getLast().end(),speed,gaze);
    }

    record Role(TimelineTrack track,ActorTrack payload,UUID id,boolean second) {
        static Role of(TimelineTrack track,boolean second) {
            if (track==null || track.getType()!=TrackType.ACTOR || track.getActorTrackPayload()==null ||
                    track.getActorTrackPayload().getActorId()==null) throw new IllegalArgumentException("请选择绑定演员的轨道");
            var payload=track.getActorTrackPayload();
            return new Role(track,payload,payload.getActorId(),second);
        }

        void check(TimelineModel model,Plan plan,Set<EntityClip> existing) {
            ActorMotionDrop.validateExcluding(model,track,payload,id,plan.start,plan.end,existing);
            var actor=ActorRegistryManager.getInstance().getActor(id).orElseThrow(()->new IllegalArgumentException("演员不存在"));
            for (var cue:plan.cues) {
                if (cue.second!=second) continue;
                String key=cue.motion.getId();
                if (AnimationLibrary.getInstance().get(key).orElse(null)!=cue.motion ||
                        AnimationAssetLibrary.getInstance().contains(key) ||
                        !ActorRigCompatibility.acceptsAnimationForPlayback(actor,key))
                    throw new IllegalArgumentException(actor.getName()+" 无法使用内置动作 "+key);
            }
            if (plan.gaze) for (var item:payload.getClips()) {
                if (existing.contains(item) || !overlaps(item,plan)) continue;
                if (item instanceof EntityLookAtClip ||
                        item instanceof EntitySpawnClip spawn && spawn.getLookTargets().stream().anyMatch(t->overlaps(t,plan)) ||
                        item instanceof ActorRelationClip relation && relation.isMaintainLookAt())
                    throw new IllegalArgumentException(actor.getName()+" 已有注视，请关闭互相注视或更换时段");
            }
        }

        private static boolean overlaps(EntityClip item,Plan plan) {
            return !item.isMuted() && item.getStartTime()<plan.end && item.getEndTime()>plan.start;
        }

        void append(TimelineModel model,EntityClip clip,UUID batch,List<ActorAnimationAssetCommand.Change> changes) {
            clip.setGroupBatchId(batch);
            var wrapper=new EntityTimelineClip(clip,payload.getColorRgba());
            changes.add(new ActorAnimationAssetCommand.Change(()->payload.removeClip(clip.getId()),()->payload.addClip(clip)));
            changes.add(new ActorAnimationAssetCommand.Change(()->{
                track.removeClip(wrapper);
                if (model.isSelected(wrapper)) model.selectItem(track,false);
            },()->{
                if (!track.addClip(wrapper)) throw new IllegalArgumentException("轨道无法接收表演片段");
            }));
        }
    }

    static void insert(TimelineModel model,TimelineTrack first,TimelineTrack second,Plan plan) {
        var a=Role.of(first,false);
        var b=Role.of(second,true);
        if (a.id.equals(b.id)) throw new IllegalArgumentException("双人表演需要两名不同演员");
        Runnable check=()->{
            ActorMotionDrop.requireEditable(model);
            a.check(model,plan,Set.of());
            b.check(model,plan,Set.of());
        };
        check.run();
        var batch=UUID.randomUUID();
        var changes=new ArrayList<ActorAnimationAssetCommand.Change>();
        for (var cue:plan.cues) {
            var clip=new EntityAnimationClip(cue.motion.getName(),cue.start,cue.end);
            clip.setAnimationId(cue.motion.getId());
            clip.setSource(EntityAnimationClip.AnimationSource.BUILT_IN);
            clip.setSpeed(plan.speed);
            clip.setLoop(false);
            var base=PoseBlendSettings.DEFAULT;
            float fade=Math.min(.15f,(cue.end-cue.start)*.2f);
            clip.setBlendSettings(new PoseBlendSettings(base.mode(),1,base.channels(),true,Set.of(),fade,fade));
            (cue.second ? b : a).append(model,clip,batch,changes);
        }
        if (plan.gaze) for (var role:List.of(a,b)) {
            var look=EntityLookAtClip.authored("LookAt",plan.start,plan.end);
            look.setMode(EntityLookAtClip.TargetMode.ENTITY_UUID);
            look.setTargetEntityUuid(role.second ? a.id : b.id);
            look.setStrength(.75f);
            role.append(model,look,batch,changes);
        }
        var command=new ActorAnimationAssetCommand(model,"插入双人表演",check,changes);
        if (TimelineCommandBridge.execute(command)!=TimelineCommand.Result.APPLIED)
            throw new IllegalArgumentException("双人表演未插入");
    }
}
