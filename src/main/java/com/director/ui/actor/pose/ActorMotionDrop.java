package com.director.ui.actor.pose;

import com.director.actor.ActorRegistryManager;
import com.director.actor.animation.AnimationData;
import com.director.actor.animation.AnimationLibrary;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.timeline.commands.*;
import java.util.List;
import java.util.Objects;

/** A drag captures the originating project and asset, never the destination actor. */
public record ActorMotionDrop(TimelineModel owner,String id,Object source,float rate) {
    private static final SequenceTerrain DROP_PREVIEW=new SequenceTerrain();
    public static final String TYPE="DIRECTOR_ACTOR_MOTION";

    static ActorMotionDrop capture(TimelineModel model,String id,float rate) {
        Object source=AnimationAssetLibrary.getInstance().find(id).orElse(null);
        if (source==null) source=AnimationLibrary.getInstance().get(id).orElse(null);
        return new ActorMotionDrop(model,id,source,rate);
    }

    float duration() {
        if (source instanceof AnimationData data) return data.getDuration();
        if (source instanceof com.director.actor.animation.asset.AnimationAsset asset) return asset.duration();
        return 0;
    }

    static void validateRange(ActorTrack payload,float start,float end) {
        validateRange(payload,start,end,java.util.Set.of());
    }

    static void validateRange(ActorTrack payload,float start,float end,java.util.Set<EntityClip> ignored) {
        if (!(start>=0 && end>start && Float.isFinite(end))) throw new IllegalArgumentException("请选择有效的时间范围");
        boolean covered=false;
        for (var item:payload.getClips()) {
            if (ignored.contains(item) || item.isMuted() || item.getStartTime()>=end || item.getEndTime()<=start) continue;
            if (item instanceof EntityAnimationClip animation && animation.hasAnimation())
                throw new IllegalArgumentException("此处已有动画，请移至空闲时段");
            if (item instanceof EntityDespawnClip) throw new IllegalArgumentException("动作跨越了演员退场时刻");
            if (item instanceof EntitySpawnClip spawn) {
                if (spawn.getPreset()!=null || spawn.getSecondaryPreset()!=null)
                    throw new IllegalArgumentException("生成片段已有预设，请先解除绑定或选择其他时段");
                if (covered || !spawn.isVisibleOnSpawn() || spawn.getStartTime()>start || spawn.getEndTime()<end)
                    throw new IllegalArgumentException("请将完整动作放在同一段可见的演员生成区间内");
                if (!payload.isPresentAt(start) || payload.hasCompletedDespawn(start,spawn,EntityDespawnClip.DespawnMode.HIDE))
                    throw new IllegalArgumentException("演员轨道已停用或演员已退场");
                covered=true;
            }
        }
        if (!covered) throw new IllegalArgumentException("落点没有可见的演员生成片段");
    }

    public void insert(TimelineModel model,TimelineTrack track,float start) {
        apply(model,track,start);
        ActorAnimationTryOnSession.getInstance().stop();
        ActorAnimationAssetPanel.remember(id);
    }

    public float previewEnd(TimelineModel model,TimelineTrack track,float start) {
        if (model!=owner || track==null || track.getType()!=TrackType.ACTOR || track.getActorTrackPayload()==null)
            throw new IllegalArgumentException("请拖到当前工程的演员轨道");
        requireEditable(model);
        return previewAsset(model,track,start);
    }

    static void requireEditable(TimelineModel model) {
        if (model.isPlaying() || model.isScrubbing() || ActorBoneGizmoController.getInstance().isDragging()
                || ActorBonePropertiesPanel.hasNumericDraft() || com.director.export.video.VideoExportManager.getInstance().isExporting())
            throw new IllegalArgumentException("请先暂停并结束当前编辑或导出");
    }

