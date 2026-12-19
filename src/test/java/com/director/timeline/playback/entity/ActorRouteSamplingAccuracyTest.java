package com.director.timeline.playback.entity;

import com.director.timeline.model.entity.ActorRouteClip;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-026-05 / DIR-026-R01…R04: route geometry must keep every control point and
 * compare against an independent dense reference that includes segment endpoints.
 */
class ActorRouteSamplingAccuracyTest {

    private static final float EPS = 1e-4f;

    @Test
    void shortGentleSegmentKeepsLegacyDensityFloor() {
        assertEquals(12, ActorRouteSampler.samplesForSegment(2f, 0.01f));
        assertEquals(12, ActorRouteSampler.samplesForSegment(0.1f, 0f));
    }

    @Test
    void longOrBentSegmentDensifiesWithCap() {
        assertTrue(ActorRouteSampler.samplesForSegment(80f, 0f) > 12);
        assertEquals(48, ActorRouteSampler.samplesForSegment(400f, 50f));
    }

    @Test
    void smoothThreePointPathPassesThroughMiddleControlPoint() {
        List<Vector3f> waypoints = List.of(
                new Vector3f(0, 0, 0),
                new Vector3f(10, 0, 0),
                new Vector3f(10, 0, 10));
        assertCurveContainsControlPoints(waypoints, ActorRouteClip.InterpolationMode.SMOOTH);
    }

    @Test
    void catmullRomThreePointPathPassesThroughMiddleControlPoint() {
        List<Vector3f> waypoints = List.of(
                new Vector3f(0, 0, 0),
                new Vector3f(10, 0, 0),
                new Vector3f(10, 0, 10));
        assertCurveContainsControlPoints(waypoints, ActorRouteClip.InterpolationMode.CATMULL_ROM);
    }

    @Test
    void multiControlPointOrderIsPreserved() {
        List<Vector3f> waypoints = List.of(
                new Vector3f(0, 0, 0),
                new Vector3f(5, 0, 0),
                new Vector3f(5, 0, 5),
                new Vector3f(0, 0, 5),
                new Vector3f(0, 2, 0));
        for (var mode : List.of(
                ActorRouteClip.InterpolationMode.LINEAR,
                ActorRouteClip.InterpolationMode.SMOOTH,
                ActorRouteClip.InterpolationMode.CATMULL_ROM)) {
            assertCurveContainsControlPointsInOrder(waypoints, mode);
        }
    }

    @Test
    void smoothRightAngleArcLengthEqualsSegmentSum() {
        List<Vector3f> waypoints = List.of(
                new Vector3f(0, 0, 0),
                new Vector3f(10, 0, 0),
                new Vector3f(10, 0, 10));
        float expected = 20f;
        float actual = ActorRouteSampler.computeCurveLength(waypoints, ActorRouteClip.InterpolationMode.SMOOTH);
        assertEquals(expected, actual, 1e-3f);
    }

    @Test
    void controlPointsRemainAtDifferentDensities() {
        List<Vector3f> waypoints = List.of(
                new Vector3f(0, 0, 0),
                new Vector3f(40, 0, 0),
                new Vector3f(40, 0, 40));
        assertCurveContainsControlPoints(waypoints, ActorRouteClip.InterpolationMode.SMOOTH);
        assertCurveContainsControlPoints(waypoints, ActorRouteClip.InterpolationMode.CATMULL_ROM);
    }

    @Test
    void catmullRomArcLengthMatchesIndependentDenseReference() {
        List<Vector3f> waypoints = List.of(
                new Vector3f(0, 0, 0),
                new Vector3f(40, 0, 0),
                new Vector3f(40, 0, 40),
                new Vector3f(0, 20, 40),
                new Vector3f(0, 20, 0));

        float adaptive = ActorRouteSampler.computeCurveLength(waypoints, ActorRouteClip.InterpolationMode.CATMULL_ROM);
        float dense = independentDenseCatmullLength(waypoints, 64);
        float relativeError = Math.abs(adaptive - dense) / Math.max(1e-3f, dense);
        assertTrue(relativeError < 0.02f,
                "adaptive arc length error too high: " + relativeError
                        + " adaptive=" + adaptive + " dense=" + dense);
    }

