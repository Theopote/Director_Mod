package com.director.timeline.playback.entity;

import com.director.timeline.model.entity.ActorRouteClip;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * Actor 路径曲线采样：预览、弧长与沿路径位移。
 */
public final class ActorRouteSampler {

    /** Floor / ceiling for adaptive curve discretization (DIR-026-05). */
    private static final int MIN_CURVE_SAMPLES_PER_SEGMENT = 8;
    private static final int MAX_CURVE_SAMPLES_PER_SEGMENT = 48;
    /** Legacy density used as the baseline for short, gentle segments. */
    private static final int BASE_CURVE_SAMPLES_PER_SEGMENT = 12;
    private static final float TARGET_SAMPLES_PER_BLOCK = 0.5f;
    private static final float MIN_SEGMENT_LENGTH = 1.0e-6f;

    private ActorRouteSampler() {
    }

    public record RouteSample(Vector3f position, Vector3f direction) {
    }

    /** Authoring helper: each sample remembers which control interval produced it. */
    public record SegmentSample(Vec3d position, int segmentIndex, float arcFromStart) {}

    public static List<Vec3d> sampleCurvePositions(List<Vector3f> waypoints, ActorRouteClip.InterpolationMode mode) {
        return sampleCurvePositions(waypoints, mode, false);
    }

    public static List<Vec3d> sampleCurvePositions(List<Vector3f> waypoints,
                                                   ActorRouteClip.InterpolationMode mode,
                                                   boolean closed) {
        if (waypoints == null || waypoints.isEmpty()) {
            return List.of();
        }
        if (waypoints.size() == 1) {
            Vector3f p = waypoints.getFirst();
            return List.of(new Vec3d(p.x, p.y, p.z));
        }

        boolean isClosed = closed && waypoints.size() >= 3;
        ActorRouteClip.InterpolationMode resolved = mode != null ? mode : ActorRouteClip.InterpolationMode.LINEAR;
        return switch (resolved) {
            case LINEAR -> sampleLinearPolyline(waypoints, isClosed);
            case SMOOTH -> sampleSmoothPolyline(waypoints, isClosed);
            case CATMULL_ROM -> sampleCatmullRomSpline(waypoints, isClosed);
        };
    }

    /**
     * Same geometry as {@link #sampleCurvePositions}, with per-sample control-interval tags.
     * Editing/insert only — does not alter runtime motion sampling.
     */
    public static List<SegmentSample> sampleCurveWithSegments(List<Vector3f> waypoints,
                                                              ActorRouteClip.InterpolationMode mode) {
        if (waypoints == null || waypoints.isEmpty()) return List.of();
        if (waypoints.size() == 1) {
            Vector3f p = waypoints.getFirst();
            return List.of(new SegmentSample(new Vec3d(p.x, p.y, p.z), 0, 0f));
        }
        ActorRouteClip.InterpolationMode resolved = mode != null ? mode : ActorRouteClip.InterpolationMode.LINEAR;
        List<SegmentSample> out = new ArrayList<>();
        float arc = 0f;
        Vec3d previous = null;
        if (resolved == ActorRouteClip.InterpolationMode.LINEAR) {
            for (int i = 0; i < waypoints.size(); i++) {
                Vector3f p = waypoints.get(i);
                Vec3d v = new Vec3d(p.x, p.y, p.z);
                if (previous != null) arc += (float) previous.distanceTo(v);
                int seg = Math.min(Math.max(0, i - 1), waypoints.size() - 2);
                if (i == 0) seg = 0;
                out.add(new SegmentSample(v, seg, arc));
                previous = v;
            }
            return List.copyOf(out);
        }
        for (int i = 0; i < waypoints.size() - 1; i++) {
            List<Vec3d> segment = sampleControlSegment(waypoints, resolved, i);
            for (int s = 0; s < segment.size(); s++) {
                Vec3d v = segment.get(s);
                if (i > 0 && s == 0) {
                    // Shared join belongs to both intervals at the same arc (no double-count travel).
                    out.add(new SegmentSample(v, i, arc));
                    previous = v;
                    continue;
                }
                if (previous != null) arc += (float) previous.distanceTo(v);
                out.add(new SegmentSample(v, i, arc));
                previous = v;
            }
        }
        return List.copyOf(out);
    }

