package com.director.lighting;
import com.director.timeline.model.*;
import java.util.*;
public final class LightTimelineSampler {
    private LightTimelineSampler() {}
    public static List<PointLight> sample(TimelineModel model,float time) {
        if(model==null || !Float.isFinite(time)) return List.of();
        List<PointLight> result=new ArrayList<>();
        for(var clip:activeClips(model,time)) {
            var base=model.getPointLight(clip.lightId());if(base==null) continue;
            var group=base.group().isEmpty()?LightGroup.DEFAULT:model.getLightGroup(base.group());
            if(!group.enabled()) continue;
            // D-03: base.enabled() is the default when unkeyed; keyframes own animated enabled state.
            var value=clip.sample(base,time);
            // Phase 2.10-D.1: Inherit object-level rig fields from base while preserving animated cone angle/softness.
            var resolvedRig = base.rig().withCone(value.rig().angle(), value.rig().softness());
            value=value.inGroup(base.group()).withRig(resolvedRig);
            if(!value.enabled() || value.brightness()==0) continue;
            float multiplier=clip.turnOn()==null ? 1 : clip.turnOn().multiplierAt(time);
            multiplier*=clip.fadeMultiplierAt(time);
            double localTime=(double)time-clip.getStartTime();
            multiplier*=clip.effect().multiplier(localTime,base.id())*group.gain()*group.effect().multiplier(time,base.id());
            float brightness=Math.min(15,value.brightness()*multiplier);
            if(brightness>0) result.add(multiplier==1 ? value : value.settings(brightness,value.range(),value.falloff(),true));
        }
        return List.copyOf(result);
    }

    public static List<LightTimelineClip> activeClips(TimelineModel model,float time) {
        if(model==null || !Float.isFinite(time)) return List.of();
        boolean solo=model.getTracks().stream().anyMatch(t -> t.getType()==TrackType.LIGHT && t.isSolo() && t.isVisible() && !t.isMuted());
        Map<UUID,LightTimelineClip> active=new LinkedHashMap<>();
        for(var track:model.getTracks()) {
            if(track.getType()!=TrackType.LIGHT || !track.isVisible() || track.isMuted() || solo&&!track.isSolo()) continue;
            for(var clip:track.getClips()) if(clip instanceof LightTimelineClip light && time>=clip.getStartTime() && time<clip.getEndTime()) {
                var previous=active.get(light.lightId());
                if(previous==null || previous.getStartTime()<clip.getStartTime()) active.put(light.lightId(),light);
            }
        }
        return List.copyOf(active.values());
    }
}
