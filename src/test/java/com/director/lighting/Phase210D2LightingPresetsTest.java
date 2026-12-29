package com.director.lighting;

import com.director.timeline.model.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.google.gson.Gson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-D.2 — Lighting Animation Presets & Authoring Efficiency Regression Suite.
 */
class Phase210D2LightingPresetsTest {

    private TimelineCommandHistory history;

    @BeforeEach
    void setUp() {
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
    }

    @AfterEach
    void tearDown() {
        PointLightRuntime.clear();
        TimelineCommandBridge.bind(null);
    }

    private static TimelineModel newModel(float duration) {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(duration);
        return model;
    }

    private static LightTimelineClip addClip(TimelineModel model, PointLight light, float start, float end) {
        model.replacePointLight(light.id(), light);
        TimelineTrack track = new TimelineTrack("Light", TrackType.LIGHT);
        LightTimelineClip clip = new LightTimelineClip(light.name(), start, end, light.id());
        track.addClip(clip);
        model.addTrack(track);
        return clip;
    }

    // 1. Fade In / Fade Out presets configure fadeIn/fadeOut without creating redundant keyframes or touching other fields
    @Test
    void t01_fadeInAndFadeOutReuseExistingFadeWithoutCreatingKeyframes() {
        TimelineModel model = newModel(10f);
        PointLight light = PointLight.create(0, 64, 0);
        LightTimelineClip clip = addClip(model, light, 1f, 6f);
        TimelineTrack track = model.findTrackForClip(clip);
        LightKeyframe existing = new LightKeyframe(2f, light.settings(10f, 8f, 1f, true));
        clip.addKeyframe(existing);

        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, track, clip, LightAnimationPresets.Preset.FADE_IN, null, false));
        assertEquals(1.5f, clip.fadeIn(), 1e-4f);
        assertEquals(0f, clip.fadeOut(), 1e-4f);
        assertEquals(1, clip.getClipKeyframes().size(), "Fade preset must not remove or add keyframes");

        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, track, clip, LightAnimationPresets.Preset.FADE_OUT, null, false));
        assertEquals(1.5f, clip.fadeIn(), 1e-4f, "Fade Out must not wipe Fade In");
        assertEquals(1.5f, clip.fadeOut(), 1e-4f);
        assertEquals(1, clip.getClipKeyframes().size());
    }

    // 2. Breath, Flicker, Pulse reuse LightEffect without creating keyframes
    @Test
    void t02_breathFlickerPulseReuseLightEffectWithoutTouchingKeyframes() {
        TimelineModel model = newModel(10f);
        PointLight light = PointLight.create(0, 64, 0);
        LightTimelineClip clip = addClip(model, light, 0f, 5f);
        TimelineTrack track = model.findTrackForClip(clip);

        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, track, clip, LightAnimationPresets.Preset.BREATH, null, false));
        assertEquals(LightEffect.Mode.BREATH, clip.effect().mode());
        assertTrue(clip.getClipKeyframes().isEmpty());

        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, track, clip, LightAnimationPresets.Preset.FLICKER, null, false));
        assertEquals(LightEffect.Mode.FLICKER, clip.effect().mode());
        assertTrue(clip.getClipKeyframes().isEmpty());

        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, track, clip, LightAnimationPresets.Preset.PULSE, null, false));
        assertEquals(LightEffect.Mode.PULSE, clip.effect().mode());
        assertTrue(clip.getClipKeyframes().isEmpty());
    }

    // 3. Horizontal Sweep generates 2 standard keyframes with exact start/end, reverse & shortest-angle yaw
    @Test
    void t03_horizontalSweepGeneratesStandardKeyframesAndSupportsReverse() {
        TimelineModel model = newModel(10f);
        PointLight spot = PointLight.createSpotlight(0, 70, 0, 10f, 30f);
        LightTimelineClip clip = addClip(model, spot, 2f, 7f);
        TimelineTrack track = model.findTrackForClip(clip);

        var opts = new LightAnimationPresets.Options(90f, false, TimelineInterpolation.SMOOTH);
        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, track, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, opts, false));

        assertEquals(2, clip.getClipKeyframes().size());
        LightKeyframe k0 = (LightKeyframe) clip.getClipKeyframes().get(0);
        LightKeyframe k1 = (LightKeyframe) clip.getClipKeyframes().get(1);
        assertEquals(2f, k0.getTime(), 0f);
        assertEquals(7f, k1.getTime(), 0f, "End keyframe must sit at exact clip end (no end - epsilon)");
        assertEquals(TimelineInterpolation.SMOOTH, k0.getInterpolation());
        assertEquals(-35f, k0.value().yaw(), 1e-3f);
        assertEquals(55f, k1.value().yaw(), 1e-3f);
        assertEquals(30f, k0.value().pitch(), 1e-3f);
        // Base light must NOT be mutated
        assertEquals(10f, model.getPointLight(spot.id()).yaw(), 1e-4f);

        // Reverse swaps start and end yaw
        var revOpts = new LightAnimationPresets.Options(90f, true, TimelineInterpolation.LINEAR);
        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, track, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, revOpts, true));
        LightKeyframe r0 = (LightKeyframe) clip.getClipKeyframes().get(0);
        LightKeyframe r1 = (LightKeyframe) clip.getClipKeyframes().get(1);
        assertEquals(55f, r0.value().yaw(), 1e-3f);
        assertEquals(-35f, r1.value().yaw(), 1e-3f);
        assertEquals(TimelineInterpolation.LINEAR, r0.getInterpolation());

        // Ceiling spotlight (pitch = +90 deg) must tilt off gimbal lock so horizontal sweep visibly swings beam
        PointLight ceilingSpot = PointLight.createSpotlight(0, 72, 0, 0f, 90f);
        LightTimelineClip ceilingClip = addClip(model, ceilingSpot, 0f, 5f);
        TimelineTrack ceilingTrack = model.findTrackForClip(ceilingClip);
        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, ceilingTrack, ceilingClip,
                        LightAnimationPresets.Preset.HORIZONTAL_SWEEP, opts, false));
        LightKeyframe c0 = (LightKeyframe) ceilingClip.getClipKeyframes().get(0);
        LightKeyframe c1 = (LightKeyframe) ceilingClip.getClipKeyframes().get(1);
        assertEquals(45f, c0.value().pitch(), 1e-3f);
        assertEquals(45f, c1.value().pitch(), 1e-3f);
        var dir0 = PointLightMarkerRenderer.computeSpotlightDirection(c0.value().yaw(), c0.value().pitch());
        var dir1 = PointLightMarkerRenderer.computeSpotlightDirection(c1.value().yaw(), c1.value().pitch());
        assertTrue(dir0.distanceTo(dir1) > 0.5, "Ceiling horizontal sweep must visibly swing the spotlight beam");
    }

    // 4. Vertical Sweep respects [-90, 90] pitch bounds even from extreme pitch
    @Test
    void t04_verticalSweepClampsAndShiftsWindowWithinValidPitchBounds() {
        TimelineModel model = newModel(10f);
        PointLight spot = PointLight.createSpotlight(0, 70, 0, 0f, 85f); // near straight down
        LightTimelineClip clip = addClip(model, spot, 0f, 4f);
        TimelineTrack track = model.findTrackForClip(clip);

        var opts = new LightAnimationPresets.Options(60f, false, TimelineInterpolation.SMOOTH);
        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, track, clip, LightAnimationPresets.Preset.VERTICAL_SWEEP, opts, false));

        LightKeyframe k0 = (LightKeyframe) clip.getClipKeyframes().get(0);
        LightKeyframe k1 = (LightKeyframe) clip.getClipKeyframes().get(1);
        assertEquals(30f, k0.value().pitch(), 1e-3f);
        assertEquals(90f, k1.value().pitch(), 1e-3f);
        assertTrue(k0.value().pitch() >= -90f && k1.value().pitch() <= 90f);
    }

    // 5. Cone Expand & Cone Contract generate valid animated angle keyframes
    @Test
    void t05_coneExpandAndContractGenerateValidAngleKeyframes() {
        TimelineModel model = newModel(10f);
        PointLight spot = PointLight.createSpotlight(0, 70, 0, 0f, 90f); // angle=45
        LightTimelineClip clip = addClip(model, spot, 0f, 5f);
        TimelineTrack track = model.findTrackForClip(clip);

        var expandOpts = new LightAnimationPresets.Options(40f, false, TimelineInterpolation.LINEAR);
        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, track, clip, LightAnimationPresets.Preset.CONE_EXPAND, expandOpts, false));
        assertEquals(45f, LightTimelineSampler.sample(model, 0f).getFirst().rig().angle(), 1e-3f);
        assertEquals(65f, LightTimelineSampler.sample(model, 2.5f).getFirst().rig().angle(), 1e-3f);

        var contractOpts = new LightAnimationPresets.Options(30f, false, TimelineInterpolation.LINEAR);
        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, track, clip, LightAnimationPresets.Preset.CONE_CONTRACT, contractOpts, true));
        assertEquals(45f, LightTimelineSampler.sample(model, 0f).getFirst().rig().angle(), 1e-3f);
        assertEquals(30f, LightTimelineSampler.sample(model, 2.5f).getFirst().rig().angle(), 1e-3f);
    }

    // 6. Invalid parameters, ultra-short clips, and non-spotlight lights are safely blocked
    @Test
    void t06_invalidParamsShortClipsAndNonSpotlightsAreBlockedSafely() {
        TimelineModel model = newModel(10f);
        PointLight point = PointLight.create(0, 64, 0);
        LightTimelineClip pointClip = addClip(model, point, 0f, 5f);
        TimelineTrack track = model.findTrackForClip(pointClip);

        // Non-spotlight cannot use spotlight presets and is NEVER auto-converted to spotlight
        assertFalse(LightAnimationPresets.applicablePresets(point).contains(LightAnimationPresets.Preset.HORIZONTAL_SWEEP));
        assertEquals(LightAnimationPresets.ApplyResult.BLOCKED_UNSUPPORTED_LIGHT,
                LightAnimationPresets.apply(model, track, pointClip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, null, false));
        assertFalse(model.getPointLight(point.id()).rig().spotlight());

        // NaN magnitude blocked
        PointLight spot = PointLight.createSpotlight(0, 70, 0, 0f, 90f);
        LightTimelineClip spotClip = addClip(model, spot, 0f, 5f);
        TimelineTrack spotTrack = model.findTrackForClip(spotClip);
        assertEquals(LightAnimationPresets.ApplyResult.BLOCKED_INVALID,
                LightAnimationPresets.apply(model, spotTrack, spotClip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP,
                        new LightAnimationPresets.Options(Float.NaN, false, TimelineInterpolation.SMOOTH), false));

        // Ultra-short clip (< 0.05s) blocked
        LightTimelineClip tinyClip = addClip(model, spot, 1f, 1.01f);
        TimelineTrack tinyTrack = model.findTrackForClip(tinyClip);
        assertEquals(LightAnimationPresets.ApplyResult.BLOCKED_INVALID,
                LightAnimationPresets.apply(model, tinyTrack, tinyClip, LightAnimationPresets.Preset.FADE_IN, null, false));
    }

    // 7. Existing keyframes require explicit confirmation; cancelling leaves zero Undo and zero mutation
    @Test
    void t07_existingKeyframesRequireConfirmationAndCancelLeavesCleanState() {
        TimelineModel model = newModel(10f);
        PointLight spot = PointLight.createSpotlight(0, 70, 0, 0f, 90f);
        LightTimelineClip clip = addClip(model, spot, 0f, 5f);
        TimelineTrack track = model.findTrackForClip(clip);
        LightKeyframe original = new LightKeyframe(2f, spot.settings(7f, 8f, 1f, true));
        clip.addKeyframe(original);

        int undoBefore = history.getUndoSize();
        assertEquals(LightAnimationPresets.ApplyResult.REQUIRES_CONFIRMATION,
                LightAnimationPresets.apply(model, track, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, null, false));
        assertEquals(undoBefore, history.getUndoSize());
        assertEquals(1, clip.getClipKeyframes().size());
        assertSame(original, clip.getClipKeyframes().getFirst());

        // Confirmed replacement succeeds with 1 atomic Undo
        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, track, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, null, true));
        assertEquals(undoBefore + 1, history.getUndoSize());
        assertEquals(2, clip.getClipKeyframes().size());
    }

    // 8. Track lock & group lock block preset application
    @Test
    void t08_trackLockAndGroupLockBlockPresetApplication() {
        TimelineModel model = newModel(10f);
        PointLight spot = PointLight.createSpotlight(0, 70, 0, 0f, 90f).inGroup("Stage");
        LightTimelineClip clip = addClip(model, spot, 0f, 5f);
        TimelineTrack track = model.findTrackForClip(clip);

        track.setLocked(true);
        assertEquals(LightAnimationPresets.ApplyResult.BLOCKED_LOCKED,
                LightAnimationPresets.apply(model, track, clip, LightAnimationPresets.Preset.FADE_IN, null, false));
        track.setLocked(false);

        model.setLightGroup("Stage", LightGroup.DEFAULT.withLocked(true));
        assertEquals(LightAnimationPresets.ApplyResult.BLOCKED_LOCKED,
                LightAnimationPresets.apply(model, track, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP, null, false));
        assertTrue(clip.getClipKeyframes().isEmpty());
    }

    // 9 & 10. Single atomic Undo/Redo restores full clip state without affecting base light or sibling clips
    @Test
    void t09_singleAtomicUndoRedoAndIsolationFromBaseAndOtherClips() {
        TimelineModel model = newModel(10f);
        PointLight spot = PointLight.createSpotlight(0, 70, 0, 15f, 45f);
        LightTimelineClip clipA = addClip(model, spot, 0f, 5f);
        LightTimelineClip clipB = new LightTimelineClip("B", 5f, 10f, spot.id());
        TimelineTrack track = model.findTrackForClip(clipA);
        track.addClip(clipB);

        LightKeyframe origKey = new LightKeyframe(1f, spot.settings(9f, 8f, 1f, true));
        origKey.setInterpolation(TimelineInterpolation.STEP);
        clipA.addKeyframe(origKey);
        clipA.setFadeIn(0.5f);

        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, track, clipA, LightAnimationPresets.Preset.CONE_EXPAND,
                        new LightAnimationPresets.Options(50f, false, TimelineInterpolation.SMOOTH), true));
        assertEquals(1, history.getUndoSize());
        assertEquals(2, clipA.getClipKeyframes().size());
        assertTrue(clipB.getClipKeyframes().isEmpty(), "Other clip referencing same light must remain untouched");
        assertEquals(spot, model.getPointLight(spot.id()), "Base light must remain untouched");

        history.undo();
        assertEquals(1, clipA.getClipKeyframes().size());
        assertEquals(9f, ((LightKeyframe) clipA.getClipKeyframes().getFirst()).value().brightness(), 1e-4f);
        assertEquals(TimelineInterpolation.STEP, clipA.getClipKeyframes().getFirst().getInterpolation());
        assertEquals(0.5f, clipA.fadeIn(), 1e-4f);

        history.redo();
        assertEquals(2, clipA.getClipKeyframes().size());
        assertEquals(TimelineInterpolation.SMOOTH, clipA.getClipKeyframes().getFirst().getInterpolation());
    }

    // 11, 12 & 13. Persistence round-trip + forward/backward/repeated sampling determinism
    @Test
    void t10_presetsSurvivePersistenceAndSampleDeterministically() {
        TimelineModel model = newModel(10f);
        PointLight spot = PointLight.createSpotlight(0, 70, 0, 0f, 45f);
        LightTimelineClip clip = addClip(model, spot, 0f, 6f);
        TimelineTrack track = model.findTrackForClip(clip);

        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, track, clip, LightAnimationPresets.Preset.HORIZONTAL_SWEEP,
                        new LightAnimationPresets.Options(80f, false, TimelineInterpolation.SMOOTH), false));
        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, track, clip, LightAnimationPresets.Preset.FADE_IN, null, false));
        assertEquals(LightAnimationPresets.ApplyResult.APPLIED,
                LightAnimationPresets.apply(model, track, clip, LightAnimationPresets.Preset.BREATH, null, false));

        Gson gson = new Gson();
        var dto = gson.fromJson(gson.toJson(TimelineModelPersistence.toDTO(model, null)),
                TimelineModelPersistence.TimelineDTO.class);
        TimelineModel restored = newModel(10f);
        TimelineModelPersistence.fromDTO(dto, restored, null);

        float[] probes = {0.5f, 1.5f, 3.0f, 4.8f, 5.9f};
        for (float t : probes) {
            assertEquals(LightTimelineSampler.sample(model, t), LightTimelineSampler.sample(restored, t));
        }
        // Reverse & repeated probes remain identical
        for (int i = probes.length - 1; i >= 0; i--) {
            float t = probes[i];
            assertEquals(LightTimelineSampler.sample(model, t), LightTimelineSampler.sample(restored, t));
        }
    }
}
