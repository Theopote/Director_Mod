package com.director.ui.actor.pose;

import com.director.actor.ActorRegistryManager;
import com.director.actor.animation.AnimationData;
import com.director.actor.animation.AnimationLibrary;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.timeline.commands.*;
import java.util.List;
import java.util.Objects;

/** A drag captures the originating project and asset, never the destination actor. */
public record ActorMotionDrop(TimelineModel owner,String id,Object source,float rate) {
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
        if (!(start>=0 && end>start && Float.isFinite(end))) throw new IllegalArgumentException("请选择有效的时间范围");
        boolean covered=false;
        for (var item:payload.getClips()) {
            if (item.isMuted() || item.getStartTime()>=end || item.getEndTime()<=start) continue;
            if (item instanceof EntityAnimationClip animation && animation.hasAnimation())
                throw new IllegalArgumentException("此处已有动画，请移至空闲时段");
            if (item instanceof EntityDespawnClip) throw new IllegalArgumentException("动作跨越了演员退场时刻");
            if (item instanceof EntitySpawnClip spawn) {
                if (spawn.getPreset()!=null || spawn.getSecondaryPreset()!=null)
                    throw new IllegalArgumentException("生成片段已有预设，请先解除绑定或选择其他时段");
                if (covered || !spawn.isVisibleOnSpawn() || spawn.getStartTime()>start || spawn.getEndTime()<end)
                    throw new IllegalArgumentException("请将完整动作放在同一段可见的演员生成区间内");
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
        if (model.isPlaying() || model.isScrubbing() || ActorBoneGizmoController.getInstance().isDragging()
                || ActorBonePropertiesPanel.hasNumericDraft() || com.director.export.video.VideoExportManager.getInstance().isExporting())
            throw new IllegalArgumentException("请先暂停并结束当前编辑或导出");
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
        return end;
    }

    public float span() { return Math.max(.05f,duration()/rate); }

    private void validateTarget(TimelineModel model,TimelineTrack track,ActorTrack payload,java.util.UUID actorId,float start,float end) {
        if (!model.getAllTracks().contains(track) || track.getActorTrackPayload()!=payload ||
                !Objects.equals(actorId,payload.getActorId()) || track.isLocked() || track.isMuted())
            throw new IllegalArgumentException("演员轨道已锁定、静音或绑定已变化");
        var actor=ActorRegistryManager.getInstance().getActor(actorId).orElse(null);
        if (actor==null || capture(model,id,rate).source()!=source || !ActorRigCompatibility.acceptsAnimationForPlayback(actor,id))
            throw new IllegalArgumentException("动作已变化或与目标演员不兼容");
        validateRange(payload,start,end);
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
        var wrapper=new EntityTimelineClip(clip,payload.getColorRgba());
        var command=new ActorAnimationAssetCommand(model,"插入演员动作",()->{
            validateTarget(model,track,payload,actorId,start,end);
        },List.of(new ActorAnimationAssetCommand.Change(()->payload.removeClip(clip.getId()),()->payload.addClip(clip)),
                new ActorAnimationAssetCommand.Change(()->{
                    track.removeClip(wrapper);
                    if (model.isSelected(wrapper)) model.selectItem(track,false);
                },()->{
                    if (!track.addClip(wrapper)) throw new IllegalArgumentException("轨道无法接收动作");
                })));
        if (TimelineCommandBridge.execute(command)!=TimelineCommand.Result.APPLIED)
            throw new IllegalArgumentException("未插入动作，请检查轨道和时间范围");
        model.selectItem(wrapper,false);
    }
}
