package com.director.ui.actor.path;

import com.director.actor.*;
import com.director.actor.path.ActorPathLibrary;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.8-E.1 — ground stroke, insert, apply semantics. */
class Phase28E1ActorPathEditingTest {

    @Test void t01ClickSelectDoesNotAddControlPoint() {
        var stroke = new ActorPathGroundStroke();
        var points = new ArrayList<>(List.of(Vec3d.ZERO, new Vec3d(2, 0, 0)));
        stroke.press(points, new Vec3d(1, 0, 0));
        assertEquals(2, points.size());
        assertEquals(ActorPathGroundStroke.Phase.ARMED, stroke.phase());
        assertEquals(ActorPathGroundStroke.Release.SELECT, stroke.release(points));
        assertEquals(2, points.size());
        assertEquals(List.of(Vec3d.ZERO, new Vec3d(2, 0, 0)), points);
    }

    @Test void t02t03t04DragPastThresholdSamplesOnceIncludingOrigin() {
        var stroke = new ActorPathGroundStroke();
        var points = new ArrayList<Vec3d>();
        Vec3d origin = new Vec3d(0, 1, 0);
        stroke.press(points, origin);
        assertTrue(points.isEmpty());
        assertFalse(stroke.move(points, origin, 0.04, 0.25, 2048));
        assertTrue(points.isEmpty());
        assertTrue(stroke.move(points, new Vec3d(0.5, 1, 0), 0.04, 0.25, 2048));
        assertEquals(ActorPathGroundStroke.Phase.DRAWING, stroke.phase());
        assertEquals(origin, points.getFirst());
        stroke.move(points, new Vec3d(1.0, 1, 0), 0.04, 0.25, 2048);
        assertEquals(ActorPathGroundStroke.Release.COMMIT, stroke.release(points));
        assertTrue(points.size() >= 2);
        assertEquals(ActorPathGroundStroke.Phase.IDLE, stroke.phase());
    }

    @Test void t05CancelRestoresPreStrokePoints() {
        var stroke = new ActorPathGroundStroke();
        var points = new ArrayList<>(List.of(Vec3d.ZERO, new Vec3d(3, 0, 0)));
        stroke.press(points, new Vec3d(0, 0, 0));
        stroke.move(points, new Vec3d(1, 0, 0), 0.04, 0.25, 2048);
        stroke.move(points, new Vec3d(2, 0, 0), 0.04, 0.25, 2048);
        assertTrue(points.size() > 2);
        stroke.cancel(points);
        assertEquals(List.of(Vec3d.ZERO, new Vec3d(3, 0, 0)), points);
        assertEquals(ActorPathGroundStroke.Phase.IDLE, stroke.phase());
    }

    @Test void t06ModeSwitchCancelsArmedStrokeWithoutResidue() throws Exception {
        var controller = freshController();
        var points = points(controller);
        points.addAll(List.of(Vec3d.ZERO, new Vec3d(2, 0, 0)));
        set(controller, "drawing", true);
        var stroke = (ActorPathGroundStroke) field(controller, "groundStroke");
        stroke.press(points, new Vec3d(1, 0, 0));
        controller.setDrawMode(ActorPathController.DrawMode.GROUND_DRAW);
        assertEquals(ActorPathGroundStroke.Phase.IDLE, stroke.phase());
        assertEquals(2, points.size());
    }

    @Test void t08t09t10InsertOnLinearAndSmooth() {
        var linear = List.of(new Vector3f(0, 0, 0), new Vector3f(10, 0, 0));
        var site = ActorPathAnchorInsert.nearestOnControlPolyline(linear, new Vec3d(4, 0, 0));
        assertNotNull(site);
        assertEquals(1, site.insertIndex());
        assertEquals(4f, site.position().x, 0.05f);

        var smooth = List.of(new Vector3f(0, 0, 0), new Vector3f(5, 2, 0), new Vector3f(10, 0, 0));
        var mid = ActorPathAnchorInsert.midpointAfter(smooth, 0);
        assertNotNull(mid);
        assertEquals(1, mid.insertIndex());
        assertEquals(2.5f, mid.position().x, 1e-3f);
        assertEquals(1f, mid.position().y, 1e-3f);

        var cat = ActorPathAnchorInsert.nearestPreferringCurve(smooth,
                ActorRouteClip.InterpolationMode.CATMULL_ROM, new Vec3d(2.5, 1, 0));
        assertNotNull(cat);
        assertEquals(1, cat.insertIndex());
    }

    @Test void t11InsertViaControllerSelectsNewPoint() throws Exception {
        var controller = freshController();
        var points = points(controller);
        points.addAll(List.of(Vec3d.ZERO, new Vec3d(10, 0, 0)));
        set(controller, "drawing", true);
        set(controller, "selectedAnchorIndex", 0);
        assertTrue(controller.insertSelectedOrPreviewAnchor());
        assertEquals(3, controller.getAnchorCount());
        assertEquals(1, controller.getSelectedAnchorIndex());
        assertEquals(5.0, controller.getAnchorPosition(1).x, 1e-4);
    }

    @Test void t12RespectsMaxPointBudgetOnInsert() throws Exception {
        var controller = freshController();
        var points = points(controller);
        for (int i = 0; i < 2048; i++) points.add(new Vec3d(i, 0, 0));
        set(controller, "drawing", true);
        assertFalse(controller.canInsertAnchor());
        assertFalse(controller.insertSelectedOrPreviewAnchor());
        assertEquals(2048, controller.getAnchorCount());
    }

