package com.director.ui.actor.pose;

import com.director.actor.animation.asset.*;
import com.director.actor.animation.pack.EnsembleTemplate;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.timeline.commands.*;
import com.director.ui.actor.pose.ActorAnimationAssetCommand.Change;
import java.util.*;

/** An edit keeps the original actor assignments, motion identities and time origin. */
record EnsembleUpdate(EnsembleDraft source,AnimationAssetLibrary library,PerformanceEventEdits.Batch events) {
    EnsembleUpdate(EnsembleDraft source,AnimationAssetLibrary library) {
        this(source,library,PerformanceEventEdits.Batch.EMPTY);
    }
    record Cue(EnsemblePanel.Part part,SoloStaging.Plan plan,List<SequenceRoutes.Segment> paths,
               EntityLookAtClip look,Set<EntityClip> excluded,EntityTransformClip mark) {}

    private static IllegalArgumentException edited() {
        return new IllegalArgumentException("原编排或路径已单独修改，请重新回载或在空闲时段插入副本");
    }

    static List<Cue> prepare(TimelineModel model,EnsembleTemplate template,List<TimelineTrack> tracks,
                             float origin,EnsembleUpdate edit) {
        var cues=inspect(model,template,tracks,origin,edit);
        if (template.formation()!=null && template.formation().grounded())
            EnsembleGround.checkCast(reservations(cues));
        return cues;
    }

    static List<CrowdTraffic.Reservation> reservations(List<Cue> cues) {
        var cast=new ArrayList<CrowdTraffic.Reservation>();
        for (var cue:cues) {
            var terrain=EnsembleGround.terrain(cue.part.track(),cue.mark.getFromScale());
            cast.add(EnsembleGround.path(cue.mark,cue.paths,terrain.dimensions()));
        }
        return List.copyOf(cast);
    }

    static List<Cue> inspect(TimelineModel model,EnsembleTemplate template,List<TimelineTrack> tracks,
                             float origin,EnsembleUpdate edit) {
        var old=edit==null?null:edit.source;
        if (edit!=null) {
            if (edit.library.isReadOnlySnapshot() || !tracks.equals(old.tracks())
                    || !old.equals(EnsembleDraft.resolve(model,edit.library,old.batch()))) throw edited();
        }
        var parts=EnsemblePanel.parts(template,tracks,old==null?"preview:ensemble_":"project:ensemble_"+old.batch()+"_");
        var marks=EnsembleFormation.build(template,tracks,origin,old);
        var result=new ArrayList<Cue>();
        for (var part:parts) {
            var track=part.track();
            var payload=track.getActorTrackPayload();
            if (!payload.isEnabled()) throw new IllegalArgumentException("演员轨道未启用");
            var role=part.role();
            var asset=part.asset();
            var ignored=old==null?Set.<EntityClip>of():old.excluded(track);
            var prior=old==null?null:old.looks().get(track);
            if (edit!=null) edit.verify(model,part,ignored);
            var plan=SoloStaging.plan(payload,origin+role.delay(),asset.duration(),role.speed(),SoloStaging.Timing.PLAYHEAD);
            ActorMotionDrop.validateExcluding(model,track,payload,payload.getActorId(),plan.start(),plan.end(),ignored);
            List<SequenceRoutes.Segment> paths;
            try {
                paths=SequenceRoutes.build(payload,plan,asset.recipe(),new SequenceTerrain(),ignored,marks.get(track));
            } catch (SequenceTerrain.Blocked blocked) {
                blocked.role=result.size();
                throw blocked;
            }
            var p=new ActorCrowd.Part(track,payload,payload.getActorId(),role.name(),asset.rig(),
                    role.recipe(),plan.start(),plan.end(),role.speed());
            var gaze=part.gaze();
            EntityLookAtClip look=null;
            if (gaze!=null) {
                gaze.validateTarget(model,List.of(p));
                gaze.checkMember(p,prior);
                look=gaze.create(p);
                if (prior!=null) {
                    look.setFadeIn(prior.getFadeIn());
                    look.setFadeOut(prior.getFadeOut());
                    look.setStrength(prior.getStrength());
                    look.setGazeSettings(prior.getGazeSettings());
                    look.setWeight(prior.getWeight());
                }
            } else if (prior!=null && (prior.getStrength()!=.8f || prior.getWeight()!=1
                    || prior.getFadeIn()!=EntityLookAtClip.DEFAULT_NEW_FADE_IN
                    || prior.getFadeOut()!=EntityLookAtClip.DEFAULT_NEW_FADE_OUT
                    || !prior.getGazeSettings().equals(com.director.actor.runtime.ActorGazeSettings.DEFAULT)
                    || !prior.getName().equals("LookAt"))) throw edited();
            result.add(new Cue(part,plan,paths,look,ignored,marks.get(track)));
        }
        return result;
    }

