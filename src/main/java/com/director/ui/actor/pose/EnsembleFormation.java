package com.director.ui.actor.pose;

import com.director.actor.animation.pack.EnsembleTemplate;
import com.director.actor.group.ActorGroupClipInheritance;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.EntityClipSampler;
import java.util.*;

/** Actor A occupies the first slot. Only the layout, never the anchor, travels with a template. */
final class EnsembleFormation {
    private EnsembleFormation() {}

    record Slot(float x,float z,float yaw) {}

    static Slot slot(EnsembleTemplate.Formation layout,int count,int i,float heading) {
        double angle=Math.toRadians(heading),cos=Math.cos(angle),sin=Math.sin(angle);
        double x=0,z=0,cx=0,cz=0;
        switch (layout.shape()) {
            case CUSTOM -> {
                var offset=layout.offsets().get(i);
                x=offset.x();
                z=offset.z();
                heading+=offset.yaw();
            }
            case LINE -> { x=i*layout.spacing(); cx=(count-1)*layout.spacing()/2; }
            case COLUMN -> { z=-i*layout.spacing(); cz=-(count-1)*layout.spacing()/2; }
            case RING -> {
                double theta=2*Math.PI*i/count;
                cz=layout.spacing()/(2*Math.sin(Math.PI/count));
                x=cz*Math.sin(theta);
                z=cz*(1-Math.cos(theta));
            }
        }
        float yaw=heading;
        if (layout.faceCenter() && Math.hypot(cx-x,cz-z)>.0001)
            yaw+=(float)Math.toDegrees(Math.atan2(x-cx,cz-z));
        return new Slot((float)(x*cos-z*sin),(float)(x*sin+z*cos),yaw);
    }

    static Map<TimelineTrack,EntityTransformClip> build(EnsembleTemplate template,List<TimelineTrack> tracks,
                                                         float start,EnsembleDraft old) {
        return build(template,tracks,start,old,EnsembleGround::terrain);
    }

    static Map<TimelineTrack,EntityTransformClip> build(EnsembleTemplate template,List<TimelineTrack> tracks,
            float start,EnsembleDraft old,java.util.function.BiFunction<TimelineTrack,org.joml.Vector3f,
            com.director.actor.path.ActorGroundTerrain> resolver) {
        var layout=template.formation();
        if (layout==null) return Map.of();
        var lead=tracks.getFirst();
        var anchor=new EntityClipSampler(lead.getActorTrackPayload()).sampleRehearsal(start,List.of(),List.of(),
                List.of(),old==null?Set.of():old.excluded(lead));
        if (!anchor.active || !anchor.position.isFinite() || !Float.isFinite(anchor.rotation.x))
            throw new IllegalArgumentException("无法确定 A 角站位");
        float heading=anchor.rotation.x+layout.yaw();
        int count=tracks.size();
        float end=start;
        for (var role:template.roles()) end=Math.max(end,start+role.delay()+role.recipe().duration()/role.speed());
        var marks=new LinkedHashMap<TimelineTrack,EntityTransformClip>();
        for (int i=0;i<count;i++) {
            var track=tracks.get(i);
            var payload=track.getActorTrackPayload();
            var ignored=old==null?Set.<EntityClip>of():old.excluded(track);
            ActorMotionDrop.validateRange(payload,start,end,ignored);
            var spawn=payload.findSpawnClipAt(start);
            var existing=new ArrayList<EntityClip>(payload.getClips());
            for (var group:ActorGroupClipInheritance.findOwningGroups(null,payload.getActorId()))
                existing.addAll(group.getGroupClips());
            for (var clip:existing) {
                if (clip==spawn || ignored.contains(clip) || clip.isMuted()
                        || clip.getEndTime()<start || clip.getStartTime()>end) continue;
                if (clip instanceof EntityTransformClip || clip instanceof ActorRouteClip || clip instanceof ActorRelationClip
                        || clip instanceof EntityDespawnClip || clip instanceof EntitySpawnClip)
                    throw new IllegalArgumentException(track.getName()+" 的队形与已有走位、跟随或登退场冲突");
            }
            var slot=slot(layout,count,i,heading);
            float px=anchor.position.x+slot.x(),pz=anchor.position.z+slot.z();
            if (Math.abs(px)>30000000 || Math.abs(pz)>30000000) throw new IllegalArgumentException("队形超出世界范围");
            float yaw=slot.yaw();
            var mark=new EntityTransformClip("Ensemble",start,end);
            var scale=spawn.getScale();
            float py=anchor.position.y;
            if (layout.grounded()) py=EnsembleGround.floor(resolver.apply(track,scale),px,py,pz,i);
            mark.setFromPos(px,py,pz);
            mark.setToPos(px,py,pz);
            mark.setFromRot(yaw,spawn.getPitchDeg(),spawn.getRollDeg());
            mark.setToRot(yaw,spawn.getPitchDeg(),spawn.getRollDeg());
            mark.setFromScale(scale.x,scale.y,scale.z);
            mark.setToScale(scale.x,scale.y,scale.z);
            mark.setEnsemblePosition(new EntityTransformClip.EnsemblePosition(layout,heading,start,end,mark.currentPosition()));
            marks.put(track,mark);
        }
        return Map.copyOf(marks);
    }

    static void verify(EntityTransformClip mark) {
        var snapshot=mark.getEnsemblePosition();
        if (snapshot==null || !mark.currentPosition().equals(snapshot.original())
                || mark.getStartTime()!=snapshot.start() || mark.getEndTime()!=snapshot.end()
                || !mark.getFromPos().equals(mark.getToPos()) || !mark.getFromRot().equals(mark.getToRot())
                || !mark.getFromScale().equals(mark.getToScale()) || mark.isFollowPath() || mark.getWeight()!=1
                || !"Ensemble".equals(mark.getName()) || mark.getInterpolation()!=com.director.timeline.model.TimelineInterpolation.SMOOTH)
            throw new IllegalArgumentException("队形站位已单独编辑，请保留原片段或插入副本");
    }

    static void unchanged(Map<TimelineTrack,EntityTransformClip> before,Map<TimelineTrack,EntityTransformClip> after) {
        for (var entry:before.entrySet()) {
            if (!entry.getValue().getEnsemblePosition().equals(after.get(entry.getKey()).getEnsemblePosition()))
                throw new IllegalArgumentException("队形起点或演员状态已变化，请重新试演");
        }
    }
}
