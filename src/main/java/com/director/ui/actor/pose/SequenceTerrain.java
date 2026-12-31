package com.director.ui.actor.pose;

import com.director.actor.ActorRegistryManager;
import com.director.actor.path.ActorCollisionDimensions;
import com.director.actor.path.ActorGroundTerrain;
import com.director.actor.path.GroundRoute;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.ui.actor.path.ActorPathGroundProjection;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.List;
import java.util.UUID;

/** Terrain snapshots are reused only for UI previews. A commit always has its own resolver. */
final class SequenceTerrain {
    private record Key(List<Vec3d> points,ActorCollisionDimensions dimensions) {}
    private final HashMap<Key,ActorPathGroundProjection.Result> cache=new HashMap<>();
    private long refreshed;
    private java.lang.ref.WeakReference<Object> world=new java.lang.ref.WeakReference<>(null);
    private final GroundRoute.Terrain testTerrain;

    SequenceTerrain() { this(null); }
    SequenceTerrain(GroundRoute.Terrain terrain) { testTerrain=terrain; }

    static Vec3d vec(Vector3f v) { return new Vec3d(v.x,v.y,v.z); }

    ActorPathGroundProjection.Result project(UUID actor,Vector3f scale,Vector3f from,Vector3f to) {
        return project(actor,scale,List.of(from,to));
    }

    ActorPathGroundProjection.Result project(UUID actor,Vector3f scale,List<Vector3f> points) {
        if (testTerrain!=null) return project(points,testTerrain);
        var client=MinecraftClient.getInstance();
        if (client==null || client.world==null) throw new IllegalArgumentException("贴地移动需要已加载的世界");
        var dimensions=ActorCollisionDimensions.forActor(
                ActorRegistryManager.getInstance().getActor(actor).orElse(null),scale);
        long now=System.nanoTime();
        if (world.get()!=client.world || now-refreshed>=500_000_000L || cache.size()>=256) {
            cache.clear();
            refreshed=now;
            world=new java.lang.ref.WeakReference<>(client.world);
        }
        return cache.computeIfAbsent(new Key(points.stream().map(SequenceTerrain::vec).toList(),dimensions),
                k->project(points,new ActorGroundTerrain(client.world,dimensions)));
    }

    private static ActorPathGroundProjection.Result project(List<Vector3f> points,GroundRoute.Terrain terrain) {
        var from=points.getFirst();
        // Disallow a snap to a different floor at the start of a sequence.
        if (terrain.floor(from.x,from.z,from.y,.6,1.25).isEmpty())
            return new ActorPathGroundProjection.Result(List.of(),"起点附近没有可站立地面或区块未加载",true);
        return ActorPathGroundProjection.project(points,ActorRouteClip.InterpolationMode.LINEAR,terrain);
    }

    static final class Blocked extends IllegalArgumentException {
        final List<SequenceRoutes.Segment> completed;
        final List<Vector3f> reachable;
        final Vector3f from,scale,goal;
        final float seconds;
        int role=-1;
        Blocked(Vector3f from,Vector3f scale,float seconds,List<SequenceRoutes.Segment> completed,List<Vector3f> reachable,Vector3f goal,String reason) {
            super("移动 "+(completed.size()+1)+" 无法贴地完成："+reason);
            this.from=new Vector3f(from);
            this.scale=new Vector3f(scale);
            this.seconds=seconds;
            this.completed=List.copyOf(completed);
            this.reachable=List.copyOf(reachable);
            this.goal=new Vector3f(goal);
        }
    }
}