    private float previewAsset(TimelineModel model,TimelineTrack track,float start) {
        var payload=track.getActorTrackPayload();
        var actorId=payload.getActorId();
        if (source==null || actorId==null || !(rate>=.01f && rate<=4) || !(duration()>0))
            throw new IllegalArgumentException("动作或演员不可用");
        boolean builtin=source instanceof AnimationData;
        var asset=AnimationAssetLibrary.getInstance().find(id).orElse(null);
        if (capture(model,id,rate).source()!=source) throw new IllegalArgumentException("动作资源已变化");
        var purpose=builtin ? ((AnimationData)source).purpose() : asset.purpose();
        if (purpose==AnimationData.Purpose.STATIC_POSE) throw new IllegalArgumentException("请使用姿态应用入口");
        float end=start+span();
        validateTarget(model,track,payload,actorId,start,end);
        dropRoutes(payload,start,end,DROP_PREVIEW);
        return end;
    }

    private List<SequenceRoutes.Segment> dropRoutes(ActorTrack payload,float start,float end,SequenceTerrain terrain) {
        if (!(source instanceof AnimationAsset asset) || asset.recipe()==null || !asset.recipe().hasMoves())
            return List.of();
        if (Math.abs(asset.recipe().duration()-asset.duration())>.0001f)
            throw new IllegalArgumentException("动作长度已变化，请重新编排移动步骤");
        return SequenceRoutes.build(payload,new SoloStaging.Plan(start,end,rate,null,0,0),asset.recipe(),terrain);
    }

    public float span() { return Math.max(.05f,duration()/rate); }

    private void validateTarget(TimelineModel model,TimelineTrack track,ActorTrack payload,java.util.UUID actorId,float start,float end) {
        validateTrack(model,track,payload,actorId,start,end,null);
        var actor=ActorRegistryManager.getInstance().getActor(actorId).orElse(null);
        if (actor==null || capture(model,id,rate).source()!=source || !ActorRigCompatibility.acceptsAnimationForPlayback(actor,id))
            throw new IllegalArgumentException("动作已变化或与目标演员不兼容");
    }

    static void validateTrack(TimelineModel model,TimelineTrack track,ActorTrack payload,java.util.UUID actorId,float start,float end,EntityAnimationClip ignored) {
        validateExcluding(model,track,payload,actorId,start,end,ignored==null ? java.util.Set.of() : java.util.Set.of(ignored));
    }

    static void validateExcluding(TimelineModel model,TimelineTrack track,ActorTrack payload,java.util.UUID actorId,
                                  float start,float end,java.util.Set<EntityClip> ignored) {
        if (!model.getAllTracks().contains(track) || track.getActorTrackPayload()!=payload ||
                !Objects.equals(actorId,payload.getActorId()) || track.isLocked() || track.isMuted())
            throw new IllegalArgumentException("演员轨道已锁定、静音或绑定已变化");
        validateRange(payload,start,end,ignored);
    }

    void apply(TimelineModel model,TimelineTrack track,float start) {
        float end=previewEnd(model,track,start);
        var payload=track.getActorTrackPayload();
        var actorId=payload.getActorId();
        boolean builtin=source instanceof AnimationData;
        var asset=AnimationAssetLibrary.getInstance().find(id).orElse(null);
        var clip=new EntityAnimationClip(builtin ? ((AnimationData)source).getName() : asset.name(),start,end);
        clip.setAnimationId(id);
        clip.setSpeed(rate);
        clip.setLoop(false);
        clip.setSource(builtin ? EntityAnimationClip.AnimationSource.BUILT_IN : EntityAnimationClip.AnimationSource.CUSTOM);
        var routes=dropRoutes(payload,start,end,new SequenceTerrain());
        if (routes.isEmpty()) {
            commit(model,track,payload,clip,()->validateTarget(model,track,payload,actorId,start,end),null);
        } else {
            commitStaged(model,track,clip,()->{
                validateTarget(model,track,payload,actorId,start,end);
                if (!routes.equals(dropRoutes(payload,start,end,new SequenceTerrain())))
                    throw new IllegalArgumentException("移动路径已变化，请重新插入");
            },null,routes,null,List.of());
        }
    }

    static void insertPerformance(TimelineModel model,TimelineTrack track,float start,AnimationAssetLibrary library,
                                  AnimationAsset asset,float speed) {
        savePerformance(model,track,start,library,asset,speed,null);
    }

