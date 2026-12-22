package com.director.timeline.playback;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorType;
import com.director.actor.runtime.ActorRuntimeController;
import com.director.core.DirectorServices;
import com.director.export.video.ActorAnimationSoundExport;
import com.director.timeline.actor.ActorTrackOwnership;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.weather.WeatherKeyframe;
import com.director.timeline.playback.weather.TimelineWeatherController;
import com.director.ui.timeline.commands.AddTrackCommand;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.3-R2 Pre-tasks:
 * - DIR-073-R1-C01: Actor ownership lifecycle across handoff windows, rebind, and re-acquisition
 * - DIR-073-R1-C02: AbstractTrackTimelinePlaybackController manuallyDisabled vs AddTrackCommand undo/redo
 */
class Phase273R2R1SupplementaryVerificationTest {

    private TimelineModel previousModel;

    @BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setup() {
        previousModel = DirectorServices.get().containerTimeline().getTimelineModel();
        TimelineWeatherController.getInstance().clear();
        ActorRuntimeController.getInstance().bind(null, null);
    }

    @AfterEach
    void teardown() {
        TimelineWeatherController.getInstance().clear();
        ActorRuntimeController.getInstance().bind(null, null);
        DirectorServices.get().containerTimeline().setTimelineModel(previousModel);
    }

    private static TimelineModel newModel() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        return model;
    }

    @Test
    void undoAddingFirstWeatherTrackDoesNotLockOutSubsequentAutoActivate() {
        TimelineModel model = newModel();
        DirectorServices.get().containerTimeline().setTimelineModel(model);
        TimelineWeatherController controller = TimelineWeatherController.getInstance();

        // Start with 0 weather tracks: disabled, NOT manually disabled
        controller.checkAndAutoActivate();
        assertFalse(controller.isEnabled());

        // Add first weather track via real AddTrackCommand, then undo it
        TimelineTrack weatherTrack = new TimelineTrack("Weather 1", TrackType.WEATHER);
        WeatherKeyframe kf = new WeatherKeyframe(0f);
        kf.setRainType(WeatherKeyframe.RainType.RAIN);
        kf.setRainStrength(0.7f);
        weatherTrack.addAutomationKeyframe(kf);

        AddTrackCommand cmd = new AddTrackCommand(model, weatherTrack);
        cmd.execute();
        controller.checkAndAutoActivate();
        assertTrue(controller.isEnabled());

        // Undo calls controller.bindActiveTrack(null) + controller.setEnabled(false)
        cmd.undo();
        assertFalse(controller.isEnabled());
        assertNull(controller.getActiveWeatherTrack());

        // Redo (or adding a new weather track) MUST auto-enable again, not stay permanently locked out!
        cmd.execute();
        controller.checkAndAutoActivate();
        assertSame(weatherTrack, controller.getActiveWeatherTrack());
        assertTrue(controller.isEnabled(),
                "Undo of AddTrackCommand must not mark weather controller as manuallyDisabled");
    }

    @Test
    void actorOwnershipHandoffWindowMatchesSoundExportAndRebind() {
        ActorRegistry registry = new ActorRegistry();
        Actor actor = new Actor("Hero", ActorType.PLAYER);
        registry.registerActor(actor);
        UUID actorId = actor.getActorId();

        TimelineModel model = newModel();
        // Track 1 owns [0, 4], Track 2 owns [4, 8] (exclusive handoff at t=4)
        TimelineTrack t1 = new TimelineTrack("T1", TrackType.ACTOR);
        ActorTrack p1 = new ActorTrack("T1");
        p1.setActorRef(ActorRef.of(actor));
        EntitySpawnClip s1 = new EntitySpawnClip("S1", 0f, 3.9f);
        s1.setPosition(10f, 64f, 0f);
        p1.addClip(s1);
        EntityActionClip a1 = new EntityActionClip("A1", 2.0f, 2.5f);
        a1.setActionType(EntityActionClip.ActionType.PLAY_SOUND);
        a1.setParams(Map.of("soundId", "minecraft:block.stone.place", "volume", 1f, "pitch", 1f));
        p1.addClip(a1);
        t1.setActorTrackPayload(p1);

        TimelineTrack t2 = new TimelineTrack("T2", TrackType.ACTOR);
        ActorTrack p2 = new ActorTrack("T2");
        p2.setActorRef(ActorRef.of(actor));
        EntitySpawnClip s2 = new EntitySpawnClip("S2", 4.0f, 8.0f);
        s2.setPosition(30f, 64f, 0f);
        p2.addClip(s2);
        EntityActionClip a2 = new EntityActionClip("A2", 6.0f, 6.5f);
        a2.setActionType(EntityActionClip.ActionType.PLAY_SOUND);
        a2.setParams(Map.of("soundId", "minecraft:block.wood.place", "volume", 1f, "pitch", 1f));
        p2.addClip(a2);
        t2.setActorTrackPayload(p2);

        model.addTrack(t1);
        model.addTrack(t2);

        // Ownership crosses boundary [0..8] cleanly
        assertSame(t1, ActorTrackOwnership.resolveOwnerTrack(model.getTracks(), actorId, 2.0f));
        assertSame(t2, ActorTrackOwnership.resolveOwnerTrack(model.getTracks(), actorId, 6.0f));

        List<ActorAnimationSoundExport.Cue> cues = ActorAnimationSoundExport.collect(model, 0f, 8f);
        assertEquals(2, cues.size(), "Both tracks should emit their cues during their respective ownership windows");
        assertEquals("minecraft:block.stone.place", cues.get(0).soundId());
        assertEquals("minecraft:block.wood.place", cues.get(1).soundId());

        // Rebind T1 to a different actor -> T2 becomes sole owner at all times
        Actor other = new Actor("Other", ActorType.PLAYER);
        registry.registerActor(other);
        p1.setActorRef(ActorRef.of(other));
        assertSame(t2, ActorTrackOwnership.resolveOwnerTrack(model.getTracks(), actorId, 2.0f));
        assertSame(t2, ActorTrackOwnership.resolveOwnerTrack(model.getTracks(), actorId, 6.0f));
    }
}
