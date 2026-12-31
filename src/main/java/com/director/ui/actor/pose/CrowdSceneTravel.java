package com.director.ui.actor.pose;

import com.director.actor.path.ActorGroundTerrain;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.entity.EntityTransformClip;
import net.minecraft.util.math.Vec3d;
import java.util.*;
import java.util.function.Function;

/** Derive home positions in this world; no terrain or absolute coordinates enter the pack. */
final class CrowdSceneTravel {
    static List<EntityTransformClip> plan(CrowdScene scene,CrowdStage.Plan stage,
            Function<CrowdWardrobe.Look,ActorGroundTerrain> terrain,List<Vec3d> occupied) {
        if (scene==null || !scene.travel().active()) return List.of();
        var motion=scene.travel();
        var cues=scene.schedule(stage);
        float end=cues.stream().map(CrowdScene.Cue::end).max(Float::compare).orElseThrow();
        var traffic=motion.avoidance()?new CrowdTraffic():null;
        var clips=new ArrayList<EntityTransformClip>();
        var busy=new ArrayList<>(occupied);
        for (var spot:stage.spots()) {
            var ground=terrain.apply(spot.look());
            double angle=Math.toRadians(spot.yaw());
            float x=(float)(spot.x()+Math.sin(angle)*motion.distance());
            float z=(float)(spot.z()-Math.cos(angle)*motion.distance());
            String label="#"+(clips.size()+1);
            var floor=ground.floor(x,z,spot.y(),2,8);
            if (floor.isEmpty()) throw new IllegalArgumentException(label+" 缺少可用的进退场原位");
            float y=(float)floor.getAsDouble();
            var home=new Vec3d(x,y,z);
            if (!ground.clear(home) || busy.stream().anyMatch(p->Math.abs(p.y-y)<2*spot.look().scale()
                    && Math.hypot(p.x-x,p.z-z)<1))
                throw new IllegalArgumentException(label+" 的进退场原位被占用，请调整距离或队形");
            busy.add(home);
            var spawn=new EntitySpawnClip(label,stage.start(),stage.start()+stage.layout().duration());
            spawn.setPosition(x,y,z);
            spawn.setYawDeg(spot.yaw());
            var clip=new EntityTransformClip(label,stage.start(),end+motion.exit());
            clip.setFromPos(spot.x(),spot.y(),spot.z());
            clip.setToPos(spot.x(),spot.y(),spot.z());
            clip.setFromRot(spot.yaw(),0,0);
            clip.setToRot(spot.yaw(),0,0);
            float scale=spot.look().scale();
            clip.setFromScale(scale,scale,scale);
            clip.setToScale(scale,scale,scale);
            CrowdTransit.bake(clip,spawn,stage.start()+motion.entrance(),end,
                    motion.stagger()*clips.size()/(stage.spots().size()-1),ground,label,traffic);
            clips.add(clip);
        }
        return List.copyOf(clips);
    }

    static boolean same(List<EntityTransformClip> a,List<EntityTransformClip> b) {
        if (a.size()!=b.size()) return false;
        for (int i=0;i<a.size();i++)
            if (!a.get(i).currentPosition().equals(b.get(i).currentPosition())) return false;
        return true;
    }
}
