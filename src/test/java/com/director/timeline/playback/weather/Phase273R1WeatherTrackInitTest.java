package com.director.timeline.playback.weather;

import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.weather.WeatherKeyframe;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.3-R1 (DIR-073-F13): Weather controller initialization with 0, 1, or 2+ tracks,
 * active track deletion, project switch, and respecting explicit user disable.
 */
class Phase273R1WeatherTrackInitTest {

    private TimelineModel previousModel;

    @org.junit.jupiter.api.BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setup() {
        previousModel = DirectorServices.get().containerTimeline().getTimelineModel();
        TimelineWeatherController.getInstance().clear();
    }

    @AfterEach
    void teardown() {
        TimelineWeatherController.getInstance().clear();
        DirectorServices.get().containerTimeline().setTimelineModel(previousModel);
    }

    private static TimelineModel newModel() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        return model;
    }

    private static TimelineTrack weatherTrack(String name, float rain) {
        TimelineTrack track = new TimelineTrack(name, TrackType.WEATHER);
        WeatherKeyframe kf = new WeatherKeyframe(0f);
        kf.setRainType(WeatherKeyframe.RainType.RAIN);
        kf.setRainStrength(rain);
        track.addAutomationKeyframe(kf);
        return track;
    }

    @Test
    void twoOrMoreWeatherTracksAutoActivateFirstTrackOnInitialLoad() {
        TimelineModel model = newModel();
        TimelineTrack w1 = weatherTrack("W1", 0.8f);
        TimelineTrack w2 = weatherTrack("W2", 0.2f);
        model.addTrack(w1);
        model.addTrack(w2);
        DirectorServices.get().containerTimeline().setTimelineModel(model);

        TimelineWeatherController controller = TimelineWeatherController.getInstance();
        assertNull(controller.getActiveWeatherTrack());
        controller.checkAndAutoActivate();

        assertSame(w1, controller.getActiveWeatherTrack(), "Initial load with 2+ weather tracks must select first track");
        assertTrue(controller.isEnabled(), "Weather controller must auto-enable on initial load with 2+ tracks");
        controller.updateForPlayback(0f);
        assertNotNull(controller.getCurrentSample());
        assertEquals(0.8f, controller.getCurrentSample().rainIntensity, 1e-4f);
    }

    @Test
    void zeroTracksDisablesAndSingleTrackAutoActivates() {
        TimelineModel model = newModel();
        DirectorServices.get().containerTimeline().setTimelineModel(model);
        TimelineWeatherController controller = TimelineWeatherController.getInstance();

        controller.checkAndAutoActivate();
        assertNull(controller.getActiveWeatherTrack());
        assertFalse(controller.isEnabled());

        TimelineTrack w1 = weatherTrack("W1", 0.6f);
        model.addTrack(w1);
        controller.checkAndAutoActivate();
        assertSame(w1, controller.getActiveWeatherTrack());
        assertTrue(controller.isEnabled());
    }

    @Test
    void validActiveTrackIsPreservedAndDeletedActiveTrackFallsBack() {
        TimelineModel model = newModel();
        TimelineTrack w1 = weatherTrack("W1", 0.8f);
        TimelineTrack w2 = weatherTrack("W2", 0.3f);
        model.addTrack(w1);
        model.addTrack(w2);
        DirectorServices.get().containerTimeline().setTimelineModel(model);

        TimelineWeatherController controller = TimelineWeatherController.getInstance();
        controller.bindActiveTrack(w2);
        controller.setEnabled(true);

        // Adding a third track must preserve valid active track w2
        TimelineTrack w3 = weatherTrack("W3", 0.5f);
        model.addTrack(w3);
        controller.checkAndAutoActivate();
        assertSame(w2, controller.getActiveWeatherTrack());

        // Deleting w2 must fall back to w1
        model.removeTrack(w2);
        controller.checkAndAutoActivate();
        assertSame(w1, controller.getActiveWeatherTrack());
        assertTrue(controller.isEnabled());
    }

    @Test
    void userExplicitDisableIsNotOverriddenBySubsequentAutoActivate() {
        TimelineModel model = newModel();
        TimelineTrack w1 = weatherTrack("W1", 0.8f);
        TimelineTrack w2 = weatherTrack("W2", 0.2f);
        model.addTrack(w1);
        model.addTrack(w2);
        DirectorServices.get().containerTimeline().setTimelineModel(model);

        TimelineWeatherController controller = TimelineWeatherController.getInstance();
        controller.checkAndAutoActivate();
        assertTrue(controller.isEnabled());

        // User manually disables weather
        controller.setEnabled(false);
        assertFalse(controller.isEnabled());

        // Paused keyframe edit triggers checkAndAutoActivate() -> must NOT re-enable!
        WeatherKeyframe kf2 = new WeatherKeyframe(2f);
        kf2.setRainStrength(0.4f);
        w1.addAutomationKeyframe(kf2);
        controller.checkAndAutoActivate();
        assertFalse(controller.isEnabled(), "Explicit user disable must not be re-enabled by checkAndAutoActivate");
    }

    @Test
    void projectSwitchResetsManualDisableAndAutoActivatesNewProject() {
        TimelineModel projectA = newModel();
        projectA.addTrack(weatherTrack("A1", 0.5f));
        DirectorServices.get().containerTimeline().setTimelineModel(projectA);

        TimelineWeatherController controller = TimelineWeatherController.getInstance();
        controller.checkAndAutoActivate();
        controller.setEnabled(false);
        assertFalse(controller.isEnabled());

        // Switch project -> clear() resets manual disable state
        controller.clear();
        TimelineModel projectB = newModel();
        TimelineTrack b1 = weatherTrack("B1", 0.9f);
        TimelineTrack b2 = weatherTrack("B2", 0.1f);
        projectB.addTrack(b1);
        projectB.addTrack(b2);
        DirectorServices.get().containerTimeline().setTimelineModel(projectB);

        controller.checkAndAutoActivate();
        assertSame(b1, controller.getActiveWeatherTrack());
        assertTrue(controller.isEnabled(), "New project after clear() must auto-activate");
    }
}
