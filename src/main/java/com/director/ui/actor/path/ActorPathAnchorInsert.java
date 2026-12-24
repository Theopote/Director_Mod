package com.director.ui.actor.path;

import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.playback.entity.ActorRouteSampler;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

import java.util.List;

/** Pure geometry for inserting a control point onto an authored path. */
public final class ActorPathAnchorInsert {
    private static final float MIN_EDGE = 1.0e-3f;

    private ActorPathAnchorInsert() {}

    /**
     * @param insertIndex index at which the new control should be inserted (between existing controls)
     * @param position world position of the new control
     */
    public record Site(int insertIndex, Vector3f position) {}

    /**
     * Closest point on the control polyline (chords between consecutive waypoints).
     * Works for LINEAR / SMOOTH / CATMULL_ROM authoring — insert index is always between controls.
     */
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
            // Reject endpoints so we do not duplicate existing controls.
            if (t <= 0.02f || t >= 0.98f) continue;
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

    /** Midpoint of the control chord after {@code selectedIndex} (fallback when no hover hint). */
    public static Site midpointAfter(List<Vector3f> controls, int selectedIndex) {
        if (controls == null || controls.size() < 2) return null;
        int i = selectedIndex;
        if (i < 0 || i >= controls.size() - 1) i = 0;
        Vector3f a = controls.get(i);
        Vector3f b = controls.get(i + 1);
        if (a == null || b == null || !a.isFinite() || !b.isFinite()) return null;
        if (a.distanceSquared(b) < MIN_EDGE * MIN_EDGE) return null;
        return new Site(i + 1, new Vector3f(a).add(b).mul(0.5f));
    }

    /**
     * Prefer curve-space hint: project onto sampled curve, then snap to nearest control chord site.
     */
    public static Site nearestPreferringCurve(List<Vector3f> controls, ActorRouteClip.InterpolationMode mode,
                                             Vec3d worldHint) {
        Site chord = nearestOnControlPolyline(controls, worldHint);
        if (chord != null) return chord;
        if (worldHint == null || controls == null || controls.size() < 2) return null;
        List<Vec3d> curve = ActorRouteSampler.sampleCurvePositions(controls, mode);
        if (curve.size() < 2) return null;
        Vec3d closest = null;
        double best = Double.POSITIVE_INFINITY;
        for (Vec3d p : curve) {
            double d = worldHint.squaredDistanceTo(p);
            if (d < best) {
                best = d;
                closest = p;
            }
        }
        return closest == null ? null : nearestOnControlPolyline(controls, closest);
    }
}
