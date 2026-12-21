package com.director.timeline.playback.entity;

import com.director.actor.rig.skeleton.PoseBlendSettings;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorPresetBinding;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityAnimationClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.google.gson.Gson;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.3-R1 (DIR-073-F10): Standalone EntityAnimationClip must override
 * Spawn.preset during its active window, then restore Spawn.preset afterward.
 */
class Phase273R1ActorAnimationPriorityTest {

    private static EntityAnimationClip animClip(String name, float start, float end, String animId) {
        EntityAnimationClip clip = new EntityAnimationClip(name, start, end);
        clip.setAnimationId(animId);
        return clip;
    }

    @Test
    void standaloneAnimationOverridesSpawnPresetDuringWindowAndRestoresAfter() {
        ActorTrack track = new ActorTrack("Hero");
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", 0f, 10f);
        spawn.setPreset(new ActorPresetBinding("walk", true, 1.0f, PoseBlendSettings.DEFAULT));
        track.addClip(spawn);

        EntityAnimationClip wave = animClip("Wave", 2f, 5f, "wave");
        wave.setLoop(false);
        wave.setSpeed(1.5f);
        PoseBlendSettings waveBlend = new PoseBlendSettings(PoseBlendSettings.DEFAULT.mode(), 0.8f,
                PoseBlendSettings.DEFAULT.channels(), true, java.util.Set.of(), 0.2f, 0.3f);
        wave.setBlendSettings(waveBlend);
        track.addClip(wave);

        EntityClipSampler sampler = new EntityClipSampler(track);

        // Before [2, 5]: Walk
        EntitySample before = sampler.sampleSnapshot(1.0f);
        assertEquals("walk", before.animationId);
        assertTrue(before.animationLoop);
        assertEquals(1.0f, before.animationSpeed, 1e-4f);
        assertEquals(1.0f, before.animationLocalTime, 1e-4f);

        // Inside [2, 5]: Wave overrides Walk with its own loop/speed/blend/localTime
        EntitySample during = sampler.sampleSnapshot(3.5f);
        assertEquals("wave", during.animationId, "Standalone EntityAnimationClip must override Spawn.preset");
        assertFalse(during.animationLoop);
        assertEquals(1.5f, during.animationSpeed, 1e-4f);
        assertEquals(1.5f, during.animationLocalTime, 1e-4f);
        assertEquals(waveBlend, during.animationBlendSettings);

        // After [2, 5]: Restores Walk
        EntitySample after = sampler.sampleSnapshot(7.0f);
        assertEquals("walk", after.animationId);
        assertEquals(7.0f, after.animationLocalTime, 1e-4f);

        // Muted Wave keeps Walk
        wave.setMuted(true);
        EntitySample muted = sampler.sampleSnapshot(3.5f);
        assertEquals("walk", muted.animationId);
    }

    @Test
    void embeddedBoneAnimationStillLayersAboveStandaloneAnimationClip() {
        ActorTrack track = new ActorTrack("Hero");
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", 0f, 10f);
        spawn.setPreset(new ActorPresetBinding("walk", true, 1.0f, PoseBlendSettings.DEFAULT));
        spawn.setBoneAnimationId("custom_bone_pose");
        track.addClip(spawn);

        track.addClip(animClip("Wave", 2f, 5f, "wave"));

        EntityClipSampler sampler = new EntityClipSampler(track);
        EntitySample during = sampler.sampleSnapshot(3.0f);
        assertEquals("custom_bone_pose", during.animationId);
        assertFalse(during.animationIsPreset);
        assertNotNull(during.presetAnimation);
        assertEquals("wave", during.presetAnimation.id(),
                "Manual bone layer must sit above active standalone EntityAnimationClip");
    }

    @Test
    void seekContinuousAndExportSnapshotMatch() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack track = new TimelineTrack("Hero", TrackType.ACTOR);
        ActorTrack payload = new ActorTrack("Hero");
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", 0f, 10f);
        spawn.setPreset(new ActorPresetBinding("walk", true, 1.0f, PoseBlendSettings.DEFAULT));
        payload.addClip(spawn);
        payload.addClip(animClip("Wave", 2f, 5f, "wave"));
        track.setActorTrackPayload(payload);
        model.addTrack(track);

        EntityClipSampler continuous = new EntityClipSampler(payload);
        for (float t = 0f; t <= 3.0f; t += 0.5f) {
            continuous.sampleAt(t);
        }
        EntitySample contAt3 = continuous.sampleSnapshot(3.0f);

        Gson gson = new Gson();
        var dto = TimelineModelPersistence.toDTO(model, model.getViewportState());
        TimelineModel frozen = new TimelineModel(new TimelineViewportState(), false);
        frozen.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(
                gson.fromJson(gson.toJson(dto), TimelineModelPersistence.TimelineDTO.class),
                frozen, frozen.getViewportState());
        ActorTrack frozenPayload = frozen.getTracks().getFirst().getActorTrackPayload();
        EntitySample exportAt3 = new EntityClipSampler(frozenPayload).sampleSnapshot(3.0f);

        assertEquals("wave", contAt3.animationId);
        assertEquals(contAt3.animationId, exportAt3.animationId);
        assertEquals(contAt3.animationLocalTime, exportAt3.animationLocalTime, 1e-4f);
    }
}
