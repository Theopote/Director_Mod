package com.director.ui.actor.path;

import com.director.actor.path.GroundRoute;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.playback.entity.ActorRouteSampler;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.OptionalDouble;

/**
 * Authoring-time ground bake: projects a 3D authored curve onto standable surfaces.
 * Result is ordinary path geometry (editable, undoable) — not runtime terrain follow.
 */
public final class ActorPathGroundProjection {
    /** Horizontal spacing when thinning dense GroundRoute samples into library anchors. */
    public static final double DEFAULT_ANCHOR_SPACING = 0.75;
    public static final int DEFAULT_MAX_ANCHORS = 512;
    /** Preserve stairs / cliffs even when closer than spacing. */
    public static final double HEIGHT_KEEP = 0.35;
    /** Preserve sharp plan turns (degrees). */
    public static final double TURN_KEEP_DEG = 28.0;
    /** Refuse snapping to a floor this far from the authored reference Y. */
    public static final double MAX_SNAP_DELTA_Y = 8.0;

    private ActorPathGroundProjection() {}

    public record Result(List<Vector3f> waypoints, String warning, boolean truncated) {
        public Result {
            waypoints = waypoints == null ? List.of() : List.copyOf(waypoints);
            warning = warning == null ? "" : warning;
        }
        public boolean valid() {
            return waypoints.size() >= 2;
        }
    }

    public static Result project(List<Vector3f> source, ActorRouteClip.InterpolationMode mode,
                                 GroundRoute.Terrain terrain) {
        return project(source, mode, false, terrain, DEFAULT_ANCHOR_SPACING, DEFAULT_MAX_ANCHORS);
    }

    public static Result project(List<Vector3f> source, ActorRouteClip.InterpolationMode mode,
                                 boolean closed, GroundRoute.Terrain terrain) {
        return project(source, mode, closed, terrain, DEFAULT_ANCHOR_SPACING, DEFAULT_MAX_ANCHORS);
    }

    public static Result project(List<Vector3f> source, ActorRouteClip.InterpolationMode mode,
                                 GroundRoute.Terrain terrain, double anchorSpacing, int maxAnchors) {
        return project(source, mode, false, terrain, anchorSpacing, maxAnchors);
    }

    public static Result project(List<Vector3f> source, ActorRouteClip.InterpolationMode mode,
                                 boolean closed, GroundRoute.Terrain terrain, double anchorSpacing, int maxAnchors) {
        if (terrain == null) throw new IllegalArgumentException("地形查询不可用");
        if (source == null || source.size() < 2)
            return new Result(List.of(), projectMessage("project_too_few_anchors", "路径至少需要两个锚点"), true);
        List<Vec3d> curve = ActorRouteSampler.sampleCurvePositions(source, mode, closed);
        if (curve.size() < 2)
            return new Result(List.of(), projectMessage("project_sample_invalid", "路径采样无效"), true);
        GroundRoute ground = GroundRoute.compile(curve, terrain);
        if (!ground.valid()) return new Result(List.of(),
                ground.warning().isEmpty()
                        ? projectMessage("project_no_ground", "无法投影到可站立地面")
                        : ground.warning(), true);
        DecimateResult anchors = decimateDetailed(ground.points(), anchorSpacing, maxAnchors);
        if (anchors.refused()) {
            return new Result(List.of(), anchors.refusalReason().isEmpty()
                    ? projectMessage("project_budget_refused",
                    "控制点预算不足，无法在不穿越地形的前提下完成投影；请缩短路径或拆成多段")
                    : anchors.refusalReason(), true);
        }
        if (anchors.points().size() < 2)
            return new Result(List.of(), projectMessage("project_result_too_short", "投影结果过短"), true);
        if (!linearAnchorsPassTerrain(anchors.points(), terrain)) {
            return new Result(List.of(), projectMessage("project_chord_blocked",
                    "简化后的路径线段无法通过地形；请缩短路径或拆成多段"), true);
        }
        String warning = ground.warning();
        boolean truncated = !ground.warning().isEmpty();
        return new Result(anchors.points(), warning, truncated);
    }

    private static String projectMessage(String key, String fallback) {
        return ActorPathEditAvailability.text("gui.director.actor.path." + key, fallback);
    }

