package com.director.client.focus;

import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;

/**
 * 纯数学自动取景（Auto Framing）与 45° 俯瞰候选视角计算。
 * 不依赖 Minecraft 运行时单例，支持独立单元测试。
 */
public final class WorldFocusCameraFraming {

    public static final float DEFAULT_PITCH_DEG = 45.0f;
    public static final double MIN_FOCUS_DISTANCE = 3.5;
    public static final double MIN_TARGET_RADIUS = 0.75;
    public static final double VIEWPORT_PADDING = 1.25;
    public static final double DEFAULT_MAX_DISTANCE = 96.0;
    public static final double MIN_ALLOWED_MAX_DISTANCE = 16.0;

    private static final float[] HORIZONTAL_YAW_OFFSETS_DEG = {
            0f, 45f, -45f, 90f, -90f, 135f, -135f, 180f
    };

    private WorldFocusCameraFraming() {}

    public record CameraPose(Vec3d eyePosition, float yawDeg, float pitchDeg, double distance) {
        public boolean isFinite() {
            return WorldFocusTarget.isFiniteVec(eyePosition)
                    && Float.isFinite(yawDeg)
                    && Float.isFinite(pitchDeg)
                    && Double.isFinite(distance)
                    && distance > 0.0;
        }
    }

    /**
     * 计算只读空间采样时间：sampleTime = clamp(playheadTime, clipStart, clipEnd)。
     * 不改变播放头位置。
     */
    public static float computeSampleTime(float playheadTime, float clipStart, float clipEnd) {
        float start = Float.isFinite(clipStart) ? clipStart : 0f;
        float end = Float.isFinite(clipEnd) ? Math.max(start, clipEnd) : start;
        if (!Float.isFinite(playheadTime)) {
            return start;
        }
        return Math.max(start, Math.min(end, playheadTime));
    }

    /**
     * 根据目标包围盒、垂直视场角、视口宽高比及最大观察距离，计算合适的观察距离。
     */
    public static double computeFramingDistance(Box bounds,
                                                double verticalFovDeg,
                                                double aspectRatio,
                                                double maxDistance) {
        double radius = MIN_TARGET_RADIUS;
        if (bounds != null && WorldFocusTarget.isFiniteBox(bounds)) {
            double dx = bounds.maxX - bounds.minX;
            double dy = bounds.maxY - bounds.minY;
            double dz = bounds.maxZ - bounds.minZ;
            double halfDiag = 0.5 * Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (Double.isFinite(halfDiag) && halfDiag > radius) {
                radius = halfDiag;
            }
        }

        double clampedFov = Double.isFinite(verticalFovDeg)
                ? Math.max(20.0, Math.min(120.0, verticalFovDeg))
                : 70.0;
        double clampedAspect = (Double.isFinite(aspectRatio) && aspectRatio > 0.0)
                ? Math.max(0.3, Math.min(4.0, aspectRatio))
                : (16.0 / 9.0);
        double effectiveMax = (Double.isFinite(maxDistance) && maxDistance > 0.0)
                ? Math.max(MIN_ALLOWED_MAX_DISTANCE, maxDistance)
                : DEFAULT_MAX_DISTANCE;

        double halfV = Math.toRadians(clampedFov * 0.5);
        double halfH = Math.atan(Math.tan(halfV) * clampedAspect);
        double sinV = Math.max(0.1, Math.sin(halfV));
        double sinH = Math.max(0.1, Math.sin(halfH));

        double distV = (radius * VIEWPORT_PADDING) / sinV;
        double distH = (radius * VIEWPORT_PADDING) / sinH;
        double desired = Math.max(distV, distH);
        return Math.max(MIN_FOCUS_DISTANCE, Math.min(effectiveMax, desired));
    }

    /**
     * 计算指定水平朝向与俯仰角下，使相机正对目标中心的观察姿态。
     * Minecraft 约定：pitch = +45° 表示向下俯视 45°，forward = (-sin(yaw)*cos(pitch), -sin(pitch), cos(yaw)*cos(pitch))。
     */
    public static CameraPose computePoseForDirection(Vec3d targetCenter,
                                                     float yawDeg,
                                                     float pitchDeg,
                                                     double distance) {
        float normalizedYaw = normalizeYaw(yawDeg);
        float clampedPitch = Math.max(-85.0f, Math.min(85.0f, Float.isFinite(pitchDeg) ? pitchDeg : DEFAULT_PITCH_DEG));
        double yawRad = Math.toRadians(normalizedYaw);
        double pitchRad = Math.toRadians(clampedPitch);

        double cosPitch = Math.cos(pitchRad);
        double forwardX = -Math.sin(yawRad) * cosPitch;
        double forwardY = -Math.sin(pitchRad);
        double forwardZ = Math.cos(yawRad) * cosPitch;

        Vec3d eye = new Vec3d(
                targetCenter.x - forwardX * distance,
                targetCenter.y - forwardY * distance,
                targetCenter.z - forwardZ * distance
        );
        return new CameraPose(eye, normalizedYaw, clampedPitch, distance);
    }

