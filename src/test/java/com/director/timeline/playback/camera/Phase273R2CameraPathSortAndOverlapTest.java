package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.google.gson.Gson;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.3-R2 (DIR-073-F06, F07):
 * - CameraPathClip re-sorting after setStartTime / offsetTime (F06)
 * - Zero-length CameraPathClip does not block hasCameraPathOverlap (F07)
 * - Adjacent handoff, seek, reverse scrub, and reload parity
 */
class Phase273R2CameraPathSortAndOverlapTest {

    private static DollyPathClip dolly(String name, float start, float end, Vec3d startPos, Vec3d dir, float dist) {
        DollyPathClip clip = new DollyPathClip(name, start, end);
        clip.setAlignStartToCurrentPosition(false);
        clip.setStartPosition(startPos);
        clip.setDirectionMode(DollyPathClip.DirectionMode.FIXED_DIRECTION);
        clip.setFixedDirection(dir);
        clip.setDistance(dist);
        return clip;
    }

    @Test
    void movingCameraPathClipUpdatesOrderAndMatchesReload() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack track = new TimelineTrack("Cam", TrackType.CAMERA);
        DollyPathClip clipA = dolly("A", 0f, 5f, new Vec3d(0, 0, 0), new Vec3d(1, 0, 0), 10f);
        DollyPathClip clipB = dolly("B", 5f, 10f, new Vec3d(100, 0, 0), new Vec3d(1, 0, 0), 10f);
        track.addCameraPathClip(clipA);
        track.addCameraPathClip(clipB);
        model.addTrack(track);

        // Move A past B: A becomes [6, 11), B remains [5, 10)
        clipA.offsetTime(6f);
        assertEquals(6f, clipA.getStartTime(), 1e-4f);
        assertSame(clipB, track.getCameraPathClips().get(0), "After offsetTime, B(5..10) must sort before A(6..11)");
        assertSame(clipA, track.getCameraPathClips().get(1));
        assertSame(clipB, track.findActivePathClip(7.0f), "In [6, 10) overlap, earlier-starting B must win");

        // Verify parity with save/reload
        Gson gson = new Gson();
        var dto = TimelineModelPersistence.toDTO(model, model.getViewportState());
        TimelineModel reloaded = new TimelineModel(new TimelineViewportState(), false);
        reloaded.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(gson.fromJson(gson.toJson(dto), TimelineModelPersistence.TimelineDTO.class),
                reloaded, reloaded.getViewportState());
        TimelineTrack reloadedTrack = reloaded.getTracks().getFirst();
        assertEquals("B", reloadedTrack.findActivePathClip(7.0f).getName(),
                "In-memory overlap winner must match reloaded project");

        // Move A back via setStartTime to [1, 11) -> A sorts first again
        clipA.setStartTime(1f);
        assertSame(clipA, track.getCameraPathClips().get(0));
        assertSame(clipA, track.findActivePathClip(7.0f));
    }

    @Test
    void zeroLengthCameraPathClipIsNeverActiveAndDoesNotBlockOverlapCheck() {
        TimelineTrack track = new TimelineTrack("Cam", TrackType.CAMERA);
        DollyPathClip zero = dolly("Zero", 5f, 5f, Vec3d.ZERO, new Vec3d(1, 0, 0), 5f);
        track.addCameraPathClip(zero);

        assertFalse(zero.isActiveAt(5.0f));
        assertNull(track.findActivePathClip(5.0f));
        assertFalse(track.hasCameraPathOverlap(0f, 10f, null),
                "Zero-length inactive CameraPathClip must not block overlap checks");
    }

    @Test
    void adjacentRelativePathClipsHandOffSeamlesslyAcrossSeekReverseAndFps() {
        TimelineTrack track = new TimelineTrack("Cam", TrackType.CAMERA);
        DollyPathClip first = dolly("First", 0f, 4f, new Vec3d(0, 10, 0), new Vec3d(1, 0, 0), 8f);
        DollyPathClip second = new DollyPathClip("Second", 4f, 8f);
        second.setAlignStartToCurrentPosition(true);
        second.setDirectionMode(DollyPathClip.DirectionMode.FIXED_DIRECTION);
        second.setFixedDirection(new Vec3d(0, 0, 1));
        second.setDistance(8f);
        track.addCameraPathClip(first);
        track.addCameraPathClip(second);

        CameraTrackSampler sampler = new CameraTrackSampler(() -> 0.0);
        CameraSample endOfFirst = sampler.sampleSnapshot(track, java.util.List.of(), Math.nextDown(4.0f)).orElseThrow();
        CameraSample startOfSecond = sampler.sampleSnapshot(track, java.util.List.of(), 4.0f).orElseThrow();
        assertEquals(endOfFirst.position().x, startOfSecond.position().x, 1e-2,
                "Adjacent relative clip must hand off from predecessor end position");

        // Reverse scrub & direct seek to t=6.0 (midpoint of second)
        sampler.sampleSnapshot(track, java.util.List.of(), 7.5f);
        CameraSample revAt6 = sampler.sampleSnapshot(track, java.util.List.of(), 6.0f).orElseThrow();
        CameraSample freshAt6 = new CameraTrackSampler(() -> 0.0).sampleSnapshot(track, java.util.List.of(), 6.0f).orElseThrow();
        assertEquals(freshAt6.position().x, revAt6.position().x, 1e-3);
        assertEquals(freshAt6.position().z, revAt6.position().z, 1e-3);
    }

    @Test
    void removeClipDetachesListenerSafely() {
        TimelineTrack track = new TimelineTrack("Cam", TrackType.CAMERA);
        CameraPathClip clip = dolly("A", 0f, 5f, Vec3d.ZERO, new Vec3d(1, 0, 0), 5f);
        track.addCameraPathClip(clip);
        track.removeCameraPathClip(clip);
        // Mutating removed clip must not throw or re-attach
        assertDoesNotThrow(() -> clip.offsetTime(3f));
        assertTrue(track.getCameraPathClips().isEmpty());
    }
}