    @Test
    void repeatedControlPointsDoNotExplode() {
        List<Vector3f> waypoints = List.of(
                new Vector3f(0, 0, 0),
                new Vector3f(0, 0, 0),
                new Vector3f(5, 0, 0));
        float len = ActorRouteSampler.computeCurveLength(waypoints, ActorRouteClip.InterpolationMode.CATMULL_ROM);
        assertTrue(Float.isFinite(len));
        assertTrue(len >= 0f);
        var sample = ActorRouteSampler.sampleAtDistance(waypoints, 1f, ActorRouteClip.InterpolationMode.CATMULL_ROM);
        assertTrue(Float.isFinite(sample.position().x));
        assertTrue(Float.isFinite(sample.direction().x));
    }

    @Test
    void verticalPathKeepsEndpoints() {
        List<Vector3f> waypoints = List.of(
                new Vector3f(0, 0, 0),
                new Vector3f(0, 20, 0),
                new Vector3f(0, 40, 0));
        assertCurveContainsControlPoints(waypoints, ActorRouteClip.InterpolationMode.SMOOTH);
        assertCurveContainsControlPoints(waypoints, ActorRouteClip.InterpolationMode.CATMULL_ROM);
    }

    @Test
    void distanceSamplingIsDeterministicAndClampsPastEnd() {
        List<Vector3f> waypoints = List.of(
                new Vector3f(0, 0, 0),
                new Vector3f(10, 0, 0),
                new Vector3f(10, 0, 10));
        float total = ActorRouteSampler.computeCurveLength(waypoints, ActorRouteClip.InterpolationMode.SMOOTH);
        var a = ActorRouteSampler.sampleAtDistance(waypoints, total * 0.5f, ActorRouteClip.InterpolationMode.SMOOTH);
        var b = ActorRouteSampler.sampleAtDistance(waypoints, total * 0.5f, ActorRouteClip.InterpolationMode.SMOOTH);
        assertEquals(a.position().x, b.position().x, EPS);
        assertEquals(a.position().y, b.position().y, EPS);
        assertEquals(a.position().z, b.position().z, EPS);
        assertEquals(a.direction().x, b.direction().x, EPS);
        assertEquals(a.direction().y, b.direction().y, EPS);
        assertEquals(a.direction().z, b.direction().z, EPS);

        var past = ActorRouteSampler.sampleAtDistance(waypoints, total + 100f, ActorRouteClip.InterpolationMode.SMOOTH);
        assertEquals(10f, past.position().x, EPS);
        assertEquals(10f, past.position().z, EPS);
    }

    @Test
    void arcDistanceParameterIsMonotoneAlongPolyline() {
        List<Vector3f> waypoints = List.of(
                new Vector3f(0, 0, 0),
                new Vector3f(10, 0, 0),
                new Vector3f(10, 0, 10),
                new Vector3f(0, 0, 10));
        float total = ActorRouteSampler.computeCurveLength(waypoints, ActorRouteClip.InterpolationMode.LINEAR);
        float prevD = -1f;
        float prevAlong = -1f;
        for (int i = 0; i <= 40; i++) {
            float d = total * (i / 40f);
            assertTrue(d >= prevD);
            prevD = d;
            var s = ActorRouteSampler.sampleAtDistance(waypoints, d, ActorRouteClip.InterpolationMode.LINEAR);
            // For this axis-aligned square, arc distance from origin equals path parameter d.
            float along = approximateSquareAlong(s.position().x, s.position().z);
            assertTrue(along + 1e-3f >= prevAlong, "arc parameter must not go backwards");
            prevAlong = along;
            assertEquals(d, along, 0.15f);
            var again = ActorRouteSampler.sampleAtDistance(waypoints, d, ActorRouteClip.InterpolationMode.LINEAR);
            assertEquals(s.position().x, again.position().x, EPS);
            assertEquals(s.position().y, again.position().y, EPS);
            assertEquals(s.position().z, again.position().z, EPS);
        }
    }

    /** Arc length along the unit square (0,0)→(10,0)→(10,10)→(0,10). */
    private static float approximateSquareAlong(float x, float z) {
        if (z <= 1e-3f) {
            return Math.clamp(x, 0f, 10f);
        }
        if (x >= 10f - 1e-3f) {
            return 10f + Math.clamp(z, 0f, 10f);
        }
        return 20f + Math.clamp(10f - x, 0f, 10f);
    }

