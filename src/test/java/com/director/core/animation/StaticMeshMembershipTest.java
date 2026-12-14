package com.director.core.animation;

import com.director.core.container.visibility.BlockVisualStateManager.RenderEntry;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class StaticMeshMembershipTest {
    @Test void sectionLocalVerticesMatchWorldSpacePositionsAndCameraChangesOnlyTheTransform() {
        var origin = new BlockPos(-320, 64, 1024);
        var local = new org.joml.Vector3f(3.25f, 4.5f, 7.75f);
        var view = new org.joml.Matrix4f().rotateY(0.3f);
        for (float cameraX : new float[] {0, -300, 1000}) {
            var world = new org.joml.Matrix4f().rotateX(0.2f).translate(-cameraX, -75, -1010);
            var expected = new org.joml.Vector3f(local).add(origin.getX(), origin.getY(), origin.getZ());
            world.transformPosition(expected); view.transformPosition(expected);
            var actual = StaticSectionMeshRenderer.sectionTransform(view, world, origin)
                    .transformPosition(new org.joml.Vector3f(local));
            assertEquals(expected.x, actual.x, 0.001f);
            assertEquals(expected.y, actual.y, 0.001f);
            assertEquals(expected.z, actual.z, 0.001f);
        }
    }

    private RenderEntry entry(int x) { return new RenderEntry(new BlockPos(x, 0, 0), null, null, null, null, null); }

    @Test void newFrameObjectsAndIterationOrderDoNotInvalidateUnchangedGeometry() {
        var membership = new StaticMeshMembership(Map.of(0L, List.of(entry(0), entry(1))));
        assertTrue(membership.matches(Map.of(0L, List.of(entry(1), entry(0)))));
    }

    @Test void equalCountsCannotHidePositionReplacementOrSectionChanges() {
        var membership = new StaticMeshMembership(Map.of(0L, List.of(entry(0), entry(1))));
        assertFalse(membership.matches(Map.of(0L, List.of(entry(0), entry(2)))));
        assertFalse(membership.matches(Map.of(1L, List.of(entry(0), entry(1)))));
        assertFalse(membership.matches(Map.of(0L, List.of(entry(0)))));
        assertFalse(membership.matches(Map.of()));
    }

    @Test void movingAcrossSectionsInvalidatesBothEndpointsButNotDistantMeshes() {
        var membership = new StaticMeshMembership(Map.of());
        var old = Map.of(new BlockPos(2, 2, 2), 1, new BlockPos(100, 2, 2), 1);
        var next = Map.of(new BlockPos(18, 2, 2), 1, new BlockPos(100, 2, 2), 1);
        long east = net.minecraft.util.math.ChunkSectionPos.asLong(1, 0, 0);
        assertEquals(Set.of(0L, east), membership.update(Map.of(), old, next));
        assertTrue(membership.update(Map.of(), next, next).isEmpty());
    }

    @Test void stateOnlyChangesAtNegativeCornerInvalidateAllEightAoNeighbors() {
        var membership = new StaticMeshMembership(Map.of());
        var pos = new BlockPos(-1, -1, -1);
        var expected = new HashSet<Long>();
        for (int x = -1; x <= 0; x++) for (int y = -1; y <= 0; y++) for (int z = -1; z <= 0; z++)
            expected.add(net.minecraft.util.math.ChunkSectionPos.asLong(x, y, z));
        assertEquals(expected, membership.update(Map.of(), Map.of(pos, 1), Map.of(pos, 2)));
        assertEquals(expected, membership.update(Map.of(), Map.of(pos, 2), Map.of()));
        assertEquals(expected, membership.update(Map.of(), Map.of(), Map.of(pos, 1)));
    }

    @Test void eligibilityChangesOnlyExpireLocalGeometryAndUpdateMembership() {
        var initial = Map.of(0L, List.of(entry(0), entry(1)));
        var membership = new StaticMeshMembership(initial);
        var reduced = Map.of(0L, List.of(entry(1)));
        assertEquals(Set.of(0L), membership.update(reduced, Map.of(), Map.of()));
        assertTrue(membership.matches(reduced));
        assertTrue(membership.update(reduced, Map.of(), Map.of()).isEmpty());
        assertEquals(Set.of(0L), membership.update(Map.of(), Map.of(), Map.of()));
        assertTrue(membership.matches(Map.of()));
        assertEquals(Set.of(0L), membership.update(initial, Map.of(), Map.of()));
    }

    @Test void sharedSectionCombinesOnlyDrawnClipsWithoutMutatingMembership() {
        var handled = new StaticMeshMembership.Handled();
        var groups = new StaticMeshMembership.Groups();
        groups.addEntry(entry(-1));
        groups.addEntry(entry(15));
        var first = new StaticMeshMembership(groups);
        long section = net.minecraft.util.math.ChunkSectionPos.asLong(-1, 0, 0);
        handled.include(first, section);
        assertTrue(handled.contains(entry(-1).pos()));
        assertFalse(handled.contains(entry(15).pos()));
        for (int x : new int[]{-16, -8}) {
            var extra = new StaticMeshMembership.Groups();
            extra.addEntry(entry(x));
            handled.include(new StaticMeshMembership(extra), section);
        }
        for (int x : new int[]{-1, -16, -8}) assertTrue(handled.contains(entry(x).pos()));
        assertFalse(handled.contains(new BlockPos(-1, 1, 0)));
        assertFalse(handled.contains(new BlockPos(-1, 0, 1)));
        assertFalse(handled.contains(entry(-2).pos()));
        assertFalse(handled.contains(entry(15).pos()));
        assertTrue(first.matches(groups));
        var next = new StaticMeshMembership.Handled();
        next.include(first, section);
        assertFalse(next.contains(entry(-16).pos()));
    }
}