    private static List<Vec3d> sampleControlSegment(List<Vector3f> waypoints,
                                                    ActorRouteClip.InterpolationMode mode, int i) {
        Vector3f from = waypoints.get(i);
        Vector3f to = waypoints.get(i + 1);
        List<Vec3d> result = new ArrayList<>();
        if (mode == ActorRouteClip.InterpolationMode.SMOOTH) {
            int density = samplesForSegment(from.distance(to), 0f);
            for (int s = 0; s <= density; s++) {
                float t = s / (float) density;
                float eased = t * t * (3.0f - 2.0f * t);
                result.add(new Vec3d(
                        from.x + (to.x - from.x) * eased,
                        from.y + (to.y - from.y) * eased,
                        from.z + (to.z - from.z) * eased));
            }
            return result;
        }
        Vector3f p0 = waypoints.get(Math.max(0, i - 1));
        Vector3f p1 = from;
        Vector3f p2 = to;
        Vector3f p3 = waypoints.get(Math.min(waypoints.size() - 1, i + 2));
        float chord = p1.distance(p2);
        float bend = maxChordDeviation(p0, p1, p2, p3);
        int density = samplesForSegment(chord, bend);
        for (int s = 0; s <= density; s++) {
            result.add(catmullRom(p0, p1, p2, p3, s / (float) density));
        }
        return result;
    }

    public static float computeCurveLength(List<Vector3f> waypoints, ActorRouteClip.InterpolationMode mode) {
        return computeCurveLength(waypoints, mode, false);
    }

    public static float computeCurveLength(List<Vector3f> waypoints,
                                           ActorRouteClip.InterpolationMode mode,
                                           boolean closed) {
        List<Vec3d> curve = sampleCurvePositions(waypoints, mode, closed);
        float total = 0.0f;
        for (int i = 0; i < curve.size() - 1; i++) {
            total += (float) curve.get(i).distanceTo(curve.get(i + 1));
        }
        return total;
    }

    /** Ground locomotion measures horizontal travel; raising control points must not slow it down. */
    public static float computeGroundCurveLength(List<Vector3f> waypoints, ActorRouteClip.InterpolationMode mode) {
        List<Vec3d> curve = sampleCurvePositions(waypoints, mode);
        double length = 0;
        for (int i = 1; i < curve.size(); i++) {
            Vec3d a = curve.get(i - 1), b = curve.get(i);
            length += Math.hypot(b.x - a.x, b.z - a.z);
        }
        return (float) length;
    }

    public static RouteSample sampleAtDistance(List<Vector3f> waypoints,
                                               float distance,
                                               ActorRouteClip.InterpolationMode mode) {
        return sampleOnCurve(sampleCurvePositions(waypoints, mode),distance);
    }
    private static RouteSample sampleOnCurve(List<Vec3d> curve,float distance) {
        if (curve.isEmpty()) {
            return new RouteSample(new Vector3f(), new Vector3f(0.0f, 0.0f, 1.0f));
        }
        if (curve.size() == 1) {
            return new RouteSample(toVector3f(curve.getFirst()), new Vector3f(0.0f, 0.0f, 1.0f));
        }

        float remaining = Math.max(0.0f, distance);
        for (int i = 0; i < curve.size() - 1; i++) {
            Vec3d from = curve.get(i);
            Vec3d to = curve.get(i + 1);
            float segmentLength = (float) from.distanceTo(to);
            if (segmentLength <= MIN_SEGMENT_LENGTH) {
                continue;
            }
            if (remaining <= segmentLength) {
                float t = remaining / segmentLength;
                Vector3f pos = lerp(from, to, t);
                Vector3f dir = new Vector3f((float) (to.x - from.x), (float) (to.y - from.y), (float) (to.z - from.z));
                if (dir.lengthSquared() > 1.0e-6f) {
                    dir.normalize();
                } else {
                    dir.set(0.0f, 0.0f, 1.0f);
                }
                return new RouteSample(pos, dir);
            }
            remaining -= segmentLength;
        }

        Vec3d last = curve.getLast();
        Vec3d prev = curve.get(curve.size() - 2);
        Vector3f dir = new Vector3f((float) (last.x - prev.x), (float) (last.y - prev.y), (float) (last.z - prev.z));
        if (dir.lengthSquared() > 1.0e-6f) {
            dir.normalize();
        } else {
            dir.set(0.0f, 0.0f, 1.0f);
        }
        return new RouteSample(toVector3f(last), dir);
    }

