package com.director.ui.actor.path;

import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.playback.entity.ActorRouteSampler;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/** Pure geometry for inserting a control point onto an authored path. */
public final class ActorPathAnchorInsert {
    private static final float MIN_EDGE = 1.0e-3f;
    private static final float END_REJECT = 0.02f;

    private ActorPathAnchorInsert() {}

    public record Site(int insertIndex, Vector3f position) {}

    public static Site nearestOnControlPolyline(List<Vector3f> controls, Vec3d worldHint) {
        if (controls == null || controls.size() < 2 || worldHint == null
                || !Double.isFinite(worldHint.x) || !Double.isFinite(worldHint.y) || !Double.isFinite(worldHint.z))
            return null;
        int bestSeg = -1;
        double bestDist = Double.POSITIVE_INFINITY;
        Vector3f bestPos = null;
        for (int i = 0; i < controls.size() - 1; i++) {
            Vector3f a = controls.get(i);
            Vector3f b = controls.get(i + 1);
            if (a == null || b == null || !a.isFinite() || !b.isFinite()) continue;
            Vector3f ab = new Vector3f(b).sub(a);
            float lenSq = ab.lengthSquared();
            if (lenSq < MIN_EDGE * MIN_EDGE) continue;
            Vector3f ap = new Vector3f((float) worldHint.x, (float) worldHint.y, (float) worldHint.z).sub(a);
            float t = Math.clamp(ap.dot(ab) / lenSq, 0f, 1f);
            if (t <= END_REJECT || t >= 1f - END_REJECT) continue;
            Vector3f pos = new Vector3f(a).fma(t, ab);
            double dist = worldHint.squaredDistanceTo(pos.x, pos.y, pos.z);
            if (dist < bestDist) {
                bestDist = dist;
                bestSeg = i;
                bestPos = pos;
            }
        }
        if (bestSeg < 0 || bestPos == null) return null;
        return new Site(bestSeg + 1, bestPos);
    }

    public static Site midpointAfter(List<Vector3f> controls, int selectedIndex) {
        return midpointAfter(controls, selectedIndex, ActorRouteClip.InterpolationMode.LINEAR);
    }

    public static Site midpointAfter(List<Vector3f> controls, int selectedIndex,
                                     ActorRouteClip.InterpolationMode mode) {
        if (controls == null || controls.size() < 2) return null;
        int i = selectedIndex;
        if (i < 0 || i >= controls.size() - 1) i = 0;
        if (mode == null || mode == ActorRouteClip.InterpolationMode.LINEAR) {
            Vector3f a = controls.get(i);
            Vector3f b = controls.get(i + 1);
            if (a == null || b == null || !a.isFinite() || !b.isFinite()) return null;
            if (a.distanceSquared(b) < MIN_EDGE * MIN_EDGE) return null;
            return new Site(i + 1, new Vector3f(a).add(b).mul(0.5f));
        }
        List<ActorRouteSampler.SegmentSample> tagged =
                ActorRouteSampler.sampleCurveWithSegments(controls, mode);
        List<ActorRouteSampler.SegmentSample> interval = samplesForSegment(tagged, i);
        if (interval.size() < 2) {
            return nearestOnControlPolyline(controls,
                    new Vec3d(controls.get(i).x, controls.get(i).y, controls.get(i).z));
        }
        float segStart = interval.getFirst().arcFromStart();
        float segEnd = interval.getLast().arcFromStart();
        if (!(segEnd > segStart + MIN_EDGE)) return null;
        Vector3f pos = interpolateAtArc(interval, (segStart + segEnd) * 0.5f);
        return pos != null && pos.isFinite() ? new Site(i + 1, pos) : null;
    }

