package com.director.timeline.playback.camera;

import com.director.timeline.model.camera.CameraKeyframe;
import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * TimelineCameraPathManager v1.0
 *
 * 负责：
 *  - 维护摄像机关键帧列表
 *  - 根据 SegmentInterpolation 对关键帧进行插值
 *  - 生成用于调试渲染的轨迹采样点
 *  - 作为 Timeline / Renderer / DebugRenderer 之间的“相机轨迹单一真相源”
 */
public final class TimelineCameraPathManager {

    /** 位置段插值算法。 */
    private enum SegmentInterpolation {
        LINEAR,
        CATMULL_ROM,
        BEZIER,
        STEP
    }

    /** 排序后的关键帧列表（时间线上的绝对真相） */
    private final List<CameraKeyframe> keyframes = new ArrayList<>();

    /** 全局默认轨迹类型 */
    private SegmentInterpolation defaultInterpolation = SegmentInterpolation.CATMULL_ROM;

    /** Phase 2.9-C.2: 是否启用非线性区间等弧长采样（不改变空间几何形状，仅重映射曲线参数） */
    private boolean uniformArcLength = false;

    public boolean isUniformArcLength() {
        return uniformArcLength;
    }

    public void setUniformArcLength(boolean uniformArcLength) {
        this.uniformArcLength = uniformArcLength;
    }

    // ======================= 每区间弧长查表缓存（延迟按需构建） =======================
    private static final int ARC_LENGTH_SAMPLES = 32;
    private final List<float[]> segmentArcLengths = new ArrayList<>();
    private boolean arcLengthDirty = true;
    private int arcLengthBuildCount = 0;

    /** 测试观测接口：弧长表实际构建次数，验证不会每帧重复构建。 */
    public int getArcLengthBuildCount() {
        return arcLengthBuildCount;
    }

    public boolean setDefaultInterpolation(CameraKeyframe.SegmentPathType interpolation) {
        CameraKeyframe.SegmentPathType safe = interpolation != null
                ? interpolation
                : CameraKeyframe.SegmentPathType.CATMULL_ROM;
        var resolved = switch (safe) {
            case LINEAR -> SegmentInterpolation.LINEAR;
            case BEZIER -> SegmentInterpolation.BEZIER;
            case STEP, HOLD -> SegmentInterpolation.STEP;
            case CATMULL_ROM, DEFAULT -> SegmentInterpolation.CATMULL_ROM;
        };
        if (defaultInterpolation == resolved) return false;
        defaultInterpolation = resolved;
        markPathDirty();
        return true;
    }

    // ======================= 可视化采样缓存 =======================
    /** 调试轨迹采样点缓存（世界坐标）。仅用于可视化渲染，不参与实际采样。 */
    private final List<Vec3d> cachedPathPoints = new ArrayList<>();
    /** 轨迹缓存是否失效 */
    private boolean pathDirty = true;
    /** 每一段的最小采样数量 */
    private static final int MIN_SEGMENT_SAMPLES = 8;
    /** 最大总采样数量（防止 debug 渲染过于夸张） */
    private static final int MAX_TOTAL_SAMPLES = 512;

    // ======================= 基础管理 =======================

    /**
     * 设置关键帧列表（会进行时间排序）。
     * 调用后会自动标记轨迹缓存为 dirty。
     */
    public void setKeyframes(Collection<CameraKeyframe> frames) {
        keyframes.clear();
        if (frames != null && !frames.isEmpty()) {
            keyframes.addAll(frames);
            keyframes.sort(Comparator.comparingDouble(CameraKeyframe::getTime));
        }
        pathDirty = true;
        invalidateArcLengthCache();
    }

    private void invalidateArcLengthCache() {
        arcLengthDirty = true;
        segmentArcLengths.clear();
    }

    public List<CameraKeyframe> getKeyframes() {
        return Collections.unmodifiableList(keyframes);
    }

    public boolean isEmpty() {
        return keyframes.isEmpty();
    }

    // ======================= 采样主入口 =======================

    /**
     * 在给定时间采样摄像机状态。
     *
     * @param timeSeconds 时间（秒）
     * @return 若没有关键帧则返回 empty，否则返回插值后的 CameraSample
     */
    public Optional<CameraSample> sample(float timeSeconds) {
        if (keyframes.isEmpty()) {
            return Optional.empty();
        }

        if (keyframes.size() == 1) {
            return Optional.of(toSample(keyframes.getFirst()));
        }

        // STEP 全局模式


        // 找到 time 所在的关键帧区间 [prev, next]
        int nextIndex = findNextKeyframeIndex(timeSeconds);
        int prevIndex = nextIndex - 1;

        if (prevIndex < 0) {
            // 在第一个关键帧之前，直接贴第一个
            return Optional.of(toSample(keyframes.getFirst()));
        }
        if (nextIndex >= keyframes.size()) {
            // 超出最后一帧之后，贴最后一帧
            return Optional.of(toSample(keyframes.getLast()));
        }

        CameraKeyframe k0 = keyframes.get(prevIndex);
        CameraKeyframe k1 = keyframes.get(nextIndex);

        float t0 = k0.getTime();
        float t1 = k1.getTime();
        if (t1 <= t0 + 1e-6f) {
            return Optional.of(toSample(k0));
        }

        float localT = (timeSeconds - t0) / (t1 - t0);
        localT = clamp01(localT);

        // ⭐ 每段使用"起始"关键帧（k0）的 SegmentPathType 决定插值方式
        SegmentInterpolation segmentType = resolveSegmentType(k0, k1);

        // HOLD：从当前关键帧起，强制阶梯（保持当前值）
        if (safeKeyType(k0) == CameraKeyframe.KeyType.HOLD || segmentType == SegmentInterpolation.STEP) {
            return Optional.of(toSample(k0));
        }

        // Phase 2.9-C.2: 路径、旋转与时间缓动职责分离
        // 1) 时间缓动（TimeEasing）仅应用一次：localT -> easedT
        CameraKeyframe.TimeEasing timeEasing = k0.getTimeEasing();
        float easedT = timeEasing.apply(localT);
        boolean externalEasingApplied = timeEasing != CameraKeyframe.TimeEasing.LINEAR;
        // 2) 若启用区间等弧长模式，仅对非线性空间曲线将 easedT 映射为等弧长参数 posU
        float posU = (uniformArcLength
                && (segmentType == SegmentInterpolation.CATMULL_ROM || segmentType == SegmentInterpolation.BEZIER))
                ? mapArcLengthToParam(prevIndex, easedT)
                : easedT;

        return switch (segmentType) {
            case LINEAR -> Optional.of(sampleLinear(prevIndex, nextIndex, easedT, externalEasingApplied));
            case CATMULL_ROM -> Optional.of(sampleCatmullRom(prevIndex, nextIndex, posU, easedT, externalEasingApplied));
            case BEZIER -> Optional.of(sampleBezier(prevIndex, nextIndex, posU, easedT, externalEasingApplied));
            default -> throw new IllegalStateException("Unexpected value: " + segmentType);
        };
    }