    private record Curve(List<Vec3d> controls,ActorRouteClip.InterpolationMode mode,boolean closed,List<Vec3d> points,float length) {}
    private static final java.util.Map<ActorRouteClip,Curve> CURVES=new java.util.WeakHashMap<>();
    private static synchronized Curve curve(ActorRouteClip clip) {
        var controls=clip.getWaypoints();var mode=clip.getInterpolationMode();boolean closed=clip.isClosed();var cached=CURVES.get(clip);
        boolean same=cached!=null && cached.mode()==mode && cached.closed()==closed && cached.controls().size()==controls.size();
        if(same) for(int i=0;i<controls.size();i++) {
            var a=controls.get(i);var b=cached.controls().get(i);
            if(a.x!=b.x || a.y!=b.y || a.z!=b.z) { same=false;break; }
        }
        if(same) return cached;
        var snapshot=controls.stream().map(p->new Vec3d(p.x,p.y,p.z)).toList();
        var points=List.copyOf(sampleCurvePositions(controls,mode,closed));float length=0;
        for(int i=1;i<points.size();i++) length+=(float)points.get(i-1).distanceTo(points.get(i));
        var result=new Curve(snapshot,mode,closed,points,length);CURVES.put(clip,result);return result;
    }
    public static float lengthOf(ActorRouteClip clip) { return curve(clip).length(); }
    public static List<Vec3d> curveOf(ActorRouteClip clip) { return curve(clip).points(); }
    public static RouteSample sampleAtDistance(ActorRouteClip clip,float distance) {
        return sampleOnCurve(curve(clip).points(),distance);
    }

    /** Smooth only the facing tangent around corners; positions and arc length stay exact. */
    public static Vector3f facingAtDistance(ActorRouteClip clip,float distance) {
        var cached=curve(clip);float length=cached.length();
        var fallback=sampleOnCurve(cached.points(),distance).direction();
        if(!Float.isFinite(distance) || length<=1e-6f) return fallback;
        float at=Math.clamp(distance,0f,length),window=Math.min(.15f,length*.05f);
        float dBefore=cached.closed() ? ((at - window) % length + length) % length : Math.max(0,at-window);
        float dAfter=cached.closed() ? ((at + window) % length + length) % length : Math.min(length,at+window);
        var before=sampleOnCurve(cached.points(),dBefore).position();
        var after=sampleOnCurve(cached.points(),dAfter).position();
        var tangent=after.sub(before);
        return tangent.lengthSquared()>1e-10f?tangent.normalize():fallback;
    }

    private static List<Vec3d> sampleLinearPolyline(List<Vector3f> waypoints, boolean closed) {
        List<Vec3d> result = new ArrayList<>(waypoints.size() + (closed ? 1 : 0));
        for (Vector3f point : waypoints) {
            result.add(new Vec3d(point.x, point.y, point.z));
        }
        if (closed && !waypoints.isEmpty()) {
            Vector3f first = waypoints.getFirst();
            result.add(new Vec3d(first.x, first.y, first.z));
        }
        return result;
    }

    private static List<Vec3d> sampleSmoothPolyline(List<Vector3f> waypoints, boolean closed) {
        List<Vec3d> result = new ArrayList<>();
        int n = waypoints.size();
        int segCount = closed ? n : (n - 1);
        for (int i = 0; i < segCount; i++) {
            Vector3f from = waypoints.get(i);
            Vector3f to = waypoints.get((i + 1) % n);
            int density = samplesForSegment(from.distance(to), 0f);
            // Include both t=0 and t=1; skip only the duplicate start on later segments.
            for (int s = 0; s <= density; s++) {
                if (i > 0 && s == 0) {
                    continue;
                }
                float t = s / (float) density;
                float eased = t * t * (3.0f - 2.0f * t);
                result.add(new Vec3d(
                        from.x + (to.x - from.x) * eased,
                        from.y + (to.y - from.y) * eased,
                        from.z + (to.z - from.z) * eased
                ));
            }
        }
        return result;
    }

