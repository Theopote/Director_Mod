package com.director.ui.actor.path;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibrary;
import com.director.actor.path.GroundRoute;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.DoubleUnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.8-E.1 — feature-preserving ground projection. */
class Phase28E1GroundProjectionConsistencyTest {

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

    @Test void t13KeepsStartAndEnd() {
        var dense = stairSamples();
        var thin = ActorPathGroundProjection.decimate(dense, 0.75, 512);
        assertEquals(dense.getFirst().x, thin.getFirst().x, 1e-3);
        assertEquals(dense.getLast().x, thin.getLast().x, 1e-3);
        assertEquals(dense.getFirst().y, thin.getFirst().y, 1e-3);
        assertEquals(dense.getLast().y, thin.getLast().y, 1e-3);
    }

    @Test void t14PreservesHeightDiscontinuities() {
        var dense = stairSamples();
        var thin = ActorPathGroundProjection.decimate(dense, 2.0, 512);
        // With large spacing, distance-only thinning would skip steps; height keep must retain them.
        long distinctHeights = thin.stream().map(p -> Math.round(p.y * 2) / 2.0).distinct().count();
        assertTrue(distinctHeights >= 3, "expected stair heights retained, got " + thin);
        assertTrue(thin.size() < dense.size());
    }

    @Test void t15PreservesPlanTurns() {
        var dense = List.of(
                new Vec3d(0, 0, 0), new Vec3d(2, 0, 0), new Vec3d(2.1, 0, 0),
                new Vec3d(2.2, 0, 0), new Vec3d(2.2, 0, 2), new Vec3d(2.2, 0, 4));
        var thin = ActorPathGroundProjection.decimate(dense, 3.0, 512);
        assertTrue(thin.stream().anyMatch(p -> Math.abs(p.x - 2.2f) < 0.15f && Math.abs(p.z) < 0.15f)
                        || thin.stream().anyMatch(p -> Math.abs(p.x - 2f) < 0.2f && Math.abs(p.z) < 0.2f),
                "corner near (2,0,0) should remain: " + thin);
    }

    @Test void t16BudgetLimitDoesNotInventLongTerrainSkipWithoutFlag() {
        var dense = stairSamples();
        // Too few slots for all stair height keys → refuse rather than chord through terrain.
        var detailed = ActorPathGroundProjection.decimateDetailed(dense, 0.5, 4);
        assertTrue(detailed.refused(), "must refuse when necessary height keys exceed budget");
        assertTrue(detailed.points().isEmpty());
        assertFalse(detailed.refusalReason().isEmpty());
        // Adequate budget keeps geometry without multi-riser chords.
        var ok = ActorPathGroundProjection.decimateDetailed(dense, 0.5, 64);
        assertFalse(ok.refused());
        assertTrue(ok.points().size() >= 2);
        for (int i = 1; i < ok.points().size(); i++) {
            float dy = Math.abs(ok.points().get(i).y - ok.points().get(i - 1).y);
            assertTrue(dy < 1.5f + 1e-3f, "illegal stair skip in " + ok.points());
        }
    }

    @Test void t17FailedProjectionCreatesNoLibraryEntry() {
        ActorRegistryManager.setRegistry(new ActorRegistry());
        try {
            ActorRegistryManager.getInstance().registerActor(new Actor("P", ActorType.PLAYER));
            var model = new TimelineModel(new TimelineViewportState());
            var library = new ActorPathLibrary();
            TimelineCommandBridge.bind(new TimelineCommandHistory());
            var source = new ActorPathDefinition("Fly");
            source.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(3, 0, 0)));
            library.add(source);
            int before = library.getAll().size();
            assertThrows(IllegalArgumentException.class, () ->
                    ActorPathEditing.projectToGround(model, library, source,
                            flat(x -> Double.NaN), () -> {}));
            assertEquals(before, library.getAll().size());
            assertSame(source, library.get(source.getId()));
        } finally {
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
        }
    }

    @Test void t18ProjectionLeavesOriginalUnchanged() {
        ActorRegistryManager.setRegistry(new ActorRegistry());
        try {
            ActorRegistryManager.getInstance().registerActor(new Actor("P", ActorType.PLAYER));
            var model = new TimelineModel(new TimelineViewportState());
            var library = new ActorPathLibrary();
            TimelineCommandBridge.bind(new TimelineCommandHistory());
            var source = new ActorPathDefinition("Air");
            var original = List.of(new Vector3f(0, 8, 0), new Vector3f(4, 9, 0));
            source.setWaypoints(original);
            source.setInterpolationMode(ActorRouteClip.InterpolationMode.LINEAR);
            library.add(source);
            var result = ActorPathEditing.projectToGround(model, library, source, flat(x -> 0), new AtomicInteger()::incrementAndGet);
            assertNotEquals(source.getId(), result.path().getId());
            assertEquals(8f, source.getWaypoints().getFirst().y, 1e-4f);
            assertEquals(9f, source.getWaypoints().getLast().y, 1e-4f);
            assertEquals(0f, result.path().getWaypoints().getFirst().y, 1e-3f);
        } finally {
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
        }
    }

    private static List<Vec3d> stairSamples() {
        List<Vec3d> dense = new ArrayList<>();
        for (int step = 0; step < 4; step++) {
            double y = step;
            for (int i = 0; i < 5; i++) {
                dense.add(new Vec3d(step * 2 + i * 0.2, y, 0));
            }
        }
        return dense;
    }
}