    static void savePerformance(TimelineModel model,TimelineTrack track,float start,AnimationAssetLibrary library,
                                AnimationAsset asset,float speed,EntityAnimationClip target) {
        stage(model,track,start,library,asset,speed,target,SoloStaging.Timing.PLAYHEAD,null);
    }

    static void stage(TimelineModel model,TimelineTrack track,float playhead,AnimationAssetLibrary library,
                      AnimationAsset asset,float rate,EntityAnimationClip target,SoloStaging.Timing timing,
                      ActorCrowd.Gaze requested) {
        stage(model,track,playhead,library,asset,rate,target,timing,requested,false);
    }

    static void stage(TimelineModel model,TimelineTrack track,float playhead,AnimationAssetLibrary library,
                      AnimationAsset asset,float rate,EntityAnimationClip target,SoloStaging.Timing timing,
                      ActorCrowd.Gaze requested,boolean atStops) {
        stage(model,track,playhead,library,asset,rate,target,timing,requested,atStops,null);
    }

    static final class Batch {
        final java.util.UUID id=java.util.UUID.randomUUID();
        final java.util.Map<TimelineTrack,List<SequenceRoutes.Segment>> paths=new java.util.HashMap<>();
        java.util.Map<TimelineTrack,EntityTransformClip> marks=java.util.Map.of();
        final List<Runnable> checks=new java.util.ArrayList<>();
        final List<ActorAnimationAssetCommand.Change> changes=new java.util.ArrayList<>();

        void apply(TimelineModel model) {
            Runnable validate=()->{
                requireEditable(model);
                checks.forEach(Runnable::run);
            };
            validate.run();
            var command=new ActorAnimationAssetCommand(model,"插入多人编排",validate,changes);
            if (TimelineCommandBridge.execute(command)!=TimelineCommand.Result.APPLIED)
                throw new IllegalArgumentException("无法插入多人编排");
        }
    }

    static void stage(TimelineModel model,TimelineTrack track,float playhead,AnimationAssetLibrary library,
                      AnimationAsset asset,float rate,EntityAnimationClip target,SoloStaging.Timing timing,
                      ActorCrowd.Gaze requested,boolean atStops,Batch group) {
        stage(model,track,playhead,library,asset,rate,target,timing,requested,atStops,group,null);
    }

    static void updateReviewed(TimelineModel model,TimelineTrack track,AnimationAssetLibrary library,
                               AnimationAsset asset,float rate,EntityAnimationClip target,PerformanceEventEdits.Selection selection) {
        stage(model,track,target.getStartTime(),library,asset,rate,target,SoloStaging.Timing.PLAYHEAD,
                null,false,null,selection);
    }

