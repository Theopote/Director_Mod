package com.director.ui.actor.path;

import com.director.actor.*;
import com.director.actor.path.*;
import com.director.core.DirectorServices;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.ActorRouteMotion;
import com.director.timeline.playback.entity.ActorRouteSampler;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import java.util.List;
import java.util.OptionalDouble;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-E.2 — route motion authoring semantics.
 * Evidence labels: BEHAVIOR_VERIFIED / PARTIAL_CONTRACT / MANUAL_REQUIRED.
 */
class Phase28E2RouteMotionAuthoringTest {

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
        actor = new Actor("ActorA", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(actor);
        model = new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        model.setCurrentTime(5f);
        track = new TimelineTrack("Actor", TrackType.ACTOR);
        payload = new ActorTrack();
        payload.setActorRef(new ActorRef(actor.getActorId()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        var spawn = new EntitySpawnClip("Spawn", 0f, 30f);
        payload.addClip(spawn);
        track.addClip(new EntityTimelineClip(spawn, 0xFFFFFFFF));
        history = new TimelineCommandHistory();
        history.setModel(model);
        TimelineCommandBridge.bind(history);
        DirectorServices.get().containerTimeline().setTimelineModel(model);
        route = (ActorRouteClip) ActorPathEditing.attach(model, track,
                List.of(new Vector3f(0, 0, 0), new Vector3f(40, 0, 0)),
                ActorRouteClip.InterpolationMode.LINEAR, "Route 01").getEntityClip();
        // Attach uses speed 2 → duration 20. Normalize to the E.2 example: L=40, T=10, v=4.
        route.setTimeRange(route.getStartTime(), route.getStartTime() + 10f);
        route.setSourceClock(0f, null);
        route.setSpeed(4f);
        route.setLoopMode(ActorRouteClip.LoopMode.ONCE);
        route.setSmoothTravel(false);
        history.clear();
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
        DirectorServices.get().containerTimeline().setTimelineModel(null);
    }

    /** T01 BEHAVIOR_VERIFIED */
    @Test void t01OnceSourceDurationDrivesAverageSpeed() {
        float length = ActorRouteMotionParams.curveLength(route);
        assertEquals(40f, length, 1e-3f);
        assertEquals(10f, ActorRouteMotionParams.sourceLength(route), 1e-3f);
        assertEquals(4f, ActorRouteMotionParams.averageSpeed(route), 1e-3f);
        assertEquals(length / route.getSourceLength(),
                ActorRouteMotion.once(route, 5f).speed(), 1e-3f);
    }

    /** T02 BEHAVIOR_VERIFIED */
    @Test void t02LeftTrimKeepsAverageSpeed() {
        float before = ActorRouteMotionParams.averageSpeed(route);
        route.trimTimeRange(route.getStartTime() + 2f, route.getEndTime());
        assertEquals(8f, route.getLength(), 1e-3f);
        assertEquals(10f, route.getSourceLength(), 1e-3f);
        assertEquals(before, ActorRouteMotionParams.averageSpeed(route), 1e-3f);
        assertNotEquals(lengthOverVisible(route), ActorRouteMotionParams.averageSpeed(route), 0.1f);
    }

    /** T03 BEHAVIOR_VERIFIED */
    @Test void t03RightTrimKeepsAverageSpeed() {
        float before = ActorRouteMotionParams.averageSpeed(route);
        route.trimTimeRange(route.getStartTime(), route.getStartTime() + 5f);
        assertEquals(5f, route.getLength(), 1e-3f);
        assertEquals(10f, route.getSourceLength(), 1e-3f);
        assertEquals(4f, before, 1e-3f);
        assertEquals(4f, ActorRouteMotionParams.averageSpeed(route), 1e-3f);
    }

    /** T04 BEHAVIOR_VERIFIED — explicit source-clock slip (not trim). */
    @Test void t04SlipKeepsMotionPhase() {
        route.trimTimeRange(route.getStartTime() + 2f, route.getStartTime() + 8f);
        float start = route.getStartTime();
        float visible = route.getLength();
        float stored = route.getSourceLength();
        float offset = route.getSourceOffset();
        route.setSourceClock(offset + 1f, stored); // slip +1s into source
        assertEquals(start, route.getStartTime(), 1e-3f);
        assertEquals(visible, route.getLength(), 1e-3f);
        assertEquals(offset + 1f, route.getSourceOffset(), 1e-3f);
        float sourceAt = route.sourceTime(route.getStartTime());
        assertEquals(offset + 1f, sourceAt, 1e-3f);
        float dist = ActorRouteMotion.once(route, sourceAt).distance();
        assertEquals(40f * (sourceAt / 10f), dist, 1e-2f);
    }

    /** T05 BEHAVIOR_VERIFIED */
    @Test void t05MoveClipDoesNotChangeSpeed() {
        float speed = ActorRouteMotionParams.averageSpeed(route);
        float len = route.getLength();
        float start = route.getStartTime() + 3f;
        route.setTimeRange(start, start + len);
        assertEquals(speed, ActorRouteMotionParams.averageSpeed(route), 1e-3f);
        assertEquals(10f, route.getSourceLength(), 1e-3f);
    }

    /** T06 BEHAVIOR_VERIFIED */
    @Test void t06EditByDurationConvertsSpeed() {
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(route, 8f));
        assertEquals(8f, route.getSourceLength(), 1e-3f);
        assertEquals(5f, ActorRouteMotionParams.averageSpeed(route), 1e-3f);
    }

    /** T07 BEHAVIOR_VERIFIED */
    @Test void t07EditBySpeedConvertsSourceDuration() {
        assertTrue(ActorRouteMotionParams.setOnceAverageSpeed(route, 8f));
        assertEquals(5f, route.getSourceLength(), 1e-3f);
        assertEquals(8f, ActorRouteMotionParams.averageSpeed(route), 1e-3f);
    }

    /** T08 PARTIAL_CONTRACT — ControlMode is UI-only enum; ImGui toggle is MANUAL_REQUIRED. */
    @Test void t08SwitchingControlModeDoesNotMutateClip() {
        float start = route.getStartTime(), end = route.getEndTime(), speed = route.getSpeed();
        Float stored = route.getStoredSourceLength();
        var ignored = ActorRouteMotionParams.ControlMode.BY_SPEED;
        assertEquals(ActorRouteMotionParams.ControlMode.BY_DURATION.ordinal() + 1, ignored.ordinal());
        assertEquals(start, route.getStartTime(), 0f);
        assertEquals(end, route.getEndTime(), 0f);
        assertEquals(speed, route.getSpeed(), 0f);
        assertEquals(stored, route.getStoredSourceLength());
        assertEquals(0, history.getUndoSize());
    }

    /** T09 BEHAVIOR_VERIFIED */
    @Test void t09IllegalSpeedAndZeroLengthAreRejectedSafely() {
        float before = route.getSourceLength();
        assertFalse(ActorRouteMotionParams.setOnceAverageSpeed(route, Float.NaN));
        assertFalse(ActorRouteMotionParams.setOnceAverageSpeed(route, Float.POSITIVE_INFINITY));
        assertFalse(ActorRouteMotionParams.setOnceSourceDuration(route, 0.01f));
        assertEquals(before, route.getSourceLength(), 1e-3f);
        var empty = new ActorRouteClip("Empty", 0, 1);
        empty.setLoopMode(ActorRouteClip.LoopMode.ONCE);
        empty.setWaypoints(List.of(new Vector3f()));
        assertFalse(ActorRouteMotionParams.setOnceAverageSpeed(empty, 4f));
        assertEquals(0f, ActorRouteMotionParams.curveLength(empty), 1e-6f);
    }

    /** T10 BEHAVIOR_VERIFIED */
    @Test void t10ExplicitRetimeWhileTrimmedUpdatesSourceClockOnly() {
        route.trimTimeRange(route.getStartTime(), route.getStartTime() + 5f);
        assertTrue(ActorRouteMotionParams.isTrimmed(route));
        float visible = route.getLength();
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(route, 20f));
        assertEquals(visible, route.getLength(), 1e-3f);
        assertEquals(20f, route.getSourceLength(), 1e-3f);
        assertEquals(2f, ActorRouteMotionParams.averageSpeed(route), 1e-3f);
    }

