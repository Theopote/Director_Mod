package com.director.export.video;

import com.director.timeline.model.*;
import com.director.timeline.model.camera.CameraKeyframe;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExportTimelineSnapshotTest {
    @Test void editingTracksClipsAndCameraKeysCannotChangeTheExportCopy() {
        var source = new TimelineModel(new TimelineViewportState(), false);
        source.setSuppressPersistenceWrites(true);
        var track = new TimelineTrack("blocks", TrackType.CONTAINER);
        var clip = new TimelineClip("block cue", 1, 3, 0);
        assertTrue(track.addClip(clip));
        source.addTrack(track);
        var camera = new TimelineTrack("camera", TrackType.CAMERA);
        var key = new CameraKeyframe("key", 0);
        camera.addAutomationKeyframe(key);
        source.addTrack(camera);

        var frozen = ExportTimelineSnapshot.copy(source);
        clip.setStartTime(2);
        key.setFov(100);
        track.setName("edited");
        source.removeTrack(camera);
        track.removeClip(clip);
        source.addTrack(new TimelineTrack("later", TrackType.CONTAINER));

        assertEquals("blocks", frozen.getTracks().getFirst().getName());
        assertEquals(1, frozen.getTracks().getFirst().getClips().size());
        assertEquals(1, frozen.getTracks().getFirst().getClips().getFirst().getStartTime());
        var frozenKey = (CameraKeyframe) frozen.getTracks().get(1).getAutomationKeyframes().getFirst();
        assertNotEquals(100, frozenKey.getFov());
        assertEquals("camera", frozen.getTracks().get(1).getName());
        assertFalse(frozen.isPlaying());
        assertTrue(frozen.isSuppressPersistenceWrites());
    }
}
