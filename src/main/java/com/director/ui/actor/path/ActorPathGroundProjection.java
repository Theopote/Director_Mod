package com.director.ui.actor.path;

import com.director.actor.path.GroundRoute;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.playback.entity.ActorRouteSampler;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

import java.util.ArrayList;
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
        List<Vector3f> anchors = decimate(ground.points(), anchorSpacing, maxAnchors);
        if (anchors.size() < 2) return new Result(List.of(), "投影结果过短", true);
        return new Result(anchors, ground.warning(), !ground.warning().isEmpty());
    }

    /** Snap feet Y at (x,z) near referenceY for authoring place/draw. */
    public static OptionalDouble snapFeetY(GroundRoute.Terrain terrain, double x, double referenceY, double z) {
        if (terrain == null) return OptionalDouble.empty();
        return terrain.floor(x, z, referenceY, 2.0, 64.0);
    }

    public static Vec3d snapPoint(GroundRoute.Terrain terrain, Vec3d point) {
        if (point == null || terrain == null) return point;
        return snapFeetY(terrain, point.x, point.y, point.z)
                .stream()
                .mapToObj(y -> new Vec3d(point.x, y, point.z))
                .findFirst()
                .orElse(point);
    }

    static List<Vector3f> decimate(List<Vec3d> dense, double minSpacing, int maxPoints) {
        if (dense == null || dense.isEmpty()) return List.of();
        if (dense.size() == 1) {
            Vec3d p = dense.getFirst();
            return List.of(new Vector3f((float) p.x, (float) p.y, (float) p.z));
        }
        double spacing = Math.max(0.25, minSpacing);
        int limit = Math.max(2, maxPoints);
        List<Vector3f> out = new ArrayList<>();
        Vec3d last = dense.getFirst();
        out.add(new Vector3f((float) last.x, (float) last.y, (float) last.z));
        for (int i = 1; i < dense.size() - 1; i++) {
            Vec3d p = dense.get(i);
            if (Math.hypot(p.x - last.x, p.z - last.z) + Math.abs(p.y - last.y) < spacing) continue;
            out.add(new Vector3f((float) p.x, (float) p.y, (float) p.z));
            last = p;
            if (out.size() >= limit - 1) break;
        }
        Vec3d end = dense.getLast();
        Vector3f endV = new Vector3f((float) end.x, (float) end.y, (float) end.z);
        if (out.isEmpty() || out.getLast().distance(endV) > 1e-3f) {
            if (out.size() >= limit) out.set(out.size() - 1, endV);
            else out.add(endV);
        }
        return List.copyOf(out);
    }
}