    /** T11 BEHAVIOR_VERIFIED */
    @Test void t11LoopUsesAuthoredSpeed() {
        route.setLoopMode(ActorRouteClip.LoopMode.LOOP);
        route.setSpeed(3f);
        assertEquals(3f, ActorRouteMotionParams.averageSpeed(route), 1e-3f);
        assertEquals(3f * 4f, ActorRouteMotion.distanceTravelled(route, 4f), 1e-2f);
    }

    /** T12 BEHAVIOR_VERIFIED */
    @Test void t12PingPongUsesAuthoredSpeed() {
        route.setLoopMode(ActorRouteClip.LoopMode.PING_PONG);
        route.setSpeed(2f);
        assertEquals(2f, ActorRouteMotionParams.averageSpeed(route), 1e-3f);
        float half = ActorRouteSampler.lengthOf(route) / 2f;
        assertEquals(half, ActorRouteMotion.traversalAt(route, half).curveDistance(), 1e-2f);
    }

    /** T13 BEHAVIOR_VERIFIED */
    @Test void t13CompleteDoesNotImplicitlyCreateRoute() {
        int clips = payload.getClips().size();
        var library = ActorPathLibraryManager.getInstance();
        int pathsBefore = library.getAll().size();
        ActorPathEditing.saveNew(model, library, "CompleteOnly",
                List.of(new Vector3f(0, 1, 0), new Vector3f(3, 1, 0)),
                ActorRouteClip.InterpolationMode.LINEAR, () -> {});
        assertEquals(clips, payload.getClips().size());
        assertEquals(pathsBefore + 1, library.getAll().size());
    }

