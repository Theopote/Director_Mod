package com.director.lighting;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.TimelineSamplingContext;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.TimelineCameraController;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-A: Lighting System Core Audit & Stabilization test suite (A-03 .. A-09).
 */
class Phase210ALightingCoreAuditTest {

    @AfterEach
    void tearDown() {
        PointLightRuntime.clear();
        TimelineCameraController.getInstance().init(null);
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
    }

    private static TimelineModel newModel(float duration) {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(duration);
        return model;
    }

    // A-03: Parameter boundary guards, zero-length clip, and duplicate-timestamp keyframe NaN safety
    @Test
    void t01_parameterBoundariesAndDuplicateTimestampKeyframesSafe() {
        UUID id = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class, () -> new PointLight(id, "Bad", Double.NaN, 0, 0, 10, 8, 1, true));
        assertThrows(IllegalArgumentException.class, () -> new PointLight(id, "Bad", 0, Double.POSITIVE_INFINITY, 0, 10, 8, 1, true));
        assertThrows(IllegalArgumentException.class, () -> new PointLight(id, "Bad", 0, 0, 0, -1, 8, 1, true));
        assertThrows(IllegalArgumentException.class, () -> new PointLight(id, "Bad", 0, 0, 0, 16, 8, 1, true));
        assertThrows(IllegalArgumentException.class, () -> new PointLight(id, "Bad", 0, 0, 0, 10, 0.5f, 1, true));
        assertThrows(IllegalArgumentException.class, () -> new PointLight(id, "Bad", 0, 0, 0, 10, 8, 0.1f, true));
        assertThrows(IllegalArgumentException.class, () -> new LightRig(true, 0f, 0.3f, 0f, null));
        assertThrows(IllegalArgumentException.class, () -> new LightEffect(LightEffect.Mode.BREATH, 1.5f, 1f, 0));
        assertThrows(IllegalArgumentException.class, () -> new LightGroup(true, -0.1f, LightEffect.NONE));

        // Zero-length request is normalized to MINIMUM_LENGTH by TimelineClip and yields empty at end boundary
        TimelineModel model = newModel(10f);
        PointLight base = PointLight.create(5, 65, 5);
        model.replacePointLight(base.id(), base);
        TimelineTrack track = new TimelineTrack("Lights", TrackType.LIGHT);
        model.addTrack(track);
        LightTimelineClip zeroClip = new LightTimelineClip("Zero", 3f, 3f, base.id());
        track.addClip(zeroClip);
        assertTrue(zeroClip.getEndTime() > zeroClip.getStartTime());
        assertEquals(1, LightTimelineSampler.sample(model, zeroClip.getStartTime()).size());
        assertTrue(LightTimelineSampler.sample(model, zeroClip.getEndTime()).isEmpty());

