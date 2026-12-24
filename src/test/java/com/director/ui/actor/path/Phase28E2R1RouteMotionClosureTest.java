package com.director.ui.actor.path;

import com.director.actor.*;
import com.director.actor.path.*;
import com.director.core.DirectorServices;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.ActorRouteSampler;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import java.util.List;
import java.util.OptionalDouble;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-E.2-R1 — route motion semantic closure regressions.
 */
class Phase28E2R1RouteMotionClosureTest {

    TimelineModel model;
    TimelineTrack track;
    ActorTrack payload;
    ActorRouteClip route;
    TimelineCommandHistory history;

    @BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ActorRegistryManager.setRegistry(new ActorRegistry());
        var actor = new Actor("ActorA", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(actor);
        model = new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        model.setCurrentTime(5f);
        track = new TimelineTrack("Actor", TrackType.ACTOR);
        payload = new ActorTrack();
        payload.setActorRef(new ActorRef(actor.getActorId()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        var spawn = new EntitySpawnClip("Spawn", 0f, 40f);
        payload.addClip(spawn);
        track.addClip(new EntityTimelineClip(spawn, 0xFFFFFFFF));
        history = new TimelineCommandHistory();
        history.setModel(model);
        TimelineCommandBridge.bind(history);
        DirectorServices.get().containerTimeline().setTimelineModel(model);
        route = (ActorRouteClip) ActorPathEditing.attach(model, track,
                List.of(new Vector3f(0, 0, 0), new Vector3f(40, 0, 0)),
                ActorRouteClip.InterpolationMode.LINEAR, "Route").getEntityClip();
        route.setTimeRange(5f, 15f);
        route.setSourceClock(0f, null);
        route.setSpeed(4f);
        route.setLoopMode(ActorRouteClip.LoopMode.ONCE);
        history.clear();
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
        DirectorServices.get().containerTimeline().setTimelineModel(null);
        ActorRouteMotionParams.invalidateLengthCache();
    }

    /** R09.1 BEHAVIOR_VERIFIED — panel-style visible edit uses Trim. */
    @Test void untrimmedVisibleDurationEditKeepsSourceSpeed() {
        assertTrue(ActorRouteMotionParams.trimVisibleDuration(route, 5f));
        assertEquals(5f, route.getLength(), 1e-3f);
        assertEquals(10f, route.getSourceLength(), 1e-3f);
        assertEquals(4f, ActorRouteMotionParams.averageSpeed(route), 1e-3f);
        assertNotNull(route.getStoredSourceLength());
    }

    /** R09.2 BEHAVIOR_VERIFIED */
    @Test void alreadyTrimmedVisibleDurationEditKeepsSourceSpeed() {
        route.trimTimeRange(7f, 12f);
        assertEquals(5f, route.getLength(), 1e-3f);
        assertTrue(ActorRouteMotionParams.trimVisibleDuration(route, 3f));
        assertEquals(3f, route.getLength(), 1e-3f);
        assertEquals(10f, route.getSourceLength(), 1e-3f);
        assertEquals(4f, ActorRouteMotionParams.averageSpeed(route), 1e-3f);
    }

    /** R09.3 BEHAVIOR_VERIFIED */
    @Test void explicitRetimeChangesSourceDuration() {
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(route, 8f));
        assertEquals(8f, route.getSourceLength(), 1e-3f);
        assertEquals(5f, ActorRouteMotionParams.averageSpeed(route), 1e-3f);
    }

    /** R09.4 BEHAVIOR_VERIFIED — keep layout; flag fully past. */
    @Test void shortenSourcePastVisibleOffset() {
        route.trimTimeRange(9f, 14f); // offset 4, visible 5 into source 10
        assertEquals(4f, route.getSourceOffset(), 1e-3f);
        float start = route.getStartTime();
        float end = route.getEndTime();
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(route, 3f));
        assertEquals(start, route.getStartTime(), 1e-3f);
        assertEquals(end, route.getEndTime(), 1e-3f);
        assertEquals(4f, route.getSourceOffset(), 1e-3f);
        assertEquals(3f, route.getSourceLength(), 1e-3f);
        assertTrue(ActorRouteMotionParams.isFullyPastSource(route));
    }

