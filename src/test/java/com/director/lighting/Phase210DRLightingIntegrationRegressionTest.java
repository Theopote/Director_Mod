package com.director.lighting;

import com.director.timeline.model.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.lighting.PointLightEditor;
import com.director.ui.lighting.StaggerLightCommand;
import com.director.ui.timeline.commands.DeleteClipCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.google.gson.Gson;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-D.R — Comprehensive Lighting Animation Integration & Freeze Regression Suite (DR-01 .. DR-06).
 */
class Phase210DRLightingIntegrationRegressionTest {

    private TimelineCommandHistory history;

    @BeforeEach
    void setUp() {
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        PointLightEditor.clearMultiSelection();
    }

    @AfterEach
    void tearDown() {
        PointLightEditor.clearMultiSelection();
        PointLightRuntime.clear();
        TimelineCommandBridge.bind(null);
    }

    private static TimelineModel newModel(float duration) {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(duration);
        return model;
    }

    private static LightTimelineClip addClip(TimelineModel model, TimelineTrack track, PointLight light, float start, float end) {
        model.replacePointLight(light.id(), light);
        LightTimelineClip clip = new LightTimelineClip(light.name(), start, end, light.id());
        assertTrue(track.addClip(clip));
        return clip;
    }

    // DR-01: Wrong/unlocked track parameter, deleted/foreign track, export-active state, and stale confirmation targets
    @Test
    void dr01_presetCommandRejectsMismatchedTrackForeignTrackExportAndStaleTargets() {
        TimelineModel model = newModel(20f);
        TimelineTrack lockedTrack = new TimelineTrack("Locked", TrackType.LIGHT);
        TimelineTrack unlockedTrack = new TimelineTrack("Unlocked", TrackType.LIGHT);
        model.addTrack(lockedTrack);
        model.addTrack(unlockedTrack);

        PointLight spot = PointLight.createSpotlight(0, 70, 0, 0f, 45f);
        LightTimelineClip clip = addClip(model, lockedTrack, spot, 0f, 5f);
        lockedTrack.setLocked(true);

        // Passing another UNLOCKED track must NEVER bypass the clip's real locked track
        assertEquals(LightAnimationPresets.ApplyResult.BLOCKED_INVALID,
                LightAnimationPresets.apply(model, unlockedTrack, clip, LightAnimationPresets.Preset.FADE_IN, null, false));
        assertEquals(0f, clip.fadeIn(), 1e-5f);

        // Passing a track from another project or a deleted track must be rejected
        TimelineModel otherProject = newModel(20f);
        TimelineTrack foreignTrack = new TimelineTrack("Foreign", TrackType.LIGHT);
        otherProject.addTrack(foreignTrack);
        lockedTrack.setLocked(false);
        assertEquals(LightAnimationPresets.ApplyResult.BLOCKED_INVALID,
                LightAnimationPresets.apply(model, foreignTrack, clip, LightAnimationPresets.Preset.FADE_IN, null, false));

        // Video export active must block preset application at the backend command entry
        assertEquals(LightAnimationPresets.ApplyResult.BLOCKED_LOCKED,
                LightAnimationPresets.applyInternal(model, lockedTrack, clip, LightAnimationPresets.Preset.FADE_IN, null, false, true));
        assertEquals(0f, clip.fadeIn(), 1e-5f);

        // Stale target during confirmation: delete clip or lock track before confirming replace -> blocked
        clip.addKeyframe(new LightKeyframe(1f, spot));
        assertEquals(LightAnimationPresets.ApplyResult.REQUIRES_CONFIRMATION,
                LightAnimationPresets.apply(model, lockedTrack, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, null, false));
        lockedTrack.setLocked(true);
        assertEquals(LightAnimationPresets.ApplyResult.BLOCKED_LOCKED,
                LightAnimationPresets.apply(model, lockedTrack, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, null, true));
        lockedTrack.setLocked(false);

        lockedTrack.removeClip(clip);
        assertEquals(LightAnimationPresets.ApplyResult.BLOCKED_INVALID,
                LightAnimationPresets.apply(model, lockedTrack, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, null, true));
        assertEquals(0, history.getUndoSize());
    }

