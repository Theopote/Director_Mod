package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance;
import com.director.actor.group.ActorGroupClipInheritance;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.EntityClipSampler;
import org.joml.Vector3f;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Freeze the walk at insertion time. Each segment ends at the next segment's origin. */
final class SequenceRoutes {
    private SequenceRoutes() {}

    private static void check(List<EntityClip> clips,SoloStaging.Plan plan,Set<EntityClip> excluded) {
        for (var clip:clips) {
            if (excluded.contains(clip) || clip.isMuted() || clip.getStartTime()>=plan.end() || clip.getEndTime()<=plan.start()) continue;
            if (clip instanceof ActorRouteClip || clip instanceof EntityTransformClip || clip instanceof ActorRelationClip)
                throw new IllegalArgumentException("编排移动与已有路径、变换或演员关系冲突，请选择空闲时段");
        }
    }

    private static com.director.timeline.playback.entity.EntitySample origin(ActorTrack track,SoloStaging.Plan plan,Set<EntityClip> excluded) {
        check(track.getClips(),plan,excluded);
        for (var group:ActorGroupClipInheritance.findOwningGroups(null,track.getActorId()))
            check(group.getGroupClips(),plan,excluded);
        var sample=new EntityClipSampler(track).sampleRehearsal(plan.start(),List.of(),List.of(),List.of(),excluded);
        if (!sample.active || !sample.position.isFinite() || !Float.isFinite(sample.rotation.x))
            throw new IllegalArgumentException("无法确定移动起点，请检查演员登场位置");
        return sample;
    }

    record Segment(Vector3f from,Vector3f to,float start,float end,boolean facing,float entryYaw,float turn,
                   List<Vector3f> points,float length) {
        ActorRouteClip clip(int number) {
            var route=new ActorRouteClip("Move "+number,start,end);
            route.setWaypoints(points);
            route.setLoopMode(ActorRouteClip.LoopMode.ONCE);
            route.setAlignRotationToRoute(facing);
            route.setEntryTurn(entryYaw,turn);
            route.setSpeed(length/(end-start));
            return route;
        }
    }

    static List<Vector3f> polyline(Vector3f from,Vector3f to,float lateral) {
        if (lateral==0) return List.of(new Vector3f(from),new Vector3f(to));
        double dx=to.x-from.x,dz=to.z-from.z,length=Math.hypot(dx,dz);
        if (length<.001) throw new IllegalArgumentException("绕行需要水平位移");
        var mid=new Vector3f(from).lerp(to,.5f).add((float)(-dz*lateral/length),0,(float)(dx*lateral/length));
        if (!mid.isFinite() || Math.abs(mid.x)>30000000 || Math.abs(mid.z)>30000000)
            throw new IllegalArgumentException("绕行超出世界范围");
        return List.of(new Vector3f(from),mid,new Vector3f(to));
    }

    static List<Vector3f> polyline(Vector3f from,Vector3f to,ActorPerformance.Destination target) {
        if (target.via()==null) return polyline(from,to,target.lateral());
        double dx=to.x-from.x,dz=to.z-from.z,n=Math.hypot(dx,dz);
        if (n<.001) throw new IllegalArgumentException("控制点路径需要水平位移");
        var points=new ArrayList<Vector3f>();
        points.add(new Vector3f(from));
        for (var p:target.via()) {
            var v=new Vector3f((float)(from.x+dx*p.fraction()-dz*p.side()/n),
                    from.y+(to.y-from.y)*Math.clamp(p.fraction(),0,1),
                    (float)(from.z+dz*p.fraction()+dx*p.side()/n));
            if (!v.isFinite() || Math.abs(v.x)>30000000 || Math.abs(v.z)>30000000)
                throw new IllegalArgumentException("路径控制点超出世界范围");
            if (v.distance(points.getLast())<.001) throw new IllegalArgumentException("相邻路径控制点重合");
            points.add(v);
        }
        if (to.distance(points.getLast())<.001) throw new IllegalArgumentException("末尾控制点与终点重合");
        points.add(new Vector3f(to));
        return List.copyOf(points);
    }