    /**
     * LINEAR: control polyline. SMOOTH / CATMULL_ROM: project onto tagged sample chords within
     * the owning control interval (not discrete nearest-sample snap).
     */
    public static Site nearestPreferringCurve(List<Vector3f> controls, ActorRouteClip.InterpolationMode mode,
                                             Vec3d worldHint) {
        if (worldHint == null || controls == null || controls.size() < 2) return null;
        if (!Double.isFinite(worldHint.x) || !Double.isFinite(worldHint.y) || !Double.isFinite(worldHint.z))
            return null;
        ActorRouteClip.InterpolationMode resolved = mode == null
                ? ActorRouteClip.InterpolationMode.LINEAR : mode;
        if (resolved == ActorRouteClip.InterpolationMode.LINEAR) {
            return nearestOnControlPolyline(controls, worldHint);
        }

        List<ActorRouteSampler.SegmentSample> tagged =
                ActorRouteSampler.sampleCurveWithSegments(controls, resolved);
        if (tagged.size() < 2) return nearestOnControlPolyline(controls, worldHint);

        int bestSeg = -1;
        double bestDist = Double.POSITIVE_INFINITY;
        Vector3f bestPos = null;
        for (int s = 0; s < tagged.size() - 1; s++) {
            ActorRouteSampler.SegmentSample a = tagged.get(s);
            ActorRouteSampler.SegmentSample b = tagged.get(s + 1);
            if (a.segmentIndex() != b.segmentIndex()) continue;
            Vec3d pa = a.position();
            Vec3d pb = b.position();
            Vec3d ab = pb.subtract(pa);
            double lenSq = ab.lengthSquared();
            if (lenSq < (double) MIN_EDGE * MIN_EDGE) continue;
            Vec3d ap = worldHint.subtract(pa);
            double t = Math.clamp(ap.dotProduct(ab) / lenSq, 0d, 1d);
            Vec3d hit = pa.add(ab.multiply(t));
            double dist = worldHint.squaredDistanceTo(hit);
            if (dist < bestDist) {
                bestDist = dist;
                bestSeg = a.segmentIndex();
                bestPos = new Vector3f((float) hit.x, (float) hit.y, (float) hit.z);
            }
        }
        if (bestSeg < 0 || bestPos == null || !bestPos.isFinite()) return null;
        bestSeg = Math.clamp(bestSeg, 0, controls.size() - 2);
        List<ActorRouteSampler.SegmentSample> interval = samplesForSegment(tagged, bestSeg);
        if (interval.size() < 2) return null;
        float segStart = interval.getFirst().arcFromStart();
        float segEnd = interval.getLast().arcFromStart();
        float span = segEnd - segStart;
        if (span > MIN_EDGE) {
            float arc = closestArcOnInterval(interval, worldHint);
            float t = (arc - segStart) / span;
            if (t <= END_REJECT || t >= 1f - END_REJECT) return null;
        }
        return new Site(bestSeg + 1, bestPos);
    }

    private static List<ActorRouteSampler.SegmentSample> samplesForSegment(
            List<ActorRouteSampler.SegmentSample> tagged, int segment) {
        List<ActorRouteSampler.SegmentSample> out = new ArrayList<>();
        for (var sample : tagged) {
            if (sample.segmentIndex() == segment) out.add(sample);
        }
        return out;
    }

    private static Vector3f interpolateAtArc(List<ActorRouteSampler.SegmentSample> interval, float arc) {
        if (interval.isEmpty()) return null;
        if (arc <= interval.getFirst().arcFromStart()) {
            Vec3d p = interval.getFirst().position();
            return new Vector3f((float) p.x, (float) p.y, (float) p.z);
        }
        if (arc >= interval.getLast().arcFromStart()) {
            Vec3d p = interval.getLast().position();
            return new Vector3f((float) p.x, (float) p.y, (float) p.z);
        }
        for (int i = 0; i < interval.size() - 1; i++) {
            ActorRouteSampler.SegmentSample a = interval.get(i);
            ActorRouteSampler.SegmentSample b = interval.get(i + 1);
            if (arc < a.arcFromStart() || arc > b.arcFromStart()) continue;
            float span = b.arcFromStart() - a.arcFromStart();
            float t = span <= MIN_EDGE ? 0f : (arc - a.arcFromStart()) / span;
            Vec3d pa = a.position();
            Vec3d pb = b.position();
            return new Vector3f(
                    (float) (pa.x + (pb.x - pa.x) * t),
                    (float) (pa.y + (pb.y - pa.y) * t),
                    (float) (pa.z + (pb.z - pa.z) * t));
        }
        return null;
    }

    private static float closestArcOnInterval(List<ActorRouteSampler.SegmentSample> interval, Vec3d hint) {
        float bestArc = interval.getFirst().arcFromStart();
        double bestDist = Double.POSITIVE_INFINITY;
        for (int i = 0; i < interval.size() - 1; i++) {
            Vec3d pa = interval.get(i).position();
            Vec3d pb = interval.get(i + 1).position();
            Vec3d ab = pb.subtract(pa);
            double lenSq = ab.lengthSquared();
            double t = lenSq < 1e-12 ? 0d : Math.clamp(hint.subtract(pa).dotProduct(ab) / lenSq, 0d, 1d);
            Vec3d hit = pa.add(ab.multiply(t));
            double dist = hint.squaredDistanceTo(hit);
            if (dist < bestDist) {
                bestDist = dist;
                float a0 = interval.get(i).arcFromStart();
                float a1 = interval.get(i + 1).arcFromStart();
                bestArc = a0 + (a1 - a0) * (float) t;
            }
        }
        return bestArc;
    }
}