    // DR-02: Combined animation determinism across all 7 multi-feature scenarios (forward, backward, jump, repeat)
    @Test
    void dr02_combinedAnimationsAreDeterministicAcrossForwardBackwardAndRepeatedSampling() {
        TimelineModel model = newModel(30f);

        // 1) Brightness keyframes + fadeIn/fadeOut
        TimelineTrack t1 = new TimelineTrack("Arch", TrackType.LIGHT);
        model.addTrack(t1);
        PointLight arch = PointLight.create(10, 66, 0).inGroup("Facade");
        LightTimelineClip c1 = addClip(model, t1, arch, 0f, 10f);
        c1.setFadeIn(2f);
        c1.setFadeOut(2f);
        c1.addKeyframe(new LightKeyframe(0f, arch.settings(4f, 8f, 1f, true)));
        c1.addKeyframe(new LightKeyframe(10f, arch.settings(14f, 12f, 1f, true)));

        // 2) Spotlight sweep + Breath effect
        TimelineTrack t2 = new TimelineTrack("SweepSpot", TrackType.LIGHT);
        model.addTrack(t2);
        PointLight sweepSpot = PointLight.createSpotlight(20, 72, 0, 0f, 45f);
        LightTimelineClip c2 = addClip(model, t2, sweepSpot, 5f, 20f);
        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, t2, c2, LightAnimationPresets.Preset.HORIZONTAL_SWEEP,
                        new LightAnimationPresets.Options(90f, false, TimelineInterpolation.SMOOTH), false));
        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, t2, c2, LightAnimationPresets.Preset.BREATH, null, false));

        // 3) Cone angle animation + Pulse effect
        TimelineTrack t3 = new TimelineTrack("ConeSpot", TrackType.LIGHT);
        model.addTrack(t3);
        PointLight coneSpot = PointLight.createSpotlight(30, 72, 0, 0f, 60f);
        LightTimelineClip c3 = addClip(model, t3, coneSpot, 15f, 30f);
        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, t3, c3, LightAnimationPresets.Preset.CONE_EXPAND,
                        new LightAnimationPresets.Options(60f, false, TimelineInterpolation.SMOOTH), false));
        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, t3, c3, LightAnimationPresets.Preset.PULSE, null, false));

        // 4) Stagger turnOn + group gain
        model.setLightGroup("Facade", new LightGroup(true, 1.25f, LightEffect.NONE, false));
        TimelineTrack t4 = new TimelineTrack("Arch2", TrackType.LIGHT);
        model.addTrack(t4);
        PointLight arch2 = PointLight.create(14, 66, 0).inGroup("Facade");
        LightTimelineClip c4 = addClip(model, t4, arch2, 0f, 10f);
        var staggerTargets = StaggerLightCommand.targetsAt(model, "Facade", 1f);
        history.executeCommand(StaggerLightCommand.apply(model, staggerTargets, arch, 1f, 3f,
                StaggerLightCommand.Order.DISTANCE, 0, true));

        // 5) Line light anchor animation + fade
        TimelineTrack t5 = new TimelineTrack("Line", TrackType.LIGHT);
        model.addTrack(t5);
        PointLight line = PointLight.createLine(List.of(new LightPoint(0, 65, 5), new LightPoint(8, 65, 5)));
        LightTimelineClip c5 = addClip(model, t5, line, 4f, 18f);
        c5.setFadeIn(1.5f);
        c5.addKeyframe(new LightKeyframe(4f, line));
        c5.addKeyframe(new LightKeyframe(18f, line.withAnchor(1, new LightPoint(8, 70, 5))));

        // 6) Actor-attached light with animated local offset & yaw/pitch
        UUID actorId = UUID.randomUUID();
        TimelineTrack t6 = new TimelineTrack("ActorLight", TrackType.LIGHT);
        model.addTrack(t6);
        PointLight actorLight = PointLight.create(0, 2, 1)
                .withRig(new LightRig(true, 45f, 0.3f, 0f, actorId));
        LightTimelineClip c6 = addClip(model, t6, actorLight, 8f, 27f);
        c6.addKeyframe(new LightKeyframe(8f, actorLight.at(0, 1.5, 0.5).area(2, 2, -20f, 10f)));
        c6.addKeyframe(new LightKeyframe(27f, actorLight.at(0, 2.5, 1.5).area(2, 2, 30f, -10f)));

        float[] probes = {0.5f, 2.5f, 6.0f, 10.0f, 15.5f, 20.0f, 25.0f, 29.0f};
        List<List<PointLight>> forward = new ArrayList<>();
        for (float t : probes) {
            forward.add(LightTimelineSampler.sample(model, t));
        }
        // Reverse & random jump sampling must match bit-for-bit
        for (int i = probes.length - 1; i >= 0; i--) {
            assertEquals(forward.get(i), LightTimelineSampler.sample(model, probes[i]),
                    "Reverse sample mismatch at t=" + probes[i]);
        }
        assertEquals(forward.get(3), LightTimelineSampler.sample(model, probes[3]));
        // Actor attachment transform determinism
        PointLight attachedSample = LightTimelineSampler.sample(model, 17.5f).stream()
                .filter(l -> l.id().equals(actorLight.id())).findFirst().orElseThrow();
        Vec3d actorPos = new Vec3d(50, 64, -20);
        assertEquals(
                LightAttachments.transform(attachedSample, actorPos, 45f, 5f),
                LightAttachments.transform(attachedSample, actorPos, 45f, 5f));
    }

    // DR-03: Multi-track shared light, partial vs last reference deletion, Undo/Redo, locks & preset isolation
    @Test
    void dr03_sharedLightMultiTrackDeletionUndoLockAndPresetIsolation() {
        TimelineModel model = newModel(20f);
        TimelineTrack trackA = new TimelineTrack("Light A", TrackType.LIGHT);
        TimelineTrack trackB = new TimelineTrack("Light B", TrackType.LIGHT);
        model.addTrack(trackA);
        model.addTrack(trackB);

        PointLight shared = PointLight.createSpotlight(0, 70, 0, 0f, 45f).inGroup("Shared");
        LightTimelineClip clipA = addClip(model, trackA, shared, 0f, 10f);
        LightTimelineClip clipB = addClip(model, trackB, shared, 6f, 16f);

        // Apply preset to clipA -> clipB untouched
        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, trackA, clipA, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, null, false));
        assertEquals(2, clipA.getClipKeyframes().size());
        assertTrue(clipB.getClipKeyframes().isEmpty());

        // Overlap [6, 10): clipB started later -> clipB wins
        assertEquals(0f, LightTimelineSampler.sample(model, 8f).getFirst().yaw(), 1e-4f);
        // Muting trackB falls back cleanly to clipA
        trackB.setMuted(true);
        assertNotEquals(0f, LightTimelineSampler.sample(model, 8f).getFirst().yaw());
        trackB.setMuted(false);

        // Locking group blocks edits but NOT playback
        model.setLightGroup("Shared", LightGroup.DEFAULT.withLocked(true));
        assertEquals(1, LightTimelineSampler.sample(model, 8f).size());
        assertEquals(LightAnimationPresets.ApplyResult.BLOCKED_LOCKED,
                LightAnimationPresets.apply(model, trackB, clipB, LightAnimationPresets.Preset.FADE_IN, null, false));
        model.setLightGroup("Shared", LightGroup.DEFAULT.withLocked(false));

        // Deleting 1 of 2 clips keeps the shared PointLight asset alive
        history.executeCommand(new DeleteClipCommand(model, clipB, trackB.getClips()));
        assertNotNull(model.getPointLight(shared.id()));
        assertEquals(1, LightTimelineSampler.sample(model, 8f).size());

        // Deleting the last referencing clip removes the asset; Undo restores both clip and asset
        history.executeCommand(new DeleteClipCommand(model, clipA, trackA.getClips()));
        assertNull(model.getPointLight(shared.id()));
        assertTrue(LightTimelineSampler.sample(model, 8f).isEmpty());

        history.undo();
        assertNotNull(model.getPointLight(shared.id()));
        assertEquals(1, LightTimelineSampler.sample(model, 8f).size());
    }

    // DR-04 & DR-05: Persistence round-trip, project switching, Dirty hygiene, and runtime cache cleanup
    @Test
    void dr04AndDr05_persistenceProjectSwitchDirtyHygieneAndCacheCleanup() {
        TimelineModel projA = newModel(30f);
        TimelineTrack trackA = new TimelineTrack("Spot", TrackType.LIGHT);
        projA.addTrack(trackA);
        PointLight spot = PointLight.createSpotlight(5, 70, -5, 15f, 45f).inGroup("Stage");
        LightTimelineClip clip = addClip(projA, trackA, spot, 0f, 15f);
        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(projA, trackA, clip, LightAnimationPresets.Preset.CONE_EXPAND, null, false));
        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(projA, trackA, clip, LightAnimationPresets.Preset.FADE_IN, null, false));
        projA.setLightGroup("Stage", new LightGroup(true, 1.1f, LightEffect.NONE, true));

        // Verify cancelled preset / playback / scrub do NOT bump project/light edit revision or Undo stack
        projA.setLightGroup("Stage", new LightGroup(true, 1.1f, LightEffect.NONE, false));
        long revBefore = projA.getProjectRevision();
        long lightRevBefore = projA.getLightEditRevision();
        int undoBefore = history.getUndoSize();
        assertEquals(LightAnimationPresets.ApplyResult.REQUIRES_CONFIRMATION,
                LightAnimationPresets.apply(projA, trackA, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, null, false));
        projA.setPlaying(true);
        projA.setCurrentTime(7.5f);
        projA.setPlaying(false);
        assertEquals(revBefore, projA.getProjectRevision(), "Cancelled preset, playback, and scrub must not bump projectRevision");
        assertEquals(lightRevBefore, projA.getLightEditRevision(), "Cancelled preset, playback, and scrub must not bump lightEditRevision");
        assertEquals(undoBefore, history.getUndoSize());

        // Restore group lock & test full JSON save/reload round-trip
        projA.setLightGroup("Stage", new LightGroup(true, 1.1f, LightEffect.NONE, true));
        Gson gson = new Gson();
        var dto = gson.fromJson(gson.toJson(TimelineModelPersistence.toDTO(projA, null)),
                TimelineModelPersistence.TimelineDTO.class);
        TimelineModel restored = newModel(30f);
        TimelineModelPersistence.fromDTO(dto, restored, null);

        assertTrue(restored.getLightGroup("Stage").locked());
        assertEquals(1.1f, restored.getLightGroup("Stage").gain(), 1e-4f);
        assertEquals(LightTimelineSampler.sample(projA, 7.5f), LightTimelineSampler.sample(restored, 7.5f));

        // Project switch & PointLightRuntime.clear() release cached model reference cleanly
        PointLightRuntime.evaluateLightsIncremental(projA, true);
        assertSame(projA, PointLightRuntime.cachedModelForTest());
        PointLightRuntime.clear();
        assertNull(PointLightRuntime.cachedModelForTest());
        PointLightRuntime.evaluateLightsIncremental(restored, true);
        assertSame(restored, PointLightRuntime.cachedModelForTest());
    }

    // DR-06: Repeatable performance regression check on mixed static + animated + attached lights
    @Test
    void dr06_mixedLightingSamplingAndDiffPerformanceStaysBounded() {
        TimelineModel model = newModel(30f);
        for (int i = 0; i < 60; i++) {
            TimelineTrack track = new TimelineTrack("L" + i, TrackType.LIGHT);
            model.addTrack(track);
            PointLight light = (i % 3 == 0)
                    ? PointLight.createSpotlight(i * 4, 70, 0, 0f, 45f)
                    : PointLight.create(i * 4, 66, 0);
            LightTimelineClip clip = addClip(model, track, light, 0f, 30f);
            if (i % 2 == 0) {
                clip.setFadeIn(2f);
                clip.setFadeOut(2f);
                clip.addKeyframe(new LightKeyframe(0f, light.settings(4f, 8f, 1f, true)));
                clip.addKeyframe(new LightKeyframe(30f, light.at(i * 4, 72, 4).settings(14f, 12f, 1f, true)));
            }
        }

        // Warmup
        List<PointLight> prev = LightTimelineSampler.sample(model, 5f);
        for (int i = 0; i < 50; i++) {
            LightTimelineSampler.sample(model, (i % 29) + 0.5f);
        }

        int iterations = 200;
        long startNs = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            float t = (i % 29) + 0.25f;
            List<PointLight> cur = LightTimelineSampler.sample(model, t);
            PointLightChanges.affected(prev, cur);
            prev = cur;
        }
        double avgMs = (System.nanoTime() - startNs) / 1e6 / iterations;
        // Pure Java headless sanity budget: 60 mixed lights sample+diff should comfortably finish well under 5ms/frame
        assertTrue(avgMs < 5.0, "60 mixed lights sample+diff took " + avgMs + " ms/frame");
    }
}
