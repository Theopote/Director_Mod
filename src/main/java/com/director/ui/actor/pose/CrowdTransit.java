package com.director.ui.actor.pose;

import com.director.actor.path.GroundRoute;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.entity.*;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import java.util.*;
import com.director.actor.path.ActorGroundTerrain;
import com.director.ui.actor.pose.CrowdTraffic.Key;

/** Bake a checked ground path once. Playback and export use the same transform keys. */
final class CrowdTransit {
    private CrowdTransit() {}

    static void bake(EntityTransformClip clip,EntitySpawnClip spawn,float start,float end,float offset,
                     ActorGroundTerrain ground,String actor,CrowdTraffic traffic) {
        var home=spawn.getPosition();
        var spot=clip.getFromPos();
        if (clip.getStartTime()<start) {
            float duration=start-clip.getStartTime();
            leg(clip,home,spot,spawn.getYawDeg(),clip.getFromRot().x,
                    clip.getStartTime(),start,offset*duration,ground,actor,traffic,true);
        }
        if (clip.getEndTime()>end) {
            float duration=clip.getEndTime()-end;
            leg(clip,spot,home,clip.getFromRot().x,spawn.getYawDeg(),
                    end,clip.getEndTime(),offset*duration,ground,actor,traffic,false);
        }
    }

    private static void leg(EntityTransformClip clip,Vector3f a,Vector3f b,float yawA,float yawB,
                            float start,float end,float delay,ActorGroundTerrain terrain,String actor,
                            CrowdTraffic traffic,boolean entering) {
        var origin=new Vec3d(a.x,a.y,a.z);
        var goal=new Vec3d(b.x,b.y,b.z);
        double distance=Math.hypot(b.x-a.x,b.z-a.z);
        float from=start+delay;
        double limit=Math.min(96,8*(end-from)*.8);
        if (end-from<.05f || distance>limit)
            throw new IllegalArgumentException(actor+" 的进出路线过长或速度过快，请缩短距离、增加时长或降低错峰比例");
        var route=GroundRoute.compile(List.of(origin,goal),terrain);
        if (!CrowdTraffic.usable(route,origin,goal)) {
            if (traffic==null) throw new IllegalArgumentException(actor+" · "+
                    (route.warning().isEmpty()?"原位或目标位置不贴地":route.warning()));
            route=traffic.detour(origin,goal,terrain,limit);
            if (route==null) throw new IllegalArgumentException(actor+" 在当前时长和搜索范围内找不到可通行路线");
        }
        var keys=schedule(route,yawA,yawB,start,from,end,traffic,terrain,entering);
        // When yielding alone fails (e.g. opposing traffic), try passing on either side.
        if (keys==null && distance>.001) {
            var mid=origin.lerp(goal,.5);
            for (double side:new double[]{1.25,-1.25,2.5,-2.5}) {
                var via=mid.add((goal.z-origin.z)*side/distance,0,(origin.x-goal.x)*side/distance);
                var alternate=GroundRoute.compile(List.of(origin,via,goal),terrain);
                if (!CrowdTraffic.usable(alternate,origin,goal) || alternate.length()>limit) continue;
                keys=schedule(alternate,yawA,yawB,start,from,end,traffic,terrain,entering);
                if (keys!=null) break;
            }
        }
        if (keys==null) throw new IllegalArgumentException(actor+" 与其他群演路线冲突，请调整原位、队形或进出时长");
        for (var k:keys) key(clip,k.time(),(float)k.point().x,(float)k.point().y,(float)k.point().z,k.yaw());
    }

    private static List<Key> schedule(GroundRoute route,float yawA,float yawB,float start,float from,float end,
                                      CrowdTraffic traffic,ActorGroundTerrain terrain,boolean entering) {
        var points=route.points();
        var path=new ArrayList<Vec3d>();
        for (var point:points) {
            if (path.size()>=2) {
                var p=path.get(path.size()-2);
                var q=path.getLast();
                double cross=(q.x-p.x)*(point.z-q.z)-(q.z-p.z)*(point.x-q.x);
                if (p.y==q.y && q.y==point.y && Math.abs(cross)<1e-8 &&
                        (q.x-p.x)*(point.x-q.x)+(q.z-p.z)*(point.z-q.z)>0) path.removeLast();
            }
            path.add(point);
        }
        for (int attempt=0;attempt<=10;attempt++) {
            float depart=from+(end-from)*attempt*.06f;
            float turn=Math.min(.24f,(end-depart)*.1f);
            float walk=end-depart-2*turn;
            if (walk<.035f || route.length()>8*walk+.0001) break;
            var keys=new ArrayList<Key>();
            keys.add(new Key(depart,points.getFirst(),yawA));
            double travelled=0;
            for (int i=0;i<path.size() && route.length()>.001;i++) {
                var p=path.get(i);
                var prev=i==0?p:path.get(i-1);
                var next=i+1==path.size()?p:path.get(i+1);
                travelled+=Math.hypot(p.x-prev.x,p.z-prev.z);
                float heading=(float)Math.toDegrees(Math.atan2(prev.x-next.x,next.z-prev.z));
                keys.add(new Key(depart+turn+walk*(float)(travelled/route.length()),p,heading));
            }
            keys.add(new Key(end,points.getLast(),yawB));
            if (traffic==null || traffic.reserve(entering,keys,start,end,terrain.dimensions())) return keys;
        }
        return null;
    }

    private static void key(EntityTransformClip clip,float time,float x,float y,float z,float yaw) {
        var key=new EntityClipKeyframe(time,TimelineInterpolation.LINEAR);
        key.setChannels(EntityClipKeyframe.POSITION|EntityClipKeyframe.ROTATION);
        key.setPosition(x,y,z);
        key.setRotation(yaw,clip.getFromRot().y,clip.getFromRot().z);
        int size=clip.getKeyframes().size();
        clip.addKeyframe(key);
        if (clip.getKeyframes().size()!=size+1)
            throw new IllegalArgumentException("入退场关键帧时间过近，请增加时长");
    }
}
