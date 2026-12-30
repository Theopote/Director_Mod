package com.director.client.camera;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.CameraTrackSampler;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.google.gson.Gson;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-F.3 regression & lifecycle tests:
 * <ul>
 *   <li>DoF parameter validity, interpolation, discrete switching, multi-clip cuts, determinism,
 *       Free-Edit release, JSON persistence, and Undo/Redo;</li>
 *   <li>Pure-logic {@link CameraDepthOfFieldLifecycle} state machine (on-demand create, reuse,
 *       3s idle grace, resize, Iris yield/recovery, auxiliary pass skip, partial init cleanup,
 *       explicit release, idempotent close, lens UBO cache invalidation);</li>
 *   <li>Unimplemented post-processing placeholder cleanup, outdated i18n removal, and shader guards.</li>
 * </ul>
 */
class Phase210F3DepthOfFieldTest {

    @AfterEach
    void tearDown() {
        CameraRenderOverride.clear();
        CameraDepthOfField.close();
    }

    // ==================== 8A. DoF Parameter & Sampling Logic ====================

    @Test
    void cameraSampleValidatesDepthOfFieldAndRejectsInvalidInputs() {
        CameraSample valid = new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 70f, 0.1f, 1000f, true, 12.5f, 2.8f);
        assertTrue(valid.hasValidDepthOfField());

