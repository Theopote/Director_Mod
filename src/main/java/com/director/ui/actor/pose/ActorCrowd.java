package com.director.ui.actor.pose;

import com.director.actor.*;
import com.director.actor.animation.ActorPerformance;
import com.director.actor.animation.AnimationLibrary;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.rig.skeleton.*;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.timeline.commands.*;
import java.util.*;
import java.util.function.Function;
import static com.director.actor.animation.ActorPerformance.*;

/** Deterministic casting for existing actors. Only the commit step creates project assets. */
final class ActorCrowd {
    enum Scene {
        CHEER(APPLAUSE,CELEBRATION,FESTIVAL),
        AUDIENCE(WATCH,REACT,BRIEFING),
        PARTY(FESTIVAL,GREETING,CELEBRATION);
        final List<ActorPerformance> variants;
        Scene(ActorPerformance... variants) { this.variants=List.of(variants); }
    }

    record Settings(Scene scene,int seed,float delay,float variation,float speed,int repeats,boolean mix) {
        Settings {
            if (scene==null || !(delay>=0 && delay<=5 && variation>=0 && variation<=.5f && speed>=.25f && speed<=4)
                    || repeats<1 || repeats>8) throw new IllegalArgumentException("群演参数无效");
        }
    }

    record Part(TimelineTrack track,ActorTrack payload,UUID actor,String name,RigDefinition rig,
                Recipe recipe,float start,float end,float speed) {}

    static List<TimelineTrack> tracks(TimelineModel model,ActorGroup group) {
        var selected=new LinkedHashSet<TimelineTrack>();
        if (group==null) {
            for (var item:model.getSelectedItems()) {
                var t=item instanceof TimelineTrack track ? track : item instanceof TimelineClip c ? c.getParentTrack() : null;
                if (t!=null && t.getType()==TrackType.ACTOR) selected.add(t);
            }
        } else {
            var byActor=new HashMap<UUID,List<TimelineTrack>>();
            for (var t:model.getAllTracks()) {
                var p=t.getActorTrackPayload();
                if (t.getType()==TrackType.ACTOR && p!=null && p.getActorId()!=null)
                    byActor.computeIfAbsent(p.getActorId(),k->new ArrayList<>()).add(t);
            }
            for (var id:group.getActorIds()) {
                var matches=byActor.getOrDefault(id,List.of());
                if (matches.size()!=1) {
                    String name=ActorRegistryManager.getInstance().getActor(id).map(Actor::getName).orElse(id.toString());
                    throw new IllegalArgumentException(name+" 需要唯一的演员轨道，或改用时间线多选");
                }
                selected.add(matches.getFirst());
            }
        }
        return List.copyOf(selected);
    }

    static List<Part> plan(List<TimelineTrack> tracks,float start,Settings settings) {
        if (!(start>=0 && Float.isFinite(start))) throw new IllegalArgumentException("播放头时间无效");
        if (tracks.size()<2) throw new IllegalArgumentException("请至少选择两名演员");
        var ids=new HashSet<UUID>();
        var parts=new ArrayList<Part>();
        for (var track:tracks) {
            var payload=track.getActorTrackPayload();
            if (track.getType()!=TrackType.ACTOR || payload==null || payload.getActorId()==null)
                throw new IllegalArgumentException(track.getName()+" 未绑定演员");
            UUID id=payload.getActorId();
            var actor=ActorRegistryManager.getInstance().getActor(id)
                    .orElseThrow(()->new IllegalArgumentException(track.getName()+" 的演员不存在"));
            if (!ids.add(id)) throw new IllegalArgumentException(actor.getName()+" 重复参与，请只选一条轨道");
            var rig=ActorRigCompatibility.resolveRig(actor).orElse(null);
            if (rig!=HumanoidRig.DEFINITION && rig!=ArticulatedPlayerRig.DEFINITION)
                throw new IllegalArgumentException(actor.getName()+" 需要标准人形或关节玩家骨骼");
            var rng=new SplittableRandom(id.getMostSignificantBits() ^ Long.rotateLeft(id.getLeastSignificantBits(),23)
                    ^ Integer.toUnsignedLong(settings.seed));
            var variants=settings.scene.variants;
            int pick=rng.nextInt(variants.size());
            boolean mirror=rng.nextBoolean();
            float delay=rng.nextFloat()*settings.delay;
            float amplitude=1+(2*rng.nextFloat()-1)*settings.variation;
            var recipe=new Recipe(variants.get(settings.mix ? pick : 0),amplitude,settings.repeats,
                    settings.mix && mirror,0,.2f,.2f);
            float from=start+delay;
            parts.add(new Part(track,payload,id,actor.getName(),rig,recipe,from,from+recipe.duration()/settings.speed,settings.speed));
        }
        parts.sort(Comparator.comparingDouble(Part::start).thenComparing(Part::actor));
        return List.copyOf(parts);
    }

    static void check(TimelineModel model,List<Part> parts) {
        for (var p:parts) {
            try {
                ActorMotionDrop.validateTrack(model,p.track,p.payload,p.actor,p.start,p.end,null);
                var actor=ActorRegistryManager.getInstance().getActor(p.actor).orElse(null);
                if (ActorRigCompatibility.resolveRig(actor).orElse(null)!=p.rig)
                    throw new IllegalArgumentException("演员或骨骼已变化");
            } catch (IllegalArgumentException conflict) {
                throw new IllegalArgumentException(p.name+" · "+conflict.getMessage(),conflict);
            }
        }
    }

    static void insert(TimelineModel model,AnimationAssetLibrary library,List<Part> parts,
                       Function<ActorPerformance,String> label) {
        var batch=UUID.randomUUID();
        var changes=new ArrayList<ActorAnimationAssetCommand.Change>();
        var ids=new ArrayList<String>();
        Runnable preflight=()->{
            ActorMotionDrop.requireEditable(model);
            if (parts.size()<2 || library.isReadOnlySnapshot()) throw new IllegalArgumentException("无法编辑群演");
            check(model,parts);
            for (String id:ids) if (library.contains(id) || AnimationLibrary.getInstance().get(id).isPresent())
                throw new IllegalArgumentException("动作 ID 已被占用 "+id);
        };
        preflight.run();
        for (var p:parts) {
            String id="project:crowd_"+batch+"_"+ids.size();
            ids.add(id);
            var motion=p.recipe.bake(id,p.name+" · "+label.apply(p.recipe.preset()),p.rig);
            var clip=new EntityAnimationClip(motion.name(),p.start,p.end);
            clip.setSource(EntityAnimationClip.AnimationSource.CUSTOM);
            clip.setAnimationId(id);
            clip.setSpeed(p.speed);
            clip.setLoop(false);
            changes.add(new ActorAnimationAssetCommand.Change(()->{
                if (library.find(id).orElse(null)==motion) ActorAnimationAssetEditing.removeOwned(model,library,motion);
            },()->{
                if (!library.addIfAbsent(motion)) throw new IllegalArgumentException("群演动作 ID 冲突");
            }));
            ActorMotionDrop.appendClip(model,p.track,clip,batch,changes);
        }
        var command=new ActorAnimationAssetCommand(model,"插入群体表演",preflight,changes);
        if (TimelineCommandBridge.execute(command)!=TimelineCommand.Result.APPLIED)
            throw new IllegalArgumentException("群体表演未插入");
    }
}