    /**
     * Phase 2.9-C.3: 仅采样空间位置（遵循 TimeEasing 与等弧长设置，不分配旋转/FOV 以外的额外状态）。
     */
    public Vec3d samplePositionOnly(float timeSeconds) {
        if (keyframes.isEmpty()) {
            return null;
        }
        if (keyframes.size() == 1) {
            return vec(keyframes.getFirst().getPosition());
        }
        int nextIndex = findNextKeyframeIndex(timeSeconds);
        int prevIndex = nextIndex - 1;
        if (prevIndex < 0) {
            return vec(keyframes.getFirst().getPosition());
        }
        if (nextIndex >= keyframes.size()) {
            return vec(keyframes.getLast().getPosition());
        }
        CameraKeyframe k0 = keyframes.get(prevIndex);
        CameraKeyframe k1 = keyframes.get(nextIndex);
        float t0 = k0.getTime();
        float t1 = k1.getTime();
        if (t1 <= t0 + 1e-6f) {
            return vec(k0.getPosition());
        }
        float localT = clamp01((timeSeconds - t0) / (t1 - t0));
        SegmentInterpolation segmentType = resolveSegmentType(k0, k1);
        if (safeKeyType(k0) == CameraKeyframe.KeyType.HOLD || segmentType == SegmentInterpolation.STEP) {
            return vec(k0.getPosition());
        }
        float easedT = k0.getTimeEasing().apply(localT);
        float posU = (uniformArcLength
                && (segmentType == SegmentInterpolation.CATMULL_ROM || segmentType == SegmentInterpolation.BEZIER))
                ? mapArcLengthToParam(prevIndex, easedT)
                : easedT;
        return evaluateSegmentPosition(prevIndex, posU);
    }

    /**
     * Phase 2.9-C.3: 确定性采样空间路径前向切线（支持前视时间 lookAheadSeconds）。
     * <ul>
     *   <li>路径首尾采用单侧差分，中间采用中心差分；</li>
     *   <li>直接在空间曲线参数 u 上求切线，不因 TimeEasing 在端点导数为 0 而退化，也不因反向拖动时间线翻转方向；</li>
     *   <li>零长度路径或 HOLD/STEP 段返回 {@code null}，由调用方使用确定性回退姿态。</li>
     * </ul>
     */
    public Vec3d samplePathTangent(float timeSeconds, float lookAheadSeconds) {
        if (keyframes.size() < 2 || !Float.isFinite(timeSeconds)) {
            return null;
        }
        float tFirst = keyframes.getFirst().getTime();
        float tLast = keyframes.getLast().getTime();
        float clampedT = Math.max(tFirst, Math.min(tLast, timeSeconds));

        // 1. 前视目标方向（当 lookAheadSeconds > 0 且前方存在有效位移时）
        if (Float.isFinite(lookAheadSeconds) && lookAheadSeconds > 1e-4f && clampedT < tLast - 1e-5f) {
            Vec3d posNow = samplePositionOnly(clampedT);
            Vec3d posAhead = samplePositionOnly(Math.min(tLast, clampedT + lookAheadSeconds));
            if (posNow != null && posAhead != null) {
                Vec3d aheadDir = posAhead.subtract(posNow);
                if (Double.isFinite(aheadDir.lengthSquared()) && aheadDir.lengthSquared() >= 1e-10) {
                    return aheadDir;
                }
            }
        }

        // 2. 精确几何切线（按空间参数 u 差分，完全独立于时间推进方向）
        int segIndex;
        float posU;
        if (clampedT <= tFirst + 1e-6f) {
            segIndex = 0;
            posU = 0f;
        } else if (clampedT >= tLast - 1e-6f) {
            segIndex = keyframes.size() - 2;
            posU = 1f;
        } else {
            int nextIndex = findNextKeyframeIndex(clampedT);
            segIndex = Math.max(0, Math.min(keyframes.size() - 2, nextIndex - 1));
            CameraKeyframe k0 = keyframes.get(segIndex);
            CameraKeyframe k1 = keyframes.get(segIndex + 1);
            float t0 = k0.getTime();
            float t1 = k1.getTime();
            float localT = (t1 > t0 + 1e-6f) ? clamp01((clampedT - t0) / (t1 - t0)) : 0f;
            SegmentInterpolation segType = resolveSegmentType(k0, k1);
            if (safeKeyType(k0) == CameraKeyframe.KeyType.HOLD || segType == SegmentInterpolation.STEP) {
                return null;
            }
            float easedT = k0.getTimeEasing().apply(localT);
            posU = (uniformArcLength
                    && (segType == SegmentInterpolation.CATMULL_ROM || segType == SegmentInterpolation.BEZIER))
                    ? mapArcLengthToParam(segIndex, easedT)
                    : easedT;
        }

        CameraKeyframe k0 = keyframes.get(segIndex);
        CameraKeyframe k1 = keyframes.get(segIndex + 1);
        SegmentInterpolation segType = resolveSegmentType(k0, k1);
        if (safeKeyType(k0) == CameraKeyframe.KeyType.HOLD || segType == SegmentInterpolation.STEP) {
            return null;
        }

        final float eps = 1e-3f;
        float u0 = Math.max(0f, posU - eps);
        float u1 = Math.min(1f, posU + eps);
        if (u1 <= u0 + 1e-6f) {
            return null;
        }
        Vec3d pA = evaluateSegmentPosition(segIndex, u0);
        Vec3d pB = evaluateSegmentPosition(segIndex, u1);
        Vec3d tangent = pB.subtract(pA);
        if (!Double.isFinite(tangent.lengthSquared()) || tangent.lengthSquared() < 1e-10) {
            return null;
        }
        return tangent;
    }