    /**
     * 生成有界候选观察姿态列表：
     * 1. 首选保留当前水平朝向 + 45° 俯瞰；
     * 2. 若被遮挡，尝试有限数量的水平方向偏移（±45°/±90°/±135°/180°）；
     * 3. 最后尝试更陡俯角（60°）与适度拉近距离，避免无限搜索。
     */
    public static List<CameraPose> generateCandidates(WorldFocusTarget target,
                                                      float currentYawDeg,
                                                      double verticalFovDeg,
                                                      double aspectRatio,
                                                      double maxDistance) {
        if (target == null || !WorldFocusTarget.isFiniteVec(target.center())) {
            return List.of();
        }
        double baseDistance = computeFramingDistance(target.bounds(), verticalFovDeg, aspectRatio, maxDistance);
        float baseYaw = Float.isFinite(currentYawDeg) ? normalizeYaw(currentYawDeg) : 0f;

        List<CameraPose> candidates = new ArrayList<>(12);
        for (float offset : HORIZONTAL_YAW_OFFSETS_DEG) {
            candidates.add(computePoseForDirection(target.center(), baseYaw + offset, DEFAULT_PITCH_DEG, baseDistance));
        }
        // Steeper overlook & slightly closer fallbacks for enclosed/tight spaces
        candidates.add(computePoseForDirection(target.center(), baseYaw, 60.0f, baseDistance));
        if (baseDistance > MIN_FOCUS_DISTANCE + 0.5) {
            candidates.add(computePoseForDirection(target.center(), baseYaw, DEFAULT_PITCH_DEG,
                    Math.max(MIN_FOCUS_DISTANCE, baseDistance * 0.65)));
            candidates.add(computePoseForDirection(target.center(), baseYaw, 60.0f,
                    Math.max(MIN_FOCUS_DISTANCE, baseDistance * 0.5)));
        }
        return candidates;
    }

    public static float normalizeYaw(float yawDeg) {
        if (!Float.isFinite(yawDeg)) {
            return 0f;
        }
        float y = yawDeg % 360.0f;
        if (y > 180.0f) {
            y -= 360.0f;
        } else if (y <= -180.0f) {
            y += 360.0f;
        }
        return y;
    }

    /**
     * 为目标生成有限数量的代表性可见性采样点（最多 6 个）：
     * 对大型建筑/容器包含包围盒顶面与四个侧面中心，避免因建筑中心在内部而误判为自遮挡。
     */
    public static List<Vec3d> sampleVisibilityPoints(WorldFocusTarget target) {
        if (target == null || !WorldFocusTarget.isFiniteVec(target.center())) {
            return List.of();
        }
        Vec3d c = target.center();
        Box b = target.bounds();
        if (b == null || !WorldFocusTarget.isFiniteBox(b)) {
            return List.of(c);
        }
        double dx = b.maxX - b.minX;
        double dy = b.maxY - b.minY;
        double dz = b.maxZ - b.minZ;
        double maxSpan = Math.max(dx, Math.max(dy, dz));

        List<Vec3d> points = new ArrayList<>(6);
        // 优先采样顶面中心与包围盒中心
        points.add(new Vec3d(c.x, b.maxY, c.z));
        points.add(c);
        if (maxSpan >= 2.0) {
            points.add(new Vec3d(b.minX, c.y, c.z));
            points.add(new Vec3d(b.maxX, c.y, c.z));
            points.add(new Vec3d(c.x, c.y, b.minZ));
            points.add(new Vec3d(c.x, c.y, b.maxZ));
        }
        return points;
    }

    /**
     * 判断射线命中点是否落在目标自身包围盒表面/内部（大型建筑自身外墙命中应视为可见，而非遮挡）。
     */
    public static boolean isHitOnTargetSurface(Vec3d hitPos, WorldFocusTarget target) {
        if (!WorldFocusTarget.isFiniteVec(hitPos) || target == null) {
            return false;
        }
        Box bounds = target.bounds();
        if (bounds != null && WorldFocusTarget.isFiniteBox(bounds)) {
            if (bounds.expand(0.55).contains(hitPos)) {
                return true;
            }
        }
        return hitPos.distanceTo(target.center()) <= 0.75;
    }
}
