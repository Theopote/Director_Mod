package com.director.client.camera;

import com.director.client.camera.CameraDepthOfFieldLifecycle.Action;
import com.director.client.camera.CameraDepthOfFieldLifecycle.FrameContext;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.CameraKeyframe.SegmentPathType;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.CameraTrackSampler;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-G.4 camera optical effects closure tests covering all 12 scenarios in G.4-E:
 * Linear / Catmull-Rom / Bezier DoF fade-in/out, OFF->ON->OFF continuity, ultra-short intervals,
 * exact keyframe boundaries, repeat &amp; reverse determinism, clip cuts, temporary aperture data
 * isolation, invalid parameter handling, and OFF-state lifecycle skip/release.
 */
class Phase210G4CameraOpticsClosureTest {

    private static TimelineTrack buildThreeKeyframeTrack(SegmentPathType pathType, float t0, float t1, float t2) {
        TimelineTrack track = new TimelineTrack("G4_" + pathType.name(), TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("Shot_" + pathType.name(), t0, t2 + 1.0f);

        CameraKeyframe k0 = new CameraKeyframe("K0", t0);
        k0.setPosition(new Vector3f(0f, 64f, 0f));
        k0.setFov(70f);
        k0.setDepthOfFieldEnabled(false);
        k0.setFocusDistance(88f); // unused OFF default
        k0.setAperture(5.6f);
        k0.setSegmentPathType(pathType);

        CameraKeyframe k1 = new CameraKeyframe("K1", t1);
        k1.setPosition(new Vector3f(10f, 66f, 4f));
        k1.setFov(50f);
        k1.setDepthOfFieldEnabled(true);
        k1.setFocusDistance(14f);
        k1.setAperture(2.0f);
        k1.setSegmentPathType(pathType);

        CameraKeyframe k2 = new CameraKeyframe("K2", t2);
        k2.setPosition(new Vector3f(20f, 64f, 0f));
        k2.setFov(80f);
        k2.setDepthOfFieldEnabled(false);
        k2.setFocusDistance(66f); // unused OFF default
        k2.setAperture(8.0f);
        k2.setSegmentPathType(pathType);

        CameraKeyframe k3 = new CameraKeyframe("K3", t2 + 1.0f);
        k3.setPosition(new Vector3f(25f, 64f, 0f));
        k3.setFov(80f);
        k3.setDepthOfFieldEnabled(false);
        k3.setSegmentPathType(pathType);

        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        clip.addKeyframe(k2);
        clip.addKeyframe(k3);
        track.addCameraPathClip(clip);
        return track;
    }

    // 1, 2, 3, 4. Linear, Catmull-Rom, and Bezier OFF -> ON -> OFF continuous fade-in and fade-out
    @ParameterizedTest
    @EnumSource(value = SegmentPathType.class, names = {"LINEAR", "CATMULL_ROM", "BEZIER"})
    void allPathTypesFadeDoFSmoothlyAcrossOffOnOff(SegmentPathType pathType) {
        TimelineTrack track = buildThreeKeyframeTrack(pathType, 0f, 2f, 4f);
        CameraTrackSampler sampler = new CameraTrackSampler();

        // Exact K0 (OFF)
        CameraSample s0 = sampler.sampleSnapshot(track, List.of(), 0f).orElseThrow();
        assertFalse(s0.depthOfFieldEnabled());
        assertFalse(s0.hasValidDepthOfField());

        // OFF -> ON monotonic blur strength increase (1 / aperture) with FOV animation coexisting
        float prevStrength = 0f;
        for (int i = 1; i <= 20; i++) {
            float t = i * 0.1f;
            CameraSample s = sampler.sampleSnapshot(track, List.of(), t).orElseThrow();
            assertTrue(s.depthOfFieldEnabled(), pathType + " expected DoF enabled at t=" + t);
            assertTrue(s.hasValidDepthOfField());
            assertEquals(14.0f, s.focusDistance(), 1e-4f, pathType + " must lock target focus during fade-in");
            float strength = 1f / s.aperture();
            assertTrue(strength > prevStrength, pathType + " strength must rise monotonically at t=" + t);
            prevStrength = strength;
        }
        CameraSample peak = sampler.sampleSnapshot(track, List.of(), 2f).orElseThrow();
        assertEquals(2.0f, peak.aperture(), 1e-4f);
        assertEquals(50.0f, peak.fov(), 1e-3f);

        // ON -> OFF monotonic blur strength decrease
        for (int i = 1; i < 20; i++) {
            float t = 2f + i * 0.1f;
            CameraSample s = sampler.sampleSnapshot(track, List.of(), t).orElseThrow();
            assertTrue(s.depthOfFieldEnabled(), pathType + " expected DoF enabled during fade-out at t=" + t);
            assertEquals(14.0f, s.focusDistance(), 1e-4f);
            float strength = 1f / s.aperture();
            assertTrue(strength < prevStrength, pathType + " strength must fall monotonically at t=" + t);
            prevStrength = strength;
        }

        // Exact K2 (OFF) and OFF -> OFF tail
        CameraSample sEnd = sampler.sampleSnapshot(track, List.of(), 4f).orElseThrow();
        assertFalse(sEnd.depthOfFieldEnabled());
        CameraSample sOffOff = sampler.sampleSnapshot(track, List.of(), 4.5f).orElseThrow();
        assertFalse(sOffOff.depthOfFieldEnabled());
        assertFalse(sOffOff.hasValidDepthOfField());
    }

    // 5 & 6. Ultra-short keyframe interval & exact keyframe boundary sampling
    @Test
    void ultraShortKeyframeIntervalAndExactBoundariesRemainFiniteAndStable() {
        TimelineTrack track = buildThreeKeyframeTrack(SegmentPathType.BEZIER, 0f, 0.002f, 0.004f);
        CameraTrackSampler sampler = new CameraTrackSampler();

        CameraSample at0 = sampler.sampleSnapshot(track, List.of(), 0f).orElseThrow();
        CameraSample midIn = sampler.sampleSnapshot(track, List.of(), 0.001f).orElseThrow();
        CameraSample atPeak = sampler.sampleSnapshot(track, List.of(), 0.002f).orElseThrow();
        CameraSample midOut = sampler.sampleSnapshot(track, List.of(), 0.003f).orElseThrow();
        CameraSample atOff = sampler.sampleSnapshot(track, List.of(), 0.004f).orElseThrow();

        assertFalse(at0.depthOfFieldEnabled());
        assertTrue(midIn.hasValidDepthOfField());
        assertTrue(Float.isFinite(midIn.aperture()));
        assertEquals(2.0f, atPeak.aperture(), 1e-3f);
        assertTrue(midOut.hasValidDepthOfField());
        assertTrue(Float.isFinite(midOut.aperture()));
        assertFalse(atOff.depthOfFieldEnabled());
    }

    // 7 & 8. Repeated same-timestamp sampling & reverse vs forward parity
    @Test
    void repeatAndReverseSamplingAreStrictlyDeterministic() {
        TimelineTrack track = buildThreeKeyframeTrack(SegmentPathType.CATMULL_ROM, 0f, 2f, 4f);
        CameraTrackSampler sampler = new CameraTrackSampler();

        float[] times = {0.0f, 0.35f, 1.0f, 1.75f, 2.0f, 2.6f, 3.8f, 4.0f};
        CameraSample[] forward = new CameraSample[times.length];
        for (int i = 0; i < times.length; i++) {
            forward[i] = sampler.sampleSnapshot(track, List.of(), times[i]).orElseThrow();
        }
        // Reverse order
        for (int i = times.length - 1; i >= 0; i--) {
            CameraSample rev = sampler.sampleSnapshot(track, List.of(), times[i]).orElseThrow();
            assertEquals(forward[i], rev, "Reverse sample differed at t=" + times[i]);
        }
        // Repeated same timestamp
        CameraSample rep1 = sampler.sampleSnapshot(track, List.of(), 1.0f).orElseThrow();
        CameraSample rep2 = sampler.sampleSnapshot(track, List.of(), 1.0f).orElseThrow();
        assertEquals(rep1, rep2);
    }

    // 9. Cut between different camera clips does not leak prior optical state
    @Test
    void cameraClipCutDoesNotInheritPreviousClipOpticalState() {
        TimelineTrack track = new TimelineTrack("CutTrack", TrackType.CAMERA);

        CustomPathClip clipA = new CustomPathClip("ShotA", 0f, 2f);
        CameraKeyframe a0 = new CameraKeyframe("A0", 0f);
        a0.setDepthOfFieldEnabled(true);
        a0.setFocusDistance(6f);
        a0.setAperture(1.4f);
        CameraKeyframe a1 = new CameraKeyframe("A1", 2f);
        a1.setDepthOfFieldEnabled(true);
        a1.setFocusDistance(6f);
        a1.setAperture(1.4f);
        clipA.addKeyframe(a0);
        clipA.addKeyframe(a1);

        CustomPathClip clipB = new CustomPathClip("ShotB", 2f, 4f);
        CameraKeyframe b0 = new CameraKeyframe("B0", 2f);
        b0.setDepthOfFieldEnabled(false);
        b0.setFocusDistance(40f);
        b0.setAperture(11f);
        CameraKeyframe b1 = new CameraKeyframe("B1", 4f);
        b1.setDepthOfFieldEnabled(false);
        b1.setFocusDistance(40f);
        b1.setAperture(11f);
        clipB.addKeyframe(b0);
        clipB.addKeyframe(b1);

        track.addCameraPathClip(clipA);
        track.addCameraPathClip(clipB);

        CameraTrackSampler sampler = new CameraTrackSampler();
        CameraSample beforeCut = sampler.sampleSnapshot(track, List.of(), 1.99f).orElseThrow();
        CameraSample atCut = sampler.sampleSnapshot(track, List.of(), 2.0f).orElseThrow();
        CameraSample afterCut = sampler.sampleSnapshot(track, List.of(), 2.5f).orElseThrow();

        assertTrue(beforeCut.depthOfFieldEnabled());
        assertEquals(1.4f, beforeCut.aperture(), 1e-4f);
        assertFalse(atCut.depthOfFieldEnabled(), "ShotB must not inherit ShotA DoF enabled state");
        assertFalse(afterCut.depthOfFieldEnabled());
    }

    // 10. Temporary fade-in aperture never mutates source keyframes, never marks dirty, and is sanitized on copyOpticalFrom
    @Test
    void temporaryFadeApertureDoesNotPolluteKeyframesOrModelDirtyState() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        TimelineTrack track = buildThreeKeyframeTrack(SegmentPathType.BEZIER, 0f, 2f, 4f);
        model.addTrack(track);
        long editRevBefore = model.getEditRevision();

        CustomPathClip clip = (CustomPathClip) track.getCameraPathClips().get(0);
        CameraKeyframe k0 = clip.getKeyframes().get(0);
        CameraKeyframe k1 = clip.getKeyframes().get(1);

        CameraTrackSampler sampler = new CameraTrackSampler();
        // Sample very early in OFF->ON fade where temporary aperture is huge (> 240)
        CameraSample earlyFade = sampler.sampleSnapshot(track, List.of(), 0.05f).orElseThrow();
        assertTrue(earlyFade.depthOfFieldEnabled());
        assertTrue(earlyFade.aperture() > 240.0f, "Expected large synthetic fade aperture near OFF boundary");

        // Source keyframes and model edit/dirty revision remain completely untouched
        assertFalse(k0.isDepthOfFieldEnabled());
        assertEquals(5.6f, k0.getAperture(), 1e-6f);
        assertEquals(88f, k0.getFocusDistance(), 1e-6f);
        assertTrue(k1.isDepthOfFieldEnabled());
        assertEquals(2.0f, k1.getAperture(), 1e-6f);
        assertEquals(editRevBefore, model.getEditRevision(), "Sampling/scrubbing must not bump TimelineModel edit revision");

        // Converting a near-sharp early fade sample into a persistent keyframe must NOT bake aperture=64 or >22
        CameraKeyframe bakedEarly = new CameraKeyframe("BakedEarly", 0.05f);
        bakedEarly.copyOpticalFrom(earlyFade);
        assertFalse(bakedEarly.isDepthOfFieldEnabled(), "Visually sharp tail (aperture >= 240) should bake as OFF");
        assertTrue(bakedEarly.getAperture() <= 22.0f);

        // Converting a mid-fade sample with aperture=40 clamps to valid authored UI f-stop range [1.4, 22.0]
        CameraSample midFade = new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 60f, 0.1f, 1000f, true, 14f, 40f);
        CameraKeyframe bakedMid = new CameraKeyframe("BakedMid", 0.5f);
        bakedMid.copyOpticalFrom(midFade);
        assertTrue(bakedMid.isDepthOfFieldEnabled());
        assertEquals(22.0f, bakedMid.getAperture(), 1e-6f);
        assertEquals(14.0f, bakedMid.getFocusDistance(), 1e-6f);
    }

    // 11. Invalid parameter safety (NaN, Infinity, zero, negative)
    @Test
    void invalidOpticalParametersAreHandledSafelyWithoutNaNOrCrash() {
        CameraSample nanAperture = new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 70f, 0.1f, 1000f, true, 10f, Float.NaN);
        CameraSample infAperture = new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 70f, 0.1f, 1000f, true, 10f, Float.POSITIVE_INFINITY);
        CameraSample zeroAperture = new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 70f, 0.1f, 1000f, true, 10f, 0f);
        CameraSample negFocus = new CameraSample(Vec3d.ZERO, 0f, 0f, 0f, 70f, 0.1f, 1000f, true, -5f, 2.8f);

        assertFalse(nanAperture.hasValidDepthOfField());
        assertFalse(infAperture.hasValidDepthOfField());
        assertFalse(zeroAperture.hasValidDepthOfField());
        assertFalse(negFocus.hasValidDepthOfField());

        CameraKeyframe kf = new CameraKeyframe("SafeKf", 1f);
        kf.copyOpticalFrom(nanAperture);
        assertFalse(kf.isDepthOfFieldEnabled());
        assertTrue(Float.isFinite(kf.getAperture()) && kf.getAperture() > 0f);
    }

    // 12. Lifecycle completely skips GPU DoF pass when OFF->OFF or after ON->OFF ends
    @Test
    void dofLifecycleSkipsAndReleasesWhenFadeEndsAtOff() {
        CameraDepthOfFieldLifecycle lc = new CameraDepthOfFieldLifecycle(3_000_000_000L);
        long t = 10_000_000_000L;

        // OFF -> OFF never allocates or renders
        assertEquals(Action.SKIP, lc.evaluateFrame(new FrameContext(false, true, false, false, 1920, 1080, t)));
        assertFalse(lc.isAllocated());
        assertEquals(0, lc.stats().renderCount());

        // Active fade-out renders
        assertEquals(Action.CREATE_AND_RENDER, lc.evaluateFrame(new FrameContext(false, true, true, false, 1920, 1080, t + 16_000_000L)));
        lc.onCreated(1920, 1080);
        lc.onRendered();

        // Fade reaches OFF keyframe -> immediately skips GPU pass and releases after idle grace
        assertEquals(Action.KEEP_IDLE_AND_SKIP, lc.evaluateFrame(new FrameContext(false, true, false, false, 1920, 1080, t + 32_000_000L)));
        assertEquals(Action.RELEASE_AND_SKIP, lc.evaluateFrame(new FrameContext(false, true, false, false, 1920, 1080, t + 3_032_000_000L)));
        lc.onReleased();
        assertFalse(lc.isAllocated());
        assertEquals(1, lc.stats().renderCount());
        assertEquals(1, lc.stats().releaseCount());
    }
}
