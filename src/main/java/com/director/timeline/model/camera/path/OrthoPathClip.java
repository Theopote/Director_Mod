package com.director.timeline.model.camera.path;

import com.director.timeline.model.camera.CameraProjectionMode;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.UUID;

/**
 * OrthoPathClip — 正交投影摄像机片段（Phase 3.0）。
 *
 * <p>默认使用真正交投影（{@link CameraProjectionMode#TRUE_ORTHO}），同时支持用户切换至
 * 光影兼容超长焦伪正交（{@link CameraProjectionMode#SHADER_COMPAT_TELEPHOTO}）。
 * 内置四视图预设、包围盒一键对齐算法以及建筑图纸图框配置。</p>
 */
public class OrthoPathClip extends CameraPathClip {

    public static final float MIN_ORTHO_HALF_HEIGHT = 1.0f;
    public static final float MAX_ORTHO_HALF_HEIGHT = 512.0f;
    public static final float DEFAULT_ORTHO_HALF_HEIGHT = 16.0f;
    public static final float DEFAULT_TELEPHOTO_FOV = 2.0f;
    public static final float MIN_TELEPHOTO_FOV = 1.0f;
    public static final float MAX_TELEPHOTO_FOV = 5.0f;
    public static final float DEFAULT_FRAMING_PADDING = 0.15f;

    /** 默认固定为真正交模式，UI 提供选项与 Iris 光影兼容提示。 */
    private CameraProjectionMode projectionMode = CameraProjectionMode.TRUE_ORTHO;
    private OrthoViewPreset viewPreset = OrthoViewPreset.AXONOMETRIC_SW;

    /** 视口中心目标点（世界坐标）。 */
    private Vec3d targetCenter = Vec3d.ZERO;
    private float yaw = OrthoViewPreset.AXONOMETRIC_SW.defaultYaw();
    private float pitch = OrthoViewPreset.AXONOMETRIC_SW.defaultPitch();

    /** 正交视口半高（单位：Minecraft 方块 / 米）。画面总高度严格等于 2 * orthoHalfHeight。 */
    private float orthoHalfHeight = DEFAULT_ORTHO_HALF_HEIGHT;
    /** 可选结尾视口半高（NaN 表示不缩放，保持恒定画幅）。 */
    private float endOrthoHalfHeight = Float.NaN;

