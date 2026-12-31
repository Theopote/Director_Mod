package com.director.ui.actor.pose;

import com.director.actor.ActorRegistryManager;
import com.director.actor.group.ActorGroupClipInheritance;
import com.director.actor.path.ActorGroundTerrain;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.*;
import com.director.timeline.model.entity.EntityAnimationClip.Formation;
import net.minecraft.util.math.Vec3d;

import java.util.*;
import java.util.function.Function;

/** Formation slot order is independent of action delays. */
record CrowdFormation(Formation settings, CrowdStage.Plan plan, Map<TimelineTrack,EntityTransformClip> clips) {
    static CrowdFormation build(ActorCrowdBatch batch,List<ActorCrowd.Part> parts,Formation settings,
                                Function<CrowdWardrobe.Look,ActorGroundTerrain> terrain,List<Vec3d> occupied) {
        float start=batch==null?parts.getFirst().origin():batch.setup().origin();
        float end=parts.stream().map(ActorCrowd.Part::end).max(Float::compare).orElseThrow();
        if (!(settings.entrance()>=0 && settings.entrance()<=30 && settings.exit()>=0 && settings.exit()<=30
                && settings.stagger()>=0 && settings.stagger()<=.75f))
            throw new IllegalArgumentException("入退场参数无效");
        float from=start-settings.entrance(),until=end+settings.exit();
        if (from<0) throw new IllegalArgumentException("表演前没有足够的入场时间，请后移播放头或缩短入场");
        var layout=new CrowdStage.Layout(CrowdStage.Shape.valueOf(settings.shape()),parts.size(),
                settings.spacing(),settings.clearance(),settings.seed(),Math.clamp(end-start,1,600));
        var center=new Vec3d(settings.x(),settings.y(),settings.z());
        var slots=parts.stream().sorted(Comparator.comparing(ActorCrowd.Part::actor)).toList();
        var looks=new ArrayList<CrowdWardrobe.Look>();
        for (var p:slots) {
            var spawn=spawn(p,from,until);
            var scale=spawn.getScale();
            var actor=ActorRegistryManager.getInstance().getActor(p.actor()).orElseThrow(
                    ()->new IllegalArgumentException("群演成员不存在"));
            looks.add(new CrowdWardrobe.Look(actor.getType(),null,Math.max(scale.x,Math.max(scale.y,scale.z)),null));
        }
        var plan=CrowdStage.preview(layout,center,settings.yaw(),start,looks,terrain,occupied);
        var clips=new LinkedHashMap<TimelineTrack,EntityTransformClip>();
        var traffic=settings.avoidance()?new CrowdTraffic():null;
        for (int i=0;i<slots.size();i++) {
            var p=slots.get(i);
            var spot=plan.spots().get(i);
            var spawn=spawn(p,from,until);
            var scale=spawn.getScale();
            var clip=new EntityTransformClip("Crowd",from,until);
            clip.setFromPos(spot.x(),spot.y(),spot.z());
            clip.setToPos(spot.x(),spot.y(),spot.z());
            float yaw=settings.faceCenter()?spot.yaw():settings.yaw();
            clip.setFromRot(yaw,spawn.getPitchDeg(),spawn.getRollDeg());
            clip.setToRot(yaw,spawn.getPitchDeg(),spawn.getRollDeg());
            clip.setFromScale(scale.x,scale.y,scale.z);
            clip.setToScale(scale.x,scale.y,scale.z);
            if (settings.entrance()>0 || settings.exit()>0)
                CrowdTransit.bake(clip,spawn,start,end,settings.stagger()*i/(slots.size()-1),
                        terrain.apply(looks.get(i)),p.name(),traffic);
            clip.setCrowdPosition(clip.currentPosition());
            clips.put(p.track(),clip);
        }
        var result=new CrowdFormation(settings,plan,Map.copyOf(clips));
        result.validate(batch,parts);
        return result;
    }

    private static EntitySpawnClip spawn(ActorCrowd.Part p,float start,float end) {
        var spawn=p.payload().findSpawnClipAt(start);
        if (spawn==null || spawn.getEndTime()<end || !spawn.getKeyframes().isEmpty() ||
                !spawn.isVisibleOnSpawn() || !p.payload().isPresentAt(start))
            throw new IllegalArgumentException(p.name()+" 需要覆盖整场表演且未设关键帧的登场片段");
        return spawn;
    }

    static void checkOriginal(ActorCrowdBatch batch) {
        float end=batch.members().values().stream().map(m->m.clip().getEndTime()).max(Float::compare).orElseThrow();
        var layout=batch.setup().formation();
        if (layout==null) return;
        for (var member:batch.members().values()) {
            var c=member.placement();
            if (c!=null && (!c.currentPosition().equals(c.getCrowdPosition()) || c.isMuted() || c.isFollowPath() || c.getPathId()!=null
                    || c.getSourceOffset()!=0 || c.getStoredSourceLength()!=null
                    || c.getStartTime()!=batch.setup().origin()-layout.entrance() || c.getEndTime()!=end+layout.exit()
                    || !c.getFromPos().equals(c.getToPos()) || !c.getFromRot().equals(c.getToRot())
                    || !c.getFromScale().equals(c.getToScale())))
                throw new IllegalArgumentException("批次站位已单独编辑，请先恢复");
        }
    }

    void validate(ActorCrowdBatch batch,List<ActorCrowd.Part> parts) {
        if (batch!=null) checkOriginal(batch);
        float start=batch==null?parts.getFirst().origin():batch.setup().origin();
        float end=parts.stream().map(ActorCrowd.Part::end).max(Float::compare).orElseThrow();
        start-=settings.entrance();
        end+=settings.exit();
        for (var p:parts) {
            var c=clips.get(p.track());
            var spawn=spawn(p,start,end);
            if (c==null || c.getStartTime()!=start || c.getEndTime()!=end || !spawn.getScale().equals(c.getFromScale())
                    || spawn.getPitchDeg()!=c.getFromRot().y || spawn.getRollDeg()!=c.getFromRot().z)
                throw new IllegalArgumentException("群演站位已过期，请重新预览");
            // A finished route can still own the actor's resting position for the rest of the spawn.
            if ((settings.entrance()>0 || settings.exit()>0) &&
                    (p.payload().findLastCompletedRouteClipInSpawn(start,spawn)!=null ||
                     ActorGroupClipInheritance.findLastCompletedGroupRoute(p.payload(),start,spawn)!=null))
                throw new IllegalArgumentException(p.name()+" 已停在前一条路径终点，无法以登场位置作为进出场原位");
            var existing=new ArrayList<EntityClip>(p.payload().getClips());
            for (var group:ActorGroupClipInheritance.findOwningGroups(ActorRegistryManager.getInstance(),p.actor()))
                existing.addAll(group.getGroupClips());
            for (var other:existing) {
                if ((batch!=null && other==batch.members().get(p.track()).placement()) || other==spawn || other.isMuted()
                        || other.getEndTime()<start || other.getStartTime()>end) continue;
                if (other instanceof EntityAnimationClip && (batch==null || other!=batch.members().get(p.track()).clip()))
                    throw new IllegalArgumentException(p.name()+" 的入场、站位或退场时段已有动作");
                if (other instanceof EntityTransformClip || other instanceof ActorRouteClip ||
                        other instanceof ActorRelationClip || other instanceof EntityDespawnClip || other instanceof EntitySpawnClip)
                    throw new IllegalArgumentException(p.name()+" 的站位与已有移动、跟随或登退场冲突");
            }
        }
    }
}
