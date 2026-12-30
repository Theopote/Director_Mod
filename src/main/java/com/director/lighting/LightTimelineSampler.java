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
        List<TimelineTrack> tracks = model.getTracks();
        boolean solo = false;
        boolean hasVisibleLightTrack = false;
        for (int i = 0; i < tracks.size(); i++) {
            TimelineTrack t = tracks.get(i);
            if (t.getType() == TrackType.LIGHT && t.isVisible() && !t.isMuted()) {
                hasVisibleLightTrack = true;
                if (t.isSolo()) {
                    solo = true;
                    break;
                }
            }
        }
        if (!hasVisibleLightTrack) return List.of();
        Map<UUID,LightTimelineClip> active=null;
        for(int i = 0; i < tracks.size(); i++) {
            var track = tracks.get(i);
            if(track.getType()!=TrackType.LIGHT || !track.isVisible() || track.isMuted() || (solo&&!track.isSolo())) continue;
            var clips = track.getClips();
            for(int j = 0; j < clips.size(); j++) {
                var clip = clips.get(j);
                if(clip instanceof LightTimelineClip light && time>=clip.getStartTime() && time<clip.getEndTime()) {
                    if (active == null) active = new LinkedHashMap<>();
                    var previous=active.get(light.lightId());
                    if(previous==null || previous.getStartTime()<clip.getStartTime()) active.put(light.lightId(),light);
                }
            }
        }
        return active == null ? List.of() : List.copyOf(active.values());
    }
}