    static float length(List<Vector3f> points) {
        float total=0;
        for (int i=1;i<points.size();i++) total+=points.get(i-1).distance(points.get(i));
        return total;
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
        return build(track,plan,recipe,new SequenceTerrain());
    }

    static List<Segment> build(ActorTrack track,SoloStaging.Plan plan,ActorPerformance.Recipe recipe,SequenceTerrain terrain) {
        return build(track,plan,recipe,terrain,Set.of());
    }

    static List<Segment> build(ActorTrack track,SoloStaging.Plan plan,ActorPerformance.Recipe recipe,
                               SequenceTerrain terrain,Set<EntityClip> excluded) {
        return build(track,plan,recipe,terrain,excluded,null);
    }

    static List<Segment> build(ActorTrack track,SoloStaging.Plan plan,ActorPerformance.Recipe recipe,
                               SequenceTerrain terrain,Set<EntityClip> excluded,EntityTransformClip mark) {
        if (recipe==null || !recipe.hasMoves()) return List.of();
        var initial=origin(track,plan,excluded);
        if (mark!=null) {
            initial.position.set(mark.getFromPos());
            initial.rotation.set(mark.getFromRot());
        }
        var position=new Vector3f(initial.position);
        var routes=new ArrayList<Segment>();
        double[] budget={1024};
        recipe.forEachMove((step,time)->{
            var d=step.destination();
            var end=new Vector3f(d.x(),d.y(),d.z());
            if (mark!=null && d.relative()) {
                double yaw=Math.toRadians(mark.getEnsemblePosition().heading());
                end.set((float)(d.x()*Math.cos(yaw)-d.z()*Math.sin(yaw)),d.y(),
                        (float)(d.x()*Math.sin(yaw)+d.z()*Math.cos(yaw)));
            }
            if (d.relative()) end.add(position);
            if (d.ground()) end.y=position.y;
            if (!end.isFinite() || Math.abs(end.x)>30000000 || Math.abs(end.z)>30000000 || Math.abs(end.y)>30000000)
                throw new IllegalArgumentException("移动终点超出范围");
            float start=plan.start()+recipe.mapped(time)/plan.speed();
            float stop=plan.start()+recipe.mapped(step.endAt(time))/plan.speed();
            if (!(stop>start && stop<=plan.end())) throw new IllegalArgumentException("移动时间无效");
            var points=polyline(position,end,d);
            float length=length(points);
            if (d.ground()) {
                double horizontal=length;
                if (horizontal<.001 || horizontal>20*(stop-start)+.001 || (budget[0]-=horizontal)<0)
                    throw new IllegalArgumentException("贴地路径需有水平位移，速度不超过 20 格/秒，累计不超过 1024 格");
                var result=terrain.project(track.getActorId(),initial.scale,points);
                if (!result.valid() || result.truncated() || !result.warning().isEmpty())
                    throw new SequenceTerrain.Blocked(position,initial.scale,stop-start,routes,result.waypoints().isEmpty()
                            ?List.of(new Vector3f(position)):result.waypoints(),end,result.warning());
                points=result.waypoints();
                end.set(points.getLast());
                length=length(points);
            }
            float speed=length/(stop-start);
            if (!(speed>=.05f && speed<=20))
                throw new IllegalArgumentException("移动 "+(routes.size()+1)+" 需要 0.05～20 格/秒，请调整距离或时长");
            float yaw=initial.rotation.x;
            if (!routes.isEmpty() && routes.getLast().facing()) {
                var previous=routes.getLast();
                var before=previous.points.get(previous.points.size()-2);
                yaw=(float)Math.toDegrees(Math.atan2(before.x-previous.to.x,previous.to.z-before.z));
            }
            // Entry turns are authored in the same local seconds as the move.
            float turn=0;
            if (d.faceTravel() && d.turnSeconds()>0) {
                float local=Math.min(step.hold(),d.turnSeconds());
                if (recipe.clock()!=null) local=recipe.mapped(time+local)-recipe.mapped(time);
                turn=Math.min(stop-start,local/plan.speed());
            }
            routes.add(new Segment(points.getFirst(),end,start,stop,d.faceTravel(),yaw,turn,points,length));
            position.set(end);
        });
        return List.copyOf(routes);
    }
}