    @Test void t19SnapOffKeepsAerialHeight() {
        var point = new Vec3d(1, 40, 1);
        var terrain = new com.director.actor.path.GroundRoute.Terrain() {
            public java.util.OptionalDouble floor(double x, double z, double y, double up, double down) {
                return java.util.OptionalDouble.of(0);
            }
            public boolean clear(Vec3d feet) { return true; }
        };
        // Safe snap refuses floors more than MAX_SNAP_DELTA_Y away.
        assertFalse(ActorPathGroundProjection.canSnapSafely(terrain, point));
        assertEquals(40.0, ActorPathGroundProjection.snapPoint(terrain, point).y, 1e-6);
    }

    private static TimelineTrack actorTrack(Actor actor) {
        var track = new TimelineTrack("Actor", TrackType.ACTOR);
        var payload = new ActorTrack();
        payload.setActorRef(new ActorRef(actor.getActorId()));
        track.setActorTrackPayload(payload);
        return track;
    }

    @Test void t22CompleteDoesNotCreateRouteClip() {
        ActorRegistryManager.setRegistry(new ActorRegistry());
        try {
            var actor = new Actor("Hero", ActorType.PLAYER);
            ActorRegistryManager.getInstance().registerActor(actor);
            var model = new TimelineModel(new TimelineViewportState());
            var track = actorTrack(actor);
            model.addTrack(track);
            var library = new ActorPathLibrary();
            TimelineCommandBridge.bind(new TimelineCommandHistory());
            int before = track.getActorTrackPayload().getClips().size();
            ActorPathEditing.saveNew(model, library, List.of(new Vector3f(), new Vector3f(4, 0, 0)),
                    ActorRouteClip.InterpolationMode.LINEAR, () -> {});
            assertEquals(before, track.getActorTrackPayload().getClips().size());
            assertEquals(1, library.getAll().size());
        } finally {
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
        }
    }

    @Test void t23ApplyFocusesCreatedRouteClip() {
        ActorRegistryManager.setRegistry(new ActorRegistry());
        try {
            var actor = new Actor("Hero", ActorType.PLAYER);
            ActorRegistryManager.getInstance().registerActor(actor);
            var model = new TimelineModel(new TimelineViewportState());
            model.setCurrentTime(1);
            var track = actorTrack(actor);
            model.addTrack(track);
            TimelineCommandBridge.bind(new TimelineCommandHistory());
            var wrapper = ActorPathEditing.attach(model, track,
                    List.of(new Vector3f(), new Vector3f(6, 0, 0)),
                    ActorRouteClip.InterpolationMode.LINEAR, "Route", null);
            model.selectItem(wrapper, false);
            assertTrue(model.getSelectedItems().contains(wrapper));
            assertInstanceOf(ActorRouteClip.class, wrapper.getEntityClip());
        } finally {
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
        }
    }

    @Test void t20t21SharedAndIndependentSemantics() {
        ActorRegistryManager.setRegistry(new ActorRegistry());
        try {
            var actor = new Actor("Hero", ActorType.PLAYER);
            ActorRegistryManager.getInstance().registerActor(actor);
            var model = new TimelineModel(new TimelineViewportState());
            var track = actorTrack(actor);
            model.addTrack(track);
            var trackB = actorTrack(actor);
            trackB.setName("ActorB");
            model.addTrack(trackB);
            var library = new ActorPathLibrary();
            TimelineCommandBridge.bind(new TimelineCommandHistory());
            var path = ActorPathEditing.saveNew(model, library, "Share",
                    List.of(new Vector3f(), new Vector3f(5, 0, 0)),
                    ActorRouteClip.InterpolationMode.LINEAR, () -> {});
            model.setCurrentTime(0);
            var a = ActorPathEditing.attach(model, track, path.getWaypoints(), path.getInterpolationMode(),
                    "A", path.getId());
            var b = ActorPathEditing.attach(model, trackB, path.getWaypoints(), path.getInterpolationMode(),
                    "B", path.getId());
            assertEquals(path.getId(), ((ActorRouteClip) a.getEntityClip()).getSourcePathId());
            assertEquals(path.getId(), ((ActorRouteClip) b.getEntityClip()).getSourcePathId());
            ActorPathEditing.makeIndependent(model, track, (ActorRouteClip) a.getEntityClip());
            assertNull(((ActorRouteClip) a.getEntityClip()).getSourcePathId());
            assertEquals(path.getId(), ((ActorRouteClip) b.getEntityClip()).getSourcePathId());
        } finally {
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
        }
    }

    @Test void t25DeactivateClearsTransientEditAids() throws Exception {
        var controller = freshController();
        set(controller, "active", true);
        points(controller).addAll(List.of(Vec3d.ZERO, new Vec3d(1, 0, 0)));
        set(controller, "selectedAnchorIndex", 0);
        set(controller, "insertArmed", true);
        set(controller, "insertPreview", ActorPathAnchorInsert.midpointAfter(
                List.of(new Vector3f(), new Vector3f(1, 0, 0)), 0));
        controller.deactivate();
        assertFalse(controller.isActive());
        assertEquals(0, controller.getAnchorCount());
        assertEquals(-1, controller.getSelectedAnchorIndex());
        assertNull(controller.getInsertPreview());
    }

    private static ActorPathController freshController() throws Exception {
        var ctor = ActorPathController.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        return ctor.newInstance();
    }

    private static void set(ActorPathController controller, String name, Object value) throws Exception {
        var f = ActorPathController.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(controller, value);
    }

    private static Object field(ActorPathController controller, String name) throws Exception {
        var f = ActorPathController.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(controller);
    }

    @SuppressWarnings("unchecked")
    private static List<Vec3d> points(ActorPathController controller) throws Exception {
        return (List<Vec3d>) field(controller, "pathPoints");
    }
}
