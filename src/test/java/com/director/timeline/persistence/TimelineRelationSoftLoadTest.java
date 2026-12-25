package com.director.timeline.persistence;

import com.director.timeline.model.entity.ActorRelationClip;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** N-4 regression: relation float soft-load clamps finite out-of-range values and records warnings. */
class TimelineRelationSoftLoadTest {

    @Test
    void clampsFiniteOutOfRangeValuesAndRecordsWarnings() {
        var clip = new ActorRelationClip("rel", 0f, 5f);
        List<String> warnings = new ArrayList<>();

        TimelineModelPersistence.applyRelationFloat(
                100f, "distance", ActorRelationClip.MIN_DISTANCE, ActorRelationClip.MAX_DISTANCE,
                clip::setDistance, warnings);
        TimelineModelPersistence.applyRelationFloat(
                5000f, "angle", ActorRelationClip.MIN_ANGLE, ActorRelationClip.MAX_ANGLE,
                clip::setAngle, warnings);
        TimelineModelPersistence.applyRelationFloat(
                -5000f, "angularSpeed", ActorRelationClip.MIN_ANGULAR_SPEED, ActorRelationClip.MAX_ANGULAR_SPEED,
                clip::setAngularSpeed, warnings);
        TimelineModelPersistence.applyRelationFloat(
                -99f, "heightOffset", ActorRelationClip.MIN_HEIGHT_OFFSET, ActorRelationClip.MAX_HEIGHT_OFFSET,
                clip::setHeightOffset, warnings);

        assertEquals(ActorRelationClip.MAX_DISTANCE, clip.getDistance());
        assertEquals(ActorRelationClip.MAX_ANGLE, clip.getAngle());
        assertEquals(ActorRelationClip.MIN_ANGULAR_SPEED, clip.getAngularSpeed());
        assertEquals(ActorRelationClip.MIN_HEIGHT_OFFSET, clip.getHeightOffset());
        assertEquals(4, warnings.size());
    }

    @Test
    void ignoresNonFiniteValuesKeepingDefaultsAndRecordsWarnings() {
        var clip = new ActorRelationClip("rel", 0f, 5f);
        float defaultDistance = clip.getDistance();
        float defaultAngle = clip.getAngle();
        List<String> warnings = new ArrayList<>();

        TimelineModelPersistence.applyRelationFloat(
                Float.NaN, "distance", ActorRelationClip.MIN_DISTANCE, ActorRelationClip.MAX_DISTANCE,
                clip::setDistance, warnings);
        TimelineModelPersistence.applyRelationFloat(
                Float.POSITIVE_INFINITY, "angle", ActorRelationClip.MIN_ANGLE, ActorRelationClip.MAX_ANGLE,
                clip::setAngle, warnings);

        assertEquals(defaultDistance, clip.getDistance());
        assertEquals(defaultAngle, clip.getAngle());
        assertEquals(2, warnings.size());
    }

    @Test
    void validInRangeValuesProduceNoWarnings() {
        var clip = new ActorRelationClip("rel", 0f, 5f);
        List<String> warnings = new ArrayList<>();

        TimelineModelPersistence.applyRelationFloat(
                30f, "distance", ActorRelationClip.MIN_DISTANCE, ActorRelationClip.MAX_DISTANCE,
                clip::setDistance, warnings);
        TimelineModelPersistence.applyRelationFloat(
                2000f, "angle", ActorRelationClip.MIN_ANGLE, ActorRelationClip.MAX_ANGLE,
                clip::setAngle, warnings);

        assertEquals(30f, clip.getDistance());
        assertEquals(2000f, clip.getAngle());
        assertTrue(warnings.isEmpty());
    }
}
