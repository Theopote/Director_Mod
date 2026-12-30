package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance;
import com.director.actor.group.ActorGroupClipInheritance;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.EntityClipSampler;
import org.joml.Vector3f;
import java.util.ArrayList;
import java.util.List;

/** Freeze the walk at insertion time. Each segment ends at the next segment's origin. */
final class SequenceRoutes {
    private SequenceRoutes() {}

    private static void check(List<EntityClip> clips,SoloStaging.Plan plan) {
        for (var clip:clips) {
            if (clip.isMuted() || clip.getStartTime()>=plan.end() || clip.getEndTime()<=plan.start()) continue;
            if (clip instanceof ActorRouteClip || clip instanceof EntityTransformClip || clip instanceof ActorRelationClip)
                throw new IllegalArgumentException("编排移动与已有路径、变换或演员关系冲突，请选择空闲时段");
        }
    }

    static Vector3f origin(ActorTrack track,SoloStaging.Plan plan) {
        check(track.getClips(),plan);
        for (var group:ActorGroupClipInheritance.findOwningGroups(null,track.getActorId()))
            check(group.getGroupClips(),plan);
        var sample=new EntityClipSampler(track).sampleSnapshot(plan.start());
        if (!sample.active || !sample.position.isFinite())
            throw new IllegalArgumentException("无法确定移动起点，请检查演员登场位置");
        return new Vector3f(sample.position);
    }

    record Segment(Vector3f from,Vector3f to,float start,float end,boolean facing) {
        ActorRouteClip clip(int number) {
            var route=new ActorRouteClip("Move "+number,start,end);
            route.setWaypoints(List.of(new Vector3f(from),new Vector3f(to)));
            route.setLoopMode(ActorRouteClip.LoopMode.ONCE);
            route.setAlignRotationToRoute(facing);
            route.setSpeed(from.distance(to)/(end-start));
            return route;
        }
    }

    static List<ActorCrowd.Part> gazeWindows(ActorCrowd.Part part,List<Segment> routes,boolean atStops) {
        if (!atStops || routes.isEmpty()) return List.of(part);
        var windows=new ArrayList<ActorCrowd.Part>();
        for (int i=0;i<routes.size();i++) {
            float from=routes.get(i).end();
            float to=i+1<routes.size()?routes.get(i+1).start():part.end();
            if (to-from<.05f) continue;
            windows.add(new ActorCrowd.Part(part.track(),part.payload(),part.actor(),part.name(),
                    part.rig(),part.recipe(),from,to,part.speed()));
        }
        if (windows.isEmpty()) throw new IllegalArgumentException("到站后没有足够的注视时间，请添加等待步骤");
        return windows;
    }

    static List<Segment> build(ActorTrack track,SoloStaging.Plan plan,ActorPerformance.Recipe recipe) {
        if (recipe==null || !recipe.hasMoves()) return List.of();
        var position=origin(track,plan);
        var routes=new ArrayList<Segment>();
        recipe.forEachMove((step,time)->{
            var d=step.destination();
            var end=new Vector3f(d.x(),d.y(),d.z());
            if (d.relative()) end.add(position);
            if (!end.isFinite() || Math.abs(end.x)>30000000 || Math.abs(end.z)>30000000 || Math.abs(end.y)>30000000)
                throw new IllegalArgumentException("移动终点超出范围");
            float start=plan.start()+time/plan.speed();
            float stop=plan.start()+step.endAt(time)/plan.speed();
            if (!(stop>start && stop<=plan.end())) throw new IllegalArgumentException("移动时间无效");
            float speed=position.distance(end)/(stop-start);
            if (!(speed>=.05f && speed<=20))
                throw new IllegalArgumentException("移动 "+(routes.size()+1)+" 需要 0.05～20 格/秒，请调整距离或时长");
            routes.add(new Segment(new Vector3f(position),end,start,stop,d.faceTravel()));
            position.set(end);
        });
        return List.copyOf(routes);
    }
}
