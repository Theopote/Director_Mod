package com.director.ui.timeline.interaction;
import com.director.timeline.model.*;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.timeline.playback.camera.TimelineCameraController;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class TimelineTrackCreationTest {
    @Test void controlMenuCreatesUndoableActiveFirstCamera() {
        var model=new TimelineModel(new TimelineViewportState(),false);
        var camera=TimelineCameraController.getInstance();camera.init(model);
        var previous=camera.getActiveCameraTrack();
        var history=new TimelineCommandHistory();
        var controller=new TimelineTrackController(model,history,()->{});
        try {
            controller.createNewTrack(TrackType.CAMERA);
            var created=model.getTracks().getFirst();
            assertSame(created,camera.getActiveCameraTrack());
            assertTrue(history.undo());assertTrue(model.getTracks().isEmpty());
            assertTrue(history.redo());assertSame(created,camera.getActiveCameraTrack());
        } finally {camera.setActiveCameraTrack(previous);}
    }
    @Test void audioAndActorTracksKeepTheirSpecializedPayloads() {
        var model=new TimelineModel(new TimelineViewportState(),false);
        var history=new TimelineCommandHistory();var controller=new TimelineTrackController(model,history,()->{});
        controller.createNewTrack(TrackType.AUDIO);
        assertInstanceOf(com.director.timeline.model.audio.AudioTrack.class,model.getTracks().getFirst());
        controller.createNewTrack(TrackType.ACTOR);
        assertNotNull(model.getTracks().getLast().getActorTrackPayload());
        assertTrue(history.undo());assertEquals(1,model.getTracks().size());
    }
    @Test void firstEnvironmentTracksActivateAndUndoRedoRetainsTheCreatedTrack() {
        var model=new TimelineModel(new TimelineViewportState(),false);
        var time=com.director.timeline.playback.time.TimelineWorldController.getInstance();
        var season=com.director.timeline.playback.season.TimelineSeasonController.getInstance();
        var weather=com.director.timeline.playback.weather.TimelineWeatherController.getInstance();
        var oldWeather=weather.getActiveWeatherTrack();
        boolean oldEnabled=weather.isEnabled();
        time.init(model);season.init(model);weather.bindActiveTrack(null);
        try {
            var history=new TimelineCommandHistory();var controller=new TimelineTrackController(model,history,()->{});
            for(var type:java.util.List.of(TrackType.TIME,TrackType.SEASON,TrackType.WEATHER)) {
                controller.createNewTrack(type);var created=model.getTracks().getLast();
                java.util.function.Supplier<TimelineTrack> active=switch(type) {
                    case TIME -> time::getActiveTimeTrack;
                    case SEASON -> season::getActiveSeasonTrack;
                    case WEATHER -> weather::getActiveWeatherTrack;
                    default -> throw new AssertionError();
                };
                assertSame(created,active.get());
                assertTrue(history.undo());assertFalse(model.getTracks().contains(created));assertNotSame(created,active.get());
                assertTrue(history.redo());assertSame(created,active.get());
            }
        } finally {time.init(null);season.init(null);weather.bindActiveTrack(oldWeather);weather.setEnabled(oldEnabled);}
    }
}
