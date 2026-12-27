package com.director.ui.actor.placement;

import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ActorWorldDragPlacerTest {

    @AfterEach
    void tearDown() {
        ActorWorldDragPlacer.getInstance().cancel();
    }

    @Test
    void singleActorDropsAtExactAnchorAndMultipleActorsFormCenteredGrid() {
        Vec3d anchor = new Vec3d(10.0, 64.0, -5.0);
        List<Vec3d> single = ActorWorldDragPlacer.computeDropPositions(anchor, 0f, 1, 2.0);
        assertEquals(1, single.size());
        assertEquals(anchor, single.getFirst());

        List<Vec3d> four = ActorWorldDragPlacer.computeDropPositions(anchor, 0f, 4, 2.0);
        assertEquals(4, four.size());
        // Centroid of the 4 drop points equals anchor
        double avgX = four.stream().mapToDouble(p -> p.x).average().orElseThrow();
        double avgZ = four.stream().mapToDouble(p -> p.z).average().orElseThrow();
        assertEquals(anchor.x, avgX, 1e-6);
        assertEquals(anchor.z, avgZ, 1e-6);
        // Adjacent spacing equals 2.0
        assertEquals(2.0, four.get(0).distanceTo(four.get(1)), 1e-6);
    }

    @Test
    void dragSessionTracksCountAndCancelsCleanly() {
        var placer = ActorWorldDragPlacer.getInstance();
        assertFalse(placer.isDragging());
        placer.beginDrag(List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()));
        assertTrue(placer.isDragging());
        assertEquals(3, placer.draggedCount());
        placer.cancel();
        assertFalse(placer.isDragging());
        assertEquals(0, placer.draggedCount());
    }
}
