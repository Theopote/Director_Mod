package com.director.ui.actor.path;

import com.director.actor.*;
import com.director.actor.path.*;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.ActorRouteSampler;
import com.director.ui.timeline.commands.*;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.DoubleUnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.8-E.1-R1 correctness: stroke, projection budget, curve insert, selection isolation. */
class Phase28E1R1PathCorrectnessTest {

    private GroundRoute.Terrain flat(DoubleUnaryOperator heights) {
        return new GroundRoute.Terrain() {
            public OptionalDouble floor(double x, double z, double y, double up, double down) {
                double floor = heights.applyAsDouble(x);
                return Double.isFinite(floor) && floor <= y + up + 1e-6 && floor >= y - down - 1e-6
                        ? OptionalDouble.of(floor) : OptionalDouble.empty();
            }
            public boolean clear(Vec3d feet) { return true; }
        };
    }

    @Test void t01t02FirstValidSampleBecomesOriginThenDragStarts() {
        var stroke = new ActorPathGroundStroke();
        var points = new ArrayList<Vec3d>();
        stroke.press(points, null);
        assertEquals(ActorPathGroundStroke.Phase.ARMED, stroke.phase());
        assertNull(stroke.origin());
        assertFalse(stroke.move(points, new Vec3d(0, 1, 0), 0.04, 0.25, 2048));
        assertEquals(new Vec3d(0, 1, 0), stroke.origin());
        assertTrue(points.isEmpty());
        assertTrue(stroke.move(points, new Vec3d(0.5, 1, 0), 0.04, 0.25, 2048));
        assertEquals(ActorPathGroundStroke.Phase.DRAWING, stroke.phase());
        assertEquals(new Vec3d(0, 1, 0), points.getFirst());
    }

    @Test void t03t04MoveReturnsFalseWhenNoPointAppended() {
        var stroke = new ActorPathGroundStroke();
        var points = new ArrayList<Vec3d>();
        stroke.press(points, new Vec3d(0, 0, 0));
        stroke.move(points, new Vec3d(1, 0, 0), 0.04, 0.25, 2048);
        int size = points.size();
        assertFalse(stroke.move(points, points.getLast(), 0.04, 0.25, 2048),
                "duplicate sample within min distance must not report mutation");
        assertEquals(size, points.size());

        while (points.size() < 4) {
            stroke.move(points, new Vec3d(points.size(), 0, 0), 0.04, 0.25, 4);
        }
        assertFalse(stroke.move(points, new Vec3d(10, 0, 0), 0.04, 0.25, 4),
                "at max points move must not report mutation");
        assertEquals(4, points.size());

        // No-op press+release (select) must not look like a stroke mutation for history.
        var select = new ActorPathGroundStroke();
        var stable = new ArrayList<>(List.of(Vec3d.ZERO, new Vec3d(2, 0, 0)));
        select.press(stable, new Vec3d(1, 0, 0));
        assertEquals(ActorPathGroundStroke.Release.SELECT, select.release(stable));
        assertEquals(2, stable.size());
    }

    @Test void t05CancelClampsSelectionIndex() throws Exception {
        var controller = freshController();
        var points = points(controller);
        points.addAll(List.of(Vec3d.ZERO, new Vec3d(2, 0, 0)));
        set(controller, "selectedAnchorIndex", 1);
        var stroke = (ActorPathGroundStroke) field(controller, "groundStroke");
        stroke.press(points, new Vec3d(0, 0, 0));
        stroke.move(points, new Vec3d(1, 0, 0), 0.04, 0.25, 2048);
        set(controller, "selectedAnchorIndex", 99);
        var method = ActorPathController.class.getDeclaredMethod("cancelGroundStroke");
        method.setAccessible(true);
        method.invoke(controller);
        assertTrue(controller.getSelectedAnchorIndex() < controller.getAnchorCount());
        assertTrue(controller.getSelectedAnchorIndex() >= -1);
        assertEquals(2, controller.getAnchorCount());
    }

    @Test void t06FlatDecimateKeepsEnds() {
        var dense = List.of(new Vec3d(0, 0, 0), new Vec3d(0.2, 0, 0), new Vec3d(2, 0, 0), new Vec3d(4, 0, 0));
        var thin = ActorPathGroundProjection.decimate(dense, 0.75, 512);
        assertEquals(0f, thin.getFirst().x, 1e-3f);
        assertEquals(4f, thin.getLast().x, 1e-3f);
        assertTrue(thin.size() >= 2);
    }