    private static List<Vec3d> sampleCatmullRomSpline(List<Vector3f> waypoints, boolean closed) {
        List<Vec3d> result = new ArrayList<>();
        int n = waypoints.size();
        int segCount = closed ? n : (n - 1);
        for (int i = 0; i < segCount; i++) {
            Vector3f p0 = closed ? waypoints.get((i - 1 + n) % n) : waypoints.get(Math.max(0, i - 1));
            Vector3f p1 = waypoints.get(i);
            Vector3f p2 = closed ? waypoints.get((i + 1) % n) : waypoints.get(i + 1);
            Vector3f p3 = closed ? waypoints.get((i + 2) % n) : waypoints.get(Math.min(n - 1, i + 2));
            float chord = p1.distance(p2);
            float bend = maxChordDeviation(p0, p1, p2, p3);
            int density = samplesForSegment(chord, bend);
            // Include both t=0 and t=1; skip only the duplicate start on later segments.
            for (int s = 0; s <= density; s++) {
                if (i > 0 && s == 0) {
                    continue;
                }
                float t = s / (float) density;
                result.add(catmullRom(p0, p1, p2, p3, t));
            }
        }
        return result;
    }

    /**
     * Adaptive density: short gentle segments stay near the legacy 12-sample baseline;
     * long or sharply bent segments densify up to {@link #MAX_CURVE_SAMPLES_PER_SEGMENT}.
     */
    static int samplesForSegment(float chordLength, float midChordBend) {
        float length = Math.max(0f, chordLength);
        float bend = Math.max(0f, midChordBend);
        int byLength = Math.round(length * TARGET_SAMPLES_PER_BLOCK);
        // Additive bend so S-curves with small mid deviation still densify above the baseline.
        int byBend = Math.round(bend * 8f);
        int density = Math.max(BASE_CURVE_SAMPLES_PER_SEGMENT, byLength) + byBend;
        return Math.clamp(density, MIN_CURVE_SAMPLES_PER_SEGMENT, MAX_CURVE_SAMPLES_PER_SEGMENT);
    }

    /** Chord deviation of the Catmull-Rom sample at parameter {@code t}. */
    static float chordDeviation(Vector3f p0, Vector3f p1, Vector3f p2, Vector3f p3, float t) {
        Vec3d onCurve = catmullRom(p0, p1, p2, p3, t);
        Vec3d onChord = new Vec3d(
                p1.x + (p2.x - p1.x) * t,
                p1.y + (p2.y - p1.y) * t,
                p1.z + (p2.z - p1.z) * t);
        return (float) onCurve.distanceTo(onChord);
    }

    /**
     * Max chord deviation at t=0.25 / 0.5 / 0.75 so S-curves with a mid-chord crossing
     * still densify (DIR-026-R04).
     */
    static float maxChordDeviation(Vector3f p0, Vector3f p1, Vector3f p2, Vector3f p3) {
        return Math.max(chordDeviation(p0, p1, p2, p3, 0.25f),
                Math.max(chordDeviation(p0, p1, p2, p3, 0.5f),
                        chordDeviation(p0, p1, p2, p3, 0.75f)));
    }

    private static Vec3d catmullRom(Vector3f p0, Vector3f p1, Vector3f p2, Vector3f p3, float t) {
        float clamped = Math.clamp(t, 0.0f, 1.0f);
        float t2 = clamped * clamped;
        float t3 = t2 * clamped;

        double x = 0.5 * (
                2.0 * p1.x
                        + (-p0.x + p2.x) * clamped
                        + (2.0 * p0.x - 5.0 * p1.x + 4.0 * p2.x - p3.x) * t2
                        + (-p0.x + 3.0 * p1.x - 3.0 * p2.x + p3.x) * t3
        );
        double y = 0.5 * (
                2.0 * p1.y
                        + (-p0.y + p2.y) * clamped
                        + (2.0 * p0.y - 5.0 * p1.y + 4.0 * p2.y - p3.y) * t2
                        + (-p0.y + 3.0 * p1.y - 3.0 * p2.y + p3.y) * t3
        );
        double z = 0.5 * (
                2.0 * p1.z
                        + (-p0.z + p2.z) * clamped
                        + (2.0 * p0.z - 5.0 * p1.z + 4.0 * p2.z - p3.z) * t2
                        + (-p0.z + 3.0 * p1.z - 3.0 * p2.z + p3.z) * t3
        );
        return new Vec3d(x, y, z);
    }

    private static Vector3f lerp(Vec3d from, Vec3d to, float t) {
        return new Vector3f(
                (float) (from.x + (to.x - from.x) * t),
                (float) (from.y + (to.y - from.y) * t),
                (float) (from.z + (to.z - from.z) * t)
        );
    }

    private static Vector3f toVector3f(Vec3d point) {
        return new Vector3f((float) point.x, (float) point.y, (float) point.z);
    }
}
