package com.director.timeline.model.camera.path;

import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineSelectable;
import com.director.timeline.model.camera.CameraProjectionMode;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * OrthoPathClip — 可动画正交投影摄像机片段（Phase 3.0）。
 *
 * <p>默认使用真正交投影（{@link CameraProjectionMode#TRUE_ORTHO}），同时支持光影兼容超长焦伪正交
 * （{@link CameraProjectionMode#SHADER_COMPAT_TELEPHOTO}）。支持：</p>
 * <ul>
 *   <li>无关键帧模式：一键四视图预设与包围盒对齐，直接出建筑图纸；</li>
 *   <li>关键帧动画模式：自由移动镜头、旋转角度、调节视野半高与远近裁切面并打关键帧，
 *       按 Linear / Smooth / Step 平滑插值，完整支持时间线播放与视频导出。</li>
 * </ul>
 */
public class OrthoPathClip extends CameraPathClip {

    public static final float MIN_ORTHO_HALF_HEIGHT = 1.0f;
    public static final float MAX_ORTHO_HALF_HEIGHT = 1024.0f;
    public static final float DEFAULT_ORTHO_HALF_HEIGHT = 16.0f;
    public static final float DEFAULT_TELEPHOTO_FOV = 2.0f;
    public static final float MIN_TELEPHOTO_FOV = 1.0f;
    public static final float MAX_TELEPHOTO_FOV = 5.0f;
    public static final float DEFAULT_FRAMING_PADDING = 0.15f;
    public static final float MIN_NEAR_PLANE = 0.05f;
    public static final float MAX_NEAR_PLANE = 2048.0f;
    public static final float MIN_FAR_PLANE = 1.0f;
    public static final float MAX_FAR_PLANE = 16384.0f;
    /** 观察目标中心 Y 的模型级兜底安全范围（无世界上下文时生效；有世界时优先按世界高度边界裁剪）。 */
    public static final double MIN_TARGET_Y = -512.0;
    public static final double MAX_TARGET_Y = 1024.0;
    /** 相机高度超过世界顶部该余量（格）时在属性面板发出超高提示。 */
    public static final double HIGH_ALTITUDE_WARN_MARGIN = 512.0;

    public static double clampTargetY(double y) {
        if (!Double.isFinite(y)) return 64.0;
        return Math.clamp(y, MIN_TARGET_Y, MAX_TARGET_Y);
    }

    public static double clampTargetYForWorld(double y, int worldBottomY, int worldTopY) {
        if (!Double.isFinite(y)) return Math.clamp(64.0, worldBottomY, worldTopY);
        double minY = Math.max(MIN_TARGET_Y, worldBottomY - 64.0);
        double maxY = Math.min(MAX_TARGET_Y, worldTopY + 256.0);
        if (minY > maxY) {
            return clampTargetY(y);
        }
        return Math.clamp(y, minY, maxY);
    }

    public static Vec3d sanitizeTargetCenter(Vec3d center) {
        if (center == null) return Vec3d.ZERO;
        double x = Double.isFinite(center.x) ? Math.clamp(center.x, -30_000_000.0, 30_000_000.0) : 0.0;
        double y = clampTargetY(center.y);
        double z = Double.isFinite(center.z) ? Math.clamp(center.z, -30_000_000.0, 30_000_000.0) : 0.0;
        return new Vec3d(x, y, z);
    }

    /** 正交相机动画关键帧（绝对时间线秒数，支持时间线点击选中与拖动）。 */
    public static final class OrthoKeyframe implements TimelineSelectable {
        private final UUID id;
        private float time;
        private Vec3d targetCenter;
        private float yaw;
        private float pitch;
        private float orthoHalfHeight;
        private boolean manualClippingPlanes;
        private float nearPlane;
        private float farPlane;
        private TimelineInterpolation interpolation;

        public OrthoKeyframe(float time, Vec3d targetCenter, float yaw, float pitch,
                             float orthoHalfHeight, boolean manualClippingPlanes,
                             float nearPlane, float farPlane, TimelineInterpolation interpolation) {
            this(UUID.randomUUID(), time, targetCenter, yaw, pitch, orthoHalfHeight,
                    manualClippingPlanes, nearPlane, farPlane, interpolation);
        }

        public OrthoKeyframe(UUID id, float time, Vec3d targetCenter, float yaw, float pitch,
                             float orthoHalfHeight, boolean manualClippingPlanes,
                             float nearPlane, float farPlane, TimelineInterpolation interpolation) {
            this.id = id != null ? id : UUID.randomUUID();
            this.time = Float.isFinite(time) ? Math.max(0.0f, time) : 0.0f;
            this.targetCenter = sanitizeTargetCenter(targetCenter);
            this.yaw = Float.isFinite(yaw) ? yaw : 0.0f;
            this.pitch = Float.isFinite(pitch) ? Math.clamp(pitch, -89.9f, 89.9f) : 0.0f;
            this.orthoHalfHeight = clampHalfHeight(orthoHalfHeight);
            this.manualClippingPlanes = manualClippingPlanes;
            this.nearPlane = clampNearPlane(nearPlane);
            this.farPlane = clampFarPlane(farPlane, this.nearPlane);
            this.interpolation = interpolation != null ? interpolation : TimelineInterpolation.SMOOTH;
        }

        public OrthoKeyframe copy() {
            return new OrthoKeyframe(id, time, targetCenter, yaw, pitch, orthoHalfHeight,
                    manualClippingPlanes, nearPlane, farPlane, interpolation);
        }

        public OrthoKeyframe copyWithNewId() {
            return new OrthoKeyframe(UUID.randomUUID(), time, targetCenter, yaw, pitch, orthoHalfHeight,
                    manualClippingPlanes, nearPlane, farPlane, interpolation);
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof OrthoKeyframe other && id.equals(other.id));
        }

        @Override
        public int hashCode() {
            return id.hashCode();
        }

        @Override
        public UUID getId() { return id; }
        @Override
        public String getName() { return String.format("Ortho KF @ %.2fs", time); }
        @Override
        public float getStartTime() { return time; }
        @Override
        public float getEndTime() { return time; }
        @Override
        public String getType() { return "OrthoKeyframe"; }
        public float getTime() { return time; }
        public void setTime(float time) { if (Float.isFinite(time)) this.time = Math.max(0.0f, time); }
        public Vec3d getTargetCenter() { return targetCenter; }
        public void setTargetCenter(Vec3d targetCenter) { this.targetCenter = sanitizeTargetCenter(targetCenter); }
        public float getYaw() { return yaw; }
        public void setYaw(float yaw) { if (Float.isFinite(yaw)) this.yaw = yaw; }
        public float getPitch() { return pitch; }
        public void setPitch(float pitch) { if (Float.isFinite(pitch)) this.pitch = Math.clamp(pitch, -89.9f, 89.9f); }
        public float getOrthoHalfHeight() { return orthoHalfHeight; }
        public void setOrthoHalfHeight(float h) { this.orthoHalfHeight = clampHalfHeight(h); }
        public boolean isManualClippingPlanes() { return manualClippingPlanes; }
        public void setManualClippingPlanes(boolean manual) { this.manualClippingPlanes = manual; }
        public float getNearPlane() { return nearPlane; }
        public void setNearPlane(float near) { this.nearPlane = clampNearPlane(near); this.farPlane = clampFarPlane(this.farPlane, this.nearPlane); }
        public float getFarPlane() { return farPlane; }
        public void setFarPlane(float far) { this.farPlane = clampFarPlane(far, this.nearPlane); }
        public TimelineInterpolation getInterpolation() { return interpolation != null ? interpolation : TimelineInterpolation.SMOOTH; }
        public void setInterpolation(TimelineInterpolation interp) { this.interpolation = interp != null ? interp : TimelineInterpolation.SMOOTH; }
    }

    /** 某一时刻采样后的完整正交相机状态。 */
    public record SampledState(
            Vec3d cameraPosition,
            Vec3d targetCenter,
            float yaw,
            float pitch,
            float orthoHalfHeight,
            float nearPlane,
            float farPlane
    ) {}

    /** 默认固定为真正交模式，UI 提供选项与 Iris 光影兼容提示。 */
    private CameraProjectionMode projectionMode = CameraProjectionMode.TRUE_ORTHO;
    private OrthoViewPreset viewPreset = OrthoViewPreset.AXONOMETRIC_SW;

    /** 视口中心目标点（世界坐标，无关键帧时生效）。 */
    private Vec3d targetCenter = Vec3d.ZERO;
    private float yaw = OrthoViewPreset.AXONOMETRIC_SW.defaultYaw();
    private float pitch = OrthoViewPreset.AXONOMETRIC_SW.defaultPitch();

    /** 正交视口半高（单位：Minecraft 方块 / 米）。画面总高度严格等于 2 * orthoHalfHeight。 */
    private float orthoHalfHeight = DEFAULT_ORTHO_HALF_HEIGHT;
    /** 可选结尾视口半高（NaN 表示不缩放，保持恒定画幅；仅在无关键帧时生效）。 */
    private float endOrthoHalfHeight = Float.NaN;

    /** 是否手动覆写远近裁切平面（关闭时自动根据包围盒退距计算安全裁切面）。 */
    private boolean manualClippingPlanes = false;
    private float nearPlane = 0.1f;
    private float farPlane = 1000.0f;

    /** 一键对齐包围盒时的安全留白比例（0.0 ~ 0.45）。 */
    private float framingPadding = DEFAULT_FRAMING_PADDING;
    /** 光影兼容超长焦模式的等效 FOV（度）。 */
    private float telephotoFov = DEFAULT_TELEPHOTO_FOV;
    /** 真正交相机沿反方向退距（保证位于建筑包围盒外侧，防止视锥误剔除）。 */
    private float pullbackDistance = 64.0f;
    /** 剖面视图近裁剪面偏移（自动裁剪模式下叠加上去；0 表示默认）。 */
    private float sectionNearOffset = 0.0f;
    /** 立面/剖面水体填充开关（解决水平正交视角下原版水面不可见或被剖切面剔除的问题）。 */
    private boolean waterSectionFillEnabled = false;
    /** 立面/剖面水体填充不透明度（0.10 ~ 0.90）。 */
    private float waterSectionFillOpacity = 0.42f;
    /** 可选关联容器 ID（用于记录上次一键对齐目标）。 */
    private UUID alignedContainerId;

    private final List<OrthoKeyframe> keyframes = new ArrayList<>();
    private BlueprintOverlayConfig blueprintConfig = new BlueprintOverlayConfig();

    public OrthoPathClip(String name, float startTime, float endTime) {
        super(name, startTime, endTime);
    }

    @Override
    public CameraPathType getPathType() {
        return CameraPathType.ORTHOGRAPHIC;
    }

    @Override
    public void onEnter(CameraPathEnterContext context) {
        if (targetCenter == null && context != null && context.position != null) {
            targetCenter = context.position;
        }
    }

    @Override
    public CameraPathSample sample(float timeSeconds) {
        SampledState state = sampleState(timeSeconds);
        return new CameraPathSample(state.cameraPosition(), state.targetCenter());
    }

    /**
     * 采样指定时间点的完整正交相机状态：
     * 存在关键帧时按关键帧插值（位置、朝向、视口半高、远近裁切面）；
     * 无关键帧时沿用静态参数及可选首尾视口半高缓动。
     */
    public SampledState sampleState(float timeSeconds) {
        float safeTime = Float.isFinite(timeSeconds) ? timeSeconds : getStartTime();
        Vec3d center;
        float sampledYaw;
        float sampledPitch;
        float halfH;
        boolean manualClip;
        float manualNear;
        float manualFar;

        if (keyframes.isEmpty()) {
            center = getTargetCenter();
            sampledYaw = this.yaw;
            sampledPitch = this.pitch;
            halfH = sampleStaticHalfHeight(safeTime);
            manualClip = this.manualClippingPlanes;
            manualNear = this.nearPlane;
            manualFar = this.farPlane;
        } else if (keyframes.size() == 1 || safeTime <= keyframes.get(0).getTime()) {
            OrthoKeyframe k = keyframes.get(0);
            center = k.getTargetCenter();
            sampledYaw = k.getYaw();
            sampledPitch = k.getPitch();
            halfH = k.getOrthoHalfHeight();
            manualClip = k.isManualClippingPlanes();
            manualNear = k.getNearPlane();
            manualFar = k.getFarPlane();
        } else {
            OrthoKeyframe last = keyframes.get(keyframes.size() - 1);
            if (safeTime >= last.getTime()) {
                center = last.getTargetCenter();
                sampledYaw = last.getYaw();
                sampledPitch = last.getPitch();
                halfH = last.getOrthoHalfHeight();
                manualClip = last.isManualClippingPlanes();
                manualNear = last.getNearPlane();
                manualFar = last.getFarPlane();
            } else {
                OrthoKeyframe k0 = keyframes.get(0);
                OrthoKeyframe k1 = last;
                for (int i = 0; i < keyframes.size() - 1; i++) {
                    OrthoKeyframe a = keyframes.get(i);
                    OrthoKeyframe b = keyframes.get(i + 1);
                    if (safeTime >= a.getTime() && safeTime <= b.getTime()) {
                        k0 = a;
                        k1 = b;
                        break;
                    }
                }
                float span = k1.getTime() - k0.getTime();
                float u = span > 1e-6f ? Math.clamp((safeTime - k0.getTime()) / span, 0.0f, 1.0f) : 0.0f;
                TimelineInterpolation interp = k0.getInterpolation();
                if (interp == TimelineInterpolation.STEP) {
                    u = 0.0f;
                } else if (interp == TimelineInterpolation.SMOOTH) {
                    u = u * u * (3.0f - 2.0f * u);
                }
                center = lerpVec(k0.getTargetCenter(), k1.getTargetCenter(), u);
                sampledYaw = lerpAngleDegrees(k0.getYaw(), k1.getYaw(), u);
                sampledPitch = Math.clamp(k0.getPitch() + (k1.getPitch() - k0.getPitch()) * u, -89.9f, 89.9f);
                halfH = clampHalfHeight(k0.getOrthoHalfHeight() + (k1.getOrthoHalfHeight() - k0.getOrthoHalfHeight()) * u);
                manualClip = k0.isManualClippingPlanes() || k1.isManualClippingPlanes();
                float n0 = k0.isManualClippingPlanes() ? k0.getNearPlane() : computeAutoNearPlane(k0.getOrthoHalfHeight());
                float n1 = k1.isManualClippingPlanes() ? k1.getNearPlane() : computeAutoNearPlane(k1.getOrthoHalfHeight());
                float f0 = k0.isManualClippingPlanes() ? k0.getFarPlane() : computeAutoFarPlane(k0.getOrthoHalfHeight(), n0);
                float f1 = k1.isManualClippingPlanes() ? k1.getFarPlane() : computeAutoFarPlane(k1.getOrthoHalfHeight(), n1);
                manualNear = clampNearPlane(n0 + (n1 - n0) * u);
                manualFar = clampFarPlane(f0 + (f1 - f0) * u, manualNear);
            }
        }

        double distance = computeDistanceForHalfHeight(halfH);
        Vec3d forward = OrthoViewPreset.forwardFromYawPitch(sampledYaw, sampledPitch);
        Vec3d camPos = center.subtract(forward.multiply(distance));

        float resolvedNear = manualClip ? clampNearPlane(manualNear) : computeAutoNearPlane(halfH);
        float resolvedFar = manualClip ? clampFarPlane(manualFar, resolvedNear) : computeAutoFarPlane(halfH, resolvedNear);

        return new SampledState(camPos, center, sampledYaw, sampledPitch, halfH, resolvedNear, resolvedFar);
    }

    /** 采样指定时间点的有效正交视口半高。 */
    public float sampleOrthoHalfHeight(float timeSeconds) {
        return sampleState(timeSeconds).orthoHalfHeight();
    }

    private float sampleStaticHalfHeight(float timeSeconds) {
        float startH = clampHalfHeight(orthoHalfHeight);
        if (!Float.isFinite(endOrthoHalfHeight)) {
            return startH;
        }
        float endH = clampHalfHeight(endOrthoHalfHeight);
        float t = getEasedNormalizedTime(timeSeconds);
        return clampHalfHeight(startH + (endH - startH) * t);
    }

    /** 计算相机在世界空间中的精确位置（按投影模式自动确定安全退距）。 */
    public Vec3d computeCameraPosition(float timeSeconds) {
        return sampleState(timeSeconds).cameraPosition();
    }

    /** 计算当前投影模式下相机距目标中心的有效距离。 */
    public double computeEffectiveDistance(float timeSeconds) {
        return computeDistanceForHalfHeight(sampleOrthoHalfHeight(timeSeconds));
    }

    private double computeDistanceForHalfHeight(float halfH) {
        double safePullback = Math.max(16.0, pullbackDistance);
        if (getProjectionMode() == CameraProjectionMode.SHADER_COMPAT_TELEPHOTO) {
            double halfFovRad = Math.toRadians(getTelephotoFov() * 0.5);
            double tanHalf = Math.tan(halfFovRad);
            double dist = halfH / Math.max(1e-5, tanHalf);
            return Math.max(safePullback, dist);
        }
        // 真正交模式使用整段恒定的最大安全退距，避免缩放视口半高时相机沿视线来回移动引发区块抖动
        return Math.max(safePullback, maxClipHalfHeight() * 1.5);
    }

    private float maxClipHalfHeight() {
        float maxH = getOrthoHalfHeight();
        if (Float.isFinite(endOrthoHalfHeight)) {
            maxH = Math.max(maxH, clampHalfHeight(endOrthoHalfHeight));
        }
        for (OrthoKeyframe kf : keyframes) {
            if (kf != null) {
                maxH = Math.max(maxH, kf.getOrthoHalfHeight());
            }
        }
        return maxH;
    }

    private float computeAutoNearPlane(float halfH) {
        double dist = computeDistanceForHalfHeight(halfH);
        if (getProjectionMode() == CameraProjectionMode.SHADER_COMPAT_TELEPHOTO) {
            double span = Math.max(32.0, pullbackDistance);
            double baseNear = Math.max(0.5, dist - span);
            return (float) Math.max(0.1, baseNear + Math.max(0.0f, sectionNearOffset));
        }
        return (float) Math.max(0.05, 0.1 + Math.max(0.0f, sectionNearOffset));
    }

    private float computeAutoFarPlane(float halfH, float resolvedNear) {
        double dist = computeDistanceForHalfHeight(halfH);
        double span = Math.max(512.0, Math.max(pullbackDistance * 2.5, halfH * 4.0));
        return (float) Math.min(MAX_FAR_PLANE, Math.max(resolvedNear + 128.0, dist + span));
    }

    /** 沿当前正交视口的屏幕右/上方向平移目标中心（单位：Minecraft 方块 / 米）。 */
    public void panByScreenOffset(float rightBlocks, float upBlocks) {
        if (!Float.isFinite(rightBlocks) && !Float.isFinite(upBlocks)) {
            return;
        }
        Vec3d right = OrthoViewPreset.rightFromYawPitch(yaw, pitch);
        Vec3d up = OrthoViewPreset.upFromYawPitch(yaw, pitch);
        double r = Float.isFinite(rightBlocks) ? rightBlocks : 0.0;
        double u = Float.isFinite(upBlocks) ? upBlocks : 0.0;
        this.targetCenter = sanitizeTargetCenter(getTargetCenter().add(right.multiply(r)).add(up.multiply(u)));
    }

    /** 整体平移所有正交关键帧的时间（拖动片段位置时调用）。 */
    public void offsetKeyframes(float deltaTime) {
        if (!Float.isFinite(deltaTime) || Math.abs(deltaTime) < 1e-6f || keyframes.isEmpty()) {
            return;
        }
        for (OrthoKeyframe kf : keyframes) {
            if (kf != null) {
                kf.setTime(Math.max(0.0f, kf.getTime() + deltaTime));
            }
        }
        keyframes.sort(Comparator.comparingDouble(OrthoKeyframe::getTime));
    }

    /** 按新旧片段起止时间线性重映射所有正交关键帧（缩放片段长度时调用）。 */
    public void remapKeyframes(float oldStart, float oldEnd, float newStart, float newEnd) {
        if (keyframes.isEmpty()) {
            return;
        }
        float oldDur = oldEnd - oldStart;
        float newDur = Math.max(0.0f, newEnd - newStart);
        for (OrthoKeyframe kf : keyframes) {
            if (kf == null) continue;
            float norm = oldDur > 1e-4f
                    ? Math.clamp((kf.getTime() - oldStart) / oldDur, 0.0f, 1.0f)
                    : 0.0f;
            kf.setTime(Math.max(0.0f, newStart + norm * newDur));
        }
        keyframes.sort(Comparator.comparingDouble(OrthoKeyframe::getTime));
    }

    /** 重新按时间排序关键帧。 */
    public void sortKeyframes() {
        keyframes.sort(Comparator.comparingDouble(OrthoKeyframe::getTime));
    }

    /** 在指定时刻更新已有邻近关键帧（保留其 ID 与插值类型，避免产生重叠抖动帧）或插入新关键帧。 */
    public void upsertKeyframeFromState(float timeSeconds, Vec3d center, float kfYaw, float kfPitch,
                                        float halfH, boolean manualClip, float near, float far) {
        for (OrthoKeyframe existing : keyframes) {
            if (existing != null && Math.abs(existing.getTime() - timeSeconds) <= 0.02f) {
                existing.setTargetCenter(center);
                existing.setYaw(kfYaw);
                existing.setPitch(kfPitch);
                existing.setOrthoHalfHeight(halfH);
                existing.setManualClippingPlanes(manualClip);
                if (manualClip) {
                    existing.setNearPlane(near);
                    existing.setFarPlane(far);
                }
                sortKeyframes();
                return;
            }
        }
        addOrUpdateKeyframe(new OrthoKeyframe(timeSeconds, center, kfYaw, kfPitch,
                halfH, manualClip, near, far, TimelineInterpolation.SMOOTH));
    }

    public boolean containsKeyframe(OrthoKeyframe kf) {
        return kf != null && findKeyframeById(kf.getId()) != null;
    }

    /** 按 ID 返回当前片段内存活的 OrthoKeyframe 实例（避免 Undo/Redo 后持有过期对象引用）。 */
    public OrthoKeyframe findKeyframeById(UUID id) {
        if (id == null) return null;
        for (OrthoKeyframe existing : keyframes) {
            if (existing != null && id.equals(existing.getId())) {
                return existing;
            }
        }
        return null;
    }

    /** 为粘贴副本重新生成全部关键帧 UUID，确保副本与源片段完全独立。 */
    public void regenerateKeyframeIds() {
        if (keyframes.isEmpty()) return;
        List<OrthoKeyframe> fresh = new ArrayList<>(keyframes.size());
        for (OrthoKeyframe kf : keyframes) {
            if (kf != null) {
                fresh.add(kf.copyWithNewId());
            }
        }
        keyframes.clear();
        keyframes.addAll(fresh);
    }

    /** 计算当前投影模式下的近裁剪面距离。 */
    public float computeNearPlane(float timeSeconds) {
        return sampleState(timeSeconds).nearPlane();
    }

    /** 计算当前投影模式下的远裁剪面距离。 */
    public float computeFarPlane(float timeSeconds) {
        return sampleState(timeSeconds).farPlane();
    }

    /** 返回当前投影模式下的有效 FOV（真正交模式不使用 FOV，返回默认值 70°）。 */
    public float effectiveFov() {
        return getProjectionMode() == CameraProjectionMode.SHADER_COMPAT_TELEPHOTO
                ? getTelephotoFov()
                : 70.0f;
    }

    /** 切换标准四视图预设并同步更新 yaw/pitch。 */
    public void applyPreset(OrthoViewPreset preset) {
        if (preset == null) return;
        this.viewPreset = preset;
        this.yaw = preset.defaultYaw();
        this.pitch = preset.defaultPitch();
        if (!preset.isSection()) {
            this.sectionNearOffset = 0.0f;
        }
    }

    /** 一键对齐世界包围盒（容器或选区）。 */
    public void fitToBox(Box bounds, float aspectRatio) {
        if (bounds == null) return;
        double aspect = (Float.isFinite(aspectRatio) && aspectRatio > 0.05f) ? aspectRatio : (16.0 / 9.0);
        Vec3d center = bounds.getCenter();
        Vec3d right = OrthoViewPreset.rightFromYawPitch(yaw, pitch);
        Vec3d up = OrthoViewPreset.upFromYawPitch(yaw, pitch);
        Vec3d forward = OrthoViewPreset.forwardFromYawPitch(yaw, pitch);

        double maxR = 0.0;
        double maxU = 0.0;
        double maxF = 0.0;
        double[] xs = { bounds.minX, bounds.maxX };
        double[] ys = { bounds.minY, bounds.maxY };
        double[] zs = { bounds.minZ, bounds.maxZ };
        for (double x : xs) {
            for (double y : ys) {
                for (double z : zs) {
                    Vec3d rel = new Vec3d(x - center.x, y - center.y, z - center.z);
                    maxR = Math.max(maxR, Math.abs(rel.dotProduct(right)));
                    maxU = Math.max(maxU, Math.abs(rel.dotProduct(up)));
                    maxF = Math.max(maxF, Math.abs(rel.dotProduct(forward)));
                }
            }
        }

        double pad = 1.0 + Math.clamp(framingPadding, 0.0f, 0.45f);
        double requiredHalfH = Math.max(maxU, maxR / aspect) * pad;
        this.targetCenter = sanitizeTargetCenter(center);
        this.orthoHalfHeight = clampHalfHeight((float) Math.max(MIN_ORTHO_HALF_HEIGHT, requiredHalfH));
        this.endOrthoHalfHeight = Float.NaN;
        this.pullbackDistance = (float) Math.max(32.0, maxF + 32.0);
    }

    // ==================== 关键帧管理 ====================

    public List<OrthoKeyframe> getKeyframes() {
        return Collections.unmodifiableList(keyframes);
    }

    public boolean hasKeyframes() {
        return !keyframes.isEmpty();
    }

    public void addOrUpdateKeyframe(OrthoKeyframe kf) {
        if (kf == null) return;
        keyframes.removeIf(existing -> existing.getId().equals(kf.getId())
                || Math.abs(existing.getTime() - kf.getTime()) < 1e-4f);
        keyframes.add(kf);
        keyframes.sort(Comparator.comparingDouble(OrthoKeyframe::getTime));
    }

    public boolean removeKeyframe(UUID id) {
        if (id == null) return false;
        return keyframes.removeIf(k -> id.equals(k.getId()));
    }

    public void clearKeyframes() {
        keyframes.clear();
    }

    public void setKeyframes(List<OrthoKeyframe> next) {
        keyframes.clear();
        if (next != null) {
            for (OrthoKeyframe k : next) {
                if (k != null) keyframes.add(k.copy());
            }
            keyframes.sort(Comparator.comparingDouble(OrthoKeyframe::getTime));
        }
    }

    @Override
    public OrthoPathClip copy() {
        OrthoPathClip copy = new OrthoPathClip(getName(), getStartTime(), getEndTime());
        copy.setEnabled(isEnabled());
        copy.setLookAtActorId(getLookAtActorId());
        copy.setLookAtGroupId(getLookAtGroupId());
        copy.setFollowActorMovement(isFollowActorMovement());
        copy.setFovOverride(getFovOverride());
        copy.setMotionEasing(getMotionEasing());
        copy.setKeepLevelHorizon(isKeepLevelHorizon());
        copy.setHideClouds(isHideClouds());
        copy.projectionMode = this.projectionMode;
        copy.viewPreset = this.viewPreset;
        copy.targetCenter = this.targetCenter;
        copy.yaw = this.yaw;
        copy.pitch = this.pitch;
        copy.orthoHalfHeight = this.orthoHalfHeight;
        copy.endOrthoHalfHeight = this.endOrthoHalfHeight;
        copy.manualClippingPlanes = this.manualClippingPlanes;
        copy.nearPlane = this.nearPlane;
        copy.farPlane = this.farPlane;
        copy.framingPadding = this.framingPadding;
        copy.telephotoFov = this.telephotoFov;
        copy.pullbackDistance = this.pullbackDistance;
        copy.sectionNearOffset = this.sectionNearOffset;
        copy.waterSectionFillEnabled = this.waterSectionFillEnabled;
        copy.waterSectionFillOpacity = this.waterSectionFillOpacity;
        copy.alignedContainerId = this.alignedContainerId;
        copy.setKeyframes(this.keyframes);
        copy.blueprintConfig = this.blueprintConfig != null ? this.blueprintConfig.copy() : new BlueprintOverlayConfig();
        return copy;
    }

    private static Vec3d lerpVec(Vec3d a, Vec3d b, float t) {
        return new Vec3d(
                a.x + (b.x - a.x) * t,
                a.y + (b.y - a.y) * t,
                a.z + (b.z - a.z) * t
        );
    }

    private static float lerpAngleDegrees(float a, float b, float t) {
        float diff = ((((b - a) % 360.0f) + 540.0f) % 360.0f) - 180.0f;
        return a + diff * t;
    }

    private static float clampHalfHeight(float value) {
        if (!Float.isFinite(value)) return DEFAULT_ORTHO_HALF_HEIGHT;
        return Math.clamp(value, MIN_ORTHO_HALF_HEIGHT, MAX_ORTHO_HALF_HEIGHT);
    }

    private static float clampNearPlane(float value) {
        if (!Float.isFinite(value)) return 0.1f;
        return Math.clamp(value, MIN_NEAR_PLANE, MAX_NEAR_PLANE);
    }

    private static float clampFarPlane(float value, float near) {
        if (!Float.isFinite(value)) return Math.max(near + 10.0f, 1000.0f);
        return Math.clamp(Math.max(value, near + 1.0f), MIN_FAR_PLANE, MAX_FAR_PLANE);
    }

    // ==================== Getters & Setters ====================

    public CameraProjectionMode getProjectionMode() {
        return projectionMode != null && projectionMode.isOrthographicLike()
                ? projectionMode : CameraProjectionMode.TRUE_ORTHO;
    }

    public void setProjectionMode(CameraProjectionMode mode) {
        if (mode != null && mode.isOrthographicLike()) {
            this.projectionMode = mode;
        } else {
            this.projectionMode = CameraProjectionMode.TRUE_ORTHO;
        }
    }

    public OrthoViewPreset getViewPreset() {
        return viewPreset != null ? viewPreset : OrthoViewPreset.AXONOMETRIC_SW;
    }

    public void setViewPreset(OrthoViewPreset viewPreset) {
        this.viewPreset = viewPreset != null ? viewPreset : OrthoViewPreset.AXONOMETRIC_SW;
    }

    public Vec3d getTargetCenter() {
        return targetCenter != null ? targetCenter : Vec3d.ZERO;
    }

    public void setTargetCenter(Vec3d targetCenter) {
        this.targetCenter = sanitizeTargetCenter(targetCenter);
    }

    public float getYaw() { return yaw; }
    public void setYaw(float yaw) { if (Float.isFinite(yaw)) this.yaw = yaw; }

    public float getPitch() { return pitch; }
    public void setPitch(float pitch) { if (Float.isFinite(pitch)) this.pitch = Math.clamp(pitch, -89.9f, 89.9f); }

    public float getOrthoHalfHeight() { return clampHalfHeight(orthoHalfHeight); }
    public void setOrthoHalfHeight(float orthoHalfHeight) { this.orthoHalfHeight = clampHalfHeight(orthoHalfHeight); }

    public float getEndOrthoHalfHeight() { return endOrthoHalfHeight; }
    public boolean hasEndOrthoHalfHeight() { return Float.isFinite(endOrthoHalfHeight); }
    public void setEndOrthoHalfHeight(float endOrthoHalfHeight) {
        this.endOrthoHalfHeight = Float.isFinite(endOrthoHalfHeight) ? clampHalfHeight(endOrthoHalfHeight) : Float.NaN;
    }

    public boolean isManualClippingPlanes() { return manualClippingPlanes; }
    public void setManualClippingPlanes(boolean manualClippingPlanes) { this.manualClippingPlanes = manualClippingPlanes; }

    public float getNearPlane() { return clampNearPlane(nearPlane); }
    public void setNearPlane(float nearPlane) {
        this.nearPlane = clampNearPlane(nearPlane);
        this.farPlane = clampFarPlane(this.farPlane, this.nearPlane);
    }

    public float getFarPlane() { return clampFarPlane(farPlane, getNearPlane()); }
    public void setFarPlane(float farPlane) {
        this.farPlane = clampFarPlane(farPlane, getNearPlane());
    }

    public float getFramingPadding() { return framingPadding; }
    public void setFramingPadding(float framingPadding) {
        if (Float.isFinite(framingPadding)) this.framingPadding = Math.clamp(framingPadding, 0.0f, 0.45f);
    }

    public float getTelephotoFov() { return telephotoFov; }
    public void setTelephotoFov(float telephotoFov) {
        if (Float.isFinite(telephotoFov)) this.telephotoFov = Math.clamp(telephotoFov, MIN_TELEPHOTO_FOV, MAX_TELEPHOTO_FOV);
    }

    public float getPullbackDistance() { return pullbackDistance; }
    public void setPullbackDistance(float pullbackDistance) {
        if (Float.isFinite(pullbackDistance)) this.pullbackDistance = Math.clamp(pullbackDistance, 16.0f, 4096.0f);
    }

    public float getSectionNearOffset() { return sectionNearOffset; }
    public void setSectionNearOffset(float sectionNearOffset) {
        if (Float.isFinite(sectionNearOffset)) this.sectionNearOffset = Math.clamp(sectionNearOffset, 0.0f, 512.0f);
    }

    public boolean isWaterSectionFillEnabled() { return waterSectionFillEnabled; }
    public void setWaterSectionFillEnabled(boolean enabled) { this.waterSectionFillEnabled = enabled; }

    public float getWaterSectionFillOpacity() { return waterSectionFillOpacity; }
    public void setWaterSectionFillOpacity(float opacity) {
        if (Float.isFinite(opacity)) this.waterSectionFillOpacity = Math.clamp(opacity, 0.10f, 0.90f);
    }

    public UUID getAlignedContainerId() { return alignedContainerId; }
    public void setAlignedContainerId(UUID alignedContainerId) { this.alignedContainerId = alignedContainerId; }

    public BlueprintOverlayConfig getBlueprintConfig() {
        if (blueprintConfig == null) blueprintConfig = new BlueprintOverlayConfig();
        return blueprintConfig;
    }

    public void setBlueprintConfig(BlueprintOverlayConfig blueprintConfig) {
        this.blueprintConfig = blueprintConfig != null ? blueprintConfig.copy() : new BlueprintOverlayConfig();
    }
}
