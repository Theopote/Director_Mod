package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorType;
import com.director.export.video.ActorAnimationSoundExport;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.google.gson.Gson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.3-R1 (DIR-073-F08): Multiple ACTOR tracks bound to the same actorId must
 * resolve ownership consistently across preview, camera target, relation target, sound export, and reload.
 */
class Phase273R1ActorOwnershipResolutionTest {

    @AfterEach
    void cleanup() {
        ActorRuntimeController.getInstance().bind(null, null);
    }

    private static TimelineModel newModel() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        return model;
    }

    private static TimelineModel cloneViaDto(TimelineModel source) {
        Gson gson = new Gson();
        var dto = TimelineModelPersistence.toDTO(source, source.getViewportState());
        TimelineModel copy = newModel();
        TimelineModelPersistence.fromDTO(
                gson.fromJson(gson.toJson(dto), TimelineModelPersistence.TimelineDTO.class),
                copy, copy.getViewportState());
        return copy;
    }

    private static TimelineTrack actorTrack(String name, Actor actor, float spawnStart, float spawnEnd, float x) {
        TimelineTrack track = new TimelineTrack(name, TrackType.ACTOR);
        ActorTrack payload = new ActorTrack(name);
        payload.setActorRef(ActorRef.of(actor));
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn_" + name, spawnStart, spawnEnd);
        spawn.setPosition(x, 64f, 0f);
        payload.addClip(spawn);
        track.setActorTrackPayload(payload);
        return track;
    }

    @Test
    void secondTrackActiveWhenFirstTrackInactiveResolvesCameraTargetToSecondTrack() {
        ActorRegistry registry = new ActorRegistry();
        Actor actor = new Actor("Hero", ActorType.PLAYER);
        registry.registerActor(actor);
        UUID actorId = actor.getActorId();

        TimelineModel model = newModel();
        // Track 1 active [0, 3], Track 2 active [5, 10]
        TimelineTrack t1 = actorTrack("Track1", actor, 0f, 3f, 10f);
        TimelineTrack t2 = actorTrack("Track2", actor, 5f, 10f, 50f);
        model.addTrack(t1);
        model.addTrack(t2);

        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.bind(model, registry);

        // At t=1.0: Track 1 active, Track 2 inactive
        var at1 = controller.sampleCameraTarget(actorId, 1.0f);
        assertNotNull(at1, "Track 1 should provide target at t=1.0");
        assertEquals(10.0, at1.feet().x, 1e-3);

        // At t=7.0: Track 1 inactive, Track 2 active -> MUST resolve Track 2, not null!
        var at7 = controller.sampleCameraTarget(actorId, 7.0f);
        assertNotNull(at7, "Track 2 must provide target at t=7.0 when Track 1 is inactive");
        assertEquals(50.0, at7.feet().x, 1e-3);

        // At t=4.0: Both inactive -> null
        assertNull(controller.sampleCameraTarget(actorId, 4.0f));
    }

    @Test
    void bothActiveUsesDeterministicTrackOrderAndRespectsMuteDeleteAndMove() {
        ActorRegistry registry = new ActorRegistry();
        Actor actor = new Actor("Hero", ActorType.PLAYER);
        registry.registerActor(actor);
        UUID actorId = actor.getActorId();

        TimelineModel model = newModel();
        TimelineTrack t1 = actorTrack("Track1", actor, 0f, 10f, 10f);
        TimelineTrack t2 = actorTrack("Track2", actor, 0f, 10f, 90f);
        model.addTrack(t1);
        model.addTrack(t2);

        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.bind(model, registry);

        // Both active -> first track in timeline order wins
        assertEquals(10.0, controller.sampleCameraTarget(actorId, 5.0f).feet().x, 1e-3);

        // Winning track muted -> second track takes over
        t1.setMuted(true);
        assertEquals(90.0, controller.sampleCameraTarget(actorId, 5.0f).feet().x, 1e-3);
        t1.setMuted(false);

        // Reorder tracks -> t2 is now first and wins
        model.moveTrack(1, 0);
        assertEquals(90.0, controller.sampleCameraTarget(actorId, 5.0f).feet().x, 1e-3);

        // Delete winning track (t2) -> t1 takes over
        model.removeTrack(t2);
        assertEquals(10.0, controller.sampleCameraTarget(actorId, 5.0f).feet().x, 1e-3);
    }

    @Test
    void soundExportDoesNotDuplicateCuesFromNonWinningOverlappingActorTrack() {
        Actor actor = new Actor("Hero", ActorType.PLAYER);
        TimelineModel model = newModel();

        TimelineTrack t1 = actorTrack("Track1", actor, 0f, 10f, 10f);
        EntityActionClip a1 = new EntityActionClip("Sound1", 2.0f, 2.5f);
        a1.setActionType(EntityActionClip.ActionType.PLAY_SOUND);
        a1.setParams(Map.of("soundId", "minecraft:entity.experience_orb.pickup", "volume", 1.0f, "pitch", 1.0f));
        t1.getActorTrackPayload().addClip(a1);

        TimelineTrack t2 = actorTrack("Track2", actor, 0f, 10f, 90f);
        EntityActionClip a2 = new EntityActionClip("Sound2", 2.0f, 2.5f);
        a2.setActionType(EntityActionClip.ActionType.PLAY_SOUND);
        a2.setParams(Map.of("soundId", "minecraft:entity.villager.yes", "volume", 1.0f, "pitch", 1.0f));
        t2.getActorTrackPayload().addClip(a2);

        model.addTrack(t1);
        model.addTrack(t2);

        List<ActorAnimationSoundExport.Cue> cues = ActorAnimationSoundExport.collect(model, 0f, 5f);
        assertEquals(1, cues.size(), "Non-winning duplicate actor track must not emit duplicate sound cues");
        assertEquals("minecraft:entity.experience_orb.pickup", cues.getFirst().soundId());
    }

    @Test
    void reloadAndExportSnapshotPreserveIdenticalOwnershipResolution() {
        ActorRegistry registry = new ActorRegistry();
        Actor actor = new Actor("Hero", ActorType.PLAYER);
        registry.registerActor(actor);
        UUID actorId = actor.getActorId();

        TimelineModel model = newModel();
        model.addTrack(actorTrack("Track1", actor, 0f, 3f, 10f));
        model.addTrack(actorTrack("Track2", actor, 5f, 10f, 50f));

        TimelineModel reloaded = cloneViaDto(model);

        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.bind(model, registry);
        var origTarget = controller.sampleCameraTarget(actorId, 7.0f);
        assertNotNull(origTarget);

        controller.bind(reloaded, registry);
        var reloadedTarget = controller.sampleCameraTarget(actorId, 7.0f);
        assertNotNull(reloadedTarget);

        assertEquals(50.0, origTarget.feet().x, 1e-3);
        assertEquals(origTarget.feet().x, reloadedTarget.feet().x, 1e-3);
    }
}
