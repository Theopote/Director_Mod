package com.director.ui.timeline.render;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TimelineRowLayoutTest {
    @Test void expandedChildrenShiftFollowingTracksWithoutBecomingTracks() {
        var layout = new TimelineRowLayout(30, 2, 20, 0, 7, 0);
        assertEquals(3, layout.trackCount());
        assertEquals(32, layout.trackTop(1));
        assertEquals(204, layout.trackTop(2));
        assertEquals(234, layout.totalHeight());
        assertEquals(1, layout.ownerAt(100));
        assertEquals(-1, layout.headerAt(100));
        assertEquals(2, layout.headerAt(204));
        assertArrayEquals(new int[]{1, 2}, layout.visibleRange(100, 120));
    }

    @Test void collapsedLayoutAndBoundaries() {
        var layout = new TimelineRowLayout(30, 2, 20, 0, 0);
        assertEquals(62, layout.totalHeight());
        assertEquals(-1, layout.headerAt(30));
        assertEquals(1, layout.headerAt(32));
        assertEquals(-1, layout.ownerAt(62));
        assertEquals(-1, layout.ownerAt(Float.NaN));
        assertArrayEquals(new int[]{0, 0}, layout.visibleRange(0, 32));
        assertArrayEquals(new int[]{-1, -1}, layout.visibleRange(62, 10));
        assertEquals(0, new TimelineRowLayout(30, 2, 20).totalHeight());
    }

    @Test void rejectsInvalidDimensions() {
        assertThrows(IllegalArgumentException.class, () -> new TimelineRowLayout(0, 2, 20));
        assertThrows(IllegalArgumentException.class, () -> new TimelineRowLayout(30, -1, 20));
        assertThrows(IllegalArgumentException.class, () -> new TimelineRowLayout(30, 2, 20, -1));
    }
    @Test
    void tallerActorHeaderMovesChildRowsAndFollowingTracks() {
        var layout = new TimelineRowLayout(new float[]{22f, 88f, 22f}, 2f, 16f, 0, 3, 0);
        assertEquals(1, layout.headerAt(111f));
        assertEquals(-1, layout.headerAt(112f));
        assertEquals(1, layout.ownerAt(114f));
        assertEquals(162f, layout.trackTop(2));
        assertEquals(2, layout.headerAt(162f));
    }

    @Test void behaviorSummaryFollowsVisibleSpawnBounds() {
        var spawn = new com.director.timeline.model.entity.EntitySpawnClip("Performance", 2, 6);
        var clippedAtStart = new com.director.timeline.model.entity.EntityLookAtClip("Look", 1, 4);
        var clippedAtEnd = new com.director.timeline.model.entity.EntityStateClip("State", 4, 8);
        var outside = new com.director.timeline.model.entity.ActorPoseClip("Pose", 7, 8);
        assertEquals(new com.director.ui.actor.edit.ActorOwnedIntervalEditing.Range(2, 4),
                TimelineRenderer.visibleActorInterval(spawn, clippedAtStart));
        assertEquals(new com.director.ui.actor.edit.ActorOwnedIntervalEditing.Range(4, 6),
                TimelineRenderer.visibleActorInterval(spawn, clippedAtEnd));
        assertNull(TimelineRenderer.visibleActorInterval(spawn, outside));
    }

    @Test void hiddenCollapsedGroupTracksConsumeZeroHeightAndAreSkippedByHitTests() {
        // Track 0 = collapsed group anchor (30px), Track 1 & 2 = hidden members (0px), Track 3 = next visible track (30px)
        var layout = new TimelineRowLayout(new float[]{30f, 0f, 0f, 30f}, 2f, 20f, 0, 5, 3, 0);
        assertEquals(4, layout.trackCount());
        assertFalse(layout.isHidden(0));
        assertTrue(layout.isHidden(1));
        assertTrue(layout.isHidden(2));
        assertFalse(layout.isHidden(3));
        assertEquals(0f, layout.trackTop(0));
        assertEquals(32f, layout.trackTop(1));
        assertEquals(32f, layout.trackTop(2));
        assertEquals(32f, layout.trackTop(3));
        assertEquals(62f, layout.totalHeight());
        assertEquals(0, layout.ownerAt(0f));
        assertEquals(0, layout.headerAt(29f));
        assertEquals(-1, layout.headerAt(30f)); // in gap
        // At y=32f, hidden tracks 1 & 2 must be skipped and resolve directly to track 3
        assertEquals(3, layout.ownerAt(32f));
        assertEquals(3, layout.headerAt(32f));
        assertArrayEquals(new int[]{0, 3}, layout.visibleRange(0f, 62f));
        assertArrayEquals(new int[]{3, 3}, layout.visibleRange(32f, 30f));
    }
}
