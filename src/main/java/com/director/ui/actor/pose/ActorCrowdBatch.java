package com.director.ui.actor.pose;

import com.director.actor.animation.asset.*;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.timeline.commands.*;
import com.director.ui.actor.pose.ActorAnimationAssetCommand.Change;
import java.util.*;

/** A complete cast is identified by its batch, never by the current group membership. */
record ActorCrowdBatch(UUID id,EntityAnimationClip.CrowdSetup setup,ActorCrowd.Gaze gaze,
                       Map<TimelineTrack,Member> members) {
    record Member(EntityAnimationClip clip,EntityLookAtClip look,EntityTransformClip placement) {
        Set<EntityClip> excluded() {
            var result=new HashSet<EntityClip>();
            result.add(clip);
            if (look!=null) result.add(look);
            if (placement!=null) result.add(placement);
            return Set.copyOf(result);
        }
    }

    static ActorCrowdBatch selected(TimelineModel model) {
        UUID id=null;
        for (var item:model.getSelectedItems()) {
            if (!(item instanceof EntityTimelineClip wrapper)) return null;
            var next=wrapper.getEntityClip().getGroupBatchId();
            if (next==null || id!=null && !id.equals(next)) return null;
            id=next;
        }
        return id==null?null:resolve(model,id);
    }

    private static ActorCrowdBatch resolve(TimelineModel model,UUID id) {
        var members=new LinkedHashMap<TimelineTrack,Member>();
        EntityAnimationClip.CrowdSetup setup=null;
        ActorCrowd.Gaze gaze=null;
        for (var track:model.getAllTracks()) {
            var payload=track.getActorTrackPayload();
            if (payload==null) continue;
            EntityAnimationClip motion=null;
            EntityLookAtClip look=null;
            EntityTransformClip placement=null;
            for (var clip:payload.getClips()) {
                if (!id.equals(clip.getGroupBatchId())) continue;
                if (clip.getTimelineClip()==null || clip.getTimelineClip().getParentTrack()!=track) return null;
                if (clip instanceof EntityAnimationClip m && motion==null && m.getCrowdSetup()!=null) motion=m;
                else if (clip instanceof EntityTransformClip t && placement==null) placement=t;
                else if (clip instanceof EntityLookAtClip l && look==null) look=l;
                else return null;
            }
            if (motion==null && look==null && placement==null) continue;
            if (motion==null || setup!=null && !setup.equals(motion.getCrowdSetup())) return null;
            setup=motion.getCrowdSetup();
            if (setup.gaze()!=(look!=null)) return null;
            if (look!=null) {
                ActorCrowd.Gaze next;
                try { next=SoloStaging.gaze(look); }
                catch (IllegalArgumentException invalid) { return null; }
                if (gaze!=null && !gaze.equals(next)) return null;
                gaze=next;
            }
            if ((setup.formation()!=null)!=(placement!=null)) return null;
            members.put(track,new Member(motion,look,placement));
        }
        if (setup==null || members.size()<2 || members.size()!=setup.members()) return null;
        return new ActorCrowdBatch(id,setup,gaze,Collections.unmodifiableMap(members));
    }

    ActorCrowd.Settings settings() {
        return new ActorCrowd.Settings(ActorCrowd.Scene.valueOf(Objects.requireNonNullElse(setup.scene(),"")),
                setup.seed(),setup.delay(),setup.variation(),setup.speed(),setup.repeats(),setup.mix());
    }

    List<TimelineTrack> tracks() { return List.copyOf(members.keySet()); }

    void check(TimelineModel model,List<ActorCrowd.Part> parts,ActorCrowd.Gaze next) {
        if (!equals(resolve(model,id)) || parts.size()!=members.size() ||
                !parts.stream().map(ActorCrowd.Part::track).collect(java.util.stream.Collectors.toSet()).equals(members.keySet()))
            throw new IllegalArgumentException("群演成员已变化，请重新载入");
        for (var p:parts) {
            var member=members.get(p.track());
            var m=member.clip();
            var original=ActorCrowd.assignment(p.actor(),settings());
            float start=setup.origin()+original.delay();
            float end=start+original.recipe().duration()/setup.speed();
            if (p.origin()!=setup.origin() || m.getSpeed()!=setup.speed() || m.hasEvents() || m.isLoop()
                    || m.getSource()!=EntityAnimationClip.AnimationSource.CUSTOM)
                throw new IllegalArgumentException("请先处理手动修改的群演动作");
            for (var clip:member.excluded()) {
                if (clip==member.placement()) continue;
                if (clip.isMuted() || !clip.getKeyframes().isEmpty() || clip.getSourceOffset()!=0 ||
                        clip.getStoredSourceLength()!=null || clip.getStartTime()!=start || clip.getEndTime()!=end)
                    throw new IllegalArgumentException("群演片段已移动、裁剪、静音或包含关键帧");
            }
        }
        CrowdFormation.checkOriginal(this);
        ActorCrowd.check(model,parts,next,this);
    }

    void verifyAssets(AnimationAssetLibrary library,List<ActorCrowd.Part> parts) {
        for (var p:parts) {
            var clip=members.get(p.track()).clip();
            var asset=library.find(clip.getAnimationId()).orElseThrow(()->new IllegalArgumentException("群演动作缺失"));
            var expected=ActorCrowd.assignment(p.actor(),settings()).recipe().bake(asset.id(),asset.name(),p.rig());
            if (!PerformanceEventEdits.matchesExceptMarkers(asset,expected))
                throw new IllegalArgumentException(p.name()+" 的动作资产已单独编辑，请保留原片段");
        }
    }

    void apply(TimelineModel model,AnimationAssetLibrary library,List<ActorCrowd.Part> parts,ActorCrowd.Gaze next,
               java.util.function.Function<com.director.actor.animation.ActorPerformance,String> label) {
        apply(model,library,parts,next,label,null);
    }

    void apply(TimelineModel model,AnimationAssetLibrary library,List<ActorCrowd.Part> parts,ActorCrowd.Gaze next,
               java.util.function.Function<com.director.actor.animation.ActorPerformance,String> label,CrowdFormation formation) {
        apply(model,library,parts,next,label,formation,PerformanceEventEdits.Batch.EMPTY);
    }

    void apply(TimelineModel model,AnimationAssetLibrary library,List<ActorCrowd.Part> parts,ActorCrowd.Gaze next,
               java.util.function.Function<com.director.actor.animation.ActorPerformance,String> label,CrowdFormation formation,
               PerformanceEventEdits.Batch events) {
        Runnable validate=()->{
            ActorMotionDrop.requireEditable(model);
            events.requireCast(members.values().stream().map(Member::clip).toList());
            if (library.isReadOnlySnapshot()) throw new IllegalArgumentException("动画库只读");
            check(model,parts,next);
            verifyAssets(library,parts);
            if (!events.choices().isEmpty()) for (var part:parts) {
                var clip=members.get(part.track()).clip();
                var old=library.find(clip.getAnimationId()).orElseThrow();
                if (!events.choices().get(clip).review().matches(old,part.recipe()))
                    throw new IllegalArgumentException("群演事件已变化，请重新检查");
            }
            if (formation!=null) formation.validate(this,parts);
        };
        validate.run();
        var changes=new ArrayList<Change>();
        for (var p:parts) {
            var member=members.get(p.track());
            var m=member.clip();
            var placement=formation==null?null:formation.clips().get(p.track());
            if (member.placement()!=null) {
                var previous=member.placement();
                var wrapper=previous.getTimelineClip();
                changes.add(new Change(()->{
                    p.payload().addClip(previous);
                    if (!p.track().addClip(wrapper)) throw new IllegalArgumentException("无法恢复站位");
                },()->{
                    if (model.isSelected(wrapper)) model.selectItem(m.getTimelineClip(),false);
                    p.track().removeClip(wrapper);
                    p.payload().removeClip(previous.getId());
                }));
            }
            if (placement!=null) ActorMotionDrop.appendClip(model,p.track(),placement,id,changes);
            var old=library.find(m.getAnimationId()).orElseThrow();
            float from=m.getStartTime(),until=m.getEndTime();
            String name=m.getName();
            boolean automatic=name.equals(old.name());
            boolean shared=ActorAnimationAssetEditing.referenceCount(model,old.id())>1;
            String key=shared?"project:crowd_"+UUID.randomUUID():old.id();
            var asset=p.recipe().bake(key,p.name()+" · "+label.apply(p.recipe().preset()),p.rig());
            events.apply(m,old,asset);
            if (shared) {
                changes.add(new Change(()->{
                    if (library.find(key).orElse(null)==asset) ActorAnimationAssetEditing.removeOwned(model,library,asset);
                },()->{
                    if (!library.addIfAbsent(asset)) throw new IllegalArgumentException("群演动作 ID 冲突");
                }));
            } else {
                changes.add(new Change(()->library.register(old),()->{
                    if (ActorAnimationAssetEditing.referenceCount(model,key)!=1)
                        throw new IllegalArgumentException("群演动作引用已变化");
                    library.register(asset);
                }));
            }
            changes.add(new Change(()->{
                m.setAnimationId(old.id()); m.setName(name); m.setSpeed(setup.speed());
                m.setTimeRange(from,until); m.setCrowdSetup(setup);
            },()->{
                m.setAnimationId(key); m.setSpeed(p.speed()); m.setTimeRange(p.start(),p.end());
                m.setCrowdSetup(p.setup(parts.size(),next!=null,formation));
                if (automatic) m.setName(asset.name());
            }));
            var look=member.look();
            if (look==null && next!=null) ActorMotionDrop.appendClip(model,p.track(),next.create(p),id,changes);
            else if (look!=null && next==null) {
                var wrapper=look.getTimelineClip();
                changes.add(new Change(()->{
                    p.payload().addClip(look);
                    if (!p.track().addClip(wrapper)) throw new IllegalArgumentException("无法恢复群演注视");
                },()->{
                    if (model.isSelected(wrapper)) model.selectItem(m.getTimelineClip(),false);
                    p.track().removeClip(wrapper);
                    p.payload().removeClip(look.getId());
                }));
            } else if (look!=null) {
                changes.add(new Change(()->update(look,gaze,from,until),()->update(look,next,p.start(),p.end())));
            }
        }
        var command=new ActorAnimationAssetCommand(model,"重新编排群演",validate,changes);
        if (TimelineCommandBridge.execute(command)!=TimelineCommand.Result.APPLIED)
            throw new IllegalArgumentException("群演未更新");
    }

    private static void update(EntityLookAtClip look,ActorCrowd.Gaze gaze,float start,float end) {
        look.setTimeRange(start,end);
        look.setMode(gaze.target()==null?EntityLookAtClip.TargetMode.CAMERA:EntityLookAtClip.TargetMode.ENTITY_UUID);
        look.setTargetEntityUuid(gaze.target());
        look.setStrength(gaze.strength());
    }
}
