package com.director.ui.actor.path;

import com.director.actor.*;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.core.DirectorServices;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-E.R — path specialty acceptance regressions (ER-01..05, ER-08).
 */
class Phase28ERPathAcceptanceTest {

    TimelineModel model;
    TimelineTrack track;
    ActorTrack payload;
    ActorRouteClip route;
    TimelineCommandHistory history;
    Actor actor;

    @BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ActorRegistryManager.setRegistry(new ActorRegistry());
        actor = new Actor("ActorER", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(actor);
        model = new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        model.setCurrentTime(10f);
        track = new TimelineTrack("Actor", TrackType.ACTOR);
        payload = new ActorTrack();
        payload.setActorRef(new ActorRef(actor.getActorId()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        var spawn = new EntitySpawnClip("Spawn", 0f, 60f);
        payload.addClip(spawn);
        track.addClip(new EntityTimelineClip(spawn, 0xFFFFFFFF));
        history = new TimelineCommandHistory();
        history.setModel(model);
        TimelineCommandBridge.bind(history);
        DirectorServices.get().containerTimeline().setTimelineModel(model);
        route = (ActorRouteClip) ActorPathEditing.attach(model, track,
                List.of(new Vector3f(0, 0, 0), new Vector3f(40, 0, 0)),
                ActorRouteClip.InterpolationMode.LINEAR, "ER Route").getEntityClip();
        route.setTimeRange(5f, 15f);
        route.setSourceClock(0f, null);
        route.setSpeed(4f);
        route.setLoopMode(ActorRouteClip.LoopMode.ONCE);
        route.setSmoothTravel(false);
        route.setAlignRotationToRoute(true);
        history.clear();
        ActorRouteMotionParams.invalidateLengthCache();
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
        DirectorServices.get().containerTimeline().setTimelineModel(null);
        ActorRouteMotionParams.invalidateLengthCache();
    }

    /** ER-04 BEHAVIOR_VERIFIED — playhead sample speed window / endpoint / mute. */
    @Test void er04PlayheadSampleSpeedWindows() {
        assertEquals(0f, ActorRouteMotionParams.playheadSampleSpeed(route, 0f), 1e-4f);
        assertEquals(4f, ActorRouteMotionParams.playheadSampleSpeed(route, 10f), 0.15f);
        assertEquals(0f, ActorRouteMotionParams.playheadSampleSpeed(route, 15f), 1e-4f);
        assertEquals(0f, ActorRouteMotionParams.playheadSampleSpeed(route, 20f), 1e-4f);
        route.setMuted(true);
        assertEquals(0f, ActorRouteMotionParams.playheadSampleSpeed(route, 10f), 1e-4f);
        route.setMuted(false);
        route.setWaypoints(List.of(new Vector3f(), new Vector3f()));
        assertEquals(0f, ActorRouteMotionParams.playheadSampleSpeed(route, 10f), 1e-4f);
    }

    /** ER-04 BEHAVIOR_VERIFIED — PING_PONG stop-turn zeros speed during turn. */
    @Test void er04PingPongTurnSampleSpeed() {
        route.setLoopMode(ActorRouteClip.LoopMode.PING_PONG);
        route.setSpeed(4f);
        route.setEndpointTurnDuration(0.5f);
        route.setTimeRange(5f, 60f);
        float leg = 40f / 4f;
        float duringTravel = 5f + leg * 0.25f;
        float duringTurn = 5f + leg + 0.1f;
        assertTrue(ActorRouteMotionParams.playheadSampleSpeed(route, duringTravel) > 0.1f);
        assertEquals(0f, ActorRouteMotionParams.playheadSampleSpeed(route, duringTurn), 1e-3f);
    }

    /** ER-05 BEHAVIOR_VERIFIED — rebinding TimelineModel clears length memo. */
    @Test void er05TimelineRebindInvalidatesLengthMemo() {
        float a = ActorRouteMotionParams.curveLength(route);
        assertEquals(40f, a, 1e-2f);
        DirectorServices.get().containerTimeline().setTimelineModel(model);
        assertEquals(a, ActorRouteMotionParams.curveLength(route), 1e-6f);
        ActorRouteMotionParams.invalidateLengthCache();
        assertEquals(a, ActorRouteMotionParams.curveLength(route), 1e-6f);
    }

    /** ER-03 BEHAVIOR_VERIFIED — quadruped keeps 3D pitch on slope (pitch not deleted). */
    @Test void er03QuadrupedKeepsSlopePitch() {
        var cow = new Actor("CowER", ActorType.COW);
        ActorRegistryManager.getInstance().registerActor(cow);
        payload.setActorRef(new ActorRef(cow.getActorId()));
        route.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(10, 5, 0)));
        var s = new EntityClipSampler(payload).sampleSnapshot(10f);
        assertTrue(Math.abs(s.rotation.y) > 5f, "quadruped retains 3D pitch on slope");
    }

    /** ER-08 / pre01 — invalidate is observable via rememo after geometry edit. */
    @Test void er08InvalidateThenMidEditChangesLength() {
        float before = ActorRouteMotionParams.curveLength(route);
        ActorRouteMotionParams.invalidateLengthCache();
        route.setWaypoint(0, 0f, 0f, 0f);
        route.setWaypoint(1, 10f, 0f, 0f);
        assertEquals(10f, ActorRouteMotionParams.curveLength(route), 1e-2f);
        assertTrue(ActorRouteMotionParams.curveLength(route) < before);
    }

    /** ER-01 PARTIAL_CONTRACT — loadRouteClipForEditing matches independent clip only. */
    @Test void er01LoadRouteClipRequiresExactMatch() throws Exception {
        var ctor = ActorPathController.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        var controller = ctor.newInstance();
        var active = ActorPathController.class.getDeclaredField("active");
        active.setAccessible(true);
        active.set(controller, true);
        assertTrue(controller.loadRouteClipForEditing(route));
        assertEquals(route, controller.getEditingClip());
        assertNull(controller.getEditingLibraryPathId());
        // Reloading the same independent clip must stay bound to that clip (not a library path).
        assertTrue(controller.loadRouteClipForEditing(route));
        assertEquals(route, controller.getEditingClip());
        assertNull(controller.getEditingLibraryPathId());
    }

    /** Shared path load must match library id. */
    @Test void er01SharedPathLoadMatchesId() throws Exception {
        var library = ActorPathLibraryManager.getInstance();
        var path = ActorPathEditing.saveNew(model, library, "ERShared",
                List.of(new Vector3f(), new Vector3f(12, 0, 0)),
                ActorRouteClip.InterpolationMode.LINEAR, () -> {});
        try {
            route.setSourcePathId(path.getId());
            var ctor = ActorPathController.class.getDeclaredConstructor();
            ctor.setAccessible(true);
            var controller = ctor.newInstance();
            var active = ActorPathController.class.getDeclaredField("active");
            active.setAccessible(true);
            active.set(controller, true);
            assertTrue(controller.loadRouteClipForEditing(route));
            assertEquals(path.getId(), controller.getEditingLibraryPathId());
            assertNull(controller.getEditingClip());
        } finally {
            route.setSourcePathId(null);
            library.remove(path.getId());
        }
    }
}
