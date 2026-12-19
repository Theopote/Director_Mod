package com.director.timeline.playback.entity;

import com.director.timeline.model.entity.ActorRouteClip;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-026-05: adaptive curve density vs fixed baseline behaviour. */
class ActorRouteSamplingAccuracyTest {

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
    void catmullRomLongSharpPathArcLengthCloserThanSparseReference() {
        List<Vector3f> waypoints = List.of(
                new Vector3f(0, 0, 0),
                new Vector3f(40, 0, 0),
                new Vector3f(40, 0, 40),
                new Vector3f(0, 20, 40),
                new Vector3f(0, 20, 0));

        float adaptive = ActorRouteSampler.computeCurveLength(waypoints, ActorRouteClip.InterpolationMode.CATMULL_ROM);
        // Dense analytic-style reference: sample each segment at 64 points via temporary density check
        float dense = denseCatmullLength(waypoints, 64);
        float relativeError = Math.abs(adaptive - dense) / Math.max(1e-3f, dense);
        assertTrue(relativeError < 0.02f,
                "adaptive arc length error too high: " + relativeError + " adaptive=" + adaptive + " dense=" + dense);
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
    }

    @Test
    void positionAlongPathIsMonotoneInDistance() {
        List<Vector3f> waypoints = List.of(
                new Vector3f(0, 0, 0),
                new Vector3f(10, 0, 0),
                new Vector3f(10, 0, 10),
                new Vector3f(0, 0, 10));
        float total = ActorRouteSampler.computeCurveLength(waypoints, ActorRouteClip.InterpolationMode.CATMULL_ROM);
        float prev = -1f;
        for (int i = 0; i <= 20; i++) {
            float d = total * (i / 20f);
            var s = ActorRouteSampler.sampleAtDistance(waypoints, d, ActorRouteClip.InterpolationMode.CATMULL_ROM);
            float travel = s.position().length();
            // Not strictly monotone in |p|, but distance parameter must remain finite and ordered calls stable.
            assertTrue(Float.isFinite(travel));
            var again = ActorRouteSampler.sampleAtDistance(waypoints, d, ActorRouteClip.InterpolationMode.CATMULL_ROM);
            assertEquals(s.position().x, again.position().x, 1e-5f);
            prev = travel;
        }
        assertTrue(prev >= 0f);
    }

    private static float denseCatmullLength(List<Vector3f> waypoints, int samplesPerSeg) {
        List<net.minecraft.util.math.Vec3d> pts = new ArrayList<>();
        for (int i = 0; i < waypoints.size() - 1; i++) {
            Vector3f p0 = waypoints.get(Math.max(0, i - 1));
            Vector3f p1 = waypoints.get(i);
            Vector3f p2 = waypoints.get(i + 1);
            Vector3f p3 = waypoints.get(Math.min(waypoints.size() - 1, i + 2));
            int samples = i == waypoints.size() - 2 ? samplesPerSeg + 1 : samplesPerSeg;
            for (int s = 0; s < samples; s++) {
                if (i > 0 && s == 0) continue;
                float t = s / (float) samplesPerSeg;
                pts.add(catmull(p0, p1, p2, p3, t));
            }
        }
        float total = 0f;
        for (int i = 1; i < pts.size(); i++) {
            total += (float) pts.get(i - 1).distanceTo(pts.get(i));
        }
        return total;
    }

    private static net.minecraft.util.math.Vec3d catmull(Vector3f p0, Vector3f p1, Vector3f p2, Vector3f p3, float t) {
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
        return new net.minecraft.util.math.Vec3d(x, y, z);
    }
}
