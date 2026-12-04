package com.director.timeline.playback.camera;
import com.director.timeline.model.*;
import com.director.timeline.model.camera.*;
import com.director.timeline.model.camera.path.*;
import com.director.ui.timeline.commands.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CameraEntrySeedTest {
    @Test void firstProceduralShotHasPersistentSeedAndUndoRedoPreservesIt() {
        for(var clip:java.util.List.of(new DollyPathClip("dolly",0,2),new CranePathClip("crane",0,2),new OrbitPathClip("orbit",0,2,net.minecraft.util.math.Vec3d.ZERO,5,90))) {
            var model=new TimelineModel(new TimelineViewportState(),false);
            var track=new TimelineTrack("camera",TrackType.CAMERA);model.addTrack(track);
            var command=new AddPathClipCommand(model,track,clip);command.execute();
            var keys=track.getAutomationKeyframes().stream().filter(CameraKeyframe.class::isInstance).map(CameraKeyframe.class::cast).toList();
            assertEquals(1,keys.size());
            var sampler=new CameraTrackSampler(()->70d);
            assertTrue(sampler.sampleSnapshot(track,keys,1).isPresent());
            var key=keys.getFirst();command.undo();assertTrue(track.getAutomationKeyframes().isEmpty());
            command.execute();assertSame(key,track.getAutomationKeyframes().getFirst());
        }
    }
}
