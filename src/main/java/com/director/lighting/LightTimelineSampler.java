package com.director.lighting;
import com.director.timeline.model.*;
import java.util.*;
public final class LightTimelineSampler {
    private LightTimelineSampler() {}
    public static List<PointLight> sample(TimelineModel model,float time) {
        if(model==null || !Float.isFinite(time)) return List.of();
        List<PointLight> result=new ArrayList<>();
        for(var clip:activeClips(model,time)) {
            var base=model.getPointLight(clip.lightId());if(base==null || !base.enabled()) continue;
            var value=clip.sample(base,time);
            if(!value.enabled() || value.brightness()==0) continue;
            float multiplier=clip.turnOn()==null ? 1 : clip.turnOn().multiplierAt(time);
            float brightness=value.brightness()*multiplier;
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