    @Test void t07StairsKeepHeightKeys() {
        var dense = stairSamples();
        var result = ActorPathGroundProjection.decimateDetailed(dense, 2.0, 512);
        assertFalse(result.refused());
        long heights = result.points().stream().map(p -> Math.round(p.y)).distinct().count();
        assertTrue(heights >= 3, "stairs must retain multiple heights: " + result.points());
    }

    @Test void t08t09t10BudgetRefuseDoesNotInventIllegalChord() {
        var dense = stairSamples();
        var result = ActorPathGroundProjection.decimateDetailed(dense, 0.5, 3);
        assertTrue(result.refused(), "necessary stair keys exceed budget of 3");
        assertTrue(result.points().isEmpty());
        assertFalse(result.refusalReason().isEmpty());

        // With enough budget, chords must respect height keys.
        var ok = ActorPathGroundProjection.decimateDetailed(dense, 0.5, 64);
        assertFalse(ok.refused());
        assertTrue(ActorPathGroundProjection.chordsRespectTerrainKeys(dense, keepAll(dense.size())));
        for (int i = 1; i < ok.points().size(); i++) {
            float dy = Math.abs(ok.points().get(i).y - ok.points().get(i - 1).y);
            assertTrue(dy < 1.5f + 1e-3f,
                    "adjacent anchors must not skip multiple stair risers: " + ok.points());
        }

        // Obstacle turn: plan corner that would chord through a blocked column if over-thinned.
        GroundRoute.Terrain walled = new GroundRoute.Terrain() {
            public OptionalDouble floor(double x, double z, double y, double up, double down) {
                return OptionalDouble.of(0);
            }
            public boolean clear(Vec3d feet) {
                // Wall around x=2 blocking straight chords from (0,0) to (4,0).
                return !(feet.x > 1.5 && feet.x < 2.5 && Math.abs(feet.z) < 0.4);
            }
        };
        var detour = List.of(
                new Vector3f(0, 0, 0), new Vector3f(1, 0, 0),
                new Vector3f(2, 0, 2), new Vector3f(3, 0, 0), new Vector3f(4, 0, 0));
        assertTrue(ActorPathGroundProjection.linearAnchorsPassTerrain(detour, walled));
        var illegalChord = List.of(new Vector3f(0, 0, 0), new Vector3f(4, 0, 0));
        assertFalse(ActorPathGroundProjection.linearAnchorsPassTerrain(illegalChord, walled),
                "end-to-end chord through a wall must fail terrain chord validation");
        var blockedProject = ActorPathGroundProjection.project(illegalChord,
                ActorRouteClip.InterpolationMode.LINEAR, walled, 0.75, 512);
        // GroundRoute may truncate before the wall; never accept a full illegal end-to-end bake.
        assertTrue(!blockedProject.valid()
                        || blockedProject.truncated()
                        || blockedProject.waypoints().getLast().x < 3.5f,
                "projection must refuse or truncate before crossing the wall");
    }

    @Test void t11t12ProjectFailureCreatesNoAssetAndLeavesOriginal() {
        ActorRegistryManager.setRegistry(new ActorRegistry());
        try {
            ActorRegistryManager.getInstance().registerActor(new Actor("P", ActorType.PLAYER));
            var model = new TimelineModel(new TimelineViewportState());
            var library = new ActorPathLibrary();
            TimelineCommandBridge.bind(new TimelineCommandHistory());
            var source = new ActorPathDefinition("Stairs");
            // Dense stair polyline so projection sampling retains height keys that exceed budget.
            List<Vector3f> waypoints = new ArrayList<>();
            for (Vec3d s : stairSamples()) waypoints.add(new Vector3f((float) s.x, (float) s.y, (float) s.z));
            source.setWaypoints(waypoints);
            source.setInterpolationMode(ActorRouteClip.InterpolationMode.LINEAR);
            library.add(source);
            int before = library.getAll().size();
            // Climbable terrain (ignore GroundRoute snap window) so stairs stay intact for budget refuse.
            GroundRoute.Terrain climbable = new GroundRoute.Terrain() {
                public OptionalDouble floor(double x, double z, double y, double up, double down) {
                    return OptionalDouble.of(Math.floor(x / 2.0));
                }
                public boolean clear(Vec3d feet) { return true; }
            };
            var refused = ActorPathGroundProjection.project(waypoints,
                    ActorRouteClip.InterpolationMode.LINEAR, climbable, 0.5, 4);
            assertFalse(refused.valid(), "stair height keys must exceed budget of 4: " + refused.waypoints());
            assertTrue(refused.waypoints().isEmpty());
            assertFalse(refused.warning().isEmpty());
            // projectToGround with no standable ground: no asset; original unchanged.
            assertThrows(IllegalArgumentException.class, () ->
                    ActorPathEditing.projectToGround(model, library, source, flat(x -> Double.NaN), () -> {}));
            assertEquals(before, library.getAll().size());
            assertEquals(0f, source.getWaypoints().getFirst().y, 1e-4f);
            assertEquals(waypoints.size(), source.getWaypoints().size());
        } finally {
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
        }
    }