    /**
     * Walk each LINEAR chord with GroundRoute.Terrain rules.
     * Reaching the endpoint is not enough: reprojected samples must stay close to the authored chords
     * (GroundRoute may snap intermediate feet Y).
     */
    static boolean linearAnchorsPassTerrain(List<Vector3f> anchors, GroundRoute.Terrain terrain) {
        if (anchors == null || anchors.size() < 2 || terrain == null) return false;
        List<Vec3d> poly = new ArrayList<>(anchors.size());
        for (Vector3f p : anchors) {
            if (p == null || !p.isFinite()) return false;
            poly.add(new Vec3d(p.x, p.y, p.z));
        }
        GroundRoute check = GroundRoute.compile(poly, terrain);
        if (!check.valid() || check.points().size() < 2) return false;
        if (check.warning() != null && !check.warning().isEmpty()) return false;
        Vec3d expectedEnd = poly.getLast();
        Vec3d actualEnd = check.points().getLast();
        if (expectedEnd.squaredDistanceTo(actualEnd) > 0.25) return false;
        return reprojectedStaysOnChords(poly, check.points());
    }

    /** Max vertical snap / lateral drift allowed vs authored LINEAR chords. */
    private static final double CHORD_Y_SLACK = 0.55;
    private static final double CHORD_XZ_SLACK_SQ = 0.36;

    public static boolean reprojectedStaysOnChords(List<Vec3d> authored, List<Vec3d> reprojected) {
        if (authored == null || reprojected == null || authored.size() < 2 || reprojected.isEmpty()) return false;
        for (Vec3d sample : reprojected) {
            if (!pointNearAuthoredPolyline(authored, sample)) return false;
        }
        return true;
    }

    private static boolean pointNearAuthoredPolyline(List<Vec3d> authored, Vec3d sample) {
        // Pass only when one chord satisfies both XZ and Y slack together — never mix bests across segments.
        for (int i = 0; i < authored.size() - 1; i++) {
            Vec3d a = authored.get(i);
            Vec3d b = authored.get(i + 1);
            Vec3d ab = b.subtract(a);
            double lenSq = ab.x * ab.x + ab.z * ab.z;
            double t = lenSq < 1e-12 ? 0d : Math.clamp(((sample.x - a.x) * ab.x + (sample.z - a.z) * ab.z) / lenSq, 0d, 1d);
            double x = a.x + ab.x * t;
            double y = a.y + (b.y - a.y) * t;
            double z = a.z + ab.z * t;
            double xz = (sample.x - x) * (sample.x - x) + (sample.z - z) * (sample.z - z);
            double dy = Math.abs(sample.y - y);
            if (xz <= CHORD_XZ_SLACK_SQ && dy <= CHORD_Y_SLACK) return true;
        }
        return false;
    }

    /** Snap feet Y at (x,z) near referenceY for authoring place/draw. */
    public static OptionalDouble snapFeetY(GroundRoute.Terrain terrain, double x, double referenceY, double z) {
        if (terrain == null) return OptionalDouble.empty();
        return terrain.floor(x, z, referenceY, 2.0, 64.0);
    }

    public static Vec3d snapPoint(GroundRoute.Terrain terrain, Vec3d point) {
        if (point == null || terrain == null) return point;
        OptionalDouble y = snapFeetY(terrain, point.x, point.y, point.z);
        if (y.isEmpty()) return point;
        double feet = y.getAsDouble();
        if (!Double.isFinite(feet) || Math.abs(feet - point.y) > MAX_SNAP_DELTA_Y) return point;
        return new Vec3d(point.x, feet, point.z);
    }

    public static boolean canSnapSafely(GroundRoute.Terrain terrain, Vec3d point) {
        if (point == null || terrain == null) return false;
        OptionalDouble y = snapFeetY(terrain, point.x, point.y, point.z);
        return y.isPresent() && Math.abs(y.getAsDouble() - point.y) <= MAX_SNAP_DELTA_Y;
    }

    static List<Vector3f> decimate(List<Vec3d> dense, double minSpacing, int maxPoints) {
        return decimateDetailed(dense, minSpacing, maxPoints).points();
    }

    record DecimateResult(List<Vector3f> points, boolean budgetLimited, boolean refused, String refusalReason) {
        DecimateResult {
            points = points == null ? List.of() : List.copyOf(points);
            refusalReason = refusalReason == null ? "" : refusalReason;
        }
        static DecimateResult ok(List<Vector3f> points) {
            return new DecimateResult(points, false, false, "");
        }
        static DecimateResult refuse(String reason) {
            return new DecimateResult(List.of(), true, true, reason);
        }
    }

