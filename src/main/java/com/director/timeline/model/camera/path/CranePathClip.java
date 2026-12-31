package com.director.timeline.model.camera.path;

import net.minecraft.util.math.Vec3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * CranePathClip - 升降路径片段
 * 
 * <p>实现"垂直升降"的摄像机路径。
 * 摄像机沿着垂直轴上下移动，用于升降镜头（Crane Shot）。
 * 
 * <p>设计语义：
 * <ul>
 *   <li>路径只影响 Y 坐标</li>
 *   <li>X / Z 永远来自进入时的摄像机位置</li>
 *   <li>LookAt 不变（构图稳定）</li>
 *   <li>起始点与前一段路径无缝衔接</li>
 * </ul>
 * 
 * <p>参数说明：
 * <ul>
 *   <li>heightDelta: 垂直移动距离（blocks），正 = 上升，负 = 下降</li>
 *   <li>alignStartToCurrentPosition: 是否在进入时对齐到当前摄像机位置</li>
 * </ul>
 * 
 * <p>数学实现：
 * <pre>
 * x(t) = startX
 * z(t) = startZ
 * y(t) = startY + heightDelta * t
 * </pre>
 * 
 * <p>其中 t ∈ [0,1] 是 clip 内的归一化时间。
 * LookAt 返回 null，表示"沿用上一帧 / 关键帧 LookAt"，保持构图稳定。
 * 
 * @author Director Team
 * @version 2.0
 */
public class CranePathClip extends CameraPathClip {
    
    private static final Logger LOGGER = LoggerFactory.getLogger(CranePathClip.class);

    /** 升降高度差的合理上下限（blocks），防止摄像机飞出世界 */
    private static final float MAX_HEIGHT_DELTA = 500.0f;

    /** 垂直移动距离（blocks），正 = 上升，负 = 下降 */
    private float heightDelta = 5.0f;
    
    /** 是否在进入时对齐到当前摄像机位置 */
    private boolean alignStartToCurrentPosition = true;
    
    // —— 运行期缓存（非常重要）——
    /** 起始位置（进入时捕获，包含完整的 X/Y/Z 坐标） */
    private Vec3d startPosition;

    /** 固化入口朝向（无 LookAt 目标时用于确定性预览与导出，替代旧式轨道级 Camera entry 关键帧） */
    private Float entryYaw;
    private Float entryPitch;
    
    /**
     * 构造函数
     * 
     * @param name 路径片段名称
     * @param startTime 开始时间（秒）
     * @param endTime 结束时间（秒）
     */
    public CranePathClip(String name, float startTime, float endTime) {
        super(name, startTime, endTime);
    }
    
    @Override
    public CameraPathType getPathType() {
        return CameraPathType.CRANE;
    }
    
    /**
     * ⭐ 当时间轴"刚进入"该 CranePathClip 时调用
     * 
     * <p>如果启用了对齐功能，会捕获当前摄像机位置作为起始点，
     * 实现与前一段路径的无缝接续。
     * 
     * <p>对齐逻辑：
     * <ul>
     *   <li>捕获进入时的完整位置（X/Y/Z）</li>
     *   <li>sample 阶段只改 Y，其它轴保持不变</li>
     *   <li>固定这些值（整个 Clip 生命周期不再变化）</li>
     * </ul>
     */
    @Override
    public void onEnter(CameraPathEnterContext ctx) {
        if (ctx == null) {
            return;
        }

        if (!alignStartToCurrentPosition && startPosition != null) {
            return;
        }

        alignFromContext(ctx);
    }

