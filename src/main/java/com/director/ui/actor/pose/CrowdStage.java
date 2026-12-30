package com.director.ui.actor.pose;

import com.director.actor.*;
import com.director.actor.path.ActorGroundTerrain;
import com.director.actor.query.ActorUsageQuery;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.timeline.commands.*;
import net.minecraft.util.math.Vec3d;
import java.util.*;

/** Staging is independent of animation assignment. Preview never registers an actor. */
final class CrowdStage {
    enum Shape { GRID, RING, SCATTER }
    record Layout(Shape shape,int count,float spacing,float clearance,int seed,float duration) {
        Layout {
            if (shape==null || count<2 || count>64 || !(spacing>=1 && spacing<=6) ||
                    !(clearance>=1 && clearance<=16) || !(duration>=1 && duration<=600))
                throw new IllegalArgumentException("群演站位参数无效");
        }
    }
    record Spot(float x,float y,float z,float yaw) {}
    record Plan(Layout layout,Vec3d center,float yaw,float start,List<Spot> spots) {}

    static Plan preview(Layout layout,Vec3d center,float yaw,float start,ActorGroundTerrain terrain,List<Vec3d> occupied) {
        if (!(start>=0 && Float.isFinite(start+layout.duration) && start+layout.duration>start) ||
                !Double.isFinite(center.x+center.y+center.z) || !Float.isFinite(yaw))
            throw new IllegalArgumentException("站位中心或播放头无效");
        var spots=new ArrayList<Spot>();
        var rng=new SplittableRandom(layout.seed);
        int cols=(int)Math.ceil(Math.sqrt(layout.count));
        double angle=Math.toRadians(yaw),sin=Math.sin(angle),cos=Math.cos(angle);
        // Spawn coordinates are floats, even when the terrain query uses doubles.
        double pad=4*Math.ulp((float)(Math.max(Math.abs(center.x),Math.abs(center.z))+100));
        double step=layout.spacing+pad, hole=layout.clearance+pad;
        double radius=Math.max(hole,step/(2*Math.sin(Math.PI/layout.count)));
        int attempts=layout.shape==Shape.SCATTER ? layout.count*48 : layout.count;
        for (int i=0;i<attempts && spots.size()<layout.count;i++) {
            double side,front;
            if (layout.shape==Shape.GRID) {
                int row=i/cols, width=Math.min(cols,layout.count-row*cols);
                side=(i%cols-(width-1)*.5)*step;
                front=hole+row*step;
            } else {
                boolean random=layout.shape==Shape.SCATTER;
                double theta=random ? rng.nextDouble()*2*Math.PI : i*2*Math.PI/layout.count;
                double r=random ? Math.sqrt(hole*hole+
                        rng.nextDouble()*step*step*layout.count*1.5) : radius;
                side=r*Math.sin(theta);
                front=r*Math.cos(theta);
            }
            float x=(float)(center.x+side*cos-front*sin),z=(float)(center.z+side*sin+front*cos);
            if (Math.hypot(x-center.x,z-center.z)+1e-5<layout.clearance ||
                    spots.stream().anyMatch(p->Math.hypot(x-p.x,z-p.z)+1e-5<layout.spacing)) continue;
            var floor=terrain.floor(x,z,center.y,2,8);
            if (floor.isEmpty()) continue;
            float y=(float)floor.getAsDouble();
            if (!terrain.clear(new Vec3d(x,y,z)) || occupied.stream().anyMatch(p->
                    Math.abs(p.y-y)<1.9 && Math.hypot(p.x-x,p.z-z)<1)) continue;
            float facing=(float)Math.toDegrees(Math.atan2(x-center.x,center.z-z));
            spots.add(new Spot(x,y,z,facing));
        }
        if (spots.size()!=layout.count)
            throw new IllegalArgumentException("可用站位 "+spots.size()+" / "+layout.count+"，请调整间距、中心或人数");
        return new Plan(layout,center,yaw,start,List.copyOf(spots));
    }

