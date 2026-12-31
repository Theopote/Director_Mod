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
                Recipe recipe,float start,float end,float speed,Settings settings,float origin) {
        Part(TimelineTrack track,ActorTrack payload,UUID actor,String name,RigDefinition rig,
             Recipe recipe,float start,float end,float speed) {
            this(track,payload,actor,name,rig,recipe,start,end,speed,null,start);
        }
        EntityAnimationClip.CrowdSetup setup(int count,boolean gaze,CrowdFormation formation) {
            return new EntityAnimationClip.CrowdSetup(settings.scene.name(),settings.seed,settings.delay,
                    settings.variation,settings.speed,settings.repeats,settings.mix,origin,count,gaze,formation==null?null:formation.settings());
        }
    }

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
            var assignment=assignment(id,settings);
            var recipe=assignment.recipe();
            float from=start+assignment.delay();
            parts.add(new Part(track,payload,id,actor.getName(),rig,recipe,from,from+recipe.duration()/settings.speed,settings.speed,settings,start));
        }
        parts.sort(Comparator.comparingDouble(Part::start).thenComparing(Part::actor));
        return List.copyOf(parts);
    }

    static int shiftSeed(int seed,int delta) { return Math.floorMod(seed+delta,10000); }

    static float lastEnd(List<Part> parts) {
        float end=parts.getFirst().end();
        for (var part:parts) end=Math.max(end,part.end());
        return end;
    }

    record Assignment(Recipe recipe,float delay) {}
    static Assignment assignment(UUID id,Settings settings) {
        var rng=new SplittableRandom(id.getMostSignificantBits() ^ Long.rotateLeft(id.getLeastSignificantBits(),23)
                ^ Integer.toUnsignedLong(settings.seed));
        var variants=settings.scene.variants;
        int pick=rng.nextInt(variants.size());
        boolean mirror=rng.nextBoolean();
        float delay=rng.nextFloat()*settings.delay;
        float amplitude=1+(2*rng.nextFloat()-1)*settings.variation;
        var recipe=new Recipe(variants.get(settings.mix ? pick : 0),amplitude,settings.repeats,
                settings.mix && mirror,0,.2f,.2f);
        return new Assignment(recipe,delay);
    }

    record Gaze(UUID target,float strength) {
        Gaze {
            if (!(strength>0 && strength<=1)) throw new IllegalArgumentException("注视强度无效");
        }

        List<TimelineTrack> excludeTarget(List<TimelineTrack> tracks) {
            if (target==null) return tracks;
            return tracks.stream().filter(t->t.getActorTrackPayload()==null ||
                    !target.equals(t.getActorTrackPayload().getActorId())).toList();
        }

        void validateTarget(TimelineModel model,List<Part> parts) {
            if (target==null) return;
            var matches=model.getAllTracks().stream().filter(t->t.getType()==TrackType.ACTOR && !t.isMuted()
                    && t.getActorTrackPayload()!=null && t.getActorTrackPayload().isEnabled()
                    && target.equals(t.getActorTrackPayload().getActorId())).toList();
            if (matches.size()!=1 || ActorRegistryManager.getInstance().getActor(target).isEmpty())
                throw new IllegalArgumentException("注视目标需要唯一启用的演员轨道");
            var payload=matches.getFirst().getActorTrackPayload();
            for (var part:parts) {
                if (target.equals(part.actor)) throw new IllegalArgumentException("演员不能注视自己");
                var spawn=payload.findSpawnClipAt(part.start);
                if (spawn==null || !spawn.isVisibleOnSpawn() || spawn.getEndTime()<part.end ||
                        !payload.isPresentAt(part.start) ||
                        payload.hasCompletedDespawn(part.start,spawn,EntityDespawnClip.DespawnMode.HIDE))
                    throw new IllegalArgumentException("注视目标在表演期间不可见");
                for (var item:payload.getClips())
                    if ((item instanceof EntityDespawnClip || item instanceof EntitySpawnClip && item!=spawn)
                            && overlaps(item,part)) throw new IllegalArgumentException("注视目标在表演期间切换或退场");
            }
        }

        private boolean overlaps(EntityClip item,Part part) {
            return !item.isMuted() && item.getStartTime()<part.end && item.getEndTime()>part.start;
        }

        void checkMember(Part part) { checkMember(part,null); }

        void checkMember(Part part,EntityLookAtClip existing) {
            for (var item:part.payload.getClips()) {
                if (item==existing || !overlaps(item,part)) continue;
                if (item instanceof EntityLookAtClip ||
                        item instanceof EntitySpawnClip spawn && spawn.getLookTargets().stream().anyMatch(t->overlaps(t,part)) ||
                        item instanceof ActorRelationClip relation && relation.isMaintainLookAt())
                    throw new IllegalArgumentException("已有注视，请保留原注视或更换时段");
            }
        }

        EntityLookAtClip create(Part part) {
            var look=EntityLookAtClip.authored("LookAt",part.start,part.end);
            look.setMode(target==null ? EntityLookAtClip.TargetMode.CAMERA : EntityLookAtClip.TargetMode.ENTITY_UUID);
            look.setTargetEntityUuid(target);
            look.setStrength(strength);
            return look;
        }
    }

    static void check(TimelineModel model,List<Part> parts,Gaze gaze) {
        check(model,parts,gaze,null);
    }

    static void check(TimelineModel model,List<Part> parts,Gaze gaze,ActorCrowdBatch batch) {
        if (gaze!=null) gaze.validateTarget(model,parts);
        for (var p:parts) {
            try {
                var member=batch==null?null:batch.members().get(p.track());
                ActorMotionDrop.validateTrack(model,p.track,p.payload,p.actor,p.start,p.end,member==null?null:member.clip());
                if (gaze!=null) gaze.checkMember(p,member==null?null:member.look());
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
        insert(model,library,parts,label,null);
    }

    static void insert(TimelineModel model,AnimationAssetLibrary library,List<Part> parts,
                       Function<ActorPerformance,String> label,Gaze gaze) {
        insert(model,library,parts,label,gaze,null);
    }

    static void insert(TimelineModel model,AnimationAssetLibrary library,List<Part> parts,
                       Function<ActorPerformance,String> label,Gaze gaze,CrowdFormation formation) {
        var batch=UUID.randomUUID();
        var changes=new ArrayList<ActorAnimationAssetCommand.Change>();
        var ids=new ArrayList<String>();
        Runnable preflight=()->{
            ActorMotionDrop.requireEditable(model);
            if (parts.size()<2 || library.isReadOnlySnapshot()) throw new IllegalArgumentException("无法编辑群演");
            check(model,parts,gaze);
            if (formation!=null) formation.validate(null,parts);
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
            clip.setCrowdSetup(p.setup(parts.size(),gaze!=null,formation));
            changes.add(new ActorAnimationAssetCommand.Change(()->{
                if (library.find(id).orElse(null)==motion) ActorAnimationAssetEditing.removeOwned(model,library,motion);
            },()->{
                if (!library.addIfAbsent(motion)) throw new IllegalArgumentException("群演动作 ID 冲突");
            }));
            ActorMotionDrop.appendClip(model,p.track,clip,batch,changes);
            if (formation!=null) ActorMotionDrop.appendClip(model,p.track,formation.clips().get(p.track),batch,changes);
            if (gaze!=null) ActorMotionDrop.appendClip(model,p.track,gaze.create(p),batch,changes);
        }
        var command=new ActorAnimationAssetCommand(model,"插入群体表演",preflight,changes);
        if (TimelineCommandBridge.execute(command)!=TimelineCommand.Result.APPLIED)
            throw new IllegalArgumentException("群体表演未插入");
    }
}