    private void verify(TimelineModel model,EnsemblePanel.Part part,Set<EntityClip> ignored) {
        var track=part.track();
        var motion=source.motions().get(track);
        for (var clip:ignored) {
            if (!clip.getKeyframes().isEmpty() || clip.getSourceOffset()!=0 || clip.getStoredSourceLength()!=null
                    || !track.getClips().contains(clip.getTimelineClip())) throw edited();
        }
        if (motion.hasEvents() || motion.getCrowdSetup()!=null) throw edited();
        var asset=library.find(motion.getAnimationId()).orElseThrow(EnsembleUpdate::edited);
        if (asset.rig()!=part.asset().rig()) throw edited();
        var expected=asset.recipe().bake(asset.id(),asset.name(),asset.rig());
        expected.setEnsembleLink(asset.ensembleLink());
        if (!PerformanceEventEdits.matchesExceptMarkers(asset,expected))
            throw new IllegalArgumentException("动作资产已经单独编辑，请保留原片段");
        events.apply(motion,asset,part.asset());
        if (replace(asset,part.asset()) && ActorAnimationAssetEditing.referenceCount(model,asset.id())!=1)
            throw new IllegalArgumentException("动作资产由其他片段共用，请改为插入副本");
        var plan=new SoloStaging.Plan(motion.getStartTime(),motion.getEndTime(),motion.getSpeed(),null,0,0);
        var mark=source.marks().get(track);
        if (mark!=null) EnsembleFormation.verify(mark);
        var paths=SequenceRoutes.build(track.getActorTrackPayload(),plan,asset.recipe(),new SequenceTerrain(),ignored,mark);
        for (int i=0;i<paths.size();i++) {
            var r=source.paths().get(track).get(i);
            var ref=paths.get(i).clip(i+1);
            if (r.getSourcePathId()!=null || r.getStartTime()!=ref.getStartTime() || r.getEndTime()!=ref.getEndTime()
                    || !r.getName().equals(ref.getName()) || r.getWeight()!=ref.getWeight()
                    || !r.getLocalWaypoints().equals(ref.getLocalWaypoints()) || r.isSmoothTravel() || r.isLocalClosed()
                    || r.getInterpolationMode()!=ref.getInterpolationMode() || r.getLoopMode()!=ref.getLoopMode()
                    || r.isAlignRotationToRoute()!=ref.isAlignRotationToRoute() || r.getSpeed()!=ref.getSpeed()
                    || r.getEntryTurnSeconds()!=ref.getEntryTurnSeconds()
                    || r.getEntryTurnSeconds()>0 && r.getEntryYaw()!=ref.getEntryYaw()
                    || r.getEndpointTurnDuration()!=0 || r.getJumpStart()!=ref.getJumpStart()
                    || r.getJumpDuration()!=ref.getJumpDuration() || r.getJumpHeight()!=ref.getJumpHeight()
                    || !r.getTerrainWarning().isEmpty()) throw edited();
        }
    }

    private static EntityTransformClip.EnsemblePosition position(EntityTransformClip mark) {
        return mark==null?null:mark.getEnsemblePosition();
    }

