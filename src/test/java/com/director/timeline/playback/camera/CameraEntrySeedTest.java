package com.director.timeline.playback.camera;
import com.director.timeline.model.*;
import com.director.timeline.model.camera.*;
import com.director.timeline.model.camera.path.*;
import com.director.ui.timeline.commands.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CameraEntrySeedTest {
    @org.junit.jupiter.api.BeforeEach void seedRuntime() {
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(new CameraSample(new net.minecraft.util.math.Vec3d(12,34,56), 45, 15, 3, 80, .1f, 1000, false, 10, 2.8f));
    }
    @org.junit.jupiter.api.AfterEach void resetRuntime() { CameraRuntime.getInstance().reset(); CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY); }

    @Test void firstProceduralShotHasPersistentSeedAndUndoRedoPreservesIt() {
        for(var clip:java.util.List.of(new DollyPathClip("dolly",0,2),new CranePathClip("crane",0,2),new OrbitPathClip("orbit",0,2,net.minecraft.util.math.Vec3d.ZERO,5,90))) {
            var model=new TimelineModel(new TimelineViewportState(),false);
            var track=new TimelineTrack("camera",TrackType.CAMERA);model.addTrack(track);
            var command=new AddPathClipCommand(model,track,clip);command.execute();
            var keys=track.getAutomationKeyframes().stream().filter(CameraKeyframe.class::isInstance).map(CameraKeyframe.class::cast).toList();
            assertEquals(1,keys.size());
            var sampler=new CameraTrackSampler(()->70d);
            assertTrue(sampler.sampleSnapshot(track,keys,1).isPresent());
            var key=keys.getFirst();
            assertEquals(new org.joml.Vector3f(12,34,56),key.getPosition());
            assertEquals(new org.joml.Vector3f(15,45,3),key.getRotation());
            assertEquals(80,key.getFov());
            command.undo();assertTrue(track.getAutomationKeyframes().isEmpty());
            command.execute();assertSame(key,track.getAutomationKeyframes().getFirst());
        }
    }
    @Test void redoRestoresOwnedSeedEvenIfAnotherShotWasAddedDirectly() {
        var model=new TimelineModel(new TimelineViewportState(),false);
        var track=new TimelineTrack("camera",TrackType.CAMERA);model.addTrack(track);
        var command=new AddPathClipCommand(model,track,new DollyPathClip("first",0,2));
        command.execute(); var key=track.getAutomationKeyframes().getFirst(); command.undo();
        new AddPathClipCommand(model,track,new CranePathClip("other",3,5)).execute();
        command.execute();
        assertTrue(track.getAutomationKeyframes().contains(key));
    }
    @Test void missingCameraRejectsInsteadOfPersistingAnOriginSeed() {
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
        var model=new TimelineModel(new TimelineViewportState(),false);
        var track=new TimelineTrack("camera",TrackType.CAMERA);model.addTrack(track);
        assertEquals(TimelineCommand.Result.REJECTED,new AddPathClipCommand(model,track,new DollyPathClip("first",0,2)).executeResult());
        assertTrue(track.getAutomationKeyframes().isEmpty());
        assertTrue(track.getCameraPathClips().isEmpty());
    }
    @Test void customPathDoesNotCreateAProceduralEntrySeed() {
        var model=new TimelineModel(new TimelineViewportState(),false);
        var track=new TimelineTrack("camera",TrackType.CAMERA);model.addTrack(track);
        assertEquals(TimelineCommand.Result.APPLIED,new AddPathClipCommand(model,track,new CustomPathClip("custom",0,2)).executeResult());
        assertTrue(track.getAutomationKeyframes().isEmpty());
        assertEquals(1,track.getCameraPathClips().size());
    }
}