        // Duplicate-timestamp keyframes must NEVER produce 0/0 NaN crash (Phase 2.10-A fix)
        LightTimelineClip clip = new LightTimelineClip("DupKeys", 0f, 5f, base.id());
        clip.addKeyframe(new LightKeyframe(2f, base.settings(4f, 8f, 1f, true)));
        clip.addKeyframe(new LightKeyframe(2f, base.settings(12f, 10f, 1f, true)));
        PointLight atTwo = clip.sample(base, 2f);
        assertNotNull(atTwo);
        assertTrue(Float.isFinite(atTwo.brightness()) && Double.isFinite(atTwo.x()));
        // Direct NaN guard in interpolate
        PointLight interpNaN = LightTimelineClip.interpolate(base, base.settings(12f, 10f, 1f, true), Double.NaN);
        assertEquals(12f, interpNaN.brightness(), 1e-4f);
    }

    // A-04: Authoritative timeline sampling determinism (forward/reverse/random), mute, solo, lock, end cleanup
    @Test
    void t02_timelineSamplingDeterminismMuteSoloLockAndEndCleanup() {
        TimelineModel model = newModel(20f);
        TimelineTrack trackA = new TimelineTrack("Light A", TrackType.LIGHT);
        TimelineTrack trackB = new TimelineTrack("Light B", TrackType.LIGHT);
        model.addTrack(trackA);
        model.addTrack(trackB);

        PointLight spot = PointLight.createArea(10, 70, 10, 45f, -30f)
                .withRig(new LightRig(true, 60f, 0.35f, 1.0f, null))
                .inGroup("stage");
        PointLight line = PointLight.createLine(List.of(new LightPoint(0, 65, 0), new LightPoint(8, 65, 0)));
        model.replacePointLight(spot.id(), spot);
        model.replacePointLight(line.id(), line);
        model.setLightGroup("stage", new LightGroup(true, 1.2f, new LightEffect(LightEffect.Mode.BREATH, 0.3f, 1.5f, 7)));

        LightTimelineClip clipA = new LightTimelineClip("SpotClip", 2f, 12f, spot.id());
        clipA.setTurnOn(new LightTurnOn(2f, 4f));
        clipA.setEffect(new LightEffect(LightEffect.Mode.FLICKER, 0.25f, 2.0f, 42));
        clipA.addKeyframe(new LightKeyframe(2f, spot.settings(6f, 10f, 1f, true)));
        clipA.addKeyframe(new LightKeyframe(12f, spot.settings(15f, 16f, 1.5f, true)));
        trackA.addClip(clipA);

        LightTimelineClip clipB = new LightTimelineClip("LineClip", 5f, 15f, line.id());
        trackB.addClip(clipB);

        float[] times = {0f, 1.99f, 2f, 3f, 5f, 8.5f, 11.9f, 12f, 14.5f, 15f, 18f};
        List<List<PointLight>> baseline = new ArrayList<>();
        for (float t : times) baseline.add(LightTimelineSampler.sample(model, t));

        // Before start and after end have zero residue
        assertTrue(baseline.get(0).isEmpty());
        assertTrue(baseline.get(times.length - 1).isEmpty());

        // Reverse and random jumps match forward baseline bit-for-bit
        for (int i = times.length - 1; i >= 0; i--) {
            assertEquals(baseline.get(i), LightTimelineSampler.sample(model, times[i]), "Reverse mismatch @ t=" + times[i]);
        }
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < times.length; i++) order.add(i);
        Collections.shuffle(order, new Random(210L));
        for (int idx : order) {
            assertEquals(baseline.get(idx), LightTimelineSampler.sample(model, times[idx]), "Random mismatch @ t=" + times[idx]);
        }

        // Locked track still plays normally
        trackA.setLocked(true);
        assertEquals(baseline.get(5), LightTimelineSampler.sample(model, times[5]));
        trackA.setLocked(false);

        // Muted track suppresses output
        trackA.setMuted(true);
        List<PointLight> mutedSample = LightTimelineSampler.sample(model, 8.5f);
        assertEquals(1, mutedSample.size());
        assertEquals(line.id(), mutedSample.getFirst().id());
        trackA.setMuted(false);

        // Solo track isolates output
        trackA.setSolo(true);
        List<PointLight> soloSample = LightTimelineSampler.sample(model, 8.5f);
        assertEquals(1, soloSample.size());
        assertEquals(spot.id(), soloSample.getFirst().id());
        trackA.setSolo(false);
    }

    // A-04 / A-06: Camera-attached light uses deterministic export coverage in Program Preview and EXPORT gaps
    @Test
    void t03_cameraAttachedLightParityInProgramPreviewAndExportGaps() {
        TimelineModel model = newModel(20f);
        TimelineTrack camTrack = new TimelineTrack("Cam1", TrackType.CAMERA);
        model.addTrack(camTrack);
        DollyPathClip dolly = new DollyPathClip("Dolly", 0f, 5f);
        dolly.setAlignStartToCurrentPosition(false);
        dolly.setStartPosition(new Vec3d(0, 70, 0));
        dolly.setDirectionMode(DollyPathClip.DirectionMode.FIXED_DIRECTION);
        dolly.setFixedDirection(new Vec3d(0, 0, 1));
        dolly.setDistance(10f);
        dolly.setEntryYaw(0f);
        dolly.setEntryPitch(0f);
        camTrack.addCameraPathClip(dolly);

        PointLight camLight = PointLight.create(0, 0, 1)
                .withRig(new LightRig(false, 45f, 0.3f, 0f, LightAttachments.CAMERA));
        model.replacePointLight(camLight.id(), camLight);

        TimelineCameraController ctrl = TimelineCameraController.getInstance();
        ctrl.init(model);
        ctrl.setActiveCameraTrack(camTrack);

        // At t=10s (uncovered gap after Dolly ends at 5s):
        model.setCurrentTime(10f);
        ctrl.setWorkMode(TimelineCameraController.CameraWorkMode.FREE_EDIT);
        assertNull(LightAttachments.resolve(model, camLight),
                "In FREE_EDIT uncovered gap, camera snapshot is empty so camera-attached light is inactive");

        // In PROGRAM_PREVIEW, camera holds deterministic end pose -> attached light MUST resolve
        ctrl.setWorkMode(TimelineCameraController.CameraWorkMode.PROGRAM_PREVIEW);
        PointLight inProgramPreview = LightAttachments.resolve(model, camLight);
        assertNotNull(inProgramPreview, "PROGRAM_PREVIEW must resolve camera-attached light in held camera gap");

        // In EXPORT context (even if workMode is FREE_EDIT), attached light MUST match Program Preview
        ctrl.setWorkMode(TimelineCameraController.CameraWorkMode.FREE_EDIT);
        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
            PointLight inExport = LightAttachments.resolve(model, camLight);
            assertNotNull(inExport, "EXPORT must resolve camera-attached light in held camera gap");
            assertEquals(inProgramPreview.x(), inExport.x(), 1e-4);
            assertEquals(inProgramPreview.y(), inExport.y(), 1e-4);
            assertEquals(inProgramPreview.z(), inExport.z(), 1e-4);
        }
    }

    // A-06 / A-07: Editor markers suppressed during both Export and Program Preview
    @Test
    void t04_markerOverlaySuppressedInProgramPreviewAndExport() {
        assertTrue(PointLightMarkerRenderer.shouldRenderMarkers(true, false, false));
        assertFalse(PointLightMarkerRenderer.shouldRenderMarkers(false, false, false));
        assertFalse(PointLightMarkerRenderer.shouldRenderMarkers(true, true, false));
        assertFalse(PointLightMarkerRenderer.shouldRenderMarkers(true, false, true));
    }

    // A-05: Project switch lifecycle, cache isolation, diagnostics reset on clear(), and unreferenced cleanup
    @Test
    void t05_projectSwitchLifecycleClearAndUnreferencedCleanup() {
        TimelineModel modelA = newModel(10f);
        TimelineTrack trackA = new TimelineTrack("LA", TrackType.LIGHT);
        modelA.addTrack(trackA);
        PointLight lightA = PointLight.create(0, 64, 0);
        modelA.replacePointLight(lightA.id(), lightA);
        trackA.addClip(new LightTimelineClip("CA", 0f, 10f, lightA.id()));
        modelA.setCurrentTime(5f);

        TimelineModel modelB = newModel(10f);
        modelB.setCurrentTime(5f);

        List<PointLight> resA = PointLightRuntime.evaluateLightsIncremental(modelA, true);
        assertEquals(1, resA.size());
        assertSame(modelA, PointLightRuntime.cachedModelForTest());

        // Direct switch to modelB must not retain modelA lights
        List<PointLight> resB = PointLightRuntime.evaluateLightsIncremental(modelB, true);
        assertTrue(resB.isEmpty());
        assertSame(modelB, PointLightRuntime.cachedModelForTest());

        // clear() detaches model listener and resets diagnostics cleanly
        PointLightRuntime.clear();
        assertNull(PointLightRuntime.cachedModelForTest());
        PointLightRuntime.Diagnostics diag = PointLightRuntime.diagnostics();
        assertEquals(0, diag.lights());
        assertEquals(0, diag.sections());
        assertEquals(0.0, diag.sampleMillis(), 1e-6);
        assertEquals(0.0, diag.pendingMillis(), 1e-6);

        // Unreferenced light cleanup & undo restore
        PointLight orphan = PointLight.create(10, 64, 10);
        modelA.replacePointLight(orphan.id(), orphan);
        List<PointLight> removed = LightLifecycle.removeUnreferenced(modelA, List.of(lightA.id(), orphan.id()));
        assertEquals(1, removed.size());
        assertEquals(orphan.id(), removed.getFirst().id());
        assertNull(modelA.getPointLight(orphan.id()));
        assertNotNull(modelA.getPointLight(lightA.id()));

        LightLifecycle.restore(modelA, removed);
        assertEquals(orphan, modelA.getPointLight(orphan.id()));
    }

    // A-03 / A-09: Full persistence round-trip for POINT/LINE/AREA + Rig + Group + TurnOn + Effect + Keyframes
    @Test
    void t06_persistenceRoundTripAllLightTypesGroupsEffectsAndRigs() {
        TimelineModel model = newModel(15f);
        TimelineTrack track = new TimelineTrack("Lights", TrackType.LIGHT);
        model.addTrack(track);

        PointLight pt = PointLight.create(1, 66, 2).inGroup("g1");
        PointLight area = PointLight.createArea(5, 70, 5, 30f, -20f)
                .withRig(new LightRig(true, 55f, 0.4f, 1.5f, null));
        PointLight line = PointLight.createLine(List.of(new LightPoint(0, 65, 0), new LightPoint(6, 67, 2)));
        model.replacePointLight(pt.id(), pt);
        model.replacePointLight(area.id(), area);
        model.replacePointLight(line.id(), line);
        model.setLightGroup("g1", new LightGroup(true, 1.35f, new LightEffect(LightEffect.Mode.PULSE, 0.4f, 2f, 9)));

        LightTimelineClip c1 = new LightTimelineClip("Pt", 0f, 10f, pt.id());
        c1.setTurnOn(new LightTurnOn(0f, 2f));
        c1.setEffect(new LightEffect(LightEffect.Mode.BREATH, 0.2f, 1f, 3));
        c1.addKeyframe(new LightKeyframe(0f, pt.settings(5f, 8f, 1f, true)));
        c1.addKeyframe(new LightKeyframe(10f, pt.settings(14f, 12f, 1.2f, true)));
        track.addClip(c1);
        track.addClip(new LightTimelineClip("Area", 2f, 12f, area.id()));
        track.addClip(new LightTimelineClip("Line", 4f, 14f, line.id()));

        List<PointLight> before = LightTimelineSampler.sample(model, 6f);
        assertEquals(3, before.size());

        String json = TimelineModelPersistence.toCompactJson(
                TimelineModelPersistence.toDTO(model, new TimelineViewportState()));
        TimelineModel restored = newModel(15f);
        TimelineModelPersistence.fromDTO(
                TimelineModelPersistence.fromJson(json), restored, new TimelineViewportState());

        List<PointLight> after = LightTimelineSampler.sample(restored, 6f);
        assertEquals(before, after, "Persisted and restored light samples must match identically");
    }

    // A-08: Reproducible headless CPU benchmark for 1 / 10 / 50 / 100 active lights
    @Test
    void t07_scalingBenchmarkOneTenFiftyHundredLights() {
        int[] counts = {1, 10, 50, 100};
        for (int count : counts) {
            TimelineModel model = newModel(30f);
            TimelineTrack track = new TimelineTrack("Bench", TrackType.LIGHT);
            model.addTrack(track);
            for (int i = 0; i < count; i++) {
                PointLight l = new PointLight(UUID.randomUUID(), "L" + i,
                        (i % 10) * 6.0, 66.0, (i / 10) * 6.0,
                        14f, 12f, 1f, true);
                model.replacePointLight(l.id(), l);
                track.addClip(new LightTimelineClip("C" + i, 0f, 30f, l.id()));
            }
            // Warmup
            List<PointLight> sampled = LightTimelineSampler.sample(model, 10f);
            assertEquals(count, sampled.size());
            for (int w = 0; w < 50; w++) {
                LightTimelineSampler.sample(model, (w % 29) + 0.5f);
                PointLightSampler.packed(sampled, 0, w * 0.5, 66.0, w * 0.5);
            }
            // Measure 200 timeline samples + 1000 spatial probes
            long t0 = System.nanoTime();
            for (int i = 0; i < 200; i++) {
                sampled = LightTimelineSampler.sample(model, (i % 290) * 0.1f);
            }
            long t1 = System.nanoTime();
            int sink = 0;
            for (int i = 0; i < 1000; i++) {
                sink ^= PointLightSampler.packed(sampled, 0x00F00000, (i % 60), 66.0, (i / 60) * 3.0);
            }
            long t2 = System.nanoTime();
            double timelineMsPerCall = (t1 - t0) / 200.0 / 1e6;
            double spatialUsPerProbe = (t2 - t1) / 1000.0 / 1e3;
            System.out.printf("[Phase210A-Bench] lights=%d timelineSample=%.4fms/call spatialProbe=%.4fus/probe sink=%d%n",
                    count, timelineMsPerCall, spatialUsPerProbe, sink);
            assertTrue(timelineMsPerCall < 10.0, "Timeline sampling too slow for " + count + " lights");
            assertTrue(spatialUsPerProbe < 200.0, "Spatial light probe too slow for " + count + " lights");
        }
    }

    // Regression: replacePointLight / setLightGroup / delete while paused MUST invalidate logic cache (no stale deleted light)
    @Test
    void t08_editRevisionInvalidatesLightCacheOnCreateEditDeleteAndGroupChange() {
        TimelineModel model = newModel(10f);
        TimelineTrack track = new TimelineTrack("Lights", TrackType.LIGHT);
        model.addTrack(track);
        model.setCurrentTime(5f);

        // Prime cache with empty lights at t=5s
        assertTrue(PointLightRuntime.evaluateLightsIncremental(model, true).isEmpty());

        // Add light + clip at same paused t=5s -> must immediately appear
        PointLight light = PointLight.create(10, 66, 10).inGroup("stage");
        model.replacePointLight(light.id(), light);
        LightTimelineClip clip = new LightTimelineClip("C1", 0f, 10f, light.id());
        track.addClip(clip);
        List<PointLight> afterCreate = PointLightRuntime.evaluateLightsIncremental(model, true);
        assertEquals(1, afterCreate.size());
        assertEquals(15f, afterCreate.getFirst().brightness(), 1e-4f);

        // Edit brightness via replacePointLight at same paused t=5s -> must immediately update
        PointLight dimmed = light.settings(6f, 12f, 1f, true);
        model.replacePointLight(light.id(), dimmed);
        List<PointLight> afterEdit = PointLightRuntime.evaluateLightsIncremental(model, true);
        assertEquals(1, afterEdit.size());
        assertEquals(6f, afterEdit.getFirst().brightness(), 1e-4f);

        // Disable group via setLightGroup at same paused t=5s -> must immediately turn off
        model.setLightGroup("stage", new LightGroup(false, 1f, LightEffect.NONE));
        assertTrue(PointLightRuntime.evaluateLightsIncremental(model, true).isEmpty());
        model.setLightGroup("stage", LightGroup.DEFAULT);
        assertEquals(1, PointLightRuntime.evaluateLightsIncremental(model, true).size());

        // Delete light via replacePointLight(id, null) at same paused t=5s -> MUST immediately disappear (never linger!)
        track.removeClip(clip);
        model.replacePointLight(light.id(), null);
        assertTrue(PointLightRuntime.evaluateLightsIncremental(model, true).isEmpty(),
                "Deleted light must never remain in PointLightRuntime logic cache");
    }

    // Regression: Sodium chunk invalidation path when WorldRenderer.chunks is null
    @Test
    void t09_sodiumSectionSchedulingDedupAndViewDistanceClamp() {
        PointLight a = PointLight.create(8, 64, 8); // range=8 -> bounds [-1..17, 55..73, -1..17]
        PointLight b = PointLight.create(10, 64, 10);
        List<PointLightChanges.Bounds> changed = PointLightChanges.affected(List.of(), List.of(a, b));
        assertEquals(2, changed.size());

        List<String> scheduled = new ArrayList<>();
        int count = PointLightRuntime.scheduleSodiumSections(
                changed, 0, 0, 8, -4, 19,
                (sx, sy, sz) -> scheduled.add(sx + "," + sy + "," + sz));
        assertTrue(count > 0);
        assertEquals(count, scheduled.size());
        // Deduplicated: no duplicate section coordinates even though light a & b overlap
        assertEquals(scheduled.size(), new java.util.HashSet<>(scheduled).size());
        // Contains the light's own section (0, 4, 0)
        assertTrue(scheduled.contains("0,4,0"));

        // Distant light outside view distance is safely clamped to 0 scheduled sections
        PointLight farLight = PointLight.create(5000, 64, 5000);
        int farCount = PointLightRuntime.scheduleSodiumSections(
                PointLightChanges.affected(List.of(), List.of(farLight)),
                0, 0, 8, -4, 19,
                (sx, sy, sz) -> fail("Out-of-view-distance section should not be scheduled"));
        assertEquals(0, farCount);
    }

    // Light clip Fade In / Fade Out smoothstep sampling, boundaries, and JSON persistence round-trip
    @Test
    void t10_fadeInFadeOutSamplingPersistenceAndUndo() {
        TimelineModel model = newModel(20f);
        TimelineTrack track = new TimelineTrack("FadeLights", TrackType.LIGHT);
        model.addTrack(track);
        PointLight base = PointLight.create(4, 65, 4); // brightness = 15
        model.replacePointLight(base.id(), base);

        LightTimelineClip clip = new LightTimelineClip("FadeClip", 2f, 12f, base.id());
        assertThrows(IllegalArgumentException.class, () -> clip.setFadeIn(-0.5f));
        assertThrows(IllegalArgumentException.class, () -> clip.setFadeOut(Float.NaN));

        var before = clip.captureState();
        clip.setFadeIn(2f);   // [2..4]
        clip.setFadeOut(4f);  // [8..12]
        track.addClip(clip);

        // At start (t=2s): multiplier == 0 -> no light emitted
        assertTrue(LightTimelineSampler.sample(model, 2f).isEmpty());
        // Mid fade-in (t=3s): smoothstep(0.5) = 0.5 -> brightness = 7.5
        assertEquals(7.5f, LightTimelineSampler.sample(model, 3f).getFirst().brightness(), 1e-4f);
        // Plateau (t=6s): full brightness = 15
        assertEquals(15f, LightTimelineSampler.sample(model, 6f).getFirst().brightness(), 1e-4f);
        // Mid fade-out (t=10s): smoothstep(0.5) = 0.5 -> brightness = 7.5
        assertEquals(7.5f, LightTimelineSampler.sample(model, 10f).getFirst().brightness(), 1e-4f);

        // Persistence round-trip preserves fadeIn/fadeOut identically
        String json = TimelineModelPersistence.toCompactJson(
                TimelineModelPersistence.toDTO(model, new TimelineViewportState()));
        TimelineModel restored = newModel(20f);
        TimelineModelPersistence.fromDTO(
                TimelineModelPersistence.fromJson(json), restored, new TimelineViewportState());
        assertEquals(LightTimelineSampler.sample(model, 3f), LightTimelineSampler.sample(restored, 3f));
        assertEquals(LightTimelineSampler.sample(model, 10f), LightTimelineSampler.sample(restored, 10f));

        // State undo restores fadeIn/fadeOut back to 0
        clip.restoreState(before);
        assertEquals(0f, clip.fadeIn(), 1e-6f);
        assertEquals(0f, clip.fadeOut(), 1e-6f);
        assertEquals(15f, LightTimelineSampler.sample(model, 2f).getFirst().brightness(), 1e-4f);
    }

    // Extending a light clip must NOT inject stray boundary keyframes; trimming inward still preserves slope
    @Test
    void t11_extendingClipDoesNotInjectStrayKeyframesWhileTrimmingPreservesSlope() {
        PointLight base = PointLight.create(0, 64, 0);
        LightTimelineClip clip = new LightTimelineClip("Ext", 2f, 8f, base.id());
        clip.addKeyframe(new LightKeyframe(3f, base.settings(4f, 8f, 1f, true)));
        clip.addKeyframe(new LightKeyframe(7f, base.settings(12f, 8f, 1f, true)));
        assertEquals(2, clip.getClipKeyframes().size());

        // Extend both ends: [2..8] -> [0..12] must keep exact 2 keyframes
        clip.setTimeRange(0f, 12f);
        assertEquals(2, clip.getClipKeyframes().size(), "Extending a clip must not synthesize extra boundary keyframes");
        assertEquals(4f, clip.sample(base, 0f).brightness(), 1e-4f);
        assertEquals(12f, clip.sample(base, 12f).brightness(), 1e-4f);

        // Trim inward: [0..12] -> [4..6] captures interpolated boundary values (6 and 10)
        var beforeTrim = clip.captureState();
        clip.setTimeRange(4f, 6f);
        assertEquals(6f, clip.sample(base, 4f).brightness(), 1e-4f);
        assertEquals(10f, clip.sample(base, 6f).brightness(), 1e-4f);

        // Undo restore recovers original 2 keyframes
        clip.restoreState(beforeTrim);
        assertEquals(2, clip.getClipKeyframes().size());
    }

    // Issue 2: World marker hidden outside active clip range unless selected
    @Test
    void t12_markerVisibilityRespectsActiveClipAndSelection() {
        PointLight a = PointLight.create(0, 64, 0);
        PointLight b = PointLight.create(10, 64, 0);
        PointLight attached = PointLight.create(0, 0, 1)
                .withRig(new LightRig(false, 45f, 0.3f, 0f, LightAttachments.CAMERA));

        var activeIds = java.util.Set.of(a.id());
        // Active light A is visible even when unselected
        assertTrue(PointLightMarkerRenderer.shouldRenderLightMarker(a, null, activeIds));
        // Inactive light B is hidden when unselected
        assertFalse(PointLightMarkerRenderer.shouldRenderLightMarker(b, null, activeIds));
        // Inactive light B becomes visible when selected
        assertTrue(PointLightMarkerRenderer.shouldRenderLightMarker(b, b, activeIds));
        // Attached light never shows standalone marker
        assertFalse(PointLightMarkerRenderer.shouldRenderLightMarker(attached, attached, java.util.Set.of(attached.id())));
    }

    // Issue 4: Spotlight aim math & cone ring match PointLightSampler's exact cone convention
    @Test
    void t13_spotlightAimAndConeGeometryMatchSamplerConvention() {
        Vec3d origin = new Vec3d(10, 70, 10);
        Vec3d target = new Vec3d(15, 65, 13);
        float[] yp = PointLightMarkerRenderer.computeAimYawPitch(origin, target);
        assertNotNull(yp);

        PointLight spot = PointLight.create(origin.x, origin.y, origin.z)
                .area(2f, 2f, yp[0], yp[1])
                .withRig(new LightRig(true, 40f, 0.3f, 0f, null));

        // Point directly along target direction (at distance 2) receives full spotlight cone factor (no angular attenuation)
        Vec3d dir = target.subtract(origin).normalize();
        Vec3d probeAhead = origin.add(dir.multiply(2.0));
        Vec3d probeBehind = origin.subtract(dir.multiply(2.0));
        double aheadLevel = PointLightSampler.level(List.of(spot), probeAhead.x, probeAhead.y, probeAhead.z);
        double behindLevel = PointLightSampler.level(List.of(spot), probeBehind.x, probeBehind.y, probeBehind.z);
        assertTrue(aheadLevel > 10.0, "Aimed spotlight should brightly illuminate target direction, got " + aheadLevel);
        assertEquals(0.0, behindLevel, 1e-6, "Opposite side of spotlight cone must receive 0 light");

        // Cone ring geometry stays finite with requested segment count
        List<Vec3d> ring = PointLightMarkerRenderer.computeSpotlightConeRing(origin, yp[0], yp[1], 40f, 8.0, 32);
        assertEquals(32, ring.size());
        for (Vec3d pt : ring) {
            assertTrue(Double.isFinite(pt.lengthSquared()));
            assertEquals(8.0, pt.distanceTo(origin), 1e-3);
        }
    }

    // Issue 1: Auto-keying inserts a new keyframe at playhead during drag and updates existing keyframe when on key
    @Test
    void t14_autoKeyingPreviewInsertsAndUpdatesKeyframeCleanly() {
        TimelineModel model = newModel(10f);
        TimelineTrack track = new TimelineTrack("Lights", TrackType.LIGHT);
        model.addTrack(track);
        PointLight base = PointLight.create(0, 64, 0);
        model.replacePointLight(base.id(), base);
        LightTimelineClip clip = new LightTimelineClip("Anim", 0f, 10f, base.id());
        clip.addKeyframe(new LightKeyframe(0f, base.settings(4f, 8f, 1f, true)));
        clip.addKeyframe(new LightKeyframe(10f, base.settings(12f, 8f, 1f, true)));
        track.addClip(clip);

        // Playhead at t=5s (no keyframe yet): auto-key creates 1 new keyframe and updates it live
        PointLight mid1 = base.settings(9f, 10f, 1f, true);
        PointLight mid2 = base.settings(14f, 12f, 1f, true);
        com.director.ui.lighting.PointLightParameterEditing.previewAutoKey(model, track, clip, 5f, mid1);
        assertEquals(3, clip.getClipKeyframes().size());
        com.director.ui.lighting.PointLightParameterEditing.previewAutoKey(model, track, clip, 5f, mid2);
        assertEquals(3, clip.getClipKeyframes().size(), "Continued drag at same playhead must update same auto-key, not duplicate");
        assertEquals(14f, clip.sample(base, 5f).brightness(), 1e-4f);

        // Clean up pending static state
        com.director.ui.lighting.PointLightParameterEditing.finish();
    }
}