    @Test void t13t14t15t16InsertOnCurveNotChord() {
        // Four controls so the bowed mid-segment is not a control endpoint.
        var controls = List.of(
                new Vector3f(0, 0, 0), new Vector3f(3, 0, 0),
                new Vector3f(7, 5, 0), new Vector3f(10, 0, 0));
        var linear = ActorPathAnchorInsert.nearestPreferringCurve(controls,
                ActorRouteClip.InterpolationMode.LINEAR, new Vec3d(1.5, 0, 0));
        assertNotNull(linear);
        assertEquals(1, linear.insertIndex());

        var catMid = ActorPathAnchorInsert.midpointAfter(controls, 1, ActorRouteClip.InterpolationMode.CATMULL_ROM);
        assertNotNull(catMid);
        assertEquals(2, catMid.insertIndex());
        var curve = ActorRouteSampler.sampleCurvePositions(controls, ActorRouteClip.InterpolationMode.CATMULL_ROM);
        double nearest = curve.stream()
                .mapToDouble(p -> p.squaredDistanceTo(catMid.position().x, catMid.position().y, catMid.position().z))
                .min().orElse(1);
        assertTrue(nearest < 0.05, "insert position must be on sampled curve, dist2=" + nearest);

        var smoothMid = ActorPathAnchorInsert.midpointAfter(controls, 1, ActorRouteClip.InterpolationMode.SMOOTH);
        assertNotNull(smoothMid);
        assertEquals(2, smoothMid.insertIndex());
        var smoothCurve = ActorRouteSampler.sampleCurvePositions(controls, ActorRouteClip.InterpolationMode.SMOOTH);
        double smoothNearest = smoothCurve.stream()
                .mapToDouble(p -> p.squaredDistanceTo(smoothMid.position().x, smoothMid.position().y, smoothMid.position().z))
                .min().orElse(1);
        assertTrue(smoothNearest < 0.05, "smooth insert must be on sampled curve");

        var hint = new Vec3d(catMid.position().x, catMid.position().y, catMid.position().z);
        var catHint = ActorPathAnchorInsert.nearestPreferringCurve(controls,
                ActorRouteClip.InterpolationMode.CATMULL_ROM, hint);
        assertNotNull(catHint);
        assertEquals(catMid.insertIndex(), catHint.insertIndex());
        assertEquals(catMid.position().x, catHint.position().x, 0.2f);
        assertEquals(catMid.position().y, catHint.position().y, 0.2f);

        // Self-overlapping path: tagged segment index drives insert, not spatial remapping alone.
        var loop = List.of(
                new Vector3f(0, 0, 0), new Vector3f(4, 3, 0), new Vector3f(0, 0, 0),
                new Vector3f(-4, 3, 0), new Vector3f(0, 0, 0));
        var midSeg2 = ActorPathAnchorInsert.midpointAfter(loop, 2, ActorRouteClip.InterpolationMode.CATMULL_ROM);
        assertNotNull(midSeg2);
        assertEquals(3, midSeg2.insertIndex());
        var remapped = ActorPathAnchorInsert.nearestPreferringCurve(loop,
                ActorRouteClip.InterpolationMode.CATMULL_ROM,
                new Vec3d(midSeg2.position().x, midSeg2.position().y, midSeg2.position().z));
        assertNotNull(remapped);
        assertEquals(3, remapped.insertIndex(),
                "hint on later overlapping interval must not remap to an earlier twin");
    }

