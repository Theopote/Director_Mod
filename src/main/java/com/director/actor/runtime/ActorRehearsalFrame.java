package com.director.actor.runtime;

import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.model.entity.EntityLookAtClip;
import java.util.List;
import com.director.actor.prop.ActorPropTimelineSampler.Preview;
import java.util.Map;
import java.util.Set;
import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;

/** One editor-only actor pass. No temporary clips are attached to the project. */
public record ActorRehearsalFrame(float time, Map<TimelineTrack, Layer> layers, List<Cue> cues,
        Map<TimelineTrack,Preview> props, java.util.function.BiFunction<TimelineTrack,Float,Layer> history) {
    public ActorRehearsalFrame(float time, Map<TimelineTrack, Layer> layers,List<Cue> cues) {
        this(time,layers,cues,Map.of(),null);
    }

    public Layer layerAt(TimelineTrack track,float at) {
        if (history!=null && at!=time) {
            var layer=history.apply(track,at);
            if (layer!=null) return layer;
        }
        return layers.get(track);
    }
    public record Cue(TimelineTrack track, float time, com.director.timeline.playback.entity.EntityActionEvent action) {}
    public ActorRehearsalFrame(float time, Map<TimelineTrack, Layer> layers) {
        this(time,layers,List.of());
    }
    public record Layer(List<ActorRouteClip> routes, List<EntityLookAtClip> looks,
                        List<? extends EntityClip> stagedClips, ActorAnimationDraftView pose,
                        Set<EntityClip> excluded) {
        public Layer(List<ActorRouteClip> routes,List<EntityLookAtClip> looks,
                     List<? extends EntityClip> stagedClips,ActorAnimationDraftView pose) {
            this(routes,looks,stagedClips,pose,Set.of());
        }
    }

    public ActorRehearsalFrame {
        layers = Map.copyOf(layers);
        props = Map.copyOf(props);
        cues = List.copyOf(cues);
    }

    public EntitySample sample(TimelineTrack track, EntityClipSampler sampler, float seconds) {
        var layer = layerAt(track,seconds);
        return layer == null ? sampler.sampleSnapshot(seconds)
                : sampler.sampleRehearsal(seconds, layer.routes(), layer.looks(), layer.stagedClips(),layer.excluded());
    }

    public ActorAnimationDraftView pose(TimelineTrack track) {
        var layer = layers.get(track);
        return layer == null ? null : layer.pose();
    }
}
