package com.director.actor.path;

import com.director.actor.ActorGroup;
import com.director.actor.ActorRef;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.model.entity.ActorTrack;
import com.director.ui.actor.group.ActorGroupTimelineCommandService;
import com.director.timeline.model.TimelineViewportState;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.junit.jupiter.api.Test;

import java.util.OptionalDouble;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ActorSurfaceFollowEvaluatorTest {

    @Test
    void flatSurfaceReturnsExactGroundAndIsDeterministic() {
        ActorSurfaceFollowEvaluator.SurfaceQuery flat = (x, z, refY, up, down) -> OptionalDouble.of(64.0);
        double y1 = ActorSurfaceFollowEvaluator.evaluateSurfaceY(10.3, -5.7, 66.0, flat);
        double y2 = ActorSurfaceFollowEvaluator.evaluateSurfaceY(10.3, -5.7, 66.0, flat);
        assertEquals(64.0, y1, 1e-6);
        assertEquals(y1, y2, 1e-9);
    }

    @Test
    void stepUpBlendsSmoothlyAtBoundaryWithoutState() {
        // Step up from y=64 (x < 5) to y=65 (x >= 5)
        ActorSurfaceFollowEvaluator.SurfaceQuery step = (x, z, refY, up, down) ->
                OptionalDouble.of(x >= 5.0 ? 65.0 : 64.0);
        // Right before step (x=4.9): center=64, +X foot (5.15)=65, other 3 feet=64 -> 64 + 0.125 = 64.125
        double before = ActorSurfaceFollowEvaluator.evaluateSurfaceY(4.9, 0.0, 64.0, step);
        assertEquals(64.125, before, 1e-6);
        // Right after step (x=5.1): center=65, -X foot (4.85)=64, other 3 feet=65 -> 65 - 0.125 = 64.875
        double after = ActorSurfaceFollowEvaluator.evaluateSurfaceY(5.1, 0.0, 64.5, step);
        assertEquals(64.875, after, 1e-6);
    }

    @Test
    void cliffEdgeDoesNotPullActorDownOffLedge() {
        // Ledge at y=70 (x <= 10), cliff drop to y=60 (x > 10)
        ActorSurfaceFollowEvaluator.SurfaceQuery cliff = (x, z, refY, up, down) ->
                OptionalDouble.of(x > 10.0 ? 60.0 : 70.0);
        double nearEdge = ActorSurfaceFollowEvaluator.evaluateSurfaceY(9.9, 0.0, 70.0, cliff);
        assertEquals(70.0, nearEdge, 1e-6, "Cliff drop > 1.25 blocks must be excluded from perimeter blend");
    }

    @Test
    void missingSurfaceFallsBackToReferenceY() {
        ActorSurfaceFollowEvaluator.SurfaceQuery voidQuery = (x, z, refY, up, down) -> OptionalDouble.empty();
        assertEquals(80.5, ActorSurfaceFollowEvaluator.evaluateSurfaceY(0, 0, 80.5, voidQuery), 1e-6);
    }

    @Test
    void routeJumpArcPreservesPeakOverTerrain() {
        var route = new ActorRouteClip("Run", 2.0f, 8.0f);
        route.setJumpStart(1.0f);
        route.setJumpDuration(0.8f);
        route.setJumpHeight(1.2f);
        assertEquals(0.0, ActorSurfaceFollowEvaluator.sampleRouteJumpOffset(route, 2.5f), 1e-6);
        // Midpoint of jump is at t = 2.0 + 1.0 + 0.4 = 3.4s -> peak = 1.2
        assertEquals(1.2, ActorSurfaceFollowEvaluator.sampleRouteJumpOffset(route, 3.4f), 1e-5);
        assertEquals(0.0, ActorSurfaceFollowEvaluator.sampleRouteJumpOffset(route, 4.0f), 1e-6);
    }

    @Test
    void setGroupSurfaceFollowTogglesAllMembersWithSingleUndo() {
        var model = new TimelineModel(new TimelineViewportState());
        var history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);

        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        var group = new ActorGroup("Hikers");
        group.addActor(a);
        group.addActor(b);

        var tA = new TimelineTrack("A", TrackType.ACTOR);
        var pA = new ActorTrack("A");
        pA.setActorRef(new ActorRef(a));
        tA.setActorTrackPayload(pA);

        var tB = new TimelineTrack("B", TrackType.ACTOR);
        var pB = new ActorTrack("B");
        pB.setActorRef(new ActorRef(b));
        tB.setActorTrackPayload(pB);

        model.addTrack(tA);
        model.addTrack(tB);

        var svc = ActorGroupTimelineCommandService.getInstance();
        assertEquals(2, svc.setGroupSurfaceFollow(model, group, true));
        assertTrue(pA.isSurfaceFollow() && pB.isSurfaceFollow());

        assertTrue(history.undo());
        assertFalse(pA.isSurfaceFollow() || pB.isSurfaceFollow());

        assertTrue(history.redo());
        assertTrue(pA.isSurfaceFollow() && pB.isSurfaceFollow());
    }

    @Test
    void twoStageFallbackPreservesIndoorFloorWhileRescuingBuriedOrHighFloatingActors() {
        // Indoor room: floor at Y=64, roof at Y=70
        ActorSurfaceFollowEvaluator.SurfaceQuery indoor = (x, z, refY, up, down) -> {
            double best = Double.NaN, bestDist = Double.POSITIVE_INFINITY;
            for (double y : new double[]{64.0, 70.0}) {
                if (y <= refY + up && y >= refY - down && Math.abs(y - refY) < bestDist) {
                    bestDist = Math.abs(y - refY);
                    best = y;
                }
            }
            return Double.isFinite(best) ? OptionalDouble.of(best) : OptionalDouble.empty();
        };
        assertEquals(64.0, ActorSurfaceFollowEvaluator.findSurfaceWithFallback(
                0, 0, 64.0, 2.5, 8.0, indoor).orElseThrow(), 1e-6);

        // Tall hill at Y=72 only (actor buried at refY=64 -> > 2.5 blocks below surface): Stage 2 rescues to Y=72
        ActorSurfaceFollowEvaluator.SurfaceQuery hillOnly = (x, z, refY, up, down) ->
                (72.0 <= refY + up && 72.0 >= refY - down) ? OptionalDouble.of(72.0) : OptionalDouble.empty();
        assertEquals(72.0, ActorSurfaceFollowEvaluator.findSurfaceWithFallback(
                0, 0, 64.0, 2.5, 8.0, hillOnly).orElseThrow(), 1e-6);

        // Deep valley ground at Y=48 (actor floating at refY=64 -> > 8 blocks above ground): Stage 2 rescues to Y=48
        ActorSurfaceFollowEvaluator.SurfaceQuery valleyOnly = (x, z, refY, up, down) ->
                (48.0 <= refY + up && 48.0 >= refY - down) ? OptionalDouble.of(48.0) : OptionalDouble.empty();
        assertEquals(48.0, ActorSurfaceFollowEvaluator.findSurfaceWithFallback(
                0, 0, 64.0, 2.5, 8.0, valleyOnly).orElseThrow(), 1e-6);
    }

    @Test
    void groupPivotUses3DTorsoCentroidInsteadOfLowestOutlierY() {
        var positions = java.util.List.of(
                new net.minecraft.util.math.Vec3d(0, 70, 0),
                new net.minecraft.util.math.Vec3d(4, 70, 0),
                new net.minecraft.util.math.Vec3d(0, 70, 4),
                new net.minecraft.util.math.Vec3d(4, 50, 4) // single outlier in a pit
        );
        var pivot = com.director.ui.actor.group.ActorGroupGizmoController.computeGroupPivot(positions);
        assertEquals(2.0, pivot.x, 1e-6);
        assertEquals(2.0, pivot.z, 1e-6);
        // Mean Y = (70+70+70+50)/4 = 65.0, torso center = 65.9 (NOT minY = 50.0!)
        assertEquals(65.9, pivot.y, 1e-6);
    }
}
