package com.director.actor.runtime;

import com.director.timeline.actor.ActorTimelineSource;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.timeline.model.entity.EntityActionClip.ActionType;
import java.util.*;

/** Deterministic timeline effects; seeking and export never depend on preview dispatch history. */
public final class ActorCameraShakeSampler {
    private ActorCameraShakeSampler() {}
    public static CameraSample sample(ActorTimelineSource source,CameraSample base,float time) {
        if(source==null || base==null || !Float.isFinite(time)) return base;
        var active=new LinkedHashMap<Object,ActorEventSources.Occurrence>();
        for(var owner:source.getTracks()) {
            var track=owner.getActorTrackPayload();
            if(owner.isMuted() || track==null) continue;
            var key=track.getActorRef()==null?owner:track.getActorRef().getActorId();
            for(var event:ActorEventSources.collect(track,Math.max(0,time-10),time,t->t==ActionType.CAMERA_SHAKE, true)) {
                var p=event.action().params();
                float duration=Math.clamp(number(p,"duration",.35f),.01f,10);
                float age=time-event.time();
                if(age<0 || age>duration) continue;
                var previous=active.get(key);
                if(previous==null || previous.time()<=event.time()) active.put(key,event);
            }
        }
        return com.director.core.animation.WholeContainerCameraShake.apply(source, apply(base,time,active.values()), time);
    }

    public static CameraSample apply(CameraSample base,float time,Collection<ActorEventSources.Occurrence> events) {
        float yaw=0,pitch=0,roll=0;int count=0;
        for(var event:events) {
            var p=event.action().params();float duration=Math.clamp(number(p,"duration",.35f),.01f,10);
            float age=time-event.time();if(age<0 || age>duration) continue;
            float fade=1-age/duration,amount=number(p,"intensity",.25f)*fade*fade;
            double phase=age*number(p,"frequency",14)*Math.PI*2;
            yaw+=(float)Math.sin(phase)*amount;
            pitch+=(float)Math.sin(phase*1.31+.7)*amount*.65f;
            roll+=(float)Math.cos(phase*.83+.2)*amount*.4f;count++;
        }
        CameraSample withActorShake = base;
        if(count>0) {
            float norm=(float)(1/Math.sqrt(count));
            withActorShake = new CameraSample(base.position(),base.yaw()+yaw*norm,Math.clamp(base.pitch()+pitch*norm,-90f,90f),base.roll()+roll*norm,
                    base.fov(),base.nearPlane(),base.farPlane(),base.depthOfFieldEnabled(),base.focusDistance(),base.aperture());
        }
        return withActorShake;
    }
    private static float number(Map<String,Object> p,String key,float fallback) {
        return p.get(key) instanceof Number n && Float.isFinite(n.floatValue())?n.floatValue():fallback;
    }
}
