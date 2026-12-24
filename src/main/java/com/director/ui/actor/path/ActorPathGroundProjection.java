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
        return project(source, mode, terrain, DEFAULT_ANCHOR_SPACING, DEFAULT_MAX_ANCHORS);
    }

    public static Result project(List<Vector3f> source, ActorRouteClip.InterpolationMode mode,
                                 GroundRoute.Terrain terrain, double anchorSpacing, int maxAnchors) {
        if (terrain == null) throw new IllegalArgumentException("地形查询不可用");
        if (source == null || source.size() < 2)
            return new Result(List.of(), "路径至少需要两个锚点", true);
        List<Vec3d> curve = ActorRouteSampler.sampleCurvePositions(source, mode);
        if (curve.size() < 2) return new Result(List.of(), "路径采样无效", true);
        GroundRoute ground = GroundRoute.compile(curve, terrain);
        if (!ground.valid()) return new Result(List.of(),
                ground.warning().isEmpty() ? "无法投影到可站立地面" : ground.warning(), true);
        DecimateResult anchors = decimateDetailed(ground.points(), anchorSpacing, maxAnchors);
        if (anchors.points().size() < 2) return new Result(List.of(), "投影结果过短", true);
        String warning = ground.warning();
        boolean truncated = !ground.warning().isEmpty() || anchors.budgetLimited();
        if (anchors.budgetLimited()) {
            String budget = "控制点已达上限，投影已按关键高度与转折保留并截断";
            warning = warning.isEmpty() ? budget : warning + "；" + budget;
        }
        return new Result(anchors.points(), warning, truncated);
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

    /** Whether snap would change Y within the safe band. */
    public static boolean canSnapSafely(GroundRoute.Terrain terrain, Vec3d point) {
        if (point == null || terrain == null) return false;
        OptionalDouble y = snapFeetY(terrain, point.x, point.y, point.z);
        return y.isPresent() && Math.abs(y.getAsDouble() - point.y) <= MAX_SNAP_DELTA_Y;
    }

    static List<Vector3f> decimate(List<Vec3d> dense, double minSpacing, int maxPoints) {
        return decimateDetailed(dense, minSpacing, maxPoints).points();
    }

    record DecimateResult(List<Vector3f> points, boolean budgetLimited) {
        DecimateResult {
            points = points == null ? List.of() : List.copyOf(points);
        }
    }

    /**
     * Keep start/end, height discontinuities, and plan turns; fill remaining budget by spacing.
     * When over budget, never invent a long chord that skips retained terrain — drop low-priority
     * middles first, then truncate before the farthest unkept span if still over limit.
     */
    static DecimateResult decimateDetailed(List<Vec3d> dense, double minSpacing, int maxPoints) {
        if (dense == null || dense.isEmpty()) return new DecimateResult(List.of(), false);
        if (dense.size() == 1) {
            Vec3d p = dense.getFirst();
            return new DecimateResult(List.of(vec(p)), false);
        }
        double spacing = Math.max(0.25, minSpacing);
        int limit = Math.max(2, maxPoints);
        int n = dense.size();
        BitSet keep = new BitSet(n);
        keep.set(0);
        keep.set(n - 1);
        for (int i = 1; i < n - 1; i++) {
            Vec3d prev = dense.get(i - 1);
            Vec3d cur = dense.get(i);
            Vec3d next = dense.get(i + 1);
            if (Math.abs(cur.y - prev.y) >= HEIGHT_KEEP || Math.abs(next.y - cur.y) >= HEIGHT_KEEP) {
                keep.set(i);
                continue;
            }
            if (turnDegrees(prev, cur, next) >= TURN_KEEP_DEG) keep.set(i);
        }
        // Spacing fill between already-marked keypoints.
        int lastKept = 0;
        for (int i = 1; i < n; i++) {
            if (!keep.get(i) && i != n - 1) continue;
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

        int marked = keep.cardinality();
        boolean budgetLimited = marked > limit;
        if (budgetLimited) {
            keep = thinToBudget(dense, keep, limit);
        }

        List<Vector3f> out = new ArrayList<>(Math.min(limit, keep.cardinality()));
        for (int i = 0; i < n; i++) {
            if (keep.get(i)) out.add(vec(dense.get(i)));
        }
        // Safety: never leave a single long skip that jumps more than ~4× spacing without a keypoint
        // when we still have budget — already handled by fill. If end is far after thinning, flag.
        if (out.size() >= 2) {
            Vector3f a = out.get(out.size() - 2);
            Vector3f b = out.getLast();
            double span = Math.hypot(b.x - a.x, b.z - a.z) + Math.abs(b.y - a.y);
            if (span > spacing * 6.0 && hasInteriorHeightOrTurn(dense, keep)) {
                budgetLimited = true;
            }
        }
        return new DecimateResult(out, budgetLimited);
    }

    private static boolean hasInteriorHeightOrTurn(List<Vec3d> dense, BitSet keep) {
        // Detect whether thinning removed a height key between last two kept indices.
        int last = -1;
        for (int i = 0; i < dense.size(); i++) {
            if (!keep.get(i)) continue;
            if (last >= 0) {
                for (int j = last + 1; j < i; j++) {
                    if (Math.abs(dense.get(j).y - dense.get(last).y) >= HEIGHT_KEEP) return true;
                }
            }
            last = i;
        }
        return false;
    }

    /** Prefer start, end, then largest |Δy|, then largest turn, then earliest. */
    private static BitSet thinToBudget(List<Vec3d> dense, BitSet keep, int limit) {
        int n = dense.size();
        List<Integer> candidates = new ArrayList<>();
        for (int i = 1; i < n - 1; i++) if (keep.get(i)) candidates.add(i);
        candidates.sort((ia, ib) -> {
            double sa = importance(dense, ia);
            double sb = importance(dense, ib);
            int cmp = Double.compare(sb, sa);
            return cmp != 0 ? cmp : Integer.compare(ia, ib);
        });
        BitSet next = new BitSet(n);
        next.set(0);
        next.set(n - 1);
        int room = limit - 2;
        for (int idx : candidates) {
            if (room <= 0) break;
            next.set(idx);
            room--;
        }
        return next;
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
