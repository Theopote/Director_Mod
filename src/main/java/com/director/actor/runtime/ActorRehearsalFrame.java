package com.director.actor.runtime;

import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.model.entity.EntityLookAtClip;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;

/** One editor-only actor pass. No temporary clips are attached to the project. */
public record ActorRehearsalFrame(float time, Map<TimelineTrack, Layer> layers, List<Cue> cues) {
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
    }

    public EntitySample sample(TimelineTrack track, EntityClipSampler sampler, float seconds) {
        var layer = layers.get(track);
        return layer == null ? sampler.sampleSnapshot(seconds)
                : sampler.sampleRehearsal(seconds, layer.routes(), layer.looks(), layer.stagedClips(),layer.excluded());
    }

    public ActorAnimationDraftView pose(TimelineTrack track) {
        var layer = layers.get(track);
        return layer == null ? null : layer.pose();
    }
}
