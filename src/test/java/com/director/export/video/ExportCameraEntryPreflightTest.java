package com.director.export.video;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-032-02 / DIR-033: export preflight range, context, and lifecycle. */
class ExportCameraEntryPreflightTest {

    @BeforeEach
    void resetCounter() {
        ExportCameraEntryPreflight.resetInvocationCount();
    }

    private static TimelineModel model(TimelineTrack... tracks) {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        for (var track : tracks) model.addTrack(track);
        model.setDuration(30f);
        return model;
    }

    private static CameraKeyframe key(float time, float x) {
        var k = new CameraKeyframe("k@" + time, time);
        k.setPosition(new Vector3f(x, 64, 0));
        k.setRotation(new Vector3f(0, 0, 0));
        k.setFov(70);
        return k;
    }

    private static DollyPathClip relativeDolly(String name, float start, float end) {
        return new DollyPathClip(name, start, end);
    }

    private static VideoExportSettings trackSettings(float start, float end) {
        var settings = new VideoExportSettings();
        settings.cameraMode = VideoExportSettings.CAMERA_TRACK;
        settings.cameraTrackIndex = 0;
        settings.cameraTrackName = "cam";
        settings.rangeMode = VideoExportSettings.RANGE_CUSTOM;
        settings.customStartTime = start;
        settings.customEndTime = end;
        settings.fps = 30;
        return settings;
    }