    private static void stage(TimelineModel model,TimelineTrack track,float playhead,AnimationAssetLibrary library,
                      AnimationAsset asset,float rate,EntityAnimationClip target,SoloStaging.Timing timing,
                      ActorCrowd.Gaze requested,boolean atStops,Batch group,PerformanceEventEdits.Selection selection) {
        requireEditable(model);
        if (track==null || track.getActorTrackPayload()==null || !(rate>=.25f && rate<=4))
            throw new IllegalArgumentException("请选择有效演员轨道和速度");
        var payload=track.getActorTrackPayload();
        var actorId=payload.getActorId();
        var plan=SoloStaging.plan(payload,playhead,asset.duration(),rate,timing);
        float start=plan.start(),end=plan.end(),speed=plan.speed();
        if (target!=null && (requested!=null || timing!=SoloStaging.Timing.PLAYHEAD))
            throw new IllegalArgumentException("更新片段时请保留原始起点和注视");
        if (target!=null && asset.recipe()!=null && asset.recipe().hasMoves())
            throw new IllegalArgumentException("含移动步骤的表演请插入新时段，避免覆盖独立编辑的路径");
        var mark=group==null?null:group.marks.get(track);
        var routes=SequenceRoutes.build(payload,plan,asset.recipe(),new SequenceTerrain(),java.util.Set.of(),mark);
        var paired=SoloStaging.pairedLook(model,track,target);
        var gaze=paired==null?requested:SoloStaging.gaze(paired);
        var part=new ActorCrowd.Part(track,payload,actorId,asset.name(),asset.rig(),asset.recipe(),start,end,speed);
        var windows=gaze==null?List.<ActorCrowd.Part>of():SequenceRoutes.gazeWindows(part,routes,atStops);
        var clip=new EntityAnimationClip(asset.name(),start,end);
        clip.setAnimationId(asset.id());
        clip.setSource(EntityAnimationClip.AnimationSource.CUSTOM);
        clip.setSpeed(speed);
        clip.setLoop(false);
        var original=target==null ? null : library.find(target.getAnimationId()).orElse(null);
        Runnable check=()->{
            plan.validate(payload);
            validateTrack(model,track,payload,actorId,start,end,target);
            if (!routes.isEmpty() && !routes.equals(SequenceRoutes.build(payload,plan,asset.recipe(),new SequenceTerrain(),java.util.Set.of(),mark)))
                throw new IllegalArgumentException("演员起点或地形已变化，请重新插入");
            if (SoloStaging.pairedLook(model,track,target)!=paired)
                throw new IllegalArgumentException("关联注视已变化");
            if (gaze!=null) {
                if (paired!=null && !gaze.equals(SoloStaging.gaze(paired)))
                    throw new IllegalArgumentException("注视目标已变化");
                gaze.validateTarget(model,windows);
                for (var window:windows) gaze.checkMember(window,paired);
            }
            if (target!=null && (original==null || original.recipe()==null ||
                    library.find(target.getAnimationId()).orElse(null)!=original ||
                    !payload.getClips().contains(target) || !track.getClips().contains(target.getTimelineClip()) ||
                    target.isMuted() || target.getStartTime()!=start || target.getSourceOffset()!=0 ||
                    target.getStoredSourceLength()!=null || target.hasEvents() || !target.getKeyframes().isEmpty() ||
                    target.isLoop() || target.getSource()!=EntityAnimationClip.AnimationSource.CUSTOM))
                throw new IllegalArgumentException("请选择未裁剪、无事件和片段关键帧的单次表演");
            var actor=actorId==null ? null : ActorRegistryManager.getInstance().getActor(actorId).orElse(null);
            if (actor==null || !ActorRigCompatibility.acceptsForPlayback(actor,asset.rig()))
                throw new IllegalArgumentException("表演与目标演员不兼容");
            if (library.isReadOnlySnapshot() || library.contains(asset.id()) || AnimationLibrary.getInstance().get(asset.id()).isPresent())
                throw new IllegalArgumentException("动作库只读或表演 ID 已被占用");
        };
        var creation=new ActorAnimationAssetCommand.Change(()->{
            if (library.find(asset.id()).orElse(null)==asset)
                ActorAnimationAssetEditing.removeOwned(model,library,asset);
        },()->{
            if (!library.addIfAbsent(asset)) throw new IllegalArgumentException("表演 ID 已存在");
        });
        if (target==null) {
            if (group!=null) {
                group.paths.put(track,routes);
                group.checks.add(check);
                group.changes.add(creation);
                if (mark!=null) appendClip(model,track,mark,group.id,group.changes);
                appendStaged(model,track,clip,routes,gaze,windows,group.id,group.changes);
                return;
            }
            if (gaze==null && routes.isEmpty()) {
                commit(model,track,payload,clip,check,creation);
                return;
            }
            commitStaged(model,track,clip,check,creation,routes,gaze,windows);
            return;
        }
        check.run();
        if (selection==null) PerformanceEventEdits.preserve(original,asset);
        else selection.review().apply(original,asset,selection.restore());
        float oldEnd=target.getEndTime(),oldSpeed=target.getSpeed();
        String oldId=target.getAnimationId(),oldName=target.getName();
        var change=new ActorAnimationAssetCommand.Change(()->{
            target.setAnimationId(oldId);
            target.setSpeed(oldSpeed);
            target.setName(oldName);
            target.setTimeRange(start,oldEnd);
        },()->{
            target.setAnimationId(asset.id());
            target.setSpeed(speed);
            if (oldName.equals(original.name())) target.setName(asset.name());
            target.setTimeRange(start,end);
        });
        var changes=new java.util.ArrayList<>(List.of(creation,change));
        if (paired!=null) changes.add(new ActorAnimationAssetCommand.Change(
                ()->paired.setTimeRange(start,oldEnd),()->paired.setTimeRange(start,end)));
        var command=new ActorAnimationAssetCommand(model,"更新演员表演",check,changes);
        if (TimelineCommandBridge.execute(command)!=TimelineCommand.Result.APPLIED)
            throw new IllegalArgumentException("无法更新表演，请检查片段状态和时间范围");
    }