    @Test void t17RejectsAppendIndex() throws Exception {
        var controller = freshController();
        var points = points(controller);
        points.addAll(List.of(Vec3d.ZERO, new Vec3d(4, 0, 0)));
        assertFalse(controller.insertAnchor(new ActorPathAnchorInsert.Site(2, new Vector3f(4, 0, 0))));
        assertFalse(controller.insertAnchor(new ActorPathAnchorInsert.Site(0, new Vector3f(1, 0, 0))));
        assertEquals(2, controller.getAnchorCount());
    }

    @Test void t18InsertCommitFailureRestoresPoints() throws Exception {
        com.director.core.DirectorServices.initialize();
        ActorRegistryManager.setRegistry(new ActorRegistry());
        var history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        ActorPathDefinition path = null;
        try {
            var model = new TimelineModel(new TimelineViewportState());
            model.setSuppressPersistenceWrites(true);
            com.director.core.DirectorServices.get().containerTimeline().setTimelineModel(model);
            var library = ActorPathLibraryManager.getInstance();
            path = new ActorPathDefinition("InsertFail");
            path.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(10, 0, 0)));
            path.setInterpolationMode(ActorRouteClip.InterpolationMode.LINEAR);
            library.add(path);
            var controller = freshController();
            points(controller).addAll(List.of(Vec3d.ZERO, new Vec3d(10, 0, 0)));
            set(controller, "drawing", true);
            set(controller, "selectedAnchorIndex", 0);
            AtomicInteger saves = new AtomicInteger();
            Runnable failingSave = () -> {
                saves.incrementAndGet();
                throw new IllegalStateException("forced path library save failure");
            };
            var target = ActorPathEditing.library(model, library, path, failingSave);
            set(controller, "editingTarget", target);
            set(controller, "editingLibrary", library);
            set(controller, "editingLibraryPathId", path.getId());
            assertEquals(2, controller.getAnchorCount());
            assertFalse(controller.insertSelectedOrPreviewAnchor(),
                    "insert must fail when bound sync/save fails");
            assertEquals(2, controller.getAnchorCount(), "points must roll back after failed commit");
            assertEquals(List.of(Vec3d.ZERO, new Vec3d(10, 0, 0)), points(controller));
            assertEquals(2, path.getWaypoints().size(), "library path must remain unchanged");
            assertTrue(saves.get() >= 1, "failure must go through the save/commit path");
        } finally {
            if (path != null) ActorPathLibraryManager.getInstance().remove(path.getId());
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
            com.director.core.DirectorServices.get().containerTimeline().setTimelineModel(null);
        }
    }

    @Test void t19InsertUndoRedoRestoresGeometry() {
        ActorRegistryManager.setRegistry(new ActorRegistry());
        var history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        try {
            var model = new TimelineModel(new TimelineViewportState());
            var library = new ActorPathLibrary();
            var path = new ActorPathDefinition("InsertUndo");
            path.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(10, 0, 0)));
            path.setInterpolationMode(ActorRouteClip.InterpolationMode.LINEAR);
            library.add(path);
            var target = ActorPathEditing.library(model, library, path, () -> {});
            assertTrue(target.commit(List.of(new Vector3f(0, 0, 0), new Vector3f(5, 0, 0), new Vector3f(10, 0, 0)),
                    ActorRouteClip.InterpolationMode.LINEAR));
            assertEquals(3, path.getWaypoints().size());
            assertTrue(history.undo());
            assertEquals(2, path.getWaypoints().size());
            assertTrue(history.redo());
            assertEquals(3, path.getWaypoints().size());
            assertEquals(5f, path.getWaypoints().get(1).x, 1e-4f);
        } finally {
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
        }
    }

    @Test void t20t21ApplyFailureDoesNotClearMultiSelection() {
        ActorRegistryManager.setRegistry(new ActorRegistry());
        try {
            var actor = new Actor("Hero", ActorType.PLAYER);
            ActorRegistryManager.getInstance().registerActor(actor);
            var model = new TimelineModel(new TimelineViewportState());
            model.setCurrentTime(1);
            var track = new TimelineTrack("Actor", TrackType.ACTOR);
            var payload = new ActorTrack();
            payload.setActorRef(new ActorRef(actor.getActorId()));
            track.setActorTrackPayload(payload);
            model.addTrack(track);
            var spawn = new EntitySpawnClip("Spawn", 0, 20);
            var wrapper = new EntityTimelineClip(spawn, 0xFFFFFFFF);
            payload.addClip(spawn);
            track.addClip(wrapper);
            var other = new EntityTransformClip("Tx", 0, 5);
            var otherWrap = new EntityTimelineClip(other, 0xFFFFFFFF);
            payload.addClip(other);
            track.addClip(otherWrap);
            model.selectItem(wrapper, false);
            model.selectItem(otherWrap, true);
            assertEquals(2, model.getSelectedItems().size());
            TimelineCommandBridge.bind(new TimelineCommandHistory());
            // Attach with overlapping range should fail when a route already occupies — use locked track.
            track.setLocked(true);
            assertThrows(IllegalArgumentException.class, () ->
                    ActorPathEditing.attach(model, track,
                            List.of(new Vector3f(), new Vector3f(3, 0, 0)),
                            ActorRouteClip.InterpolationMode.LINEAR, "R", null));
            assertEquals(2, model.getSelectedItems().size());
            assertTrue(model.getSelectedItems().contains(wrapper));
            assertTrue(model.getSelectedItems().contains(otherWrap));
        } finally {
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
        }
    }

    @Test void t22t23SharedIndependentAndCompleteSemantics() {
        ActorRegistryManager.setRegistry(new ActorRegistry());
        try {
            var actor = new Actor("Hero", ActorType.PLAYER);
            ActorRegistryManager.getInstance().registerActor(actor);
            var model = new TimelineModel(new TimelineViewportState());
            var track = new TimelineTrack("Actor", TrackType.ACTOR);
            var payload = new ActorTrack();
            payload.setActorRef(new ActorRef(actor.getActorId()));
            track.setActorTrackPayload(payload);
            model.addTrack(track);
            var library = new ActorPathLibrary();
            TimelineCommandBridge.bind(new TimelineCommandHistory());
            int clipsBefore = payload.getClips().size();
            var path = ActorPathEditing.saveNew(model, library, "Share",
                    List.of(new Vector3f(), new Vector3f(5, 0, 0)),
                    ActorRouteClip.InterpolationMode.LINEAR, () -> {});
            assertEquals(clipsBefore, payload.getClips().size());
            var a = ActorPathEditing.attach(model, track, path.getWaypoints(), path.getInterpolationMode(),
                    "A", path.getId());
            var trackB = new TimelineTrack("ActorB", TrackType.ACTOR);
            var payloadB = new ActorTrack();
            payloadB.setActorRef(new ActorRef(actor.getActorId()));
            trackB.setActorTrackPayload(payloadB);
            model.addTrack(trackB);
            var b = ActorPathEditing.attach(model, trackB, path.getWaypoints(), path.getInterpolationMode(),
                    "B", path.getId());
            ActorPathEditing.makeIndependent(model, track, (ActorRouteClip) a.getEntityClip());
            assertNull(((ActorRouteClip) a.getEntityClip()).getSourcePathId());
            assertEquals(path.getId(), ((ActorRouteClip) b.getEntityClip()).getSourcePathId());
        } finally {
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
        }
    }

    private static java.util.BitSet keepAll(int n) {
        var bits = new java.util.BitSet(n);
        bits.set(0, n);
        return bits;
    }

    private static List<Vec3d> stairSamples() {
        List<Vec3d> dense = new ArrayList<>();
        for (int step = 0; step < 4; step++) {
            double y = step;
            for (int i = 0; i < 5; i++) dense.add(new Vec3d(step * 2 + i * 0.2, y, 0));
        }
        return dense;
    }

    private static ActorPathController freshController() throws Exception {
        var ctor = ActorPathController.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        return ctor.newInstance();
    }

    private static void set(ActorPathController c, String name, Object value) throws Exception {
        var f = ActorPathController.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(c, value);
    }

    private static Object field(ActorPathController c, String name) throws Exception {
        var f = ActorPathController.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(c);
    }

    @SuppressWarnings("unchecked")
    private static List<Vec3d> points(ActorPathController c) throws Exception {
        return (List<Vec3d>) field(c, "pathPoints");
    }
}