    @Test
    void relativeDollyWithoutPredecessorIsBlocked() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(relativeDolly("Relative", 0, 2));
        var issue = ExportCameraEntryPreflight.blockingIssue(track, 0f, 2f);
        assertTrue(issue.isPresent());
        assertTrue(issue.get().contains("deterministic entry"));
    }

    @Test
    void anchoredDollyIsAllowed() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var dolly = new DollyPathClip("Anchored", 0, 2);
        dolly.setStartPosition(new Vec3d(0, 64, 0));
        dolly.setDollyDirection(new Vec3d(0, 0, 1));
        dolly.setAlignStartToCurrentPosition(false);
        dolly.setDistance(5);
        track.addCameraPathClip(dolly);
        assertTrue(ExportCameraEntryPreflight.blockingIssue(track, 0f, 2f).isEmpty());
    }

    @Test
    void relativeDollyAfterCustomPredecessorIsAllowed() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var custom = new CustomPathClip("A", 0, 2);
        custom.addKeyframe(key(0, 0));
        custom.addKeyframe(key(2, 4));
        track.addCameraPathClip(custom);
        track.addCameraPathClip(relativeDolly("Relative", 2, 4));
        assertTrue(ExportCameraEntryPreflight.blockingIssue(track, 0f, 4f).isEmpty());
    }

    @Test
    void requireCameraTrackDoesNotRunFullPreflight() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(relativeDolly("Relative", 0, 2));
        var model = model(track);
        var settings = trackSettings(0f, 2f);
        assertDoesNotThrow(() -> VideoRenderPipeline.requireCameraTrack(model, settings));
        assertEquals(0, ExportCameraEntryPreflight.invocationCount());
    }

    @Test
    void unrelatedInvalidClipAfterExportRangeDoesNotBlock() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var a = new CustomPathClip("A", 0, 10);
        a.addKeyframe(key(0, 0));
        a.addKeyframe(key(10, 10));
        track.addCameraPathClip(a);
        var b = new CustomPathClip("B", 10, 20);
        b.addKeyframe(key(10, 10));
        b.addKeyframe(key(20, 20));
        track.addCameraPathClip(b);
        track.addCameraPathClip(relativeDolly("BadAfter", 20, 30));

        var model = model(track);
        var settings = trackSettings(10f, 20f);
        assertTrue(ExportCameraEntryPreflight.blockingIssue(model, settings, 30f).isEmpty());
        assertEquals(1, ExportCameraEntryPreflight.invocationCount());
    }

    @Test
    void invalidRelativeClipInsideExportRangeIsRejected() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        // No predecessor / keyframes / anchor — export window sits entirely on this clip.
        track.addCameraPathClip(relativeDolly("BadInside", 10, 20));

        var model = model(track);
        var settings = trackSettings(10f, 20f);
        var issue = ExportCameraEntryPreflight.blockingIssue(model, settings, 30f);
        assertTrue(issue.isPresent());
        assertTrue(issue.get().contains("BadInside"));
    }

    @Test
    void predecessorBeforeExportRangeSuppliesDeterministicEntry() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var a = new CustomPathClip("A", 0, 10);
        a.addKeyframe(key(0, 0));
        a.addKeyframe(key(10, 10));
        track.addCameraPathClip(a);
        track.addCameraPathClip(relativeDolly("B", 10, 20));

        // Export only B's window; A is outside but required as entry — must allow.
        assertTrue(ExportCameraEntryPreflight.blockingIssue(track, 10f, 20f).isEmpty());
    }

    @Test
    void relativeClipOutsideRangeWithoutDependencyDoesNotBlock() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(relativeDolly("EarlyBad", 0, 5));
        var b = new CustomPathClip("B", 10, 20);
        b.addKeyframe(key(10, 10));
        b.addKeyframe(key(20, 20));
        track.addCameraPathClip(b);
        assertTrue(ExportCameraEntryPreflight.blockingIssue(track, 10f, 20f).isEmpty());
    }

    @Test
    void trackLevelKeyframesSupplyDeterministicEntry() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addAutomationKeyframe(key(0, 0));
        track.addAutomationKeyframe(key(2, 4));
        track.addCameraPathClip(relativeDolly("Relative", 0, 2));
        assertTrue(ExportCameraEntryPreflight.blockingIssue(track, 0f, 2f).isEmpty(),
                "track-level keyframes must feed sampleSnapshot like formal export");
    }

    @Test
    void disabledRelativeClipDoesNotBlock() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var good = new CustomPathClip("Good", 0, 4);
        good.addKeyframe(key(0, 0));
        good.addKeyframe(key(4, 4));
        track.addCameraPathClip(good);
        var bad = relativeDolly("DisabledBad", 0, 4);
        bad.setEnabled(false);
        track.addCameraPathClip(bad);
        assertTrue(ExportCameraEntryPreflight.blockingIssue(track, 0f, 4f).isEmpty());
    }

    @Test
    void coveredRelativeClipDoesNotBlockWhenAnotherClipIsActive() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        // Earlier start wins findActivePathClip when both active.
        var custom = new CustomPathClip("Cover", 0, 4);
        custom.addKeyframe(key(0, 0));
        custom.addKeyframe(key(4, 4));
        track.addCameraPathClip(custom);
        track.addCameraPathClip(relativeDolly("CoveredRelative", 1, 3));
        assertTrue(ExportCameraEntryPreflight.blockingIssue(track, 0f, 4f).isEmpty());
    }

    @Test
    void veryShortRelativeClipWithPredecessorIsAllowed() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var a = new CustomPathClip("A", 0, 1);
        a.addKeyframe(key(0, 0));
        a.addKeyframe(key(1, 1));
        track.addCameraPathClip(a);
        track.addCameraPathClip(relativeDolly("Tiny", 1, 1.001f));
        assertTrue(ExportCameraEntryPreflight.blockingIssue(track, 0f, 2f).isEmpty());
    }

    @Test
    void stillFramePreflightUsesStillTimeNotWholeTrack() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var a = new CustomPathClip("A", 0, 5);
        a.addKeyframe(key(0, 0));
        a.addKeyframe(key(5, 5));
        track.addCameraPathClip(a);
        track.addCameraPathClip(relativeDolly("LaterBad", 20, 25));

        var model = model(track);
        var settings = new VideoExportSettings();
        settings.cameraMode = VideoExportSettings.CAMERA_TRACK;
        settings.cameraTrackIndex = 0;
        settings.cameraTrackName = "cam";
        settings.format = VideoExportSettings.FORMAT_PNG_STILL;
        settings.stillTime = 2f;
        assertTrue(ExportCameraEntryPreflight.blockingIssue(model, settings, 30f).isEmpty());
    }

    @Test
    void playerCameraModeSkipsTimelinePreflight() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(relativeDolly("Relative", 0, 2));
        var model = model(track);
        var settings = new VideoExportSettings();
        settings.cameraMode = VideoExportSettings.CAMERA_PLAYER;
        assertTrue(ExportCameraEntryPreflight.blockingIssue(model, settings, 10f).isEmpty());
        assertEquals(0, ExportCameraEntryPreflight.invocationCount());
    }

    @Test
    void runCameraEntryPreflightOnceThenPrepareFramesDoesNotReinvoke() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var a = new CustomPathClip("A", 0, 5);
        a.addKeyframe(key(0, 0));
        a.addKeyframe(key(5, 5));
        track.addCameraPathClip(a);
        track.addCameraPathClip(relativeDolly("B", 5, 10));
        // B needs A — both in range for full timeline style window
        var model = model(track);
        var settings = trackSettings(0f, 10f);

        VideoRenderPipeline.runCameraEntryPreflight(model, settings, 30f);
        assertEquals(1, ExportCameraEntryPreflight.invocationCount());

        // Identity lookups must not increment content preflight.
        for (int i = 0; i < 5; i++) {
            VideoRenderPipeline.requireCameraTrack(model, settings);
        }
        assertEquals(1, ExportCameraEntryPreflight.invocationCount());

        VideoRenderPipeline.runCameraEntryPreflight(model, settings, 30f);
        assertEquals(2, ExportCameraEntryPreflight.invocationCount(),
                "a new export task must re-validate");
    }

    @Test
    void preflightFailureDoesNotLeavePartialSuccessSignal() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(relativeDolly("Relative", 0, 2));
        var model = model(track);
        var settings = trackSettings(0f, 2f);
        var ex = assertThrows(IllegalStateException.class,
                () -> VideoRenderPipeline.runCameraEntryPreflight(model, settings, 30f));
        assertTrue(ex.getMessage().contains("deterministic entry"));
        assertEquals(1, ExportCameraEntryPreflight.invocationCount());
    }

    @Test
    void craneRelativeInsideRangeRejectedWithoutEntry() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(new CranePathClip("Crane", 5, 10));
        assertTrue(ExportCameraEntryPreflight.blockingIssue(track, 5f, 10f).isPresent());
        // Leading gap would hold the crane start — but relative crane has no deterministic start.
        assertTrue(ExportCameraEntryPreflight.blockingIssue(track, 0f, 4f).isPresent());
    }

    @Test
    void coveragePreflightAllowsCameraEndingBeforeProjectEnd() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var custom = new CustomPathClip("A", 0, 53.8f);
        custom.addKeyframe(key(0, 0));
        custom.addKeyframe(key(53.7f, 10));
        track.addCameraPathClip(custom);
        assertTrue(ExportCameraEntryPreflight.blockingIssue(track, 0f, 54.73f, 30).isEmpty());
    }

    @Test
    void coveragePreflightAllowsMidGapHold() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var a = new CustomPathClip("A", 0, 4);
        a.addKeyframe(key(0, 0));
        a.addKeyframe(key(3.9f, 10));
        var b = new CustomPathClip("B", 6, 10);
        b.addKeyframe(key(6, 100));
        b.addKeyframe(key(9.9f, 110));
        track.addCameraPathClip(a);
        track.addCameraPathClip(b);
        assertTrue(ExportCameraEntryPreflight.blockingIssue(track, 0f, 10f, 30).isEmpty());
    }

    @Test
    void coveragePreflightRejectsEmptyTrack() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var issue = ExportCameraEntryPreflight.blockingIssue(track, 0f, 5f);
        assertTrue(issue.isPresent());
        assertTrue(issue.get().contains("no camera clips"));
    }

    @Test
    void coveragePreflightReportsTrackTimeAndAdvice() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(relativeDolly("Relative", 0, 2));
        var issue = ExportCameraEntryPreflight.blockingIssue(track, 0f, 2f).orElseThrow();
        assertTrue(issue.contains("track='cam'"));
        assertTrue(issue.contains("time="));
        assertTrue(issue.contains("Fix") || issue.contains("anchor") || issue.contains("preceding"));
    }

    @Test
    void customRangeEntirelyInTailHoldPasses() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var custom = new CustomPathClip("A", 0, 4);
        custom.addKeyframe(key(0, 0));
        custom.addKeyframe(key(3.9f, 10));
        track.addCameraPathClip(custom);
        var model = model(track);
        var settings = trackSettings(4.5f, 8f);
        assertTrue(ExportCameraEntryPreflight.blockingIssue(model, settings, 30f).isEmpty());
    }

    @Test
    void pngStillInTailHoldPasses() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var custom = new CustomPathClip("A", 0, 4);
        custom.addKeyframe(key(0, 0));
        custom.addKeyframe(key(3.9f, 10));
        track.addCameraPathClip(custom);
        var model = model(track);
        var settings = new VideoExportSettings();
        settings.cameraMode = VideoExportSettings.CAMERA_TRACK;
        settings.cameraTrackIndex = 0;
        settings.cameraTrackName = "cam";
        settings.format = VideoExportSettings.FORMAT_PNG_STILL;
        settings.stillTime = 7.5f;
        assertTrue(ExportCameraEntryPreflight.blockingIssue(model, settings, 30f).isEmpty());
    }
}