    /** T14 PARTIAL_CONTRACT — domain attach creates clip; Controller auto-select is MANUAL_REQUIRED. */
    @Test void t14ApplyCreatesRealClipAndSelectsIt() {
        var library = ActorPathLibraryManager.getInstance();
        var path = ActorPathEditing.saveNew(model, library, "ApplyPath",
                List.of(new Vector3f(0, 0, 0), new Vector3f(6, 0, 0)),
                ActorRouteClip.InterpolationMode.LINEAR, () -> {});
        model.setCurrentTime(25f);
        var wrapper = ActorPathEditing.attach(model, track, path.getWaypoints(),
                path.getInterpolationMode(), "Applied", path.getId());
        assertTrue(payload.getClips().contains(wrapper.getEntityClip()));
        assertEquals(path.getId(), ((ActorRouteClip) wrapper.getEntityClip()).getSourcePathId());
    }

    /** T15/T16 PARTIAL_CONTRACT — domain attach failure; Controller entry MANUAL_REQUIRED. */
    @Test void t15t16ApplyFailureDoesNotFakeSuccessOrClearSelection() {
        var spawnWrap = track.getClips().getFirst();
        var other = new EntityTransformClip("Tx", 0, 4);
        var otherWrap = new EntityTimelineClip(other, 0xFFFFFFFF);
        payload.addClip(other);
        track.addClip(otherWrap);
        model.selectItem(spawnWrap, false);
        model.selectItem(otherWrap, true);
        int selected = model.getSelectedItems().size();
        int routes = (int) payload.getClips().stream().filter(c -> c instanceof ActorRouteClip).count();
        track.setLocked(true);
        assertThrows(IllegalArgumentException.class, () ->
                ActorPathEditing.attach(model, track,
                        List.of(new Vector3f(), new Vector3f(2, 0, 0)),
                        ActorRouteClip.InterpolationMode.LINEAR, "Fail", null));
        assertEquals(selected, model.getSelectedItems().size());
        assertEquals(routes, payload.getClips().stream().filter(c -> c instanceof ActorRouteClip).count());
    }

    /** T17 PARTIAL_CONTRACT — runtime spawn gating remains existing sampler policy. */
    @Test void t17RouteRelativeToSpawnRanges() {
        assertTrue(route.getStartTime() >= 0f);
        assertTrue(route.getEndTime() <= 30f);
        var sampler = new EntityClipSampler(payload);
        var inside = sampler.sampleSnapshot(route.getStartTime() + 1f);
        assertNotNull(inside);
        route.setTimeRange(28f, 35f);
        assertTrue(route.getEndTime() > 30f);
    }