    static ActorGroup create(TimelineModel model,ActorRegistry registry,Plan plan,String base) {
        ActorMotionDrop.requireEditable(model);
        String name=base;
        for (int n=2;registry.hasGroupWithName(name);n++) name=base+" "+n;
        var group=new ActorGroup(name);
        group.setFormationType(switch(plan.layout.shape) {
            case GRID -> ActorGroup.FormationType.GRID;
            case RING -> ActorGroup.FormationType.CIRCLE;
            case SCATTER -> ActorGroup.FormationType.FREE;
        });
        group.setFormationSpacing(plan.layout.spacing);
        group.setRandomSeed(plan.layout.seed);
        var cast=new LinkedHashMap<Actor,TimelineTrack>();
        int index=1;
        for (var p:plan.spots) {
            String label;
            do { label=name+" #"+index++; } while (registry.hasActorWithName(label));
            var actor=new Actor(label,ActorType.PLAYER);
            actor.setShowNameTag(false);
            group.addActor(actor.getActorId());
            var track=new TimelineTrack(label,TrackType.ACTOR);
            var payload=track.getOrCreateActorTrackPayload();
            payload.setActorRef(ActorRef.of(actor));
            payload.setDisplayName(label);
            var spawn=new EntitySpawnClip("Spawn",plan.start,plan.start+plan.layout.duration);
            spawn.setPosition(p.x,p.y,p.z);
            spawn.setYawDeg(p.yaw);
            payload.addClip(spawn);
            if (!track.addClip(new EntityTimelineClip(spawn,payload.getColorRgba())))
                throw new IllegalArgumentException("无法准备演员轨道");
            cast.put(actor,track);
        }
        Runnable editable=()->{
            ActorMotionDrop.requireEditable(model);
            if (registry!=ActorRegistryManager.getInstance()) throw new IllegalArgumentException("工程已切换");
        };
        Runnable check=()->{
            editable.run();
            if (registry.containsGroup(group.getGroupId()) || registry.hasGroupWithName(group.getName()))
                throw new IllegalArgumentException("演员组已存在");
            cast.forEach((actor,track)->{
                if (registry.contains(actor.getActorId()) || registry.hasActorWithName(actor.getName()) ||
                        model.getAllTracks().contains(track) || !ActorUsageQuery.findTimelineTracksUsingActor(model,actor.getActorId()).isEmpty())
                    throw new IllegalArgumentException("演员或轨道已存在");
            });
        };
        var changes=new ArrayList<ActorAnimationAssetCommand.Change>();
        changes.add(new ActorAnimationAssetCommand.Change(ActorRegistryManager::scheduleSave,()->{}));
        for (var actor:cast.keySet()) changes.add(new ActorAnimationAssetCommand.Change(()->{
            if (registry.getActor(actor.getActorId()).orElse(null)==actor) registry.removeActor(actor.getActorId());
        },()->{
            if (!registry.addActorIfAbsent(actor)) throw new IllegalArgumentException("演员注册失败");
        }));
        changes.add(new ActorAnimationAssetCommand.Change(()->{
            if (registry.getGroup(group.getGroupId()).orElse(null)==group) registry.removeGroup(group.getGroupId());
        },()->{
            if (!registry.addGroupIfAbsent(group)) throw new IllegalArgumentException("演员组注册失败");
        }));
        for (var track:cast.values()) changes.add(new ActorAnimationAssetCommand.Change(()->{
            if (model.isSelected(track)) model.selectItem(track,true);
            for (var clip:track.getClips()) if (model.isSelected(clip)) model.selectItem(clip,true);
            if (model.getAllTracks().contains(track)) model.removeTrack(track);
        },()->model.addTrack(track)));
        changes.add(new ActorAnimationAssetCommand.Change(()->{
            editable.run();
            if (registry.getGroup(group.getGroupId()).orElse(null)!=group || group.size()!=cast.size())
                throw new IllegalArgumentException("演员组已变化");
            cast.forEach((actor,track)->{
                var id=actor.getActorId();
                if (registry.getActor(id).orElse(null)!=actor || !group.containsActor(id) ||
                        !model.getAllTracks().contains(track) || track.getActorTrackPayload()==null || !id.equals(track.getActorTrackPayload().getActorId()) ||
                        track.isLocked() || track.getClips().size()!=1 ||
                        registry.getAllGroups().stream().anyMatch(g->g!=group && g.containsActor(id)) ||
                        ActorUsageQuery.findTimelineTracksUsingActor(model,id).stream().anyMatch(t->t!=track))
                    throw new IllegalArgumentException("群演已被修改或引用，无法撤销");
            });
        },ActorRegistryManager::scheduleSave));
        var command=new ActorAnimationAssetCommand(model,"创建群演与站位",check,changes);
        if (TimelineCommandBridge.execute(command)!=TimelineCommand.Result.APPLIED)
            throw new IllegalArgumentException("未创建群演");
        return group;
    }
}
