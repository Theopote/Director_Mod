package com.director.timeline.model.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** B-01: relation setters reject non-finite / out-of-range values without mutating. */
class ActorRelationClipValidationTest {

    @Test
    void distanceRejectsNaNAndKeepsPrevious() {
        var clip = new ActorRelationClip("rel", 0, 5);
        clip.setDistance(2f);
        assertThrows(IllegalArgumentException.class, () -> clip.setDistance(Float.NaN));
        assertEquals(2f, clip.getDistance());
    }

    @Test
    void angleRejectsInfinityAndKeepsPrevious() {
        var clip = new ActorRelationClip("rel", 0, 5);
        clip.setAngle(10f);
        assertThrows(IllegalArgumentException.class, () -> clip.setAngle(Float.POSITIVE_INFINITY));
        assertEquals(10f, clip.getAngle());
    }

    @Test
    void heightOffsetRejectsNaNAndKeepsPrevious() {
        var clip = new ActorRelationClip("rel", 0, 5);
        clip.setHeightOffset(1f);
        assertThrows(IllegalArgumentException.class, () -> clip.setHeightOffset(Float.NaN));
        assertEquals(1f, clip.getHeightOffset());
    }

    @Test
    void distanceRejectsOutOfRange() {
        var clip = new ActorRelationClip("rel", 0, 5);
        float before = clip.getDistance();
        assertThrows(IllegalArgumentException.class, () -> clip.setDistance(0f));
        assertThrows(IllegalArgumentException.class, () -> clip.setDistance(100f));
        assertEquals(before, clip.getDistance());
    }
}