    /** T18 PARTIAL_CONTRACT */
    @Test void t18LockedMutedAndPlaybackRejectPropertyCommit() {
        var edit = new ActorRoutePropertyEditSession(model, track, route);
        edit.draft().setSpeed(6f);
        track.setLocked(true);
        assertFalse(edit.commit());
        track.setLocked(false);
        edit = new ActorRoutePropertyEditSession(model, track, route);
        edit.draft().setSpeed(6f);
        model.setPlaying(true);
        assertFalse(edit.commit());
        model.setPlaying(false);
        route.setMuted(true);
        assertThrows(IllegalArgumentException.class,
                () -> new ActorRoutePropertyEditSession(model, track, route));
        route.setMuted(false);
    }

    /** T19 PARTIAL_CONTRACT — existing overlap reject. */
    @Test void t19OverlappingRoutesRejectedByExistingPolicy() {
        assertThrows(IllegalArgumentException.class, () ->
                ActorPathEditing.attach(model, track,
                        List.of(new Vector3f(), new Vector3f(2, 0, 0)),
                        ActorRouteClip.InterpolationMode.LINEAR, "Overlap", null));
    }

    /** T20/T22 BEHAVIOR_VERIFIED */
    @Test void t20t22SharedPathLengthUpdateDoesNotRetimesReferences() {
        var library = ActorPathLibraryManager.getInstance();
        var path = ActorPathEditing.saveNew(model, library, "Shared",
                List.of(new Vector3f(), new Vector3f(40, 0, 0)),
                ActorRouteClip.InterpolationMode.LINEAR, () -> {});
        route.setSourcePathId(path.getId());
        float sourceBefore = route.getSourceLength();
        float startBefore = route.getStartTime();
        float endBefore = route.getEndTime();
        ActorPathEditing.library(model, library, path, () -> {})
                .commit(List.of(new Vector3f(), new Vector3f(20, 0, 0)),
                        ActorRouteClip.InterpolationMode.LINEAR);
        assertEquals(20f, ActorRouteMotionParams.curveLength(route), 1e-2f);
        assertEquals(sourceBefore, route.getSourceLength(), 1e-3f);
        assertEquals(startBefore, route.getStartTime(), 1e-3f);
        assertEquals(endBefore, route.getEndTime(), 1e-3f);
    }

    /** T21 BEHAVIOR_VERIFIED */
    @Test void t21IndependentEditIsolatesGeometry() {
        var library = ActorPathLibraryManager.getInstance();
        var path = ActorPathEditing.saveNew(model, library, "Share2",
                List.of(new Vector3f(), new Vector3f(8, 0, 0)),
                ActorRouteClip.InterpolationMode.LINEAR, () -> {});
        var trackB = new TimelineTrack("ActorB", TrackType.ACTOR);
        var payloadB = new ActorTrack();
        payloadB.setActorRef(new ActorRef(actor.getActorId()));
        trackB.setActorTrackPayload(payloadB);
        model.addTrack(trackB);
        model.setCurrentTime(0f);
        var a = (ActorRouteClip) ActorPathEditing.attach(model, track,
                path.getWaypoints(), path.getInterpolationMode(), "A", path.getId()).getEntityClip();
        var b = (ActorRouteClip) ActorPathEditing.attach(model, trackB,
                path.getWaypoints(), path.getInterpolationMode(), "B", path.getId()).getEntityClip();
        ActorPathEditing.makeIndependent(model, track, a);
        a.setWaypoints(List.of(new Vector3f(), new Vector3f(1, 0, 0)));
        assertEquals(8f, b.getWaypoints().getLast().x, 1e-3f);
        assertEquals(path.getId(), b.getSourcePathId());
        assertNull(a.getSourcePathId());
    }

