package com.director.export.video;

import com.director.timeline.actor.ActorTimelineSource;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.timeline.model.entity.EntityActionClip.ActionType;

/** Fail explicitly instead of silently omitting live-only actor particles from an export. */
public final class ActorEffectExportDiagnostics {
    private ActorEffectExportDiagnostics() {}
    public static void requireSupported(ActorTimelineSource source,float from,float to) {
        if(source==null) return;
        for(var owner:source.getTracks()) {
            var track=owner.getActorTrackPayload();
            if(owner.isMuted() || track==null) continue;
            if(!ActorEventSources.collect(track,Math.max(0,from-10),to,t->t==ActionType.SPAWN_PARTICLE,false,true).isEmpty())
                throw new IllegalStateException("演员轨道「"+owner.getName()+"」包含尚不支持离线重建的粒子事件。请静音该事件或轨道后导出。");
        }
    }
}