    /**
     * 从指定摄像机状态重新捕获升降路径起点。
     * 属性面板的手动对齐需要无视 alignStartToCurrentPosition 开关。
     */
    public void alignFromContext(CameraPathEnterContext ctx) {
        if (ctx == null || ctx.position == null) {
            return;
        }

        this.startPosition = ctx.position;
        if (Float.isFinite(ctx.yaw)) this.entryYaw = ctx.yaw;
        if (Float.isFinite(ctx.pitch)) this.entryPitch = Math.clamp(ctx.pitch, -89.5f, 89.5f);

        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[CranePathClip] onEnter() 起始位置: {}, 高度变化: {} blocks",
                    startPosition, heightDelta);
        }
    }
    
    @Override
    public CameraPathSample sample(float timeSeconds) {
        if (startPosition == null) {
            initializeFromCurrentCamera();
        }

        if (startPosition == null) {
            // 尚未初始化（理论上不会，但防御性编程）
            if (LOGGER.isWarnEnabled()) {
                LOGGER.warn("[CranePathClip] sample() 尚未初始化，返回 null");
            }
            return null;
        }
        
        float t = getEasedNormalizedTime(timeSeconds);
        return sampleAtNormalizedTime(t);
    }
    
    /**
     * 在归一化时间 [0,1] 处采样
     */
    private CameraPathSample sampleAtNormalizedTime(float t) {
        // 核心公式：只改变 Y 坐标
        double y = startPosition.y + heightDelta * t;
        
        Vec3d pos = new Vec3d(
            startPosition.x,
            y,
            startPosition.z
        );
        
        // LookAt 返回 null → 表示"沿用上一帧 / 关键帧 LookAt"
        // 这正是 Crane 的导演语义：升降但构图不变
        return new CameraPathSample(pos, null);
    }

    /** 路径终点（t=1） */
    public Vec3d getEndPosition() {
        if (startPosition == null) {
            return null;
        }
        return new Vec3d(startPosition.x, startPosition.y + heightDelta, startPosition.z);
    }

    public java.util.List<Vec3d> samplePathPositions() {
        return samplePathPositions(16);
    }

    public java.util.List<Vec3d> samplePathPositions(int minSampleCount) {
        java.util.List<Vec3d> points = new java.util.ArrayList<>();
        float duration = getEndTime() - getStartTime();
        if (duration <= 0) {
            return points;
        }
        int sampleCount = Math.max(1, Math.max(minSampleCount, (int) (duration * 10)));
        for (int i = 0; i <= sampleCount; i++) {
            float timeSeconds = getStartTime() + (duration * i) / sampleCount;
            CameraPathSample sample = sample(timeSeconds);
            if (sample != null) {
                points.add(sample.getPosition());
            }
        }
        return points;
    }

    /** 拖动起点：保持升降高度差不变，整体平移立柱 */
    public void applyStartEndpointDelta(Vec3d delta) {
        if (delta == null || delta.lengthSquared() < 1e-12) {
            return;
        }
        ensurePathInitialized();
        if (startPosition == null) {
            return;
        }
        startPosition = startPosition.add(delta);
        alignStartToCurrentPosition = false;
    }

    /** 拖动终点：仅调整垂直高度差 */
    public void applyEndEndpointDelta(Vec3d delta) {
        if (delta == null || Math.abs(delta.y) < 1e-6) {
            return;
        }
        ensurePathInitialized();
        float newHeightDelta = heightDelta + (float) delta.y;
        // ⭐ 限制在合理范围内，避免摄像机飞出世界
        if (Float.isFinite(newHeightDelta)) {
            heightDelta = Math.max(-MAX_HEIGHT_DELTA, Math.min(MAX_HEIGHT_DELTA, newHeightDelta));
        }
        alignStartToCurrentPosition = false;
    }

    /** Phase 2.9-C.4: 世界拾取或直接设置起点（保持垂直升降模型不变）。 */
    public void setStartPositionExplicit(Vec3d start) {
        if (start == null || !Double.isFinite(start.lengthSquared())) return;
        this.startPosition = start;
        this.alignStartToCurrentPosition = false;
    }

    /** Phase 2.9-C.4: 世界拾取或直接设置终点高度（沿用立柱 X/Z，仅更新垂直高度差）。 */
    public void setEndPositionExplicit(Vec3d end) {
        if (end == null || !Double.isFinite(end.lengthSquared())) return;
        ensurePathInitialized();
        if (startPosition == null) {
            this.startPosition = end;
            this.heightDelta = 0f;
            this.alignStartToCurrentPosition = false;
            return;
        }
        float deltaY = (float) (end.y - startPosition.y);
        if (Float.isFinite(deltaY)) {
            this.heightDelta = Math.max(-MAX_HEIGHT_DELTA, Math.min(MAX_HEIGHT_DELTA, deltaY));
        }
        this.alignStartToCurrentPosition = false;
    }

    /** Phase 2.9-C.4: 反向升降（交换起止高度，保留缓动/朝向/FOV 设置）。 */
    public boolean reverseMotion() {
        ensurePathInitialized();
        if (startPosition == null) return false;
        this.startPosition = new Vec3d(startPosition.x, startPosition.y + heightDelta, startPosition.z);
        this.heightDelta = -heightDelta;
        this.alignStartToCurrentPosition = false;
        return true;
    }

    private void ensurePathInitialized() {
        if (startPosition == null) {
            sample(getStartTime());
        }
    }
    
    // ========== Getter / Setter ==========
    
    public float getHeightDelta() {
        return heightDelta;
    }
    
    public void setHeightDelta(float heightDelta) {
        if (!Float.isFinite(heightDelta)) {
            return;
        }
        // ⭐ 限制在合理范围内，避免摄像机飞出世界
        this.heightDelta = Math.max(-MAX_HEIGHT_DELTA, Math.min(MAX_HEIGHT_DELTA, heightDelta));
    }
    
    public boolean isAlignStartToCurrentPosition() {
        return alignStartToCurrentPosition;
    }
    
    public void setAlignStartToCurrentPosition(boolean alignStartToCurrentPosition) {
        this.alignStartToCurrentPosition = alignStartToCurrentPosition;
    }
    
    /**
     * 获取当前缓存的起始位置（用于调试）
     */
    public Vec3d getStartPosition() {
        return startPosition;
    }

    /**
     * 用于复制/持久化恢复：直接设置已捕获的起始位置。
     * 若设置成功，建议同时将 alignStartToCurrentPosition 设为 false，避免进入时被覆盖。
     */
    public void setStartPosition(Vec3d startPosition) {
        this.startPosition = startPosition;
    }

    public Float getEntryYaw() {
        return entryYaw;
    }

    public void setEntryYaw(Float yaw) {
        this.entryYaw = (yaw != null && Float.isFinite(yaw)) ? yaw : null;
    }

    public Float getEntryPitch() {
        return entryPitch;
    }

    public void setEntryPitch(Float pitch) {
        this.entryPitch = (pitch != null && Float.isFinite(pitch)) ? Math.clamp(pitch, -89.5f, 89.5f) : null;
    }

    public boolean hasEntryOrientation() {
        return entryYaw != null && entryPitch != null && Float.isFinite(entryYaw) && Float.isFinite(entryPitch);
    }
    
    @Override
    public CameraPathClip copy() {
        CranePathClip copy = new CranePathClip(
                getName() + " (Copy)",
                getStartTime(),
                getEndTime()
        );
        copy.setHeightDelta(heightDelta);
        copy.setAlignStartToCurrentPosition(alignStartToCurrentPosition);
        if (startPosition != null) {
            copy.setStartPosition(startPosition);
        }
        copy.setEntryYaw(entryYaw);
        copy.setEntryPitch(entryPitch);
        copy.setEnabled(isEnabled());
        copy.setLookAtActorId(getLookAtActorId());
        if (getLookAtGroupId() != null) copy.setLookAtGroupId(getLookAtGroupId());
        copy.setFollowActorMovement(isFollowActorMovement());
        copy.setFovOverride(getFovOverride());
        copyProjectionTo(copy);
        copy.setMotionEasing(getMotionEasing());
        copy.setKeepLevelHorizon(isKeepLevelHorizon());
        return copy;
    }

    private void initializeFromCurrentCamera() {
        try {
            com.director.timeline.playback.camera.CameraSample currentSample =
                    com.director.timeline.playback.camera.CameraRuntime.getInstance().getCurrentSample();
            if (currentSample == null) {
                return;
            }
            alignFromContext(new CameraPathEnterContext(
                    currentSample.position(),
                    currentSample.yaw(),
                    currentSample.pitch()));
        } catch (Exception e) {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[CranePathClip] 无法从当前摄像机状态初始化", e);
            }
        }
    }
    
    @Override
    public String toString() {
        return String.format("CranePathClip{name='%s', time=[%.2f, %.2f], heightDelta=%.2f}",
                getName(), getStartTime(), getEndTime(), heightDelta);
    }
}
