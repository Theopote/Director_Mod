package com.director.actor.runtime;

import com.director.actor.*;
import com.director.actor.action.ActorActionType;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.rig.ActorRigProfile;
import com.director.actor.rig.Pose;
import com.director.actor.rig.RigPoseResult;
import com.director.core.DirectorServices;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.ActorRouteMotion;
import com.director.timeline.playback.entity.ActorRouteSampler;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import com.director.ui.actor.path.ActorPathEditing;
import com.director.ui.actor.path.ActorPathGroundProjection;
import com.director.ui.actor.path.ActorRouteMotionParams;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Phase 2.8-E.3 — PRE closures + facing / gait / locomotion coordination.
 * Evidence: BEHAVIOR_VERIFIED / PARTIAL_CONTRACT / MANUAL_REQUIRED.
 */
class Phase28E3ActorLocomotionTest {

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
        actor = new Actor("ActorE3", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(actor);
        model = new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        model.setCurrentTime(5f);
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
                ActorRouteClip.InterpolationMode.LINEAR, "E3 Route").getEntityClip();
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

    private EntitySample sampleAt(float timelineSeconds) {
        return new EntityClipSampler(payload).sampleSnapshot(timelineSeconds);
    }

    // --- PRE-01 ---

    /** PRE-01 BEHAVIOR_VERIFIED — seven-point independent path; index-1 edit invalidates length. */
    @Test void pre01IndependentMidControlPointInvalidatesLengthMemo() {
        var seven = List.of(
                new Vector3f(0, 0, 0), new Vector3f(5, 0, 0), new Vector3f(10, 0, 0),
                new Vector3f(15, 0, 0), new Vector3f(20, 0, 0), new Vector3f(25, 0, 0),
                new Vector3f(30, 0, 0));
        route.setWaypoints(seven);
        float before = ActorRouteMotionParams.curveLength(route);
        assertEquals(30f, before, 1e-2f);
        assertEquals(before, ActorRouteMotionParams.curveLength(route), 0f);
        route.setWaypoint(1, 5f, 8f, 0f);
        float after = ActorRouteMotionParams.curveLength(route);
        assertTrue(after > before + 1f, "index-1 peak must change curve length");
    }

    /** PRE-01 BEHAVIOR_VERIFIED — project-switch style cache drop. */
    @Test void pre01InvalidateLengthCacheClearsSoftMemo() {
        float a = ActorRouteMotionParams.curveLength(route);
        ActorRouteMotionParams.invalidateLengthCache();
        assertEquals(a, ActorRouteMotionParams.curveLength(route), 1e-6f);
    }

    // --- PRE-02 ---

    /**
     * PRE-02 BEHAVIOR_VERIFIED — sample with good XZ on one chord and good Y on another must fail.
     * Old mixed-min logic would incorrectly accept (5,5,0) on a stepped polyline.
     */
    @Test void pre02ChordNearnessRequiresSameSegment() {
        var authored = List.of(
                new Vec3d(0, 0, 0), new Vec3d(10, 0, 0),
                new Vec3d(10, 5, 0), new Vec3d(20, 5, 0));
        assertFalse(ActorPathGroundProjection.reprojectedStaysOnChords(
                authored, List.of(new Vec3d(5, 5, 0))));
        assertTrue(ActorPathGroundProjection.reprojectedStaysOnChords(
                authored, List.of(new Vec3d(5, 0.2, 0), new Vec3d(15, 5.1, 0))));
    }

    // --- PRE-03 ---

