package com.director.timeline.model;

import com.director.timeline.model.audio.AudioTimelineClip;
import com.director.timeline.model.entity.EntityTimelineClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import java.util.UUID;

public final class TimelineClipCopies {
    private TimelineClipCopies() {}
    private static void assignCopyIds(TimelineModelPersistence.EntityClipDTO clip) {
        if (clip == null) return;
        clip.id = UUID.randomUUID().toString();
        if (clip.keyframes != null) {
            clip.keyframes.forEach(key -> {
                if (key != null) key.id = UUID.randomUUID().toString();
            });
        }
        // Nested spawn-owned animation must receive a new identity so paste/duplicate
        // does not share UUID (or appear to share) with the source clip.
        if (clip.spawnBoneAnimation != null) assignCopyIds(clip.spawnBoneAnimation);
        if (clip.spawnIntervals != null) clip.spawnIntervals.forEach(TimelineClipCopies::assignCopyIds);
    }

    public static com.director.timeline.model.entity.EntityClip copyEntityClip(com.director.timeline.model.entity.EntityClip source) {
        var dto = TimelineModelPersistence.entityClipToDTO(source);
        assignCopyIds(dto);
        return TimelineModelPersistence.entityClipFromDTO(dto);
    }

    public static TimelineClip copy(TimelineClip source) {
        return copy(source, false);
    }

    public static TimelineClip copyForCut(TimelineClip source) {
        return copy(source, true);
    }

    private static TimelineClip copy(TimelineClip source, boolean preserveAudioBinding) {
        if (source instanceof EntityTimelineClip wrapper) {
            return new EntityTimelineClip(copyEntityClip(wrapper.getEntityClip()), source.getColor());
        }
        if (source instanceof AudioTimelineClip) {
            var copy = new AudioTimelineClip(source);
            if (!preserveAudioBinding) {
                copy.setBoundContainerId(null);
                copy.setBoundContainerName(null);
            }
            return copy;
        }
        if (source instanceof com.director.core.voxel.VoxelClip voxel) return voxel.duplicateShallow();
        if (source instanceof com.director.atmosphere.ParticleEmitterClip emitter) return new com.director.atmosphere.ParticleEmitterClip(emitter);
        if (source instanceof com.director.dialogue.DialogueClip dialogue) return new com.director.dialogue.DialogueClip(dialogue);
        if(source instanceof com.director.lighting.LightTimelineClip light) return new com.director.lighting.LightTimelineClip(light);
        return new TimelineClip(source);
    }
}
