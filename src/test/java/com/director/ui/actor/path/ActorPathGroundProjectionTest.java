package com.director.ui.actor.path;

import com.director.actor.*;
import com.director.actor.path.*;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.ui.timeline.commands.*;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.DoubleUnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

class ActorPathGroundProjectionTest {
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

    @Test void projectFlattensRaisedCurveOntoTerrain() {
        var source = List.of(new Vector3f(0, 20, 0), new Vector3f(4, 40, 0));
        var result = ActorPathGroundProjection.project(source, ActorRouteClip.InterpolationMode.LINEAR, flat(x -> 1));
        assertTrue(result.valid());
        assertFalse(result.truncated());
        assertEquals(1f, result.waypoints().getFirst().y, 1e-3f);
        assertEquals(1f, result.waypoints().getLast().y, 1e-3f);
        assertEquals(4f, result.waypoints().getLast().x, 1e-2f);
    }

    @Test void projectTruncatesAtCliffAndReportsWarning() {
        var source = List.of(new Vector3f(0, 0, 0), new Vector3f(4, 0, 0));
        var result = ActorPathGroundProjection.project(source, ActorRouteClip.InterpolationMode.LINEAR,
                flat(x -> x < 2 ? 0 : Double.NaN));
        assertTrue(result.valid());
        assertTrue(result.truncated());
        assertFalse(result.warning().isEmpty());
        assertTrue(result.waypoints().getLast().x < 2f + 1e-2f);
    }

    @Test void decimateKeepsEndsAndThinsMiddle() {
        var dense = List.of(
                new Vec3d(0, 0, 0), new Vec3d(0.2, 0, 0), new Vec3d(0.4, 0, 0),
                new Vec3d(2, 0, 0), new Vec3d(4, 0, 0));
        var thin = ActorPathGroundProjection.decimate(dense, 0.75, 512);
        assertEquals(0f, thin.getFirst().x, 1e-4f);
        assertEquals(4f, thin.getLast().x, 1e-4f);
        assertTrue(thin.size() < dense.size());
        assertTrue(thin.size() >= 2);
    }

    @Test void projectToGroundCreatesNewLibraryPathWithUndo() {
        ActorRegistryManager.setRegistry(new ActorRegistry());
        try {
            var actor = new Actor("P", ActorType.PLAYER);
            ActorRegistryManager.getInstance().registerActor(actor);
            var model = new TimelineModel(new TimelineViewportState());
            model.setCurrentTime(1);
            var library = new ActorPathLibrary();
            var history = new TimelineCommandHistory();
            TimelineCommandBridge.bind(history);
            var saves = new AtomicInteger();
            var source = new ActorPathDefinition("Fly");
            source.setWaypoints(List.of(new Vector3f(0, 10, 0), new Vector3f(3, 12, 0)));
            source.setInterpolationMode(ActorRouteClip.InterpolationMode.LINEAR);
            library.add(source);
            var result = ActorPathEditing.projectToGround(model, library, source, flat(x -> 0), saves::incrementAndGet);
            assertNotEquals(source.getId(), result.path().getId());
            assertSame(result.path(), library.get(result.path().getId()));
            assertEquals(ActorRouteClip.InterpolationMode.LINEAR, result.path().getInterpolationMode());
            assertEquals(0f, result.path().getWaypoints().getFirst().y, 1e-3f);
            assertTrue(result.path().getName().contains("ground"));
            assertEquals(1, saves.get());
            assertTrue(history.undo());
            assertNull(library.get(result.path().getId()));
            assertSame(source, library.get(source.getId()));
        } finally {
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
        }
    }
}
