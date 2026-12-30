package com.director.ui.actor.pose;

import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import java.util.UUID;

/** Resolves insertion timing without owning or changing the actor's route. */
final class SoloStaging {
    enum Timing { PLAYHEAD, FIT_ROUTE, AFTER_ROUTE }

    record Plan(float start,float end,float speed,ActorRouteClip route,float routeStart,float routeEnd) {
        void validate(ActorTrack payload) {
            if (route==null) return;
            if (!(routeStart>=0 && routeEnd>routeStart && Float.isFinite(routeEnd))
                    || !payload.getClips().contains(route) || route.isMuted() || route.getStartTime()!=routeStart
                    || route.getEndTime()!=routeEnd || route.getWaypoints().size()<2)
                throw new IllegalArgumentException("路径已变化，请重新选择");
            for (var item:payload.getClips())
                if (item instanceof ActorRouteClip other && other!=route && !other.isMuted()
                        && other.getStartTime()<routeEnd && other.getEndTime()>routeStart)
                    throw new IllegalArgumentException("路径区间重叠，请先明确演员走位");
        }
    }

    static Plan plan(ActorTrack payload,float playhead,float duration,float speed,Timing timing) {
        if (!(duration>0 && Float.isFinite(duration) && playhead>=0 && Float.isFinite(playhead)
                && speed>=.25f && speed<=4)) throw new IllegalArgumentException("无效的表演时间或速度");
        if (timing==Timing.PLAYHEAD)
            return new Plan(playhead,playhead+duration/speed,speed,null,0,0);
        var route=payload.findRouteClipAt(playhead);
        if (route==null || route.getWaypoints().size()<2)
            throw new IllegalArgumentException("请将播放头移到该演员的有效路径片段内");
        float start=route.getStartTime(),end=route.getEndTime();
        float rate=duration/(end-start);
        if (timing==Timing.FIT_ROUTE && !(rate>=.25f && rate<=4))
            throw new IllegalArgumentException("匹配路径需要超出 0.25～4 倍的速度，请调整动作或重复次数");
        var result=timing==Timing.FIT_ROUTE ? new Plan(start,end,rate,route,start,end)
                : new Plan(end,end+duration/speed,speed,route,start,end);
        result.validate(payload);
        return result;
    }

    static EntityLookAtClip pairedLook(TimelineModel model,TimelineTrack track,EntityAnimationClip motion) {
        if (motion==null || motion.getGroupBatchId()==null) return null;
        UUID id=motion.getGroupBatchId();
        EntityLookAtClip paired=null;
        for (var t:model.getAllTracks()) {
            var payload=t.getActorTrackPayload();
            if (payload==null) continue;
            for (var clip:payload.getClips()) {
                if (clip==motion || !id.equals(clip.getGroupBatchId())) continue;
                if (clip instanceof ActorRouteClip)
                    throw new IllegalArgumentException("关联路径需独立编辑，修改移动编排后请插入新时段");
                if (t!=track || paired!=null || !(clip instanceof EntityLookAtClip look))
                    throw new IllegalArgumentException("请通过对应的群演或多人编排入口编辑整组片段");
                paired=look;
            }
        }
        if (paired==null || paired.getSourceOffset()!=0 || paired.getStoredSourceLength()!=null
                || paired.isMuted() || paired.getStartTime()!=motion.getStartTime()
                || paired.getEndTime()!=motion.getEndTime() || !paired.getKeyframes().isEmpty()
                || paired.getTimelineClip()==null || !track.getClips().contains(paired.getTimelineClip()))
            throw new IllegalArgumentException("关联注视已单独编辑或缺失，请先检查原片段");
        return paired;
    }

    static ActorCrowd.Gaze gaze(EntityLookAtClip look) {
        return switch (look.getMode()) {
            case CAMERA -> new ActorCrowd.Gaze(null,look.getStrength());
            case ENTITY_UUID -> {
                if (look.getTargetEntityUuid()==null) throw new IllegalArgumentException("注视目标已失效");
                yield new ActorCrowd.Gaze(look.getTargetEntityUuid(),look.getStrength());
            }
            default -> throw new IllegalArgumentException("关联注视类型已变更，请单独编辑");
        };
    }
}