    /**
     * Keep all necessary height/turn keypoints. Spacing fills are optional and may be dropped.
     * If necessary keypoints exceed {@code maxPoints}, refuse — never keep a distant end while
     * deleting middle terrain (that invents illegal chords).
     */
    static DecimateResult decimateDetailed(List<Vec3d> dense, double minSpacing, int maxPoints) {
        if (dense == null || dense.isEmpty()) return DecimateResult.ok(List.of());
        if (dense.size() == 1) return DecimateResult.ok(List.of(vec(dense.getFirst())));
        double spacing = Math.max(0.25, minSpacing);
        int limit = Math.max(2, maxPoints);
        int n = dense.size();

        BitSet necessary = new BitSet(n);
        necessary.set(0);
        necessary.set(n - 1);
        for (int i = 1; i < n - 1; i++) {
            Vec3d prev = dense.get(i - 1);
            Vec3d cur = dense.get(i);
            Vec3d next = dense.get(i + 1);
            if (Math.abs(cur.y - prev.y) >= HEIGHT_KEEP || Math.abs(next.y - cur.y) >= HEIGHT_KEEP) {
                necessary.set(i);
                continue;
            }
            if (turnDegrees(prev, cur, next) >= TURN_KEEP_DEG) necessary.set(i);
        }

        int necessaryCount = necessary.cardinality();
        if (necessaryCount > limit) {
            return DecimateResult.refuse(ActorPathEditAvailability.text(
                    "gui.director.actor.path.project_budget_refused",
                    "控制点预算不足，无法在不穿越地形的前提下完成投影；请缩短路径或拆成多段"));
        }

        BitSet keep = (BitSet) necessary.clone();
        // Optional spacing fill between necessary keypoints.
        int lastKept = 0;
        for (int i = 1; i < n; i++) {
            if (!necessary.get(i)) continue;
            Vec3d from = dense.get(lastKept);
            for (int j = lastKept + 1; j < i; j++) {
                Vec3d p = dense.get(j);
                if (travel(from, p) >= spacing) {
                    keep.set(j);
                    from = p;
                }
            }
            lastKept = i;
        }

        // Drop optional (non-necessary) points first when over budget — never drop necessary.
        if (keep.cardinality() > limit) {
            List<Integer> optional = new ArrayList<>();
            for (int i = 1; i < n - 1; i++) {
                if (keep.get(i) && !necessary.get(i)) optional.add(i);
            }
            // Drop farthest-spaced optional first (least critical).
            optional.sort((a, b) -> Double.compare(importance(dense, a), importance(dense, b)));
            for (int idx : optional) {
                if (keep.cardinality() <= limit) break;
                keep.clear(idx);
            }
        }
        if (keep.cardinality() > limit || !chordsRespectTerrainKeys(dense, keep)) {
            return DecimateResult.refuse(ActorPathEditAvailability.text(
                    "gui.director.actor.path.project_budget_refused",
                    "控制点预算不足，无法在不穿越地形的前提下完成投影；请缩短路径或拆成多段"));
        }

        List<Vector3f> out = new ArrayList<>(keep.cardinality());
        for (int i = 0; i < n; i++) {
            if (keep.get(i)) out.add(vec(dense.get(i)));
        }
        return DecimateResult.ok(out);
    }

    /** True when every adjacent height/turn key between kept indices is itself kept. */
    static boolean chordsRespectTerrainKeys(List<Vec3d> dense, BitSet keep) {
        int last = -1;
        for (int i = 0; i < dense.size(); i++) {
            if (!keep.get(i)) continue;
            if (last >= 0) {
                for (int k = last + 1; k <= i; k++) {
                    if (Math.abs(dense.get(k).y - dense.get(k - 1).y) >= HEIGHT_KEEP && !keep.get(k)) {
                        return false;
                    }
                    if (k > last && k < i && k + 1 < dense.size()
                            && turnDegrees(dense.get(k - 1), dense.get(k), dense.get(k + 1)) >= TURN_KEEP_DEG
                            && !keep.get(k)) {
                        return false;
                    }
                }
            }
            last = i;
        }
        return true;
    }

    private static double importance(List<Vec3d> dense, int i) {
        Vec3d prev = dense.get(i - 1);
        Vec3d cur = dense.get(i);
        Vec3d next = dense.get(i + 1);
        double height = Math.max(Math.abs(cur.y - prev.y), Math.abs(next.y - cur.y));
        double turn = turnDegrees(prev, cur, next) / 90.0;
        return height * 4.0 + turn;
    }

    private static double turnDegrees(Vec3d a, Vec3d b, Vec3d c) {
        double ax = b.x - a.x, az = b.z - a.z;
        double bx = c.x - b.x, bz = c.z - b.z;
        double la = Math.hypot(ax, az), lb = Math.hypot(bx, bz);
        if (la < 1e-6 || lb < 1e-6) return 0;
        double dot = Math.clamp((ax * bx + az * bz) / (la * lb), -1.0, 1.0);
        return Math.toDegrees(Math.acos(dot));
    }

    private static double travel(Vec3d a, Vec3d b) {
        return Math.hypot(b.x - a.x, b.z - a.z) + Math.abs(b.y - a.y);
    }

    private static Vector3f vec(Vec3d p) {
        return new Vector3f((float) p.x, (float) p.y, (float) p.z);
    }
}