    /** R09.5 BEHAVIOR_VERIFIED */
    @Test void partialSourceOverlapHint() {
        route.trimTimeRange(5f, 12f); // offset 0, visible 7 into source 10
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(route, 6f));
        assertTrue(ActorRouteMotionParams.isPartiallyPastSource(route));
        assertFalse(ActorRouteMotionParams.isFullyPastSource(route));
    }

    /** R09.6 BEHAVIOR_VERIFIED */
    @Test void illegalDurationAndSpeedRejected() {
        float source = route.getSourceLength();
        float end = route.getEndTime();
        assertFalse(ActorRouteMotionParams.setOnceSourceDuration(route, Float.NaN));
        assertFalse(ActorRouteMotionParams.setOnceSourceDuration(route, -1f));
        assertFalse(ActorRouteMotionParams.setOnceSourceDuration(route, 0.01f));
        assertFalse(ActorRouteMotionParams.setOnceAverageSpeed(route, Float.POSITIVE_INFINITY));
        assertFalse(ActorRouteMotionParams.setOnceAverageSpeed(route, 40f));
        assertEquals(source, route.getSourceLength(), 1e-3f);
        assertEquals(end, route.getEndTime(), 1e-3f);
    }

    /** R09.7 BEHAVIOR_VERIFIED */
    @Test void zeroLengthPathRejectsSpeedEdit() {
        var empty = new ActorRouteClip("Empty", 0, 1);
        empty.setLoopMode(ActorRouteClip.LoopMode.ONCE);
        empty.setWaypoints(List.of(new Vector3f()));
        assertFalse(ActorRouteMotionParams.setOnceAverageSpeed(empty, 4f));
        assertEquals(0f, ActorRouteMotionParams.curveLength(empty), 1e-6f);
    }

    /** R09.8 BEHAVIOR_VERIFIED */
    @Test void onceToLoopUsesAuthoredSpeedSeed() {
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(route, 2f)); // avg 20
        route.setLoopMode(ActorRouteClip.LoopMode.LOOP);
        assertEquals(20f, route.getSpeed(), 1e-3f);
        assertEquals(20f, ActorRouteMotionParams.averageSpeed(route), 1e-3f);
        route.setLoopMode(ActorRouteClip.LoopMode.PING_PONG);
        assertEquals(20f, ActorRouteMotionParams.averageSpeed(route), 1e-3f);
    }

    /** R09.9 / R09.10 BEHAVIOR_VERIFIED */
    @Test void paramEditFailureRollsBackAndSourceClockUndo() {
        var edit = new ActorRoutePropertyEditSession(model, track, route);
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(edit.draft(), 5f));
        assertTrue(edit.commit());
        assertEquals(5f, route.getSourceLength(), 1e-3f);
        assertTrue(history.undo());
        assertEquals(10f, route.getSourceLength(), 1e-3f);
        assertTrue(history.redo());
        assertEquals(5f, route.getSourceLength(), 1e-3f);

        edit = new ActorRoutePropertyEditSession(model, track, route);
        edit.draft().removeWaypoint(0);
        assertThrows(IllegalArgumentException.class, edit::commit);
        assertEquals(2, route.getWaypoints().size());
    }

    /** R09.11 BEHAVIOR_VERIFIED */
    @Test void sharedPathLengthCacheRefreshes() {
        var library = ActorPathLibraryManager.getInstance();
        var path = ActorPathEditing.saveNew(model, library, "SharedLen",
                List.of(new Vector3f(), new Vector3f(40, 0, 0)),
                ActorRouteClip.InterpolationMode.LINEAR, () -> {});
        try {
            route.setSourcePathId(path.getId());
            float first = ActorRouteMotionParams.curveLength(route);
            assertEquals(40f, first, 1e-2f);
            assertEquals(first, ActorRouteMotionParams.curveLength(route), 1e-6f);
            ActorPathEditing.library(model, library, path, () -> {})
                    .commit(List.of(new Vector3f(), new Vector3f(10, 0, 0)),
                            ActorRouteClip.InterpolationMode.LINEAR);
            assertEquals(10f, ActorRouteMotionParams.curveLength(route), 1e-2f);
        } finally {
            route.setSourcePathId(null);
            library.remove(path.getId());
        }
    }

    /** R09.12 / R09.13 PARTIAL_CONTRACT — insert index + finite position; exact arc mid not asserted. */
    @Test void selfIntersectMidpointUsesInterpolatedArc() {
        var loop = List.of(
                new Vector3f(0, 0, 0), new Vector3f(4, 3, 0), new Vector3f(0, 0, 0),
                new Vector3f(-4, 3, 0), new Vector3f(0, 0, 0));
        var mid = ActorPathAnchorInsert.midpointAfter(loop, 2, ActorRouteClip.InterpolationMode.CATMULL_ROM);
        assertNotNull(mid);
        assertEquals(3, mid.insertIndex());
        assertTrue(mid.position().isFinite());
        // Position must fall inside the AABB of control interval 2 endpoints (self-intersect loop).
        var a = loop.get(2);
        var b = loop.get(3);
        float minX = Math.min(a.x, b.x) - 4f, maxX = Math.max(a.x, b.x) + 4f;
        float minZ = Math.min(a.z, b.z) - 4f, maxZ = Math.max(a.z, b.z) + 4f;
        assertTrue(mid.position().x >= minX && mid.position().x <= maxX);
        assertTrue(mid.position().z >= minZ && mid.position().z <= maxZ);
    }

    /** R09.14 BEHAVIOR_VERIFIED */
    @Test void groundProjectionRejectsIllegalChordSimplification() {
        GroundRoute.Terrain walled = new GroundRoute.Terrain() {
            public OptionalDouble floor(double x, double z, double y, double up, double down) {
                return OptionalDouble.of(0);
            }
            public boolean clear(Vec3d feet) {
                return !(feet.x > 1.5 && feet.x < 2.5 && Math.abs(feet.z) < 0.4);
            }
        };
        var illegal = List.of(new Vector3f(0, 0, 0), new Vector3f(4, 0, 0));
        assertFalse(ActorPathGroundProjection.linearAnchorsPassTerrain(illegal, walled));
    }

    /** R09.15 BEHAVIOR_VERIFIED */
    @Test void missingLibraryReferenceIsNotIndependent() {
        var missingId = java.util.UUID.randomUUID();
        route.setSourcePathId(missingId);
        assertNull(ActorPathLibraryManager.getPath(missingId));
        assertNotNull(route.getSourcePathId());
        assertNull(ActorPathLibraryManager.getPath(route.getSourcePathId()));
    }

    /** R09.16 PARTIAL_CONTRACT — suite presence; full green via Gradle. */
    @Test void priorPhaseSuitesPresent() {
        assertDoesNotThrow(() -> Class.forName("com.director.ui.actor.path.Phase28E2RouteMotionAuthoringTest"));
        assertDoesNotThrow(() -> Class.forName("com.director.ui.actor.path.Phase28E1R1PathCorrectnessTest"));
    }

    /**
     * PRE-05 / R04 PARTIAL_CONTRACT — same geometry returns identical length;
     * mid-control-point edit must change length (signature covers all waypoints).
     * Does not claim internal sample-counter hits.
     */
    @Test void curveLengthMemoHitsSameGeometry() {
        float a = ActorRouteMotionParams.curveLength(route);
        float b = ActorRouteMotionParams.curveLength(route);
        assertEquals(a, b, 0f);
        assertEquals(40f, a, 1e-3f);
        var points = new java.util.ArrayList<>(route.getWaypoints());
        // Independent path with only ends+mid in an old signature would miss index-1 edits.
        points.add(1, new Vector3f(5, 8, 0));
        route.setWaypoints(points);
        float after = ActorRouteMotionParams.curveLength(route);
        assertTrue(after > a + 1f, "mid-point edit must invalidate length memo");
    }
}
