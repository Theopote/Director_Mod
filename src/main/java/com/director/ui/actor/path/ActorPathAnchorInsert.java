package com.director.ui.actor.path;

import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.playback.entity.ActorRouteSampler;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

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
        float segStart = Float.NaN, segEnd = Float.NaN;
        for (var sample : tagged) {
            if (sample.segmentIndex() != i) continue;
            if (!Float.isFinite(segStart)) segStart = sample.arcFromStart();
            segEnd = sample.arcFromStart();
        }
        if (!Float.isFinite(segStart) || !(segEnd > segStart + MIN_EDGE)) {
            return nearestOnControlPolyline(controls,
                    new Vec3d(controls.get(i).x, controls.get(i).y, controls.get(i).z));
        }
        float midArc = (segStart + segEnd) * 0.5f;
        ActorRouteSampler.SegmentSample best = null;
        float bestDelta = Float.POSITIVE_INFINITY;
        for (var sample : tagged) {
            if (sample.segmentIndex() != i) continue;
            float d = Math.abs(sample.arcFromStart() - midArc);
            if (d < bestDelta) {
                bestDelta = d;
                best = sample;
            }
        }
        if (best == null) return null;
        Vector3f pos = new Vector3f((float) best.position().x, (float) best.position().y, (float) best.position().z);
        return pos.isFinite() ? new Site(i + 1, pos) : null;
    }

    /**
     * LINEAR: control polyline. SMOOTH / CATMULL_ROM: position on the tagged sampled curve;
     * insert index comes from the sample's control interval (not spatial nearest-control remapping).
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

        ActorRouteSampler.SegmentSample closest = null;
        double best = Double.POSITIVE_INFINITY;
        for (var sample : tagged) {
            double d = worldHint.squaredDistanceTo(sample.position());
            if (d < best) {
                best = d;
                closest = sample;
            }
        }
        if (closest == null) return null;

        int segment = Math.clamp(closest.segmentIndex(), 0, controls.size() - 2);
        float segStart = Float.POSITIVE_INFINITY, segEnd = Float.NEGATIVE_INFINITY;
        for (var sample : tagged) {
            if (sample.segmentIndex() != segment) continue;
            segStart = Math.min(segStart, sample.arcFromStart());
            segEnd = Math.max(segEnd, sample.arcFromStart());
        }
        float span = segEnd - segStart;
        if (span > MIN_EDGE) {
            float t = (closest.arcFromStart() - segStart) / span;
            if (t <= END_REJECT || t >= 1f - END_REJECT) return null;
        }
        Vector3f pos = new Vector3f((float) closest.position().x, (float) closest.position().y,
                (float) closest.position().z);
        return pos.isFinite() ? new Site(segment + 1, pos) : null;
    }
}
