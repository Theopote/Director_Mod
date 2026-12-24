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

    /**
     * @param insertIndex index at which the new control should be inserted (strictly inside 1..size-1 after insert prep)
     * @param position world position of the new control (on displayed curve when non-linear)
     */
    public record Site(int insertIndex, Vector3f position) {}

    /** Closest point on the control polyline (chords). Used for LINEAR and as segment index helper. */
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
        // Curve midpoint of the selected control interval via arc-length on the full sampled curve.
        List<Vec3d> curve = ActorRouteSampler.sampleCurvePositions(controls, mode);
        if (curve.size() < 2) return null;
        float[] arcs = controlArcPositions(controls, curve);
        float start = arcs[i];
        float end = arcs[i + 1];
        if (!(end > start + MIN_EDGE)) return nearestOnControlPolyline(controls,
                new Vec3d(controls.get(i).x, controls.get(i).y, controls.get(i).z));
        float midArc = (start + end) * 0.5f;
        Vec3d at = pointAtArc(curve, midArc);
        if (at == null) return null;
        Vector3f pos = new Vector3f((float) at.x, (float) at.y, (float) at.z);
        if (!pos.isFinite()) return null;
        return new Site(i + 1, pos);
    }

    /**
     * LINEAR: control polyline. SMOOTH / CATMULL_ROM: position on the displayed curve;
     * insert index is the owning control interval (never re-projected onto the chord).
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

        List<Vec3d> curve = ActorRouteSampler.sampleCurvePositions(controls, resolved);
        if (curve.size() < 2) return nearestOnControlPolyline(controls, worldHint);

        Vec3d closest = null;
        double best = Double.POSITIVE_INFINITY;
        float closestArc = 0;
        float traveled = 0;
        for (int i = 0; i < curve.size(); i++) {
            Vec3d p = curve.get(i);
            if (i > 0) traveled += (float) curve.get(i - 1).distanceTo(p);
            double d = worldHint.squaredDistanceTo(p);
            if (d < best) {
                best = d;
                closest = p;
                closestArc = traveled;
            }
        }
        if (closest == null) return null;

        float[] arcs = controlArcPositions(controls, curve);
        int segment = 0;
        for (int i = 0; i < arcs.length - 1; i++) {
            if (closestArc >= arcs[i] - 1e-4f && closestArc <= arcs[i + 1] + 1e-4f) {
                segment = i;
                break;
            }
            if (i == arcs.length - 2) segment = i;
        }
        // Reject near existing controls (duplicate endpoints).
        float localStart = arcs[segment];
        float localEnd = arcs[segment + 1];
        float span = localEnd - localStart;
        if (span > MIN_EDGE) {
            float t = (closestArc - localStart) / span;
            if (t <= END_REJECT || t >= 1f - END_REJECT) return null;
        }
        Vector3f pos = new Vector3f((float) closest.x, (float) closest.y, (float) closest.z);
        if (!pos.isFinite()) return null;
        return new Site(segment + 1, pos);
    }

    /** Arc-length along {@code curve} of the sample nearest each control. */
    private static float[] controlArcPositions(List<Vector3f> controls, List<Vec3d> curve) {
        float[] arcs = new float[controls.size()];
        for (int c = 0; c < controls.size(); c++) {
            Vector3f ctrl = controls.get(c);
            double best = Double.POSITIVE_INFINITY;
            float bestArc = 0;
            float traveled = 0;
            for (int i = 0; i < curve.size(); i++) {
                Vec3d p = curve.get(i);
                if (i > 0) traveled += (float) curve.get(i - 1).distanceTo(p);
                double d = p.squaredDistanceTo(ctrl.x, ctrl.y, ctrl.z);
                if (d < best) {
                    best = d;
                    bestArc = traveled;
                }
            }
            arcs[c] = bestArc;
        }
        // Ensure monotonic non-decreasing arcs for segment mapping.
        for (int i = 1; i < arcs.length; i++) {
            if (arcs[i] < arcs[i - 1]) arcs[i] = arcs[i - 1];
        }
        return arcs;
    }

    private static Vec3d pointAtArc(List<Vec3d> curve, float target) {
        float traveled = 0;
        for (int i = 0; i < curve.size() - 1; i++) {
            Vec3d a = curve.get(i);
            Vec3d b = curve.get(i + 1);
            float seg = (float) a.distanceTo(b);
            if (traveled + seg >= target) {
                float t = seg <= MIN_EDGE ? 0 : (target - traveled) / seg;
                return a.lerp(b, Math.clamp(t, 0f, 1f));
            }
            traveled += seg;
        }
        return curve.getLast();
    }
}