    /** 一键对齐包围盒时的安全留白比例（0.0 ~ 0.45）。 */
    private float framingPadding = DEFAULT_FRAMING_PADDING;
    /** 光影兼容超长焦模式的等效 FOV（度）。 */
    private float telephotoFov = DEFAULT_TELEPHOTO_FOV;
    /** 真正交相机沿反方向退距（保证位于建筑包围盒外侧，防止视锥误剔除）。 */
    private float pullbackDistance = 64.0f;
    /** 剖面视图近裁剪面偏移（0 表示默认近裁剪面；正值向目标推进）。 */
    private float sectionNearOffset = 0.0f;
    /** 可选关联容器 ID（用于记录上次一键对齐目标）。 */
    private UUID alignedContainerId;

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
        // 正交片段由显式目标中心与视图角度驱动，若尚未设定中心则沿用入口位置作为初始中心。
        if (targetCenter == null && context != null && context.position != null) {
            targetCenter = context.position;
        }
    }

    @Override
    public CameraPathSample sample(float timeSeconds) {
        Vec3d camPos = computeCameraPosition(timeSeconds);
        Vec3d center = getTargetCenter();
        return new CameraPathSample(camPos, center);
    }

    /** 采样指定时间点的有效正交视口半高（支持可选首尾平滑缩放）。 */
    public float sampleOrthoHalfHeight(float timeSeconds) {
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
        Vec3d forward = OrthoViewPreset.forwardFromYawPitch(yaw, pitch);
        double distance = computeEffectiveDistance(timeSeconds);
        return getTargetCenter().subtract(forward.multiply(distance));
    }

    /** 计算当前投影模式下相机距目标中心的有效距离。 */
    public double computeEffectiveDistance(float timeSeconds) {
        float halfH = sampleOrthoHalfHeight(timeSeconds);
        if (getProjectionMode() == CameraProjectionMode.SHADER_COMPAT_TELEPHOTO) {
            double halfFovRad = Math.toRadians(getTelephotoFov() * 0.5);
            double tanHalf = Math.tan(halfFovRad);
            double dist = halfH / Math.max(1e-5, tanHalf);
            return Math.max(Math.max(16.0, pullbackDistance), dist);
        }
        return Math.max(16.0, pullbackDistance);
    }

    /** 计算当前投影模式下的安全近裁剪面距离。 */
    public float computeNearPlane(float timeSeconds) {
        double dist = computeEffectiveDistance(timeSeconds);
        if (getProjectionMode() == CameraProjectionMode.SHADER_COMPAT_TELEPHOTO) {
            double span = Math.max(32.0, pullbackDistance);
            double baseNear = Math.max(0.5, dist - span);
            return (float) Math.max(0.1, baseNear + Math.max(0.0f, sectionNearOffset));
        }
        return (float) Math.max(0.05, 0.1 + Math.max(0.0f, sectionNearOffset));
    }

    /** 计算当前投影模式下的安全远裁剪面距离。 */
    public float computeFarPlane(float timeSeconds) {
        double dist = computeEffectiveDistance(timeSeconds);
        double span = Math.max(128.0, pullbackDistance * 2.5);
        return (float) Math.max(computeNearPlane(timeSeconds) + 64.0, dist + span);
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

    /**
     * 一键对齐世界包围盒（容器或选区）：
     * 将 8 个顶点投影到当前视图基向量 {@code (right, up, forward)} 上，
     * 精确计算中心点、安全退距与带留白的正交视口半高。
     *
     * @param bounds      目标世界包围盒
     * @param aspectRatio 画幅宽高比（如 16/9 ≈ 1.7778），必须 > 0
     */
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
        this.targetCenter = center;
        this.orthoHalfHeight = clampHalfHeight((float) Math.max(MIN_ORTHO_HALF_HEIGHT, requiredHalfH));
        this.endOrthoHalfHeight = Float.NaN;
        this.pullbackDistance = (float) Math.max(32.0, maxF + 32.0);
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
        copy.projectionMode = this.projectionMode;
        copy.viewPreset = this.viewPreset;
        copy.targetCenter = this.targetCenter;
        copy.yaw = this.yaw;
        copy.pitch = this.pitch;
        copy.orthoHalfHeight = this.orthoHalfHeight;
        copy.endOrthoHalfHeight = this.endOrthoHalfHeight;
        copy.framingPadding = this.framingPadding;
        copy.telephotoFov = this.telephotoFov;
        copy.pullbackDistance = this.pullbackDistance;
        copy.sectionNearOffset = this.sectionNearOffset;
        copy.alignedContainerId = this.alignedContainerId;
        copy.blueprintConfig = this.blueprintConfig != null ? this.blueprintConfig.copy() : new BlueprintOverlayConfig();
        return copy;
    }

    private static float clampHalfHeight(float value) {
        if (!Float.isFinite(value)) return DEFAULT_ORTHO_HALF_HEIGHT;
        return Math.clamp(value, MIN_ORTHO_HALF_HEIGHT, MAX_ORTHO_HALF_HEIGHT);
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
        this.targetCenter = targetCenter != null ? targetCenter : Vec3d.ZERO;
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
        if (Float.isFinite(pullbackDistance)) this.pullbackDistance = Math.clamp(pullbackDistance, 16.0f, 2048.0f);
    }

    public float getSectionNearOffset() { return sectionNearOffset; }
    public void setSectionNearOffset(float sectionNearOffset) {
        if (Float.isFinite(sectionNearOffset)) this.sectionNearOffset = Math.clamp(sectionNearOffset, 0.0f, 512.0f);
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
