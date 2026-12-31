package com.director.ui.actor.pose;

import com.director.actor.ActorRegistryManager;
import com.director.actor.path.ActorCollisionDimensions;
import com.director.actor.path.ActorGroundTerrain;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.EntityTransformClip;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import java.util.*;

/** Validate the actual timed route polylines, including waits at the first and last marks. */
final class EnsembleGround {
    private EnsembleGround() {}

    static ActorGroundTerrain terrain(TimelineTrack track,Vector3f scale) {
        var client=MinecraftClient.getInstance();
        if (client==null || client.world==null) throw new IllegalArgumentException("贴地站位需要已加载的世界");
        var actor=ActorRegistryManager.getInstance().getActor(track.getActorTrackPayload().getActorId()).orElse(null);
        var size=ActorCollisionDimensions.forActor(actor,scale);
        if (size.width()>32 || size.height()>64) throw new IllegalArgumentException("演员尺寸超出站位检测范围");
        return new ActorGroundTerrain(client.world,size);
    }

    static float floor(ActorGroundTerrain terrain,float x,float y,float z,int index) {
        var floor=terrain.floor(x,z,y,1.25,4);
        if (floor.isEmpty() || !terrain.clear(new Vec3d(x,(float)floor.getAsDouble(),z)))
            throw new IllegalArgumentException((char)('A'+index)+" 角附近没有可站立地面、净空不足或区块未加载");
        return (float)floor.getAsDouble();
    }

    static CrowdTraffic.Reservation path(EntityTransformClip mark,List<SequenceRoutes.Segment> segments,
                                         ActorCollisionDimensions size) {
        var keys=new ArrayList<CrowdTraffic.Key>();
        keys.add(new CrowdTraffic.Key(mark.getStartTime(),SequenceTerrain.vec(mark.getFromPos()),0));
        for (var segment:segments) {
            if (segment.start()>keys.getLast().time())
                keys.add(new CrowdTraffic.Key(segment.start(),SequenceTerrain.vec(segment.from()),0));
            float distance=0;
            for (int j=1;j<segment.points().size();j++) {
                var point=segment.points().get(j);
                distance+=point.distance(segment.points().get(j-1));
                float time=j==segment.points().size()-1?segment.end():
                        segment.start()+(segment.end()-segment.start())*(distance/segment.length());
                if (time>keys.getLast().time()) keys.add(new CrowdTraffic.Key(time,SequenceTerrain.vec(point),0));
            }
        }
        if (mark.getEndTime()>keys.getLast().time())
            keys.add(new CrowdTraffic.Key(mark.getEndTime(),keys.getLast().point(),0));
        return new CrowdTraffic.Reservation(keys,size);
    }

    static void check(List<TimelineTrack> tracks,Map<TimelineTrack,EntityTransformClip> marks,
                      Map<TimelineTrack,List<SequenceRoutes.Segment>> paths) {
        if (marks.isEmpty() || !marks.get(tracks.getFirst()).getEnsemblePosition().formation().grounded()) return;
        var cast=new ArrayList<CrowdTraffic.Reservation>();
        for (var track:tracks) {
            var mark=marks.get(track);
            var ground=terrain(track,mark.getFromScale());
            cast.add(path(mark,paths.get(track),ground.dimensions()));
        }
        checkCast(cast);
    }

    static void checkCast(List<CrowdTraffic.Reservation> cast) {
        for (int i=0;i<cast.size();i++) for (int j=0;j<i;j++)
            if (CrowdTraffic.overlap(cast.get(j),cast.get(i)))
                throw new IllegalArgumentException((char)('A'+j)+" 与 "+(char)('A'+i)+" 角的站位或走位冲突，请调整位置或出场时间");
    }
}