        CameraSample disabled = new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 70f, 0.1f, 1000f, false, 12.5f, 2.8f);
        assertFalse(disabled.hasValidDepthOfField());

        assertFalse(new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 70f, 0.1f, 1000f, true, Float.NaN, 2.8f).hasValidDepthOfField());
        assertFalse(new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 70f, 0.1f, 1000f, true, Float.POSITIVE_INFINITY, 2.8f).hasValidDepthOfField());
        assertFalse(new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 70f, 0.1f, 1000f, true, -1.0f, 2.8f).hasValidDepthOfField());
        assertFalse(new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 70f, 0.1f, 1000f, true, 10f, 0.0f).hasValidDepthOfField());
        assertFalse(new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 70f, 0.1f, 1000f, true, 10f, -2.0f).hasValidDepthOfField());
        assertFalse(new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 70f, 0.1f, 1000f, true, 10f, Float.NaN).hasValidDepthOfField());
        assertFalse(new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 70f, 0.0f, 1000f, true, 10f, 2.8f).hasValidDepthOfField());
        assertFalse(new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 70f, 10.0f, 10.0f, true, 10f, 2.8f).hasValidDepthOfField());
        assertFalse(new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 70f, 10.0f, 5.0f, true, 10f, 2.8f).hasValidDepthOfField());
        assertFalse(new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 70f, Float.NaN, 1000f, true, 10f, 2.8f).hasValidDepthOfField());
    }

    @Test
    void cameraKeyframeSanitizesFocusDistanceAndAperture() {
        CameraKeyframe kf = new CameraKeyframe("K", 0f);
        kf.setFocusDistance(15f);
        kf.setFocusDistance(Float.NaN);
        assertEquals(15f, kf.getFocusDistance(), 1e-4f, "NaN focusDistance must be ignored");
        kf.setFocusDistance(-5f);
        assertEquals(0f, kf.getFocusDistance(), 1e-4f, "Negative focusDistance must clamp to 0");

        kf.setAperture(4.0f);
        kf.setAperture(Float.POSITIVE_INFINITY);
        assertEquals(4.0f, kf.getAperture(), 1e-4f, "Infinite aperture must be ignored");
        kf.setAperture(0.0f);
        assertEquals(0.01f, kf.getAperture(), 1e-4f, "Zero aperture must clamp to >= 0.01");
        kf.setAperture(200f);
        assertEquals(64.0f, kf.getAperture(), 1e-4f, "Aperture above max must clamp to 64.0");
    }

    @Test
    void dofInterpolationDiscreteSwitchAndMultiClipCutAreDeterministic() {
        TimelineTrack track = new TimelineTrack("Cam", TrackType.CAMERA);

        CustomPathClip clipA = new CustomPathClip("ShotA", 0f, 4f);
        CameraKeyframe a0 = new CameraKeyframe("A0", 0f);
        a0.setPosition(new Vector3f(0f, 64f, 0f));
        a0.setDepthOfFieldEnabled(true);
        a0.setFocusDistance(10f);
        a0.setAperture(2.0f);
        a0.setSegmentPathType(CameraKeyframe.SegmentPathType.LINEAR);

        CameraKeyframe a1 = new CameraKeyframe("A1", 4f);
        a1.setPosition(new Vector3f(10f, 64f, 0f));
        a1.setDepthOfFieldEnabled(false);
        a1.setFocusDistance(30f);
        a1.setAperture(8.0f);
        a1.setSegmentPathType(CameraKeyframe.SegmentPathType.LINEAR);
        clipA.addKeyframe(a0);
        clipA.addKeyframe(a1);

        CustomPathClip clipB = new CustomPathClip("ShotB", 4f, 8f);
        CameraKeyframe b0 = new CameraKeyframe("B0", 4f);
        b0.setPosition(new Vector3f(20f, 70f, 0f));
        b0.setDepthOfFieldEnabled(true);
        b0.setFocusDistance(50f);
        b0.setAperture(1.8f);
        CameraKeyframe b1 = new CameraKeyframe("B1", 8f);
        b1.setPosition(new Vector3f(30f, 70f, 0f));
        b1.setDepthOfFieldEnabled(true);
        b1.setFocusDistance(50f);
        b1.setAperture(1.8f);
        clipB.addKeyframe(b0);
        clipB.addKeyframe(b1);

        track.addCameraPathClip(clipA);
        track.addCameraPathClip(clipB);

        CameraTrackSampler sampler = new CameraTrackSampler();

        // At t=1.0 (25% of clipA, ON->OFF fade-out): DoF stays active, holds source focus=10,
        // and smoothly widens f-stop (reduces blur strength 1/aperture) without midpoint pop.
        CameraSample s1 = sampler.sampleSnapshot(track, List.of(), 1.0f).orElseThrow();
        assertTrue(s1.depthOfFieldEnabled());
        assertTrue(s1.hasValidDepthOfField());
        assertEquals(10.0f, s1.focusDistance(), 1e-3f);
        assertTrue(s1.aperture() > 2.0f, "Aperture should increase as blur fades out");

        // At t=3.0 (75% of clipA, ON->OFF fade-out): still fading smoothly with even weaker blur
        // (larger f-stop than at t=1.0) rather than snapping off at t=2.0.
        CameraSample s3 = sampler.sampleSnapshot(track, List.of(), 3.0f).orElseThrow();
        assertTrue(s3.depthOfFieldEnabled());
        assertTrue(s3.hasValidDepthOfField());
        assertEquals(10.0f, s3.focusDistance(), 1e-3f);
        assertTrue(s3.aperture() > s1.aperture(), "Blur strength must monotonically decrease toward OFF keyframe");

        // At t=4.0 (cut into clipB): DoF ON with clipB params
        CameraSample s4 = sampler.sampleSnapshot(track, List.of(), 4.0f).orElseThrow();
        assertTrue(s4.depthOfFieldEnabled());
        assertEquals(50.0f, s4.focusDistance(), 1e-3f);
        assertEquals(1.8f, s4.aperture(), 1e-3f);

        // Random backward jump to t=1.0 must produce identical result
        CameraSample s1Again = sampler.sampleSnapshot(track, List.of(), 1.0f).orElseThrow();
        assertEquals(s1, s1Again);
    }

    @Test
    void offToOnAndOnToOffDoFTransitionsFadeSmoothlyWithoutMidpointJump() {
        TimelineTrack track = new TimelineTrack("SmoothDofFade", TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("FadeShot", 0f, 7f);

        CameraKeyframe k0 = new CameraKeyframe("K0", 0f);
        k0.setPosition(new Vector3f(0f, 64f, 0f));
        k0.setDepthOfFieldEnabled(false);
        k0.setFocusDistance(99f); // unused default on OFF keyframe; must not pull focus
        k0.setAperture(2.8f);
        k0.setSegmentPathType(CameraKeyframe.SegmentPathType.LINEAR);

        CameraKeyframe k1 = new CameraKeyframe("K1", 3f);
        k1.setPosition(new Vector3f(10f, 64f, 0f));
        k1.setDepthOfFieldEnabled(true);
        k1.setFocusDistance(12f);
        k1.setAperture(1.8f);
        k1.setSegmentPathType(CameraKeyframe.SegmentPathType.CATMULL_ROM);

        CameraKeyframe k2 = new CameraKeyframe("K2", 6f);
        k2.setPosition(new Vector3f(20f, 64f, 0f));
        k2.setDepthOfFieldEnabled(false);
        k2.setFocusDistance(77f); // unused default on OFF keyframe
        k2.setAperture(5.6f);
        k2.setSegmentPathType(CameraKeyframe.SegmentPathType.BEZIER);

        CameraKeyframe k3 = new CameraKeyframe("K3", 7f);
        k3.setPosition(new Vector3f(25f, 64f, 0f));
        k3.setDepthOfFieldEnabled(false);

        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        clip.addKeyframe(k2);
        clip.addKeyframe(k3);
        track.addCameraPathClip(clip);

        CameraTrackSampler sampler = new CameraTrackSampler();

        // Exact OFF keyframe K0: disabled (zero GPU pass)
        CameraSample atStart = sampler.sampleSnapshot(track, List.of(), 0.0f).orElseThrow();
        assertFalse(atStart.depthOfFieldEnabled());

        // Off -> On fade-in: focus locks to K1 (12.0), blur strength (1 / aperture) rises monotonically
        // from ~0 at t=0.05 through midpoint t=1.5 to full 1/1.8 at t=3.0 without any jump at t=1.5.
        float prevStrength = 0f;
        for (int i = 1; i <= 30; i++) {
            float t = i * 0.1f;
            CameraSample s = sampler.sampleSnapshot(track, List.of(), t).orElseThrow();
            assertTrue(s.depthOfFieldEnabled(), "Expected DoF active during fade-in at t=" + t);
            assertEquals(12.0f, s.focusDistance(), 1e-4f, "OFF endpoint default focus must not leak");
            float strength = 1f / s.aperture();
            assertTrue(strength > prevStrength, "Blur strength must increase smoothly at t=" + t);
            prevStrength = strength;
        }
        CameraSample atPeak = sampler.sampleSnapshot(track, List.of(), 3.0f).orElseThrow();
        assertEquals(1.8f, atPeak.aperture(), 1e-4f);

        // On -> Off fade-out: focus stays at K1 (12.0), blur strength decreases monotonically to 0
        for (int i = 1; i < 30; i++) {
            float t = 3.0f + i * 0.1f;
            CameraSample s = sampler.sampleSnapshot(track, List.of(), t).orElseThrow();
            assertTrue(s.depthOfFieldEnabled(), "Expected DoF active during fade-out at t=" + t);
            assertEquals(12.0f, s.focusDistance(), 1e-4f, "OFF endpoint default focus must not leak");
            float strength = 1f / s.aperture();
            assertTrue(strength < prevStrength, "Blur strength must decrease smoothly at t=" + t);
            prevStrength = strength;
        }
        CameraSample atEnd = sampler.sampleSnapshot(track, List.of(), 6.0f).orElseThrow();
        assertFalse(atEnd.depthOfFieldEnabled());
    }

    @Test
    void freeEditReleaseClearsTimelineOwnershipForDoF() {
        CameraSample dofSample = new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 70f, 0.1f, 1000f, true, 12f, 2.0f);
        CameraRenderOverride.publish(true, dofSample);
        assertTrue(CameraRenderOverride.get().isTimelineOwner());
        assertTrue(CameraRenderOverride.get().sample().hasValidDepthOfField());

        CameraRenderOverride.clear();
        assertFalse(CameraRenderOverride.get().isTimelineOwner());
        assertFalse(CameraRenderOverride.get().sample().hasValidDepthOfField());
    }

    @Test
    void dofParametersSurviveJsonPersistenceAndUndoRedo() throws Exception {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        TimelineTrack track = new TimelineTrack("Camera 1", TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("DofShot", 0f, 5f);
        CameraKeyframe kf = new CameraKeyframe("K0", 0f);
        kf.setPosition(new Vector3f(1f, 65f, 2f));
        kf.setNearPlane(0.25f);
        kf.setFarPlane(512f);
        kf.setDepthOfFieldEnabled(true);
        kf.setFocusDistance(24.5f);
        kf.setAperture(2.2f);
        clip.addKeyframe(kf);
        track.addCameraPathClip(clip);
        model.addTrack(track);

        // Undo/Redo snapshot semantics
        TimelineCommandHistory history = new TimelineCommandHistory();
        CameraKeyframe before = kf.copy();
        kf.setFocusDistance(40f);
        kf.setAperture(5.6f);
        CameraKeyframe after = kf.copy();
        history.executeCommand(new TimelineCommand() {
            @Override public void execute() { kf.copyFrom(after); }
            @Override public void undo() { kf.copyFrom(before); }
            @Override public String getDescription() { return "Edit DoF"; }
        });
        assertEquals(40f, kf.getFocusDistance(), 1e-4f);
        assertEquals(5.6f, kf.getAperture(), 1e-4f);
        assertTrue(history.undo());
        assertEquals(24.5f, kf.getFocusDistance(), 1e-4f);
        assertEquals(2.2f, kf.getAperture(), 1e-4f);
        assertTrue(history.redo());
        assertEquals(40f, kf.getFocusDistance(), 1e-4f);

        // JSON persistence round-trip
        Gson gson = new Gson();
        TimelineModelPersistence.TimelineDTO dto = TimelineModelPersistence.toDTO(model, model.getViewportState());
        String json = gson.toJson(dto);
        TimelineModelPersistence.TimelineDTO restoredDto = gson.fromJson(json, TimelineModelPersistence.TimelineDTO.class);
        TimelineModel loaded = new TimelineModel(new TimelineViewportState(), false);
        loaded.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(restoredDto, loaded, loaded.getViewportState());
        TimelineTrack loadedTrack = loaded.getAllTracks().stream()
                .filter(t -> t.getType() == TrackType.CAMERA).findFirst().orElseThrow();
        CustomPathClip loadedClip = (CustomPathClip) loadedTrack.getCameraPathClips().getFirst();
        CameraKeyframe loadedKf = loadedClip.getKeyframes().getFirst();
        assertTrue(loadedKf.isDepthOfFieldEnabled());
        assertEquals(40f, loadedKf.getFocusDistance(), 1e-3f);
        assertEquals(5.6f, loadedKf.getAperture(), 1e-3f);
        assertEquals(0.25f, loadedKf.getNearPlane(), 1e-3f);
        assertEquals(512f, loadedKf.getFarPlane(), 1e-3f);
    }

    // ==================== 8B. DoF GPU Resource Lifecycle (Pure Logic) ====================

    @Test
    void lifecycleCreatesOnDemandReusesAndSkipsRedundantLensUploads() {
        CameraDepthOfFieldLifecycle lc = new CameraDepthOfFieldLifecycle(3_000_000_000L);
        long t = 1_000_000_000L;

        // Inactive before any allocation -> SKIP
        assertEquals(CameraDepthOfFieldLifecycle.Action.SKIP,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, false, false, false, 1920, 1080, t)));
        assertFalse(lc.isAllocated());

        // First active DoF frame -> CREATE_AND_RENDER
        assertEquals(CameraDepthOfFieldLifecycle.Action.CREATE_AND_RENDER,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, true, false, 1920, 1080, t)));
        lc.onCreated(1920, 1080);
        assertTrue(lc.needsLensUpload(0.1f, 1000f, 10f, 2.8f));
        lc.markLensUploaded(0.1f, 1000f, 10f, 2.8f);
        lc.onRendered();

        // Next frame same resolution & params -> REUSE_AND_RENDER, no lens upload
        assertEquals(CameraDepthOfFieldLifecycle.Action.REUSE_AND_RENDER,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, true, false, 1920, 1080, t + 16_000_000L)));
        assertFalse(lc.needsLensUpload(0.1f, 1000f, 10f, 2.8f));
        lc.onRendered();

        // Parameter change triggers exactly one lens upload
        assertTrue(lc.needsLensUpload(0.1f, 1000f, 15f, 2.8f));
        lc.markLensUploaded(0.1f, 1000f, 15f, 2.8f);
        assertFalse(lc.needsLensUpload(0.1f, 1000f, 15f, 2.8f));

        var stats = lc.stats();
        assertEquals(1, stats.createCount());
        assertEquals(0, stats.resizeCount());
        assertEquals(0, stats.releaseCount());
        assertEquals(2, stats.uniformUploadCount());
        assertEquals(2, stats.renderCount());
    }

    @Test
    void lifecycleGracePeriodPreventsThrashingAndReleasesAfterTimeout() {
        CameraDepthOfFieldLifecycle lc = new CameraDepthOfFieldLifecycle(3_000_000_000L);
        long t = 10_000_000_000L;

        // Allocate
        assertEquals(CameraDepthOfFieldLifecycle.Action.CREATE_AND_RENDER,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, true, false, 1920, 1080, t)));
        lc.onCreated(1920, 1080);
        lc.markLensUploaded(0.1f, 1000f, 10f, 2.8f);

        // Short disable (< 3s) -> KEEP_IDLE_AND_SKIP, then re-enable -> REUSE_AND_RENDER without release
        assertEquals(CameraDepthOfFieldLifecycle.Action.KEEP_IDLE_AND_SKIP,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, false, false, 1920, 1080, t + 500_000_000L)));
        assertEquals(CameraDepthOfFieldLifecycle.Action.KEEP_IDLE_AND_SKIP,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, false, false, 1920, 1080, t + 2_500_000_000L)));
        assertEquals(CameraDepthOfFieldLifecycle.Action.REUSE_AND_RENDER,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, true, false, 1920, 1080, t + 2_900_000_000L)));
        assertEquals(0, lc.stats().releaseCount());
        assertEquals(1, lc.stats().createCount());

        // Long disable (>= 3s) -> RELEASE_AND_SKIP
        long idleStart = t + 5_000_000_000L;
        assertEquals(CameraDepthOfFieldLifecycle.Action.KEEP_IDLE_AND_SKIP,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, false, false, false, 1920, 1080, idleStart)));
        assertEquals(CameraDepthOfFieldLifecycle.Action.RELEASE_AND_SKIP,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, false, false, false, 1920, 1080, idleStart + 3_000_000_000L)));
        lc.onReleased();
        assertFalse(lc.isAllocated());
        assertEquals(1, lc.stats().releaseCount());

        // Re-enable after release -> CREATE_AND_RENDER and MUST re-upload lens even with same params
        assertEquals(CameraDepthOfFieldLifecycle.Action.CREATE_AND_RENDER,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, true, false, 1920, 1080, idleStart + 4_000_000_000L)));
        lc.onCreated(1920, 1080);
        assertTrue(lc.needsLensUpload(0.1f, 1000f, 10f, 2.8f),
                "Recreated lens buffer must force uniform re-upload even if values match prior cache");
        assertEquals(2, lc.stats().createCount());
    }

    @Test
    void lifecycleIrisYieldResizeAuxiliaryPassPartialInitAndIdempotentClose() {
        CameraDepthOfFieldLifecycle lc = new CameraDepthOfFieldLifecycle(3_000_000_000L);
        long t = 1_000_000_000L;

        // 1. Partial init failure: evaluate returns CREATE_AND_RENDER, creation throws -> onReleased() leaves clean state
        assertEquals(CameraDepthOfFieldLifecycle.Action.CREATE_AND_RENDER,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, true, false, 1280, 720, t)));
        lc.onReleased(); // simulates catch -> close() before onCreated
        assertFalse(lc.isAllocated());
        assertEquals(0, lc.stats().createCount());
        assertEquals(0, lc.stats().releaseCount());

        // 2. Subsequent valid frame succeeds
        assertEquals(CameraDepthOfFieldLifecycle.Action.CREATE_AND_RENDER,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, true, false, 1280, 720, t + 1)));
        lc.onCreated(1280, 720);
        lc.markLensUploaded(0.1f, 1000f, 10f, 2.8f);

        // 3. Auxiliary pass skips without disturbing allocation or idle timer
        assertEquals(CameraDepthOfFieldLifecycle.Action.SKIP,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, false, false, true, 1280, 720, t + 10_000_000_000L)));
        assertTrue(lc.isAllocated());

        // 4. Resize (e.g. 720p -> 4K export)
        assertEquals(CameraDepthOfFieldLifecycle.Action.RESIZE_AND_RENDER,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, true, false, 3840, 2160, t + 10_000_000_001L)));
        lc.onResized(3840, 2160);
        assertEquals(1, lc.stats().resizeCount());
        assertEquals(3840, lc.stats().allocatedWidth());

        // 5. Iris enabled -> immediate RELEASE_AND_SKIP (no 3s wait)
        assertEquals(CameraDepthOfFieldLifecycle.Action.RELEASE_AND_SKIP,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(true, true, true, false, 3840, 2160, t + 10_000_000_002L)));
        lc.onReleased();
        assertFalse(lc.isAllocated());
        assertEquals(1, lc.stats().releaseCount());

        // 6. Repeated close / release is strictly idempotent
        lc.onReleased();
        lc.onReleased();
        assertEquals(1, lc.stats().releaseCount());
        assertDoesNotThrow(CameraDepthOfField::close);
        assertDoesNotThrow(CameraDepthOfField::close);
        assertDoesNotThrow(() -> CameraDepthOfField.requestCloseOnRenderThread(null));

        // 7. Iris disabled -> auto-recovery recreates cleanly at preview resolution
        assertEquals(CameraDepthOfFieldLifecycle.Action.CREATE_AND_RENDER,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, true, false, 1920, 1080, t + 11_000_000_000L)));
        lc.onCreated(1920, 1080);
        assertTrue(lc.needsLensUpload(0.1f, 1000f, 10f, 2.8f));
        assertEquals(2, lc.stats().createCount());
        assertEquals(1920, lc.stats().allocatedWidth());
    }

    @Test
    void focusDistanceUsesLogarithmicRackFocusWithoutCatmullRomOvershoot() {
        TimelineTrack track = new TimelineTrack("RackFocusCam", TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("RackFocus", 0f, 6f);

        // 3 keyframes with a plateau (4 -> 4 -> 64) under default CATMULL_ROM:
        // Previously Catmull-Rom spline overshot below 4 (down toward 0) in [0, 2] and jumped linearly in [2, 6].
        CameraKeyframe k0 = new CameraKeyframe("K0", 0f);
        k0.setPosition(new Vector3f(0f, 64f, 0f));
        k0.setDepthOfFieldEnabled(true);
        k0.setFocusDistance(4.0f);
        k0.setAperture(2.0f);

        CameraKeyframe k1 = new CameraKeyframe("K1", 2f);
        k1.setPosition(new Vector3f(5f, 64f, 0f));
        k1.setDepthOfFieldEnabled(true);
        k1.setFocusDistance(4.0f);
        k1.setAperture(2.0f);

        CameraKeyframe k2 = new CameraKeyframe("K2", 6f);
        k2.setPosition(new Vector3f(15f, 64f, 0f));
        k2.setDepthOfFieldEnabled(true);
        k2.setFocusDistance(64.0f);
        k2.setAperture(8.0f);

        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        clip.addKeyframe(k2);
        track.addCameraPathClip(clip);

        CameraTrackSampler sampler = new CameraTrackSampler();

        // Plateau [0, 2]: must remain flat at 4.0 / f/2.0 with ZERO Catmull-Rom negative overshoot
        for (float t = 0.0f; t <= 2.0f; t += 0.25f) {
            CameraSample s = sampler.sampleSnapshot(track, List.of(), t).orElseThrow();
            assertEquals(4.0f, s.focusDistance(), 1e-3f, "Plateau focusDistance must not overshoot at t=" + t);
            assertEquals(2.0f, s.aperture(), 1e-3f, "Plateau aperture must not overshoot at t=" + t);
        }

        // Midpoint of [2, 6] (t=4.0): geometric mean sqrt(4 * 64) = 16.0 (not linear 34.0), sqrt(2 * 8) = 4.0
        CameraSample mid = sampler.sampleSnapshot(track, List.of(), 4.0f).orElseThrow();
        assertEquals(16.0f, mid.focusDistance(), 1e-3f, "Rack focus midpoint must follow logarithmic geometric mean");
        assertEquals(4.0f, mid.aperture(), 1e-3f, "Aperture midpoint must follow geometric f-stop progression");

        // Monotonically increasing across [2, 6]
        float prevFocus = 0f;
        for (float t = 2.0f; t <= 6.0f; t += 0.2f) {
            float f = sampler.sampleSnapshot(track, List.of(), t).orElseThrow().focusDistance();
            assertTrue(f >= prevFocus - 1e-4f, "Focus distance must be monotonic during rack focus");
            assertTrue(f >= 4.0f - 1e-4f && f <= 64.0f + 1e-4f, "Focus distance must stay within endpoint bounds");
            prevFocus = f;
        }
    }

    // ==================== 8C. Placeholder Cleanup & Shader Guards ====================

    @Test
    void placeholderPostProcessingAndOutdatedDofTranslationsAreRemoved() throws Exception {
        assertFalse(Files.exists(Path.of("src/main/java/com/director/ui/properties/adapters/PostProcessingPropertyAdapter.java")),
                "Unimplemented PostProcessingPropertyAdapter must be removed");

        String enUs = Files.readString(Path.of("src/main/resources/assets/director/lang/en_us.json"), StandardCharsets.UTF_8);
        String zhCn = Files.readString(Path.of("src/main/resources/assets/director/lang/zh_cn.json"), StandardCharsets.UTF_8);
        assertFalse(enUs.contains("gui.director.camera.dof_unsupported"));
        assertFalse(zhCn.contains("gui.director.camera.dof_unsupported"));
        assertFalse(enUs.contains("gui.director.properties.type.post_processing"));
        assertFalse(zhCn.contains("gui.director.properties.type.post_processing"));

        String fsh = Files.readString(Path.of("src/main/resources/assets/director/shaders/core/camera_dof.fsh"), StandardCharsets.UTF_8);
        assertTrue(fsh.contains("clamp("), "camera_dof.fsh must clamp sampled UVs/depth to avoid edge wrap artifacts");
        assertTrue(fsh.contains("smoothstep(0.05, 0.5, radius)"), "camera_dof.fsh must smoothly blend small blur radii");
        assertTrue(fsh.contains("for (int i = 0; i < 12; ++i)"), "Single-pass 12-tap Vogel Disk loop must be preserved");
    }
}
