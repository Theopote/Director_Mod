package com.director.timeline.playback.camera;

import com.director.timeline.model.*;
import com.director.timeline.model.camera.path.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.commands.*;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CameraEntrySeedTest {
    @BeforeEach
    void seedRuntime() {
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(
                new CameraSample(new Vec3d(12, 34, 56), 45, 15, 3, 80, .1f, 1000, false, 10, 2.8f));
    }

    @AfterEach
    void resetRuntime() {
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
    }

    @Test
    void firstProceduralShotCapturesEntryOnClipWithoutStrayTrackKeyframe() {
        for (var clip : List.of(
                new DollyPathClip("dolly", 0, 2),
                new CranePathClip("crane", 0, 2),
                new OrbitPathClip("orbit", 0, 2, Vec3d.ZERO, 5, 90))) {
            var model = new TimelineModel(new TimelineViewportState(), false);
            var track = new TimelineTrack("camera", TrackType.CAMERA);
            model.addTrack(track);

            var command = new AddPathClipCommand(model, track, clip);
            assertEquals(TimelineCommand.Result.APPLIED, command.executeResult());

            // Must NOT inject any stray track-level "Camera entry" keyframe
            assertTrue(track.getAutomationKeyframes().isEmpty(),
                    clip.getName() + " must not create a stray track-level keyframe");
            assertEquals(1, track.getCameraPathClips().size());

            // Deterministic offline snapshot (Program Preview / Export) succeeds with captured entry pose
            var sampler = new CameraTrackSampler(() -> 70d);
            var sample = sampler.sampleSnapshot(track, List.of(), 1f).orElseThrow();
            assertTrue(Double.isFinite(sample.position().lengthSquared()));
            if (clip instanceof DollyPathClip || clip instanceof CranePathClip) {
                assertEquals(45f, sample.yaw(), 1e-3f);
                assertEquals(15f, sample.pitch(), 1e-3f);
            }

            command.undo();
            assertTrue(track.getCameraPathClips().isEmpty());
            assertTrue(track.getAutomationKeyframes().isEmpty());

            command.execute();
            assertEquals(1, track.getCameraPathClips().size());
            assertTrue(track.getAutomationKeyframes().isEmpty());
            assertTrue(sampler.sampleSnapshot(track, List.of(), 1f).isPresent());
        }
    }

    @Test
    void dollyAndCraneEntryOrientationSurvivesPersistenceRoundTrip() {
        var vp = new TimelineViewportState();
        var model = new TimelineModel(vp, false);
        model.setSuppressPersistenceWrites(true);
        var track = new TimelineTrack("camera", TrackType.CAMERA);
        model.addTrack(track);

        var dolly = new DollyPathClip("dolly", 0, 2);
        var crane = new CranePathClip("crane", 3, 5);
        assertEquals(TimelineCommand.Result.APPLIED, new AddPathClipCommand(model, track, dolly).executeResult());
        crane.alignFromContext(new CameraPathEnterContext(new Vec3d(1, 2, 3), -120f, -20f));
        crane.setAlignStartToCurrentPosition(false);
        assertEquals(TimelineCommand.Result.APPLIED, new AddPathClipCommand(model, track, crane).executeResult());

        String json = TimelineModelPersistence.toCompactJson(TimelineModelPersistence.toDTO(model, vp));
        var vpReload = new TimelineViewportState();
        var reloaded = new TimelineModel(vpReload, false);
        reloaded.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(TimelineModelPersistence.fromJson(json), reloaded, vpReload);

        var rTrack = reloaded.getTracks().get(0);
        assertTrue(rTrack.getAutomationKeyframes().isEmpty());
        var sampler = new CameraTrackSampler(() -> 70d);
        var sDolly = sampler.sampleSnapshot(rTrack, List.of(), 1f).orElseThrow();
        var sCrane = sampler.sampleSnapshot(rTrack, List.of(), 4f).orElseThrow();
        assertEquals(45f, sDolly.yaw(), 1e-3f);
        assertEquals(15f, sDolly.pitch(), 1e-3f);
        assertEquals(-120f, sCrane.yaw(), 1e-3f);
        assertEquals(-20f, sCrane.pitch(), 1e-3f);
    }

    @Test
    void missingCameraRejectsInsteadOfPersistingAnOriginSeed() {
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
        var model = new TimelineModel(new TimelineViewportState(), false);
        var track = new TimelineTrack("camera", TrackType.CAMERA);
        model.addTrack(track);
        assertEquals(TimelineCommand.Result.REJECTED,
                new AddPathClipCommand(model, track, new DollyPathClip("first", 0, 2)).executeResult());
        assertTrue(track.getAutomationKeyframes().isEmpty());
        assertTrue(track.getCameraPathClips().isEmpty());
    }

    @Test
    void customPathDoesNotCreateAProceduralEntrySeed() {
        var model = new TimelineModel(new TimelineViewportState(), false);
        var track = new TimelineTrack("camera", TrackType.CAMERA);
        model.addTrack(track);
        assertEquals(TimelineCommand.Result.APPLIED,
                new AddPathClipCommand(model, track, new CustomPathClip("custom", 0, 2)).executeResult());
        assertTrue(track.getAutomationKeyframes().isEmpty());
        assertEquals(1, track.getCameraPathClips().size());
    }
}
