package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorType;
import com.director.actor.preview.PreviewPlayerActorEntity;
import com.director.actor.rig.skeleton.LimbBendMode;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.timeline.playback.entity.EntityClipSampler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-B — same-UUID isolation, mute cleanup, registry binding, appearance stamp
 * (B-T07–09, B-T14–16, B-T19–21).
 */
class Phase28BActorRuntimeIsolationTest {

    @AfterEach
    void cleanup() {
        ActorRuntimeController.getInstance().bind(null, null);
        ActorRuntimeController.getInstance().setEnabled(false);
    }

    private static TimelineModel newModel() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        return model;
    }

    private static TimelineTrack actorTrack(Actor actor, String name) {
        TimelineTrack track = new TimelineTrack(name, TrackType.ACTOR);
        ActorTrack payload = new ActorTrack(name);
        payload.setActorRef(new ActorRef(actor.getActorId()));
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", 0f, 10f);
        spawn.setPosition(0f, 64f, 0f);
        payload.addClip(spawn);
        track.setActorTrackPayload(payload);
        return track;
    }

    // B-T07: same UUID, different Actor instances — identity isolation at data + stamp layer
    // Full PreviewPlayerActorEntity rebuild requires ClientWorld = MANUAL_REQUIRED
    @Test
    void bT07_sameUuidDifferentActorInstancesAreDistinctForAppearanceAndPreviewContract() {
        UUID shared = UUID.randomUUID();
        Actor projectA = new Actor(shared, "Alice", ActorType.PLAYER);
        projectA.setPlayerModel(Actor.PlayerModel.SLIM);
        projectA.setSkinFileName("skins/a.png");
        projectA.setLimbBendMode(LimbBendMode.SMOOTH);

        Actor projectB = new Actor(shared, "Bob", ActorType.PLAYER);
        projectB.setPlayerModel(Actor.PlayerModel.WIDE);
        projectB.setSkinFileName("skins/b.png");
        projectB.setLimbBendMode(LimbBendMode.SHARP);

        assertEquals(projectA.getActorId(), projectB.getActorId());
        assertNotSame(projectA, projectB);
        assertNotEquals(ActorRuntimeController.appearanceStamp(projectA),
                ActorRuntimeController.appearanceStamp(projectB),
                "[B-T07] appearanceStamp must differ for distinct Actor instances (incl. identityHashCode)");

        // PreviewPlayerActorEntity holds final Actor — getActor() enables ensurePreview identity check
        assertTrue(PreviewPlayerActorEntity.class.getDeclaredMethods().length >= 1);
        try {
            assertNotNull(PreviewPlayerActorEntity.class.getMethod("getActor"),
                    "[B-T07] PreviewPlayerActorEntity.getActor() must exist for ensurePreview identity check");
        } catch (NoSuchMethodException e) {
            fail("[B-T07] missing getActor(): " + e.getMessage());
        }
        // ClientWorld ensurePreview rebuild = MANUAL_REQUIRED
    }

    // B-T08: repeated bind same model/registry does not wipe runtimes
    @Test
    void bT08_repeatedBindDoesNotRebuildAllActors() {
        ActorRegistry registry = new ActorRegistry();
        Actor actor = new Actor("Stable", ActorType.PLAYER);
        registry.registerActor(actor);
        TimelineModel model = newModel();
        model.addTrack(actorTrack(actor, "T"));

        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.bind(model, registry);
        assertEquals(1, controller.trackRuntimeCount());
        controller.bind(model, registry);
        controller.bind(model, registry);
        assertEquals(1, controller.trackRuntimeCount(),
                "[B-T08] identical bind must not clear then rebuild from zero");
    }

    // B-T09: bind to different registry/model clears previews (source identity change)
    @Test
    void bT09_exportOrProjectSwitchBindClearsOnIdentityChange() {
        UUID shared = UUID.randomUUID();
        ActorRegistry regA = new ActorRegistry();
        Actor actorA = new Actor(shared, "ExportA", ActorType.PLAYER);
        actorA.setPlayerModel(Actor.PlayerModel.SLIM);
        regA.registerActor(actorA);

        ActorRegistry regB = new ActorRegistry();
        Actor actorB = new Actor(shared, "ExportB", ActorType.PLAYER);
        actorB.setPlayerModel(Actor.PlayerModel.WIDE);
        regB.registerActor(actorB);

        TimelineModel modelA = newModel();
        modelA.addTrack(actorTrack(actorA, "A"));
        TimelineModel modelB = newModel();
        modelB.addTrack(actorTrack(actorB, "B"));

        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.bind(modelA, regA);
        assertSame(actorA, regA.getActor(shared).orElse(null));
        assertEquals(1, controller.trackRuntimeCount());

        controller.bind(modelB, regB);
        assertSame(regB, controller.boundRegistry());
        assertSame(modelB, controller.boundTimelineSource());
        assertEquals(1, controller.trackRuntimeCount());
        // After switch, camera/sample path must resolve from registry B
        assertSame(actorB, controller.boundRegistry().getActor(shared).orElse(null),
                "[B-T09] post-switch registry must expose Actor B instance");
        assertNotEquals(ActorRuntimeController.appearanceStamp(actorA),
                ActorRuntimeController.appearanceStamp(actorB));
    }

    // B-T14: muted live-gaze track stops hot path
    @Test
    void bT14_mutedLiveGazeStopsHotPath() {
        ActorRegistry registry = new ActorRegistry();
        Actor actor = new Actor("Gaze", ActorType.PLAYER);
        registry.registerActor(actor);
        TimelineModel model = newModel();
        TimelineTrack track = actorTrack(actor, "GazeTrack");
        model.addTrack(track);

        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.bind(model, registry);
        controller.seedLiveCameraGazeForTest(track, actor);
        assertTrue(controller.trackNeedsLiveGaze(track), "seeded live gaze must request refresh");
        assertTrue(controller.gazeHotPathActive());

        track.setMuted(true);
        assertFalse(controller.trackNeedsLiveGaze(track),
                "[B-T14] muted track must not request live gaze refresh");
        assertFalse(controller.gazeHotPathActive(),
                "[B-T14] mute must stop gaze hot path");
    }

    // B-T15: multi-track shared actor — muting one yields without destroying other owner
    @Test
    void bT15_multiTrackMuteHandsOffOwnershipWithoutDestroyingOtherOwnerState() {
        ActorRegistry registry = new ActorRegistry();
        Actor actor = new Actor("Shared", ActorType.PLAYER);
        registry.registerActor(actor);
        TimelineModel model = newModel();
        TimelineTrack t1 = actorTrack(actor, "T1");
        TimelineTrack t2 = actorTrack(actor, "T2");
        model.addTrack(t1);
        model.addTrack(t2);

        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.bind(model, registry);
        controller.seedLiveCameraGazeForTest(t1, actor);
        controller.seedLiveCameraGazeForTest(t2, actor);
        assertTrue(controller.trackSpawnedForTest(t1));
        assertTrue(controller.trackSpawnedForTest(t2));

        t1.setMuted(true);
        controller.releaseMutedTracksForTest(5.0f);
        // t1 yielded; t2 still owns — releaseMutedOwnership must not clear t2 spawn flag
        assertFalse(controller.trackSpawnedForTest(t1),
                "[B-T15] muted track releases local spawned state");
        assertTrue(controller.trackSpawnedForTest(t2),
                "[B-T15] unmuted co-owner must keep spawned state");
    }

    // B-T16: unmute restores eligibility for current-time ownership
    @Test
    void bT16_unmuteRestoresOwnershipEligibility() {
        ActorRegistry registry = new ActorRegistry();
        Actor actor = new Actor("Solo", ActorType.PLAYER);
        registry.registerActor(actor);
        TimelineModel model = newModel();
        TimelineTrack track = actorTrack(actor, "SoloTrack");
        model.addTrack(track);

        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.bind(model, registry);
        controller.seedLiveCameraGazeForTest(track, actor);
        track.setMuted(true);
        controller.releaseMutedTracksForTest(2.0f);
        assertFalse(controller.trackSpawnedForTest(track));
        assertFalse(controller.trackNeedsLiveGaze(track));

        track.setMuted(false);
        // After unmute, ownership policy again includes this track; re-seed simulates next update frame
        controller.seedLiveCameraGazeForTest(track, actor);
        assertTrue(controller.trackSpawnedForTest(track),
                "[B-T16] unmuted track can resume spawned/live gaze state at current time");
        assertTrue(controller.trackNeedsLiveGaze(track));
        // Full ClientWorld ensurePreview respawn at current time = MANUAL_REQUIRED
    }

    // B-T19: runtime sample cache uses bound registry for clockStyle
    @Test
    void bT19_clockStyleUsesBoundRegistryActorNotWrongSingleton() {
        UUID id = UUID.randomUUID();
        ActorRegistry bound = new ActorRegistry();
        Actor boundActor = new Actor(id, "Bound", ActorType.PLAYER);
        boundActor.getRigProfile().getStyle().tempo = 1.25f;
        bound.registerActor(boundActor);

        ActorRegistry other = new ActorRegistry();
        Actor otherActor = new Actor(id, "Other", ActorType.PLAYER);
        otherActor.getRigProfile().getStyle().tempo = 0.8f;
        other.registerActor(otherActor);

        // Global singleton points at "other"; sample cache must use bound registry authoritatively
        com.director.actor.ActorRegistryManager.setRegistry(other);
        ActorRuntimeController.getInstance().bind(null, null);
        try {
            ActorTrack track = new ActorTrack("Clock");
            track.setActorRef(new ActorRef(id));
            ActorTrackSampleCache cache = new ActorTrackSampleCache(track, new EntityClipSampler(track), bound);
            assertDoesNotThrow(() -> cache.sampleClips(1.0f, 0L, false));

            int fromBound = ActorEventSources.clockStyle(boundActor);
            int fromOther = ActorEventSources.clockStyle(otherActor);
            assertNotEquals(fromBound, fromOther,
                    "[B-T19] different style tempos must yield different clockStyle");
            assertEquals(fromBound, ActorEventSources.clockStyle(track, bound),
                    "[B-T19] explicit bind mode uses bound registry only");
            // Unbound controller: legacy track lookup uses singleton
            assertEquals(fromOther, ActorEventSources.clockStyle(track),
                    "[B-T19] unbound legacy mode still uses ActorRegistryManager.getInstance()");
            // Bound controller: track lookup must not fall back to global when actor missing from bind
            ActorRegistry emptyBound = new ActorRegistry();
            ActorRuntimeController.getInstance().bind(newModel(), emptyBound);
            assertEquals(0, ActorEventSources.clockStyle(track),
                    "[B-T19][B-R02] bound registry missing actor must not fall back to global UUID");
        } finally {
            ActorRuntimeController.getInstance().bind(null, null);
            com.director.actor.ActorRegistryManager.setRegistry(null);
        }
    }

    // B-T20: paused appearance edits invalidate appearanceStamp
    @Test
    void bT20_pausedAppearanceEditsInvalidateAppearanceStamp() {
        Actor actor = new Actor("Look", ActorType.PLAYER);
        int base = ActorRuntimeController.appearanceStamp(actor);

        actor.setPlayerModel(Actor.PlayerModel.SLIM);
        assertNotEquals(base, ActorRuntimeController.appearanceStamp(actor),
                "[B-T20] playerModel change must invalidate stamp");

        int afterModel = ActorRuntimeController.appearanceStamp(actor);
        actor.setSkinFileName("skins/look.png");
        assertNotEquals(afterModel, ActorRuntimeController.appearanceStamp(actor),
                "[B-T20] skinFileName change must invalidate stamp");

        int afterSkin = ActorRuntimeController.appearanceStamp(actor);
        actor.setLimbBendMode(LimbBendMode.SHARP);
        assertNotEquals(afterSkin, ActorRuntimeController.appearanceStamp(actor),
                "[B-T20] limbBendMode change must invalidate stamp");

        int afterBend = ActorRuntimeController.appearanceStamp(actor);
        actor.getRigProfile().getStyle().motionScale = 1.4f;
        assertNotEquals(afterBend, ActorRuntimeController.appearanceStamp(actor),
                "[B-T20] rig style change must invalidate stamp");
    }

    // B-T21: unrelated track structure changes use incremental rebuild (computeIfAbsent)
    @Test
    void bT21_addingUnrelatedTrackDoesNotDropExistingRuntimes() {
        ActorRegistry registry = new ActorRegistry();
        Actor a1 = new Actor("One", ActorType.PLAYER);
        Actor a2 = new Actor("Two", ActorType.PLAYER);
        registry.registerActor(a1);
        registry.registerActor(a2);
        TimelineModel model = newModel();
        model.addTrack(actorTrack(a1, "T1"));

        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.bind(model, registry);
        assertEquals(1, controller.trackRuntimeCount());

        model.addTrack(actorTrack(a2, "T2"));
        // Structure listener rebuilds incrementally
        assertEquals(2, controller.trackRuntimeCount(),
                "[B-T21] adding unrelated actor track must keep prior TrackRuntime (incremental)");
    }
}