    private static boolean replace(AnimationAsset old,AnimationAsset next) {
        return !old.markers().equals(next.markers()) || !Objects.equals(old.ensembleLink(),next.ensembleLink()) || !old.recipe().equals(next.recipe()) || !old.name().equals(next.name());
    }

    void apply(TimelineModel model,EnsembleTemplate template,List<TimelineTrack> tracks) {
        ActorMotionDrop.requireEditable(model);
        events.requireCast(source.motions().values());
        var cues=prepare(model,template,tracks,source.start(),this);
        var changes=new ArrayList<Change>();
        var originals=new ArrayList<AnimationAsset>();
        for (var cue:cues) {
            var track=cue.part.track();
            var motion=source.motions().get(track);
            var old=library.find(motion.getAnimationId()).orElseThrow();
            originals.add(old);
            var next=cue.part.asset();
            if (replace(old,next)) changes.add(new Change(()->library.register(old),()->library.register(next)));
            float from=motion.getStartTime(),until=motion.getEndTime(),speed=motion.getSpeed();
            String name=motion.getName();
            changes.add(new Change(()->{
                motion.setSpeed(speed); motion.setTimeRange(from,until); motion.setName(name);
            },()->{
                motion.setSpeed(cue.plan.speed()); motion.setTimeRange(cue.plan.start(),cue.plan.end());
                if (name.equals(old.name())) motion.setName(next.name());
            }));
            var prior=source.looks().get(track);
            if (prior==null && cue.look!=null) ActorMotionDrop.appendClip(model,track,cue.look,source.batch(),changes);
            else if (prior!=null && cue.look==null) remove(model,track,prior,motion,changes);
            else if (prior!=null) {
                var target=prior.getTargetEntityUuid();
                changes.add(new Change(()->{
                    prior.setTargetEntityUuid(target); prior.setTimeRange(from,until);
                },()->{
                    prior.setTargetEntityUuid(cue.look.getTargetEntityUuid());
                    prior.setTimeRange(cue.plan.start(),cue.plan.end());
                }));
            }
            var previous=source.marks().get(track);
            boolean sameMark=Objects.equals(position(previous),position(cue.mark));
            if (!sameMark) {
                if (previous!=null) remove(model,track,previous,motion,changes);
                if (cue.mark!=null) ActorMotionDrop.appendClip(model,track,cue.mark,source.batch(),changes);
            }
            // Unchanged routes retain their wrapper identities and timeline selection.
            if (sameMark && old.recipe().equals(next.recipe()) && from==cue.plan.start() && speed==cue.plan.speed()) continue;
            for (var path:source.paths().get(track)) remove(model,track,path,motion,changes);
            for (int i=0;i<cue.paths.size();i++)
                ActorMotionDrop.appendClip(model,track,cue.paths.get(i).clip(i+1),source.batch(),changes);
        }
        Runnable validate=()->{
            ActorMotionDrop.requireEditable(model);
            var checked=prepare(model,template,tracks,source.start(),this);
            for (int i=0;i<cues.size();i++) {
                var old=originals.get(i);
                if (!Objects.equals(position(checked.get(i).mark),position(cues.get(i).mark))
                        || library.find(old.id()).orElse(null)!=old || !checked.get(i).paths.equals(cues.get(i).paths)) throw edited();
            }
        };
        var command=new ActorAnimationAssetCommand(model,"更新多人编排",validate,changes);
        if (TimelineCommandBridge.execute(command)!=TimelineCommand.Result.APPLIED) throw edited();
    }

    private static void remove(TimelineModel model,TimelineTrack track,EntityClip clip,EntityAnimationClip motion,List<Change> changes) {
        var payload=track.getActorTrackPayload();
        var wrapper=clip.getTimelineClip();
        changes.add(new Change(()->{
            payload.addClip(clip);
            if (!track.addClip(wrapper)) throw new IllegalArgumentException("无法恢复关联片段");
        },()->{
            if (model.isSelected(wrapper)) model.selectItem(motion.getTimelineClip(),false);
            track.removeClip(wrapper);
            payload.removeClip(clip.getId());
        }));
    }
}