    /** PRE-03 BEHAVIOR_VERIFIED */
    @Test void pre03SetOnceSourceDurationRejectsZeroLengthAndNonFinite() {
        float start = route.getStartTime();
        float end = route.getEndTime();
        float source = route.getSourceLength();
        float speed = route.getSpeed();
        route.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(0, 0, 0)));
        assertFalse(ActorRouteMotionParams.setOnceSourceDuration(route, 5f));
        route.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(40, 0, 0)));
        assertFalse(ActorRouteMotionParams.setOnceSourceDuration(route, Float.NaN));
        assertFalse(ActorRouteMotionParams.setOnceSourceDuration(route, Float.POSITIVE_INFINITY));
        assertFalse(ActorRouteMotionParams.setOnceSourceDuration(route, 1e20f));
        assertEquals(start, route.getStartTime(), 0f);
        assertEquals(end, route.getEndTime(), 0f);
        assertEquals(source, route.getSourceLength(), 0f);
        assertEquals(speed, route.getSpeed(), 0f);
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(route, 8f));
        assertEquals(8f, route.getSourceLength(), 1e-3f);
    }

    // --- E3 facing / speed ---

    /** T01 BEHAVIOR_VERIFIED — straight path body yaw follows +Z→+X travel. */
    @Test void t01StraightPathFacingAlongRoute() {
        var s = sampleAt(10f); // mid source
        assertTrue(s.routeClip != null);
        assertEquals(20f, s.position.x, 0.5f);
        // Travel +X → yaw ≈ -90° (atan2(-dir.x, dir.z))
        assertEquals(-90f, s.rotation.x, 5f);
    }

    /** T03 BEHAVIOR_VERIFIED — fixed facing ignores path tangent. */
    @Test void t03FixedFacingNotOverwrittenByRoute() {
        route.setAlignRotationToRoute(false);
        route.getTimelineClip(); // keep attached
        // Seed rotation via spawn / sample without align — sampler leaves rotation when align off.
        var before = sampleAt(6f);
        float yaw = before.rotation.x;
        var mid = sampleAt(10f);
        assertEquals(yaw, mid.rotation.x, 1e-3f);
    }

    /** T07 BEHAVIOR_VERIFIED — PING_PONG reverses facing on return leg. */
    @Test void t07PingPongReversesFacing() {
        route.setLoopMode(ActorRouteClip.LoopMode.PING_PONG);
        route.setSpeed(4f);
        route.setSourceClock(0f, null);
        route.setTimeRange(5f, 45f);
        float leg = ActorRouteSampler.lengthOf(route) / 4f;
        var out = sampleAt(5f + leg * 0.25f);
        var back = sampleAt(5f + leg + leg * 0.25f);
        assertTrue(out.rotation.x * back.rotation.x < 0
                        || Math.abs(Math.abs(out.rotation.x - back.rotation.x) - 180f) < 20f,
                "return leg should face opposite travel");
    }

    /** T08 BEHAVIOR_VERIFIED — ONCE endpoint clamp → zero speed. */
    @Test void t08OnceEndpointSpeedZero() {
        var end = sampleAt(15f);
        assertEquals(0f, end.speed, 1e-4f);
        assertEquals(40f, end.position.x, 0.5f);
        EntitySample sample = new EntitySample();
        sample.routeClip = route;
        sample.action = ActorActionType.WALK;
        sample.routeLocalTime = route.getSourceLength();
        sample.speed = 0f;
        assertEquals(0f, ActorRouteGait.motionWeight(sample), 1e-4f);
    }

    /** T09 BEHAVIOR_VERIFIED — SmoothTravel mid-speed differs from constant average. */
    @Test void t09SmoothTravelInstantSpeed() {
        route.setSmoothTravel(true);
        float avg = 40f / 10f;
        float mid = ActorRouteMotion.once(route, 5f).speed();
        float early = ActorRouteMotion.once(route, 0.5f).speed();
        assertTrue(mid > avg * 0.9f);
        assertTrue(early < avg * 0.6f);
        assertEquals(0f, ActorRouteMotion.once(route, 10f).speed(), 1e-4f);
    }

    /** T10 BEHAVIOR_VERIFIED — left trim keeps mid-source gait weight. */
    @Test void t10TrimKeepsSourceGait() {
        route.trimTimeRange(7f, 15f);
        EntitySample sample = new EntitySample();
        sample.routeClip = route;
        sample.action = ActorActionType.WALK;
        sample.routeLocalTime = 5f; // mid of 10s source
        sample.speed = 4f;
        assertTrue(ActorRouteGait.motionWeight(sample) > 0.5f);
        assertTrue(ActorRouteGait.phaseCycles(sample, actor.getRigProfile()) > 0f);
    }

    /** T12 BEHAVIOR_VERIFIED — explicit retime changes average & gait phase rate. */
    @Test void t12ExplicitRetimeChangesPhase() {
        EntitySample slow = new EntitySample();
        slow.routeClip = route;
        slow.action = ActorActionType.WALK;
        slow.routeLocalTime = 5f;
        float phaseSlow = ActorRouteGait.phaseCycles(slow, actor.getRigProfile());
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(route, 5f));
        EntitySample fast = new EntitySample();
        fast.routeClip = route;
        fast.action = ActorActionType.WALK;
        fast.routeLocalTime = 2.5f; // same arc progress
        float phaseFast = ActorRouteGait.phaseCycles(fast, actor.getRigProfile());
        assertEquals(phaseSlow, phaseFast, 1e-2f, "same arc progress → same distance phase");
    }

    /** T13 BEHAVIOR_VERIFIED — zero speed → settle weight zero at start. */
    @Test void t13ZeroSpeedStopsGait() {
        EntitySample sample = new EntitySample();
        sample.routeClip = route;
        sample.action = ActorActionType.WALK;
        sample.routeLocalTime = 0f;
        sample.speed = 0f;
        assertEquals(0f, ActorRouteGait.motionWeight(sample), 1e-4f);
    }

    /** T05 BEHAVIOR_VERIFIED — duplicate control points do not NaN facing. */
    @Test void t05DuplicateControlPointsFiniteFacing() {
        route.setWaypoints(List.of(
                new Vector3f(0, 0, 0), new Vector3f(10, 0, 0),
                new Vector3f(10, 0, 0), new Vector3f(20, 0, 0)));
        var dir = ActorRouteSampler.facingAtDistance(route, 10f);
        assertTrue(dir.isFinite());
        assertTrue(dir.lengthSquared() > 1e-8f);
        var s = sampleAt(10f);
        assertTrue(Float.isFinite(s.rotation.x) && Float.isFinite(s.rotation.y));
    }

    /**
     * T06 PARTIAL_CONTRACT — 3D tangent remains finite; humanoid body pitch is upright (ER-03).
     * Full vertical visual correctness is MANUAL_REQUIRED.
     */
    @Test void t06VerticalPathFiniteFacing() {
        route.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(0, 20, 0)));
        route.setTimeRange(5f, 15f);
        route.setSourceClock(0f, null);
        var dir = ActorRouteSampler.facingAtDistance(route, 10f);
        assertTrue(dir.isFinite());
        assertTrue(Math.abs(dir.y) > 0.5f, "3D tangent still encodes vertical travel");
        var s = sampleAt(10f);
        assertTrue(Float.isFinite(s.rotation.x) && Float.isFinite(s.rotation.y));
        // Player = humanoid → upright body (pitch cleared); yaw may be unstable on pure vertical.
        assertEquals(0f, s.rotation.y, 1e-3f);
    }

    /** ER-03 BEHAVIOR_VERIFIED — humanoid on a slope does not lean with 3D tangent. */
    @Test void t06bHumanoidSlopeStaysUpright() {
        route.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(10, 5, 0)));
        route.setTimeRange(5f, 15f);
        route.setSourceClock(0f, null);
        var s = sampleAt(10f);
        assertEquals(0f, s.rotation.y, 1e-3f);
        assertTrue(Float.isFinite(s.rotation.x));
    }

    /**
     * T19 PARTIAL_CONTRACT — identical pure sampler calls agree; does not prove runtime play/seek/export.
     * Full determinism: MANUAL_REQUIRED (E.R device).
     */
    @Test void t19SeekDeterministicVsReplay() {
        float t = 11.37f;
        var a = sampleAt(t);
        var b = sampleAt(t);
        assertEquals(a.position.x, b.position.x, 0f);
        assertEquals(a.rotation.x, b.rotation.x, 0f);
        assertEquals(a.speed, b.speed, 0f);
    }

    /** T04 PARTIAL_CONTRACT — yaw near ±180 stays finite across a U-turn. */
    @Test void t04YawAcrossUTurnFinite() {
        route.setWaypoints(List.of(
                new Vector3f(0, 0, 0), new Vector3f(10, 0, 0),
                new Vector3f(10, 0, 10), new Vector3f(0, 0, 10)));
        route.setInterpolationMode(ActorRouteClip.InterpolationMode.LINEAR);
        for (float u = 0f; u <= 1f; u += 0.05f) {
            float local = u * route.getSourceLength();
            float dist = ActorRouteMotion.once(route, local).distance();
            var dir = ActorRouteSampler.facingAtDistance(route, dist);
            assertTrue(dir.isFinite(), "u=" + u);
        }
    }

    /** T23 PARTIAL_CONTRACT — shared library revision invalidates length. */
    @Test void t23SharedPathRevisionChangesLengthSignature() {
        var library = ActorPathLibraryManager.getInstance();
        var path = ActorPathEditing.saveNew(model, library, "SharedE3",
                List.of(new Vector3f(), new Vector3f(20, 0, 0)),
                ActorRouteClip.InterpolationMode.LINEAR, () -> {});
        try {
            route.setSourcePathId(path.getId());
            float before = ActorRouteMotionParams.curveLength(route);
            ActorPathEditing.library(model, library, path, () -> {})
                    .commit(List.of(new Vector3f(), new Vector3f(8, 0, 0)),
                            ActorRouteClip.InterpolationMode.LINEAR);
            float after = ActorRouteMotionParams.curveLength(route);
            assertTrue(Math.abs(after - before) > 1f);
        } finally {
            route.setSourcePathId(null);
            library.remove(path.getId());
        }
    }

    /**
     * T24 PARTIAL_CONTRACT — idle-only rig does not enter automatic walk/run blend path
     * (verified via supports() gate + followsDistance still true). Not a full visual proof.
     */
    @Test void t24UnsupportedRigSkipsAutomaticGaitBlend() {
        ActorRigProfile idleOnly = new ActorRigProfile() {
            @Override public boolean supports(ActorActionType action) {
                return action == ActorActionType.IDLE;
            }
            @Override public void applyAction(ActorRuntime runtime, ActorActionType action,
                                              float intensity, float deltaTime) {}
            @Override public RigPoseResult buildPose(ActorActionType action, float intensity, float time) {
                return new RigPoseResult(new Pose(), null);
            }
            @Override public com.director.actor.rig.RigProfileStyle getStyle() {
                return new com.director.actor.rig.RigProfileStyle();
            }
        };
        assumeTrue(!idleOnly.supports(ActorActionType.WALK));
        EntitySample sample = new EntitySample();
        sample.routeClip = route;
        sample.action = ActorActionType.WALK;
        sample.routeLocalTime = 5f;
        sample.speed = 4f;
        sample.actionExplicit = false;
        assertTrue(ActorRouteGait.followsDistance(sample));
        assertFalse(idleOnly.supports(ActorActionType.WALK) && idleOnly.supports(ActorActionType.RUN));
        var withAuto = ActorRouteGait.sample(sample, actor.getRigProfile(), new ActorRuntime());
        var without = ActorRouteGait.sample(sample, idleOnly, new ActorRuntime());
        assertNotNull(withAuto.pose);
        assertNotNull(without.pose);
        // Idle-only path uses profile.sampleAt (IDLE fallback), not walk/run lerp — poses differ.
        assertNotEquals(withAuto.pose.bodyPitch, without.pose.bodyPitch, 1e-6f);
    }

    /** Call-chain contract: production sampler uses sourceLength for ONCE speed. */
    @Test void e302OnceUsesSourceClockNotVisibleLength() {
        route.trimTimeRange(7f, 12f); // visible 5s, source still 10s
        var mid = sampleAt(10f); // source local ≈ 5
        assertEquals(4f, mid.speed, 0.15f);
        assertEquals(20f, mid.position.x, 1f);
    }

    /** MANUAL_REQUIRED markers kept as documentation (no false UI proof). */
    @Test void e310UiAndExportMarkedManual() {
        assertDoesNotThrow(() -> Class.forName(
                "com.director.ui.properties.adapters.ActorRouteClipPropertyAdapter"));
        assertDoesNotThrow(() -> Class.forName(
                "com.director.ui.properties.actor.ActorPathMovementPropertyUI"));
    }
}