    @Test
    void sCurveBendUsesQuarterSamplesNotOnlyMidpoint() {
        // Symmetric S: mid-chord deviation ≈ 0, but quarters deviate.
        Vector3f p0 = new Vector3f(-10, 0, 0);
        Vector3f p1 = new Vector3f(0, 0, 0);
        Vector3f p2 = new Vector3f(10, 0, 0);
        Vector3f p3 = new Vector3f(20, 0, 0);
        // Force an S via displaced neighbours so Catmull mid sits near chord while quarters bend.
        p0 = new Vector3f(-10, 8, 0);
        p3 = new Vector3f(20, -8, 0);
        float chord = p1.distance(p2);
        float midOnly = ActorRouteSampler.chordDeviation(p0, p1, p2, p3, 0.5f);
        float multi = ActorRouteSampler.maxChordDeviation(p0, p1, p2, p3);
        assertEquals(0f, midOnly, 1e-3f, "classic S mid sits on the chord");
        assertTrue(multi > 0.2f,
                "quarter samples must see S-curve bend: multi=" + multi);
        int density = ActorRouteSampler.samplesForSegment(chord, multi);
        assertTrue(density > 12, "S-curve should densify: " + density);
    }

    private static void assertCurveContainsControlPoints(
            List<Vector3f> waypoints, ActorRouteClip.InterpolationMode mode) {
        List<Vec3d> curve = ActorRouteSampler.sampleCurvePositions(waypoints, mode);
        assertFalse(curve.isEmpty());
        for (Vector3f wp : waypoints) {
            assertTrue(containsNear(curve, wp),
                    "missing control point " + wp + " in " + mode + " curve size=" + curve.size());
        }
    }

    private static void assertCurveContainsControlPointsInOrder(
            List<Vector3f> waypoints, ActorRouteClip.InterpolationMode mode) {
        List<Vec3d> curve = ActorRouteSampler.sampleCurvePositions(waypoints, mode);
        int searchFrom = 0;
        for (Vector3f wp : waypoints) {
            int found = indexNear(curve, wp, searchFrom);
            assertTrue(found >= 0, "missing ordered control point " + wp + " in " + mode);
            searchFrom = found;
        }
    }

    private static boolean containsNear(List<Vec3d> curve, Vector3f wp) {
        return indexNear(curve, wp, 0) >= 0;
    }

    private static int indexNear(List<Vec3d> curve, Vector3f wp, int from) {
        Vec3d target = new Vec3d(wp.x, wp.y, wp.z);
        for (int i = Math.max(0, from); i < curve.size(); i++) {
            if (curve.get(i).squaredDistanceTo(target) <= EPS * EPS) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Independent dense Catmull-Rom reference: every segment includes t=0..1;
     * subsequent segments skip only the duplicate start. Must NOT copy production bugs.
     */
    private static float independentDenseCatmullLength(List<Vector3f> waypoints, int samplesPerSeg) {
        List<Vec3d> pts = new ArrayList<>();
        for (int i = 0; i < waypoints.size() - 1; i++) {
            Vector3f p0 = waypoints.get(Math.max(0, i - 1));
            Vector3f p1 = waypoints.get(i);
            Vector3f p2 = waypoints.get(i + 1);
            Vector3f p3 = waypoints.get(Math.min(waypoints.size() - 1, i + 2));
            for (int s = 0; s <= samplesPerSeg; s++) {
                if (i > 0 && s == 0) {
                    continue;
                }
                float t = s / (float) samplesPerSeg;
                pts.add(independentCatmull(p0, p1, p2, p3, t));
            }
        }
        float total = 0f;
        for (int i = 1; i < pts.size(); i++) {
            total += (float) pts.get(i - 1).distanceTo(pts.get(i));
        }
        return total;
    }

    private static Vec3d independentCatmull(Vector3f p0, Vector3f p1, Vector3f p2, Vector3f p3, float t) {
        float clamped = Math.clamp(t, 0f, 1f);
        float t2 = clamped * clamped;
        float t3 = t2 * clamped;
        double x = 0.5 * (2 * p1.x + (-p0.x + p2.x) * clamped
                + (2 * p0.x - 5 * p1.x + 4 * p2.x - p3.x) * t2
                + (-p0.x + 3 * p1.x - 3 * p2.x + p3.x) * t3);
        double y = 0.5 * (2 * p1.y + (-p0.y + p2.y) * clamped
                + (2 * p0.y - 5 * p1.y + 4 * p2.y - p3.y) * t2
                + (-p0.y + 3 * p1.y - 3 * p2.y + p3.y) * t3);
        double z = 0.5 * (2 * p1.z + (-p0.z + p2.z) * clamped
                + (2 * p0.z - 5 * p1.z + 4 * p2.z - p3.z) * t2
                + (-p0.z + 3 * p1.z - 3 * p2.z + p3.z) * t3);
        return new Vec3d(x, y, z);
    }
}
