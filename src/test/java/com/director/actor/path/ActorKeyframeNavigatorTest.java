package com.director.actor.path;

import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityClipKeyframe;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for bounded 3D A* actor keyframe navigation (detouring walls, climbing sheer walls as fallback),
 * segment-level GROUND_FOLLOW/NAVIGATE sampling, and deterministic rewind parity.
 */
class ActorKeyframeNavigatorTest {

    private static final class MapGrid implements ActorKeyframeNavigator.TerrainGrid {
        private final Set<Long> solid = new HashSet<>();

        void fillFloor(int minX, int maxX, int minZ, int maxZ, int y) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    setSolid(x, y, z);
                }
            }
        }

        void setSolid(int x, int y, int z) {
            solid.add(net.minecraft.util.math.BlockPos.asLong(x, y, z));
        }

        @Override
        public boolean isSolid(int x, int y, int z) {
            return solid.contains(net.minecraft.util.math.BlockPos.asLong(x, y, z));
        }
    }

    @Test
    void detoursAroundTallWallWithoutClimbingWhenGroundRouteExists() {
        MapGrid grid = new MapGrid();
        grid.fillFloor(-10, 10, -10, 10, 63);
        // 3-block tall wall at x=0 from z=-3..3 (open gap at z=4)
        for (int z = -3; z <= 3; z++) {
            for (int y = 64; y <= 66; y++) {
                grid.setSolid(0, y, z);
            }
        }

        var res = ActorKeyframeNavigator.solve(
                new Vector3f(-3.5f, 64f, 0.5f),
                new Vector3f(3.5f, 64f, 0.5f),
                grid);

        assertTrue(res.found(), "Should find detour around wall");
        assertFalse(res.usedClimb(), "Should prefer ground detour over climbing the 3-block wall");
        assertTrue(res.waypoints().size() >= 3, "Detour must include corner waypoints");
        // Verify no waypoint passes through the wall at x=0, z in [-3..3]
        for (Vector3f wp : res.waypoints()) {
            int bx = (int) Math.floor(wp.x);
            int bz = (int) Math.floor(wp.z);
            assertFalse(bx == 0 && bz >= -3 && bz <= 3, "Waypoint must not pass through solid wall: " + wp);
        }
    }

    @Test
    void climbsSheerWallFallbackWhenNoWalkableGroundPathExists() {
        MapGrid grid = new MapGrid();
        grid.fillFloor(-5, 5, -5, 5, 63);
        // Solid 4-block tall platform at x in [1..4], z in [-2..2], y in [64..67] (top surface at y=68)
        for (int x = 1; x <= 4; x++) {
            for (int z = -2; z <= 2; z++) {
                for (int y = 64; y <= 67; y++) {
                    grid.setSolid(x, y, z);
                }
            }
        }

        var res = ActorKeyframeNavigator.solve(
                new Vector3f(-1.5f, 64f, 0.5f),
                new Vector3f(2.5f, 68f, 0.5f),
                grid);

        assertTrue(res.found(), "Should climb sheer wall when no stairs exist");
        assertTrue(res.usedClimb(), "Must flag usedClimb=true when climbing a sheer wall");
        assertEquals(64f, res.waypoints().getFirst().y, 1e-4f);
        assertEquals(68f, res.waypoints().getLast().y, 1e-4f);
    }

    @Test
    void unreachableFloatingIslandTerminatesCleanly() {
        MapGrid grid = new MapGrid();
        grid.fillFloor(-3, 3, -3, 3, 63);
        grid.fillFloor(10, 12, -1, 1, 80); // disconnected floating island

        var res = ActorKeyframeNavigator.solve(
                new Vector3f(0.5f, 64f, 0.5f),
                new Vector3f(11.5f, 81f, 0.5f),
                grid, 14, 20, 4000);

        assertFalse(res.found(), "Disconnected floating island must not be reachable");
        assertTrue(res.waypoints().isEmpty());
    }

    @Test
    void samplerHonorsSegmentGroundFollowAndBakedNavigateDeterministically() {
        ActorTrack track = new ActorTrack("Hero");
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", 0f, 10f);
        spawn.setPosition(0f, 64f, 0f);

        EntityClipKeyframe k0 = new EntityClipKeyframe(0f, TimelineInterpolation.LINEAR);
        k0.setPosition(0f, 64f, 0f);
        k0.setSegmentMotionMode(EntityClipKeyframe.SegmentMotionMode.GROUND_FOLLOW);

        EntityClipKeyframe k1 = new EntityClipKeyframe(4f, TimelineInterpolation.LINEAR);
        k1.setPosition(4f, 64f, 0f);
        k1.setSegmentMotionMode(EntityClipKeyframe.SegmentMotionMode.NAVIGATE);
        k1.setNavigatedPath(java.util.List.of(
                new Vector3f(4f, 64f, 0f),
                new Vector3f(4f, 64f, 4f),
                new Vector3f(4f, 68f, 4f),
                new Vector3f(8f, 68f, 4f)), true);

        EntityClipKeyframe k2 = new EntityClipKeyframe(10f, TimelineInterpolation.LINEAR);
        k2.setPosition(8f, 68f, 4f);

        spawn.addKeyframe(k0);
        spawn.addKeyframe(k1);
        spawn.addKeyframe(k2);
        track.addClip(spawn);

        EntityClipSampler sampler = new EntityClipSampler(track);

        // Segment 1 (GROUND_FOLLOW): flags segmentGroundFollow=true
        EntitySample sGround = sampler.sampleSnapshot(2.0f);
        assertTrue(sGround.segmentGroundFollow);
        assertFalse(sGround.segmentClimbing);
        assertEquals(2.0f, sGround.position.x, 1e-4f);

        // Segment 2 (NAVIGATE with vertical climb in middle third: total len = 4 + 4 + 4 = 12, mid at t=0.5 -> (4, 66, 4))
        EntitySample sClimb = sampler.sampleSnapshot(7.0f);
        assertFalse(sClimb.segmentGroundFollow);
        assertTrue(sClimb.segmentClimbing, "Middle vertical segment must flag segmentClimbing=true");
        assertEquals(4.0f, sClimb.position.x, 1e-3f);
        assertEquals(66.0f, sClimb.position.y, 1e-3f);
        assertEquals(4.0f, sClimb.position.z, 1e-3f);
        assertTrue(sClimb.speed > 1.5f, "Navigated segment must compute polyline walk speed");

        // Rewind determinism: sampling t=7.0 again after seeking away yields bit-identical position
        sampler.sampleSnapshot(1.0f);
        EntitySample sClimbAgain = sampler.sampleSnapshot(7.0f);
        assertEquals(sClimb.position, sClimbAgain.position);

        // Snapshot & copy parity
        EntityClipKeyframe k1Snap = k1.snapshot();
        assertTrue(k1.hasSameStateAs(k1Snap));
        EntityClipKeyframe k1Copy = k1.copy();
        assertEquals(EntityClipKeyframe.SegmentMotionMode.NAVIGATE, k1Copy.getSegmentMotionMode());
        assertTrue(k1Copy.isNavigatedHasClimb());
        assertEquals(4, k1Copy.getNavigatedWaypoints().size());
    }
}