    private static void commitStaged(TimelineModel model,TimelineTrack track,EntityAnimationClip clip,
                                     Runnable check,ActorAnimationAssetCommand.Change creation,
                                     List<SequenceRoutes.Segment> routes,ActorCrowd.Gaze gaze,List<ActorCrowd.Part> windows) {
        check.run();
        var changes=new java.util.ArrayList<ActorAnimationAssetCommand.Change>();
        if (creation!=null) changes.add(creation);
        var batch=java.util.UUID.randomUUID();
        appendStaged(model,track,clip,routes,gaze,windows,batch,changes);
        var command=new ActorAnimationAssetCommand(model,"插入表演与场景片段",check,changes);
        if (TimelineCommandBridge.execute(command)!=TimelineCommand.Result.APPLIED)
            throw new IllegalArgumentException("无法插入表演与场景片段");
        model.selectItem(clip.getTimelineClip(),false);
    }

    private static void appendStaged(TimelineModel model,TimelineTrack track,EntityAnimationClip clip,
                                     List<SequenceRoutes.Segment> routes,ActorCrowd.Gaze gaze,List<ActorCrowd.Part> windows,
                                     java.util.UUID batch,List<ActorAnimationAssetCommand.Change> changes) {
        appendClip(model,track,clip,batch,changes);
        for (int i=0;i<routes.size();i++) appendClip(model,track,routes.get(i).clip(i+1),batch,changes);
        for (var window:windows) appendClip(model,track,gaze.create(window),batch,changes);
    }

    static void appendClip(TimelineModel model,TimelineTrack track,EntityClip clip,java.util.UUID batch,
                           List<ActorAnimationAssetCommand.Change> changes) {
        var payload=track.getActorTrackPayload();
        clip.setGroupBatchId(batch);
        var wrapper=new EntityTimelineClip(clip,payload.getColorRgba());
        changes.add(new ActorAnimationAssetCommand.Change(()->payload.removeClip(clip.getId()),()->payload.addClip(clip)));
        changes.add(new ActorAnimationAssetCommand.Change(()->{
            track.removeClip(wrapper);
            if (model.isSelected(wrapper)) model.selectItem(track,false);
        },()->{
            if (!track.addClip(wrapper)) throw new IllegalArgumentException("轨道无法接收表演片段");
        }));
    }

    private static void commit(TimelineModel model,TimelineTrack track,ActorTrack payload,EntityAnimationClip clip,
                               Runnable check,ActorAnimationAssetCommand.Change creation) {
        var wrapper=new EntityTimelineClip(clip,payload.getColorRgba());
        var changes=new java.util.ArrayList<ActorAnimationAssetCommand.Change>();
        if (creation!=null) changes.add(creation);
        changes.addAll(List.of(new ActorAnimationAssetCommand.Change(()->payload.removeClip(clip.getId()),()->payload.addClip(clip)),
                new ActorAnimationAssetCommand.Change(()->{
                    track.removeClip(wrapper);
                    if (model.isSelected(wrapper)) model.selectItem(track,false);
                },()->{
                    if (!track.addClip(wrapper)) throw new IllegalArgumentException("轨道无法接收动作");
                })));
        var command=new ActorAnimationAssetCommand(model,"插入演员动作",check,changes);
        if (TimelineCommandBridge.execute(command)!=TimelineCommand.Result.APPLIED)
            throw new IllegalArgumentException("未插入动作，请检查轨道和时间范围");
        model.selectItem(wrapper,false);
    }
}