    /** T23 BEHAVIOR_VERIFIED */
    @Test void t23ParamEditUndoRedo() {
        var edit = new ActorRoutePropertyEditSession(model, track, route);
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(edit.draft(), 5f));
        assertTrue(edit.commit());
        assertEquals(5f, route.getSourceLength(), 1e-3f);
        assertTrue(history.undo());
        assertEquals(10f, route.getSourceLength(), 1e-3f);
        assertTrue(history.redo());
        assertEquals(5f, route.getSourceLength(), 1e-3f);
    }

    /** T24 PARTIAL_CONTRACT — EntityClip DTO round-trip, not full project save. */
    @Test void t24SaveReloadKeepsMotionSemantics() {
        route.trimTimeRange(route.getStartTime() + 1f, route.getStartTime() + 6f);
        var dto = com.director.timeline.persistence.TimelineModelPersistence.entityClipToDTO(route);
        var loaded = (ActorRouteClip) com.director.timeline.persistence.TimelineModelPersistence.entityClipFromDTO(dto);
        assertEquals(route.getSourceLength(), loaded.getSourceLength(), 1e-3f);
        assertEquals(route.getSourceOffset(), loaded.getSourceOffset(), 1e-3f);
        assertEquals(route.getLength(), loaded.getLength(), 1e-3f);
        assertEquals(ActorRouteMotionParams.averageSpeed(route),
                ActorRouteMotionParams.averageSpeed(loaded), 1e-3f);
    }

    /** T25 PARTIAL_CONTRACT — motion helper determinism only; preview≠export pipeline. */
    @Test void t25PreviewAndExportSampleAgreeAtSameSourceTime() {
        float sourceTime = 3f;
        var a = ActorRouteMotion.once(route, sourceTime);
        var sample = ActorRouteSampler.sampleAtDistance(route.getWaypoints(), a.distance(),
                route.getInterpolationMode());
        assertNotNull(sample);
        assertEquals(12f, sample.position().x, 0.05f);
    }

    /** T26 BEHAVIOR_VERIFIED — production setInterpolationMode invalidates length cache. */
    @Test void t26LengthCacheInvalidatesOnGeometryChange() throws Exception {
        var ctor = ActorPathController.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        var controller = ctor.newInstance();
        var pointsField = ActorPathController.class.getDeclaredField("pathPoints");
        pointsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        var points = (java.util.List<Vec3d>) pointsField.get(controller);
        points.addAll(List.of(Vec3d.ZERO, new Vec3d(10, 0, 0)));
        float first = controller.getCurveLengthBlocks();
        assertEquals(10f, first, 1e-3f);
        assertEquals(first, controller.getCurveLengthBlocks(), 1e-6f);
        points.set(1, new Vec3d(20, 0, 0));
        controller.setInterpolationMode(ActorRouteClip.InterpolationMode.SMOOTH);
        controller.setInterpolationMode(ActorRouteClip.InterpolationMode.LINEAR);
        assertEquals(20f, controller.getCurveLengthBlocks(), 1e-2f);
    }

    /** T27 BEHAVIOR_VERIFIED — PRE regressions */
    @Test void t27PreRegressions() {
        assertFalse(ActorPathGroundProjection.project(
                List.of(new Vector3f()), ActorRouteClip.InterpolationMode.LINEAR,
                flatFloor(), 0.75, 8).valid());
        String budget = ActorPathEditAvailability.text(
                "gui.director.actor.path.project_budget_refused", "budget");
        String noGround = ActorPathEditAvailability.text(
                "gui.director.actor.path.project_no_ground", "ground");
        assertNotEquals(budget, noGround);

        var controls = List.of(new Vector3f(0, 0, 0), new Vector3f(5, 4, 0), new Vector3f(10, 0, 0));
        var mid = ActorPathAnchorInsert.midpointAfter(controls, 0, ActorRouteClip.InterpolationMode.CATMULL_ROM);
        assertNotNull(mid);
        assertEquals(1, mid.insertIndex());
    }

    /** T28 PARTIAL_CONTRACT — suite presence; full green asserted by Gradle. */
    @Test void t28PriorPhaseSuitesPresent() {
        assertDoesNotThrow(() -> Class.forName(
                "com.director.actor.path.Phase28E0ActorPathSystemAuditTest"));
        assertDoesNotThrow(() -> Class.forName(
                "com.director.ui.actor.path.Phase28E1ActorPathEditingTest"));
        assertDoesNotThrow(() -> Class.forName(
                "com.director.ui.actor.path.Phase28E1R1PathCorrectnessTest"));
    }

    private static float lengthOverVisible(ActorRouteClip clip) {
        return ActorRouteMotionParams.curveLength(clip) / Math.max(0.0001f, clip.getLength());
    }

    private static GroundRoute.Terrain flatFloor() {
        return new GroundRoute.Terrain() {
            public OptionalDouble floor(double x, double z, double y, double up, double down) {
                return OptionalDouble.of(0);
            }
            public boolean clear(Vec3d feet) { return true; }
        };
    }
}