    /** 测量第 segIndex 个区间 [k_i, k_{i+1}] 的空间曲线弧长（延迟缓存）。 */
    public float measureSegmentArcLength(int segIndex) {
        if (segIndex < 0 || segIndex + 1 >= keyframes.size()) {
            return 0f;
        }
        CameraKeyframe k0 = keyframes.get(segIndex);
        CameraKeyframe k1 = keyframes.get(segIndex + 1);
        SegmentInterpolation segType = resolveSegmentType(k0, k1);
        if (safeKeyType(k0) == CameraKeyframe.KeyType.HOLD || segType == SegmentInterpolation.STEP) {
            return 0f;
        }
        float[] table = ensureArcLengthTable(segIndex);
        return table != null ? table[ARC_LENGTH_SAMPLES] : 0f;
    }

    private float mapArcLengthToParam(int segIndex, float s) {
        if (s <= 0f) return 0f;
        if (s >= 1f) return 1f;
        float[] table = ensureArcLengthTable(segIndex);
        if (table == null) return s;
        float total = table[ARC_LENGTH_SAMPLES];
        if (!Float.isFinite(total) || total <= 1e-6f) {
            return s;
        }
        float target = s * total;
        int lo = 0;
        int hi = ARC_LENGTH_SAMPLES;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (table[mid] <= target) lo = mid;
            else hi = mid;
        }
        float lenLo = table[lo];
        float lenHi = table[hi];
        float segLen = lenHi - lenLo;
        float frac = segLen > 1e-7f ? clamp01((target - lenLo) / segLen) : 0f;
        return clamp01((lo + frac) / (float) ARC_LENGTH_SAMPLES);
    }

    private float[] ensureArcLengthTable(int segIndex) {
        int segCount = Math.max(0, keyframes.size() - 1);
        if (segIndex < 0 || segIndex >= segCount) {
            return null;
        }
        if (arcLengthDirty) {
            segmentArcLengths.clear();
            for (int i = 0; i < segCount; i++) {
                segmentArcLengths.add(null);
            }
            arcLengthDirty = false;
        }
        float[] existing = segmentArcLengths.get(segIndex);
        if (existing != null) {
            return existing;
        }
        float[] table = buildArcLengthTable(segIndex);
        segmentArcLengths.set(segIndex, table);
        arcLengthBuildCount++;
        return table;
    }

    private float[] buildArcLengthTable(int segIndex) {
        float[] table = new float[ARC_LENGTH_SAMPLES + 1];
        table[0] = 0f;
        Vec3d prev = evaluateSegmentPosition(segIndex, 0f);
        double accum = 0.0;
        for (int i = 1; i <= ARC_LENGTH_SAMPLES; i++) {
            float u = i / (float) ARC_LENGTH_SAMPLES;
            Vec3d cur = evaluateSegmentPosition(segIndex, u);
            double step = prev.distanceTo(cur);
            if (Double.isFinite(step) && step > 0.0) {
                accum += step;
            }
            table[i] = (float) accum;
            prev = cur;
        }
        return table;
    }

    private Vec3d evaluateSegmentPosition(int prevIndex, float u) {
        int nextIndex = prevIndex + 1;
        CameraKeyframe k0 = keyframes.get(prevIndex);
        CameraKeyframe k1 = keyframes.get(nextIndex);
        SegmentInterpolation segType = resolveSegmentType(k0, k1);
        if (safeKeyType(k0) == CameraKeyframe.KeyType.HOLD || segType == SegmentInterpolation.STEP) {
            return vec(k0.getPosition());
        }
        return switch (segType) {
            case LINEAR -> lerp(vec(k0.getPosition()), vec(k1.getPosition()), u);
            case CATMULL_ROM -> {
                CameraKeyframe p0 = resolveTangentPrev(prevIndex);
                CameraKeyframe p3 = resolveTangentNext(nextIndex);
                if (safeKeyType(k0) == CameraKeyframe.KeyType.CORNER) p0 = k0;
                if (safeKeyType(k1) == CameraKeyframe.KeyType.CORNER) p3 = k1;
                yield catmullRom(vec(p0.getPosition()), vec(k0.getPosition()), vec(k1.getPosition()), vec(p3.getPosition()), u);
            }
            case BEZIER -> {
                CameraKeyframe p0 = resolveTangentPrev(prevIndex);
                CameraKeyframe p3 = resolveTangentNext(nextIndex);
                if (safeKeyType(k0) == CameraKeyframe.KeyType.CORNER) p0 = k0;
                if (safeKeyType(k1) == CameraKeyframe.KeyType.CORNER) p3 = k1;
                Vec3d P0 = vec(k0.getPosition());
                Vec3d P3 = vec(k1.getPosition());
                Vec3d C1 = resolveHandleOut(p0, k0, k1, computeAutoOutHandle(p0, k0, k1));
                Vec3d C2 = resolveHandleIn(k0, k1, p3, computeAutoInHandle(k0, k1, p3));
                yield cubicBezier(P0, C1, C2, P3, u);
            }
            default -> vec(k0.getPosition());
        };
    }

    // ======================= 各种采样实现 =======================

    /** 找到“当前时间处于其后方”的关键帧索引，若超出范围返回 keyframes.size()。 */
    private int findNextKeyframeIndex(float timeSeconds) {
        for (int i = 0; i < keyframes.size(); i++) {
            if (timeSeconds < keyframes.get(i).getTime()) {
                return i;
            }
        }
        return keyframes.size();
    }

    private CameraSample sampleLinear(int prevIndex, int nextIndex, float t, boolean externalEasingApplied) {
        CameraKeyframe k0 = keyframes.get(prevIndex);
        CameraKeyframe k1 = keyframes.get(nextIndex);
        Vec3d p0 = vec(k0.getPosition());
        Vec3d p1 = vec(k1.getPosition());
        Vec3d pos = lerp(p0, p1, t);

        Vector3f rot = interpolateRotation(k0, k1, t, resolveRotationInterpolation(k0, k1),
                resolveTangentPrev(prevIndex),
                resolveTangentNext(nextIndex), externalEasingApplied);

        float fov0 = safeFov(k0.getFov());
        float fov1 = safeFov(k1.getFov());
        float fov = lerpFloat(fov0, fov1, t);

        float near = lerpFloat(safeNear(k0.getNearPlane()), safeNear(k1.getNearPlane()), t);
        float far  = lerpFloat(
                safeFar(k0.getNearPlane(), k0.getFarPlane()),
                safeFar(k1.getNearPlane(), k1.getFarPlane()),
                t
        );

        DofState dof = interpolateDof(
                k0.isDepthOfFieldEnabled(), k0.getFocusDistance(), k0.getAperture(),
                k1.isDepthOfFieldEnabled(), k1.getFocusDistance(), k1.getAperture(),
                t);

        return new CameraSample(pos, rot.y, rot.x, rot.z, fov, near, far, dof.enabled(), dof.focus(), dof.aperture());
    }

    /**
     * Catmull-Rom 样条插值。
     *
     * 使用 prevIndex/nextIndex 作为当前段，自动查找 p0/p3 作为前后控制点。
     */
    private CameraSample sampleCatmullRom(int prevIndex, int nextIndex, float posU, float t, boolean externalEasingApplied) {
        CameraKeyframe p0 = resolveTangentPrev(prevIndex);
        CameraKeyframe p1 = keyframes.get(prevIndex);
        CameraKeyframe p2 = keyframes.get(nextIndex);
        CameraKeyframe p3 = resolveTangentNext(nextIndex);

        // CORNER：在 p1/p2 处打断切线，形成锐角
        if (safeKeyType(p1) == CameraKeyframe.KeyType.CORNER) {
            p0 = p1;
        }
        if (safeKeyType(p2) == CameraKeyframe.KeyType.CORNER) {
            p3 = p2;
        }

        Vec3d pos0 = vec(p0.getPosition());
        Vec3d pos1 = vec(p1.getPosition());
        Vec3d pos2 = vec(p2.getPosition());
        Vec3d pos3 = vec(p3.getPosition());
        Vec3d pos = catmullRom(pos0, pos1, pos2, pos3, posU);

        // 旋转曲线独立选择，可使用相邻关键帧计算切线
        Vector3f rot = interpolateRotation(p1, p2, t, resolveRotationInterpolation(p1, p2), p0, p3, externalEasingApplied);

        float fov1 = safeFov(p1.getFov());
        float fov2 = safeFov(p2.getFov());
        float fov = lerpFloat(fov1, fov2, t);

        float near = safeNear(catmullRomFloat(
                safeNear(p0.getNearPlane()),
                safeNear(p1.getNearPlane()),
                safeNear(p2.getNearPlane()),
                safeNear(p3.getNearPlane()),
                t
        ));

        float far = safeFar(near, catmullRomFloat(
                safeFar(p0.getNearPlane(), p0.getFarPlane()),
                safeFar(p1.getNearPlane(), p1.getFarPlane()),
                safeFar(p2.getNearPlane(), p2.getFarPlane()),
                safeFar(p3.getNearPlane(), p3.getFarPlane()),
                t
        ));

        DofState dof = interpolateDof(
                p1.isDepthOfFieldEnabled(), p1.getFocusDistance(), p1.getAperture(),
                p2.isDepthOfFieldEnabled(), p2.getFocusDistance(), p2.getAperture(),
                t);

        return new CameraSample(pos, rot.y, rot.x, rot.z, fov, near, far, dof.enabled(), dof.focus(), dof.aperture());
    }

    /**
     * Bezier 采样（自动控制柄）。
     *
     * 仅对位置进行 cubic Bezier 插值；旋转/FOV/DOF 使用线性插值。
     */
    private CameraSample sampleBezier(int prevIndex, int nextIndex, float posU, float t, boolean externalEasingApplied) {
        CameraKeyframe p0 = resolveTangentPrev(prevIndex);
        CameraKeyframe p1 = keyframes.get(prevIndex);
        CameraKeyframe p2 = keyframes.get(nextIndex);
        CameraKeyframe p3 = resolveTangentNext(nextIndex);

        if (safeKeyType(p1) == CameraKeyframe.KeyType.CORNER) {
            p0 = p1;
        }
        if (safeKeyType(p2) == CameraKeyframe.KeyType.CORNER) {
            p3 = p2;
        }

        Vec3d P0 = vec(p1.getPosition());
        Vec3d P3 = vec(p2.getPosition());

        Vec3d autoOut = computeAutoOutHandle(p0, p1, p2);
        Vec3d autoIn  = computeAutoInHandle(p1, p2, p3);

        // 手动控制柄优先（MANUAL_BEZIER）
        Vec3d C1 = resolveHandleOut(p0, p1, p2, autoOut);
        Vec3d C2 = resolveHandleIn(p1, p2, p3, autoIn);

        Vec3d pos = cubicBezier(P0, C1, C2, P3, posU);

        // 旋转插值（使用四元数）
        Vector3f rot = interpolateRotation(p1, p2, t, resolveRotationInterpolation(p1, p2), p0, p3, externalEasingApplied);

        float fov0 = safeFov(p1.getFov());
        float fov1 = safeFov(p2.getFov());
        float fov = lerpFloat(fov0, fov1, t);

        float near = lerpFloat(safeNear(p1.getNearPlane()), safeNear(p2.getNearPlane()), t);
        float far  = lerpFloat(
                safeFar(p1.getNearPlane(), p1.getFarPlane()),
                safeFar(p2.getNearPlane(), p2.getFarPlane()),
                t
        );

        DofState dof = interpolateDof(
                p1.isDepthOfFieldEnabled(), p1.getFocusDistance(), p1.getAperture(),
                p2.isDepthOfFieldEnabled(), p2.getFocusDistance(), p2.getAperture(),
                t);

        return new CameraSample(pos, rot.y, rot.x, rot.z, fov, near, far, dof.enabled(), dof.focus(), dof.aperture());
    }

    // ======================= 调试轨迹采样 =======================

    /**
     * 获取用于调试渲染的路径采样点（世界坐标）。
     *
     * 该列表是内部缓存的不可修改视图；如关键帧或路径类型有变化，会自动重新生成。
     */
    public List<Vec3d> getPathPointsForDebug() {
        if (!pathDirty && !cachedPathPoints.isEmpty()) {
            return Collections.unmodifiableList(cachedPathPoints);
        }

        cachedPathPoints.clear();

        if (keyframes.size() < 2) {
            pathDirty = false;
            return Collections.unmodifiableList(cachedPathPoints);
        }

        // Phase 2.9-C.2: 调试轨迹按纯空间几何参数 u 均匀采样，完全独立于 TimeEasing 与 SpeedMode，
        // 确保修改时间缓动或速度模式不会改变空间曲线几何形状。
        int segCount = keyframes.size() - 1;
        int samplesPerSeg = Math.max(MIN_SEGMENT_SAMPLES, Math.min(32, MAX_TOTAL_SAMPLES / Math.max(1, segCount)));
        for (int seg = 0; seg < segCount; seg++) {
            int startStep = (seg == 0) ? 0 : 1;
            for (int step = startStep; step <= samplesPerSeg; step++) {
                float u = step / (float) samplesPerSeg;
                cachedPathPoints.add(evaluateSegmentPosition(seg, u));
            }
        }

        pathDirty = false;
        return Collections.unmodifiableList(cachedPathPoints);
    }

    public void markPathDirty() {
        this.pathDirty = true;
        invalidateArcLengthCache();
    }

    /** 调试用：获取所有 Bezier 段的控制点（世界坐标）。 */
    public List<BezierDebugSegment> getBezierSegmentsForDebug() {
        List<BezierDebugSegment> list = new ArrayList<>();
        if (keyframes.size() < 2) {
            return list;
        }
        for (int i = 0; i < keyframes.size() - 1; i++) {
            CameraKeyframe k0 = keyframes.get(i);
            CameraKeyframe k1 = keyframes.get(i + 1);
            SegmentInterpolation seg = resolveSegmentType(k0, k1);
            if (seg != SegmentInterpolation.BEZIER) {
                continue;
            }
            int i0 = Math.max(0, i - 1);
            int i3 = Math.min(keyframes.size() - 1, i + 2);
            CameraKeyframe p0 = keyframes.get(i0);
            CameraKeyframe p3 = keyframes.get(i3);

            Vec3d P0 = vec(k0.getPosition());
            Vec3d P3 = vec(k1.getPosition());

            Vec3d autoOut = computeAutoOutHandle(p0, k0, k1);
            Vec3d autoIn  = computeAutoInHandle(k0, k1, p3);

            Vec3d C1 = resolveHandleOut(p0, k0, k1, autoOut);
            Vec3d C2 = resolveHandleIn(k0, k1, p3, autoIn);

            list.add(new BezierDebugSegment(P0, C1, C2, P3));
        }
        return list;
    }

    // ======================= 辅助（段类型选择 & 手柄） =======================

    /**
     * ⭐ 解析关键帧的段类型
     * 
     * <p>关键帧的 SegmentPathType 优先于全局 defaultInterpolation：
     * <ul>
     *   <li>如果关键帧设置了 LINEAR / CATMULL_ROM / BEZIER / STEP / HOLD，使用该设置</li>
     *   <li>DEFAULT 段在任一端为手动贝塞尔时使用贝塞尔，否则使用全局默认类型</li>
     * </ul>
     * 
     * <p>这确保了属性面板和右键菜单对插值类型的修改会立即生效。
     */
    private SegmentInterpolation resolveSegmentType(CameraKeyframe k0, CameraKeyframe k1) {
        if (k0 == null) return defaultInterpolation;
        return switch (k0.getSegmentType()) {
            case DEFAULT -> safeKeyType(k0) == CameraKeyframe.KeyType.MANUAL_BEZIER
                    || safeKeyType(k1) == CameraKeyframe.KeyType.MANUAL_BEZIER
                    ? SegmentInterpolation.BEZIER : defaultInterpolation;
            case LINEAR -> SegmentInterpolation.LINEAR;
            case CATMULL_ROM -> SegmentInterpolation.CATMULL_ROM;
            case BEZIER -> SegmentInterpolation.BEZIER;
            case STEP, HOLD -> SegmentInterpolation.STEP;
        };
    }

    private CameraKeyframe.KeyType safeKeyType(CameraKeyframe kf) {
        CameraKeyframe.KeyType type = kf.getKeyType();
        return type != null ? type : CameraKeyframe.KeyType.STANDARD;
    }

    private CameraKeyframe.RotationInterpolation safeRotType(CameraKeyframe k) {
        CameraKeyframe.RotationInterpolation type = k.getRotationInterpolation();
        return type != null ? type : CameraKeyframe.RotationInterpolation.DEFAULT;
    }

    /**
     * ⭐ 解析关键帧的旋转插值类型
     * 
     * <p>关键帧的 RotationInterpolation 优先：
     * <ul>
     *   <li>如果关键帧明确设置了旋转插值类型（LINEAR / BEZIER / CATMULL_ROM / STEP），使用该设置</li>
     *   <li>如果关键帧设置为 DEFAULT，则根据位置段类型（SegmentPathType）自动推导</li>
     * </ul>
     * 
     * <p>这确保了旋转插值与位置插值可以独立设置，也支持"跟随位置段类型"的默认行为。
     */
    private CameraKeyframe.RotationInterpolation resolveRotationInterpolation(CameraKeyframe k0, CameraKeyframe k1) {
        CameraKeyframe.RotationInterpolation t = safeRotType(k0);
        if (t != CameraKeyframe.RotationInterpolation.DEFAULT) {
            return t; // 关键帧明确设置了旋转插值类型
        }
        // 默认行为：跟随位置段类型（如位置用 LINEAR，旋转也用 LINEAR）
        SegmentInterpolation seg = resolveSegmentType(k0, k1);
        return switch (seg) {
            case STEP -> CameraKeyframe.RotationInterpolation.STEP;
            case LINEAR -> CameraKeyframe.RotationInterpolation.LINEAR;
            case CATMULL_ROM -> CameraKeyframe.RotationInterpolation.CATMULL_ROM;
            case BEZIER -> CameraKeyframe.RotationInterpolation.BEZIER;
        };
    }

    private Vec3d computeAutoOutHandle(CameraKeyframe prev, CameraKeyframe self, CameraKeyframe next) {
        Vec3d p0 = vec(prev.getPosition());
        Vec3d p1 = vec(self.getPosition());
        Vec3d p2 = vec(next.getPosition());
        Vec3d v = p2.subtract(p0).multiply(1.0 / 6.0);
        return p1.add(v);
    }

    private Vec3d computeAutoInHandle(CameraKeyframe self, CameraKeyframe next, CameraKeyframe next2) {
        Vec3d p0 = vec(self.getPosition());
        Vec3d p1 = vec(next.getPosition());
        Vec3d p2 = vec(next2.getPosition());
        Vec3d v = p2.subtract(p0).multiply(1.0 / 6.0);
        return p1.subtract(v);
    }

    // ======================= 基础工具方法 =======================

    public CameraSample toSample(CameraKeyframe keyframe) {
        Vec3d pos = vec(keyframe.getPosition());
        Vector3f rot = keyframe.getRotation();

        float fov  = safeFov(keyframe.getFov());
        float near = safeNear(keyframe.getNearPlane());
        float far  = safeFar(keyframe.getNearPlane(), keyframe.getFarPlane());

        return new CameraSample(
                pos,
                rot.y,           // yaw
                rot.x,           // pitch
                rot.z,           // roll
                fov,
                near,
                far,
                keyframe.isDepthOfFieldEnabled(),
                keyframe.getFocusDistance(),
                keyframe.getAperture()
        );
    }

    private Vec3d vec(Vector3f v) {
        return new Vec3d(v.x, v.y, v.z);
    }

    private float safeFov(float fov) {
        if (!Float.isFinite(fov) || fov <= 0f) {
            return 70f;
        }
        return Math.clamp(fov, 5f, 170f);
    }

    private float safeNear(float near) {
        return Float.isFinite(near) && near > 0.0001f ? near : 0.01f;
    }

    private float safeFar(float near, float far) {
        float safeN = safeNear(near);
        return Float.isFinite(far) ? Math.max(far, safeN + 0.1f) : Math.max(1000f, safeN + 0.1f);
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private float lerpFloat(float a, float b, float t) {
        return a + (b - a) * clamp01(t);
    }

    record DofState(boolean enabled, float focus, float aperture) {}

    private static final float DOF_FADE_EPSILON = 1e-4f;

    /**
     * Smoothly interpolates depth-of-field parameters across two endpoints.
     * <ul>
     *   <li>Both enabled: logarithmic rack-focus and f-stop interpolation.</li>
     *   <li>Both disabled: disabled, preserving sanitized parameter values.</li>
     *   <li>Disabled &lt;-&gt; Enabled: keeps the enabled endpoint's focus distance and fades optical
     *       blur strength ({@code 1 / aperture}) smoothly via Hermite smoothstep so there is no
     *       abrupt midpoint pop.</li>
     * </ul>
     */
    static DofState interpolateDof(
            boolean aEnabled, float aFocus, float aAperture,
            boolean bEnabled, float bFocus, float bAperture,
            float t
    ) {
        float u = clamp01(t);
        if (aEnabled && bEnabled) {
            return new DofState(true, lerpFocusDistance(aFocus, bFocus, u), lerpAperture(aAperture, bAperture, u));
        }
        if (!aEnabled && !bEnabled) {
            return new DofState(false, lerpFocusDistance(aFocus, bFocus, u), lerpAperture(aAperture, bAperture, u));
        }
        float smooth = u * u * (3f - 2f * u);
        if (!aEnabled) {
            // Off -> On smooth fade-in using target focus distance
            float targetFocus = sanitizeFocusDistance(bFocus);
            float targetAperture = sanitizeAperture(bAperture);
            if (smooth <= DOF_FADE_EPSILON) {
                return new DofState(false, targetFocus, targetAperture);
            }
            return new DofState(true, targetFocus, targetAperture / smooth);
        } else {
            // On -> Off smooth fade-out using source focus distance
            float sourceFocus = sanitizeFocusDistance(aFocus);
            float sourceAperture = sanitizeAperture(aAperture);
            float weight = 1f - smooth;
            if (weight <= DOF_FADE_EPSILON) {
                return new DofState(false, sourceFocus, sourceAperture);
            }
            return new DofState(true, sourceFocus, sourceAperture / weight);
        }
    }

    private static float sanitizeFocusDistance(float v) {
        return Float.isFinite(v) && v >= 0f ? v : 10f;
    }

    private static float sanitizeAperture(float v) {
        return Float.isFinite(v) && v >= 0.01f ? v : 2.8f;
    }

    /**
     * Optical rack-focus interpolation in logarithmic distance space so near-to-far transitions
     * move at a uniform perceptual rate without Catmull-Rom overshoot.
     */
    private static float lerpFocusDistance(float a, float b, float t) {
        float clampedT = clamp01(t);
        boolean aFinite = Float.isFinite(a) && a >= 0f;
        boolean bFinite = Float.isFinite(b) && b >= 0f;
        if (!aFinite && !bFinite) return 10f;
        if (!aFinite) return b;
        if (!bFinite) return a;
        if (a > 1e-4f && b > 1e-4f) {
            if (Math.abs(a - b) <= 1e-6f) return a;
            double logA = Math.log(a);
            double logB = Math.log(b);
            float res = (float) Math.exp(logA + (logB - logA) * clampedT);
            return Float.isFinite(res) ? Math.max(0f, res) : 10f;
        }
        float linear = a + (b - a) * clampedT;
        return Float.isFinite(linear) ? Math.max(0f, linear) : 10f;
    }

    /**
     * Geometric/logarithmic f-stop interpolation matching photographic aperture stops.
     */
    private static float lerpAperture(float a, float b, float t) {
        float clampedT = clamp01(t);
        boolean aValid = Float.isFinite(a) && a >= 0.01f;
        boolean bValid = Float.isFinite(b) && b >= 0.01f;
        if (!aValid && !bValid) return 2.8f;
        if (!aValid) return b;
        if (!bValid) return a;
        if (Math.abs(a - b) <= 1e-6f) return a;
        double logA = Math.log(a);
        double logB = Math.log(b);
        float res = (float) Math.exp(logA + (logB - logA) * clampedT);
        return Float.isFinite(res) ? Math.max(0.01f, res) : 2.8f;
    }

    private Vec3d lerp(Vec3d a, Vec3d b, float t) {
        t = clamp01(t);
        return new Vec3d(
                a.x + (b.x - a.x) * t,
                a.y + (b.y - a.y) * t,
                a.z + (b.z - a.z) * t
        );
    }

    // ============= 旋转插值（四元数核心） =============

    /** Uses Squad for Catmull–Rom and a cubic ease along the shortest arc for Bezier. */
    private Vector3f interpolateRotation(CameraKeyframe k0,
                                         CameraKeyframe k1,
                                         float t,
                                         CameraKeyframe.RotationInterpolation mode,
                                         CameraKeyframe neighborPrev,
                                         CameraKeyframe neighborNext,
                                         boolean externalEasingApplied) {
        t = clamp01(t);

        if (mode == CameraKeyframe.RotationInterpolation.STEP) {
            return new Vector3f(k0.getRotation());
        }

        Quaternionf q0 = eulerToQuat(k0.getRotation());
        Quaternionf q1 = eulerToQuat(k1.getRotation());
        // 若外层 TimeEasing 已对 t 施加非线性缓动，则不再重复施加 Bezier 三次缓动（防止双重缓动）
        float blend = (!externalEasingApplied && mode == CameraKeyframe.RotationInterpolation.BEZIER)
                ? t * t * (3f - 2f * t) : t;
        Quaternionf q = new Quaternionf(q0).slerp(q1, blend);
        if (mode == CameraKeyframe.RotationInterpolation.CATMULL_ROM) {
            Quaternionf before = eulerToQuat(neighborPrev.getRotation());
            Quaternionf after = eulerToQuat(neighborNext.getRotation());
            Quaternionf startTangent = squadControl(before, q0, q1);
            Quaternionf endTangent = squadControl(q0, q1, after);
            q.slerp(startTangent.slerp(endTangent, t), 2f * t * (1f - t));
        }
        float refRoll = lerpAngleDeg(k0.getRotation().z, k1.getRotation().z, blend);
        return quatToEuler(q, refRoll);
    }

    private static final float HARD_CUT_TIME_EPSILON = 1e-6f;

    /** Break auto-tangent across same-timestamp hard cuts without altering normal curve overshoot (DIR-073-F05). */
    private CameraKeyframe resolveTangentPrev(int prevIndex) {
        CameraKeyframe p1 = keyframes.get(prevIndex);
        if (prevIndex <= 0) {
            return p1;
        }
        CameraKeyframe candidate = keyframes.get(prevIndex - 1);
        return (p1.getTime() - candidate.getTime()) <= HARD_CUT_TIME_EPSILON ? p1 : candidate;
    }

    private CameraKeyframe resolveTangentNext(int nextIndex) {
        CameraKeyframe p2 = keyframes.get(nextIndex);
        if (nextIndex + 1 >= keyframes.size()) {
            return p2;
        }
        CameraKeyframe candidate = keyframes.get(nextIndex + 1);
        return (candidate.getTime() - p2.getTime()) <= HARD_CUT_TIME_EPSILON ? p2 : candidate;
    }

    private static float lerpAngleDeg(float a, float b, float t) {
        float diff = wrapDegrees180(b - a);
        return wrapDegrees180(a + diff * t);
    }

    private static float wrapDegrees180(float deg) {
        if (!Float.isFinite(deg)) {
            return 0f;
        }
        float wrapped = deg % 360.0f;
        if (wrapped > 180.0f) wrapped -= 360.0f;
        if (wrapped <= -180.0f) wrapped += 360.0f;
        return wrapped;
    }

    private static Quaternionf squadControl(Quaternionf before, Quaternionf center, Quaternionf after) {
        Vector3f tangent = relativeRotationLog(center, before)
                .add(relativeRotationLog(center, after)).mul(-.25f);
        float angle = tangent.length();
        if (angle < 1e-6f) return new Quaternionf(center);
        float scale = (float) Math.sin(angle) / angle;
        Quaternionf offset = new Quaternionf(tangent.x * scale, tangent.y * scale,
                tangent.z * scale, (float) Math.cos(angle));
        return new Quaternionf(center).mul(offset).normalize();
    }

    /** Quaternion log on the shortest arc from the reference to its neighbor. */
    private static Vector3f relativeRotationLog(Quaternionf reference, Quaternionf neighbor) {
        Quaternionf relative = new Quaternionf(reference).conjugate().mul(neighbor);
        var axis = new Vector3f(relative.x, relative.y, relative.z);
        if (relative.w < 0f) axis.negate();
        float length = axis.length();
        if (length < 1e-6f) return axis;
        return axis.mul((float) Math.atan2(length, Math.abs(relative.w)) / length);
    }

    private Quaternionf eulerToQuat(Vector3f rotDeg) {
        // rot.x = pitch, rot.y = yaw, rot.z = roll
        float pitchRad = (float) Math.toRadians(rotDeg.x);
        float yawRad   = (float) Math.toRadians(rotDeg.y);
        float rollRad  = (float) Math.toRadians(rotDeg.z);

        // 按 yaw(Y) → pitch(X) → roll(Z) 顺序
        return new Quaternionf()
                .rotateY(yawRad)
                .rotateX(pitchRad)
                .rotateZ(rollRad);
    }

    private Vector3f quatToEuler(Quaternionf q, float referenceRollDeg) {
        // 将四元数转换为欧拉角（pitch, yaw, roll），按 YXZ 内旋顺序
        // R = Ry(yaw) * Rx(pitch) * Rz(roll)，对应旋转矩阵元素：
        //   R[0][0] = 1-2(y²+z²), R[2][0] = 2(xz-wy)
        //   R[1][0] = 2(xy+wz),   R[1][1] = 1-2(x²+z²),  R[1][2] = 2(yz-wx)
        //   R[0][2] = 2(xz+wy),   R[2][2] = 1-2(x²+y²)
        Quaternionf n = new Quaternionf(q).normalize();

        // pitch (X) = asin(-R[1][2]) = asin(2(wx - yz))
        float t2 = +2.0f * (n.w * n.x - n.z * n.y);
        t2 = Math.clamp(t2, -1.0f, 1.0f);

        // Gimbal lock guard at pitch = ±90° (DIR-073-F02):
        //   p = +90° -> R[0][0] = cos(y - r), R[2][0] = -sin(y - r) -> y - r = atan2(-R[2][0], R[0][0])
        //   p = -90° -> R[0][0] = cos(y + r), R[2][0] = -sin(y + r) -> y + r = atan2(-R[2][0], R[0][0])
        if (Math.abs(t2) >= 0.99999f) {
            float r00 = 1.0f - 2.0f * (n.y * n.y + n.z * n.z);
            float r20 = 2.0f * (n.x * n.z - n.w * n.y);
            float combined = (float) Math.toDegrees(Math.atan2(-r20, r00));
            float roll = Float.isFinite(referenceRollDeg) ? referenceRollDeg : 0.0f;
            float pitch = t2 > 0.0f ? 90.0f : -90.0f;
            float yaw = wrapDegrees180(t2 > 0.0f ? combined + roll : combined - roll);
            return new Vector3f(pitch, yaw, roll);
        }

        float pitch = (float) Math.toDegrees(Math.asin(t2));

        // roll (Z) = atan2(R[1][0], R[1][1])
        float t0 = +2.0f * (n.w * n.z + n.x * n.y);
        float t1 = +1.0f - 2.0f * (n.x * n.x + n.z * n.z);
        float roll = (float) Math.toDegrees(Math.atan2(t0, t1));

        // yaw (Y) = atan2(R[0][2], R[2][2])
        float t3 = +2.0f * (n.w * n.y + n.z * n.x);
        float t4 = +1.0f - 2.0f * (n.x * n.x + n.y * n.y);
        float yaw = (float) Math.toDegrees(Math.atan2(t3, t4));

        return new Vector3f(pitch, yaw, roll);
    }

    private float catmullRomFloat(float p0, float p1, float p2, float p3, float t) {
        t = clamp01(t);
        float t2 = t * t;
        float t3 = t2 * t;
        return 0.5f * (
                2f * p1 +
                        (-p0 + p2) * t +
                        (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2 +
                        (-p0 + 3f * p1 - 3f * p2 + p3) * t3
        );
    }

    private Vec3d catmullRom(Vec3d p0, Vec3d p1, Vec3d p2, Vec3d p3, float t) {
        t = clamp01(t);
        double t2 = t * t;
        double t3 = t2 * t;

        double x = 0.5 * (
                2.0 * p1.x +
                        (-p0.x + p2.x) * t +
                        (2.0 * p0.x - 5.0 * p1.x + 4.0 * p2.x - p3.x) * t2 +
                        (-p0.x + 3.0 * p1.x - 3.0 * p2.x + p3.x) * t3
        );

        double y = 0.5 * (
                2.0 * p1.y +
                        (-p0.y + p2.y) * t +
                        (2.0 * p0.y - 5.0 * p1.y + 4.0 * p2.y - p3.y) * t2 +
                        (-p0.y + 3.0 * p1.y - 3.0 * p2.y + p3.y) * t3
        );

        double z = 0.5 * (
                2.0 * p1.z +
                        (-p0.z + p2.z) * t +
                        (2.0 * p0.z - 5.0 * p1.z + 4.0 * p2.z - p3.z) * t2 +
                        (-p0.z + 3.0 * p1.z - 3.0 * p2.z + p3.z) * t3
        );

        return new Vec3d(x, y, z);
    }

    private Vec3d cubicBezier(Vec3d P0, Vec3d C1, Vec3d C2, Vec3d P3, float t) {
        t = clamp01(t);
        double u = 1.0 - t;
        double u2 = u * u;
        double u3 = u2 * u;
        double t2 = t * t;
        double t3 = t2 * t;

        double x = u3 * P0.x +
                3.0 * u2 * t * C1.x +
                3.0 * u * t2 * C2.x +
                t3 * P3.x;

        double y = u3 * P0.y +
                3.0 * u2 * t * C1.y +
                3.0 * u * t2 * C2.y +
                t3 * P3.y;

        double z = u3 * P0.z +
                3.0 * u2 * t * C1.z +
                3.0 * u * t2 * C2.z +
                t3 * P3.z;

        return new Vec3d(x, y, z);
    }

    // ======================= 手柄解析 =======================

    private Vec3d resolveHandleOut(CameraKeyframe prev, CameraKeyframe self, CameraKeyframe next, Vec3d autoOut) {
        if (self.getKeyType() == CameraKeyframe.KeyType.MANUAL_BEZIER || self.getSegmentType() == CameraKeyframe.SegmentPathType.BEZIER) {
            if (self.getHandleMode() == CameraKeyframe.HandleMode.AUTO) {
                return autoOut;
            }
            Vec3d p0 = vec(self.getPosition());
            Vec3d manual = vec(self.getBezierOut());
            if (manual.lengthSquared() < 1e-6) {
                manual = autoOut.subtract(p0);
            }
            if (self.getHandleMode() == CameraKeyframe.HandleMode.ALIGNED) {
                // 与 in 对齐（相对偏移空间）
                Vec3d in = vec(self.getBezierIn());
                if (in.lengthSquared() > 1e-6) {
                    double len = manual.length();
                    // 方向相反，长度对齐
                    manual = in.normalize().multiply(-len);
                }
            }
            return p0.add(manual);
        }
        return autoOut;
    }

    private Vec3d resolveHandleIn(CameraKeyframe self, CameraKeyframe next, CameraKeyframe next2, Vec3d autoIn) {
        if (next.getKeyType() == CameraKeyframe.KeyType.MANUAL_BEZIER || next.getSegmentType() == CameraKeyframe.SegmentPathType.BEZIER) {
            if (next.getHandleMode() == CameraKeyframe.HandleMode.AUTO) {
                return autoIn;
            }
            Vec3d p3 = vec(next.getPosition());
            Vec3d manual = vec(next.getBezierIn());
            if (manual.lengthSquared() < 1e-6) {
                manual = autoIn.subtract(p3);
            }
            if (next.getHandleMode() == CameraKeyframe.HandleMode.ALIGNED) {
                Vec3d out = vec(next.getBezierOut());
                if (out.lengthSquared() > 1e-6) {
                    double len = manual.length();
                    // 对齐反向（相对偏移空间）
                    manual = out.normalize().multiply(-len);
                }
            }
            return p3.add(manual);
        }
        return autoIn;
    }

    /** 调试用 Bezier 段记录 */
    public record BezierDebugSegment(Vec3d p0, Vec3d c1, Vec3d c2, Vec3d p3) {}
}

