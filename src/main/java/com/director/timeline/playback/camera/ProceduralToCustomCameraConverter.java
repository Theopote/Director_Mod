package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.FollowPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Phase 2.9-C.4 (C4-08): 将程序化摄像机片段（Dolly / Orbit / Crane / 可确定性采样的 Follow）
 * 自适应烘焙为可精细编辑的 {@link CustomPathClip}。
 *
 * <p>特性：
 * <ul>
 *   <li>通过权威 {@link CameraTrackSampler#sampleSnapshot} 获取位置、旋转、FOV 与 Roll；</li>
 *   <li>采用误差约束自适应细分（位置误差 &le; 0.05 格、旋转误差 &le; 0.5°、上限 32 帧），避免逐帧堆叠关键帧；</li>
 *   <li>对相邻关键帧 Yaw 做连续展开，避免 ±180° 边界跳变；</li>
 *   <li>生成结果强制使用 {@code OrientationMode.KEYFRAMED} 与 {@code SpeedMode.ORIGINAL}，绝不重复应用已烘焙的缓动或朝向；</li>
 *   <li>返回实测位置误差、旋转误差与关键帧数量指标；失败时绝不破坏原片段。</li>
 * </ul>
 */
public final class ProceduralToCustomCameraConverter {

    public static final double POSITION_TOLERANCE_BLOCKS = 0.05;
    public static final double ROTATION_TOLERANCE_DEGREES = 0.5;
    public static final int MAX_KEYFRAMES = 33;
    private static final int VERIFICATION_PROBES = 40;

    public record ConversionMetrics(int keyframeCount, double maxPositionErrorBlocks, double maxRotationErrorDegrees) {}

    public record ConversionResult(CustomPathClip customClip, ConversionMetrics metrics, String errorKey) {
        public boolean isSuccess() {
            return customClip != null && errorKey == null;
        }

        public static ConversionResult failure(String errorKey) {
            return new ConversionResult(null, null, errorKey);
        }
    }

    private ProceduralToCustomCameraConverter() {}

    public static boolean isConvertibleType(CameraPathClip clip) {
        return clip instanceof DollyPathClip
                || clip instanceof OrbitPathClip
                || clip instanceof CranePathClip
                || clip instanceof FollowPathClip
                || clip instanceof com.director.timeline.model.camera.path.RecordedPathClip;
    }

    public static ConversionResult convert(TimelineTrack track, CameraPathClip sourceClip) {
        return convert(track, sourceClip, new CameraTrackSampler());
    }

    public static ConversionResult convert(TimelineTrack track, CameraPathClip sourceClip, CameraTrackSampler sampler) {
        if (track == null || sourceClip == null || sampler == null) {
            return ConversionResult.failure("gui.director.camera.convert.err_invalid");
        }
        if (!isConvertibleType(sourceClip)) {
            return ConversionResult.failure("gui.director.camera.convert.err_unsupported_type");
        }
        float start = sourceClip.getStartTime();
        float end = sourceClip.getEndTime();
        float duration = end - start;
        if (!Float.isFinite(start) || !Float.isFinite(end) || duration <= 1e-4f) {
            return ConversionResult.failure("gui.director.camera.convert.err_invalid_duration");
        }

        // Phase 2.9-C.5 (C5-05): RecordedPathClip 复用 RDP 误差简化路径并统计 41 点验证误差
        if (sourceClip instanceof com.director.timeline.model.camera.path.RecordedPathClip recorded) {
            var simplifiedOpt = RecordedPathClipSimplifier.simplify(
                    recorded,
                    RecordedPathClipSimplifier.DEFAULT_POSITION_TOLERANCE,
                    RecordedPathClipSimplifier.DEFAULT_ANGLE_TOLERANCE_DEG,
                    recorded.getName());
            if (simplifiedOpt.isEmpty()) {
                return ConversionResult.failure("gui.director.camera.convert.err_cannot_sample");
            }
            CustomPathClip custom = simplifiedOpt.get();
            double maxPosErr = 0.0;
            double maxRotErr = 0.0;
            for (int i = 0; i <= VERIFICATION_PROBES; i++) {
                float t = (i == VERIFICATION_PROBES) ? end : (start + duration * (i / (float) VERIFICATION_PROBES));
                CameraSample ref = recorded.sampleCamera(t);
                CameraSample cand = custom.sampleCamera(t, CameraKeyframe.SegmentPathType.CATMULL_ROM);
                if (ref != null && cand != null) {
                    maxPosErr = Math.max(maxPosErr, ref.position().distanceTo(cand.position()));
                    maxRotErr = Math.max(maxRotErr, rotationErrorDegrees(ref, cand));
                }
            }
            return new ConversionResult(custom, new ConversionMetrics(custom.getKeyframes().size(), maxPosErr, maxRotErr), null);
        }

        // 构造隔离采样轨道：保留原轨道中早于源片段的前序片段（以便相对 Orbit/Dolly/Crane 能解析前序入口姿态），
        // 同时保证源片段启用且不修改原轨道数据。
        TimelineTrack isolatedTrack = new TimelineTrack(track.getName(), track.getType());
        isolatedTrack.setCameraDefaultInterpolation(track.getCameraDefaultInterpolation());
        for (CameraPathClip existing : track.getCameraPathClips()) {
            if (existing == null || existing == sourceClip) continue;
            if (!existing.isEnabled() || existing.getEndTime() > start) continue;
            CameraPathClip prevCopy = copyClipPreservingAlign(existing);
            isolatedTrack.addCameraPathClip(prevCopy);
        }
        CameraPathClip clipCopy = copyClipPreservingAlign(sourceClip);
        clipCopy.setEnabled(true);
        isolatedTrack.addCameraPathClip(clipCopy);

        List<CameraKeyframe> trackKeys = track.getAutomationKeyframes().stream()
                .filter(CameraKeyframe.class::isInstance)
                .map(CameraKeyframe.class::cast)
                .toList();

        // 检查端点能否通过权威采样器成功解析（例如未绑定或缺失目标的 Follow 将在此安全拒绝）
        Optional<CameraSample> startSampleOpt = sampleAuthoritative(sampler, isolatedTrack, trackKeys, start, start, end);
        Optional<CameraSample> endSampleOpt = sampleAuthoritative(sampler, isolatedTrack, trackKeys, end, start, end);
        if (startSampleOpt.isEmpty() || endSampleOpt.isEmpty()) {
            return ConversionResult.failure("gui.director.camera.convert.err_cannot_sample");
        }

        boolean pureLinear = (sourceClip instanceof DollyPathClip || sourceClip instanceof CranePathClip)
                && sourceClip.getMotionEasing() == CameraKeyframe.TimeEasing.LINEAR
                && !sourceClip.hasLookAtTarget();
        CameraKeyframe.SegmentPathType segmentType = pureLinear
                ? CameraKeyframe.SegmentPathType.LINEAR
                : CameraKeyframe.SegmentPathType.CATMULL_ROM;

        // 1. 初始锚点时间戳（Orbit 按角度跨度预置防圆弧折叠，其余从首尾起）
        List<Float> times = new ArrayList<>();
        int initialSegments = 1;
        if (sourceClip instanceof OrbitPathClip orbit) {
            float approxSweep = switch (orbit.drive) {
                case TURNS -> Math.abs(orbit.turns * 360f);
                case SPEED -> Math.abs(orbit.degreesPerSecond * duration);
                case LEGACY -> Math.max(90f, Math.abs(orbit.getEndAngle() - orbit.getConfiguredStartAngle()));
            };
            initialSegments = Math.max(4, Math.min(MAX_KEYFRAMES - 1, (int) Math.ceil(approxSweep / 90f)));
        } else if (sourceClip instanceof FollowPathClip || sourceClip.getMotionEasing() != CameraKeyframe.TimeEasing.LINEAR
                || sourceClip.hasLookAtTarget()) {
            initialSegments = 2;
        }
        for (int i = 0; i <= initialSegments; i++) {
            float t = (i == initialSegments) ? end : (start + duration * (i / (float) initialSegments));
            times.add(t);
        }

        // 2. 自适应误差约束细分
        CustomPathClip candidate = buildCandidate(sourceClip, isolatedTrack, trackKeys, sampler, times, segmentType, start, end);
        if (candidate == null) {
            return ConversionResult.failure("gui.director.camera.convert.err_cannot_sample");
        }

        while (times.size() < MAX_KEYFRAMES) {
            List<Integer> failingIndices = new ArrayList<>();
            int worstIdx = -1;
            double worstScore = 1.0;
            for (int i = 0; i < times.size() - 1; i++) {
                float tA = times.get(i);
                float tB = times.get(i + 1);
                if (tB - tA < 0.04f) continue;
                double segWorst = 0.0;
                for (float frac : new float[]{0.25f, 0.5f, 0.75f}) {
                    float tProbe = tA + (tB - tA) * frac;
                    Optional<CameraSample> refOpt = sampleAuthoritative(sampler, isolatedTrack, trackKeys, tProbe, start, end);
                    CameraSample cand = candidate.sampleCamera(tProbe, segmentType);
                    if (refOpt.isEmpty() || cand == null) {
                        return ConversionResult.failure("gui.director.camera.convert.err_cannot_sample");
                    }
                    CameraSample ref = refOpt.get();
                    double posErr = ref.position().distanceTo(cand.position());
                    double rotErr = rotationErrorDegrees(ref, cand);
                    double score = Math.max(posErr / POSITION_TOLERANCE_BLOCKS, rotErr / ROTATION_TOLERANCE_DEGREES);
                    if (score > segWorst) {
                        segWorst = score;
                    }
                }
                if (segWorst > 1.0) {
                    failingIndices.add(i);
                    if (segWorst > worstScore) {
                        worstScore = segWorst;
                        worstIdx = i;
                    }
                }
            }
            if (failingIndices.isEmpty()) {
                break;
            }
            // 若对所有现有段做一轮等距细分不超过 MAX_KEYFRAMES，则优先保持均匀 Catmull-Rom 段长以消除切线失衡过冲
            if (times.size() + (times.size() - 1) <= MAX_KEYFRAMES) {
                int existingCount = times.size();
                for (int i = 0; i < existingCount - 1; i++) {
                    times.add((times.get(i) + times.get(i + 1)) * 0.5f);
                }
            } else if (times.size() + failingIndices.size() <= MAX_KEYFRAMES) {
                for (int idx : failingIndices) {
                    times.add((times.get(idx) + times.get(idx + 1)) * 0.5f);
                }
            } else if (worstIdx >= 0) {
                times.add((times.get(worstIdx) + times.get(worstIdx + 1)) * 0.5f);
            } else {
                break;
            }
            times.sort(Comparator.naturalOrder());
            candidate = buildCandidate(sourceClip, isolatedTrack, trackKeys, sampler, times, segmentType, start, end);
            if (candidate == null) {
                return ConversionResult.failure("gui.director.camera.convert.err_cannot_sample");
            }
        }

        // 3. 41 点实测误差统计
        double maxPosErr = 0.0;
        double maxRotErr = 0.0;
        for (int i = 0; i <= VERIFICATION_PROBES; i++) {
            float t = (i == VERIFICATION_PROBES) ? end : (start + duration * (i / (float) VERIFICATION_PROBES));
            Optional<CameraSample> refOpt = sampleAuthoritative(sampler, isolatedTrack, trackKeys, t, start, end);
            CameraSample cand = candidate.sampleCamera(t, segmentType);
            if (refOpt.isEmpty() || cand == null) {
                return ConversionResult.failure("gui.director.camera.convert.err_cannot_sample");
            }
            CameraSample ref = refOpt.get();
            maxPosErr = Math.max(maxPosErr, ref.position().distanceTo(cand.position()));
            maxRotErr = Math.max(maxRotErr, rotationErrorDegrees(ref, cand));
        }

        ConversionMetrics metrics = new ConversionMetrics(candidate.getKeyframes().size(), maxPosErr, maxRotErr);
        return new ConversionResult(candidate, metrics, null);
    }

    private static CameraPathClip copyClipPreservingAlign(CameraPathClip source) {
        CameraPathClip copy = source.copy();
        if (source instanceof DollyPathClip origDolly && copy instanceof DollyPathClip copyDolly) {
            copyDolly.setAlignStartToCurrentPosition(origDolly.isAlignStartToCurrentPosition());
        } else if (source instanceof CranePathClip origCrane && copy instanceof CranePathClip copyCrane) {
            copyCrane.setAlignStartToCurrentPosition(origCrane.isAlignStartToCurrentPosition());
        }
        return copy;
    }

    private static CustomPathClip buildCandidate(CameraPathClip sourceClip, TimelineTrack isolatedTrack,
                                                 List<CameraKeyframe> trackKeys,
                                                 CameraTrackSampler sampler, List<Float> times,
                                                 CameraKeyframe.SegmentPathType segmentType,
                                                 float start, float end) {
        CustomPathClip custom = new CustomPathClip(sourceClip.getName(), start, end);
        custom.setEnabled(sourceClip.isEnabled());
        custom.setSpeedMode(CustomPathClip.SpeedMode.ORIGINAL);
        custom.setOrientationMode(CustomPathClip.OrientationMode.KEYFRAMED);
        custom.setHorizonMode(sourceClip.isKeepLevelHorizon()
                ? CustomPathClip.HorizonMode.LEVEL_HORIZON
                : CustomPathClip.HorizonMode.KEYFRAMED_ROLL);
        custom.setFovOverride(sourceClip.getFovOverride());
        custom.setMotionEasing(CameraKeyframe.TimeEasing.LINEAR);
        custom.setKeepLevelHorizon(sourceClip.isKeepLevelHorizon());

        Float prevUnwrappedYaw = null;
        for (int i = 0; i < times.size(); i++) {
            float t = times.get(i);
            Optional<CameraSample> sOpt = sampleAuthoritative(sampler, isolatedTrack, trackKeys, t, start, end);
            if (sOpt.isEmpty()) {
                return null;
            }
            CameraSample s = sOpt.get();
            Vec3d p = s.position();
            if (p == null || !Double.isFinite(p.lengthSquared())
                    || !Float.isFinite(s.yaw()) || !Float.isFinite(s.pitch()) || !Float.isFinite(s.roll())) {
                return null;
            }
            float yaw = prevUnwrappedYaw == null
                    ? s.yaw()
                    : prevUnwrappedYaw + MathHelper.wrapDegrees(s.yaw() - prevUnwrappedYaw);
            prevUnwrappedYaw = yaw;

            CameraKeyframe kf = new CameraKeyframe("KF_" + (i + 1), t);
            kf.setPosition(new Vector3f((float) p.x, (float) p.y, (float) p.z));
            kf.setRotation(new Vector3f(s.pitch(), yaw, s.roll()));
            kf.setFov(Float.isFinite(s.fov()) ? s.fov() : 70f);
            kf.setNearPlane(s.nearPlane());
            kf.setFarPlane(s.farPlane());
            kf.setDepthOfFieldEnabled(s.depthOfFieldEnabled());
            kf.setFocusDistance(s.focusDistance());
            kf.setAperture(s.aperture());
            kf.setSegmentPathType(segmentType);
            kf.setTimeEasing(CameraKeyframe.TimeEasing.LINEAR);
            custom.addKeyframe(kf);
        }
        return custom;
    }

    private static Optional<CameraSample> sampleAuthoritative(CameraTrackSampler sampler, TimelineTrack isolatedTrack,
                                                              List<CameraKeyframe> trackKeys,
                                                              float t, float start, float end) {
        // CameraPathClip.isActiveAt 使用半开区间 [start, end)，末端采样使用 end - 1e-4f
        float queryT = (t >= end - 1e-5f) ? Math.max(start, end - 1e-4f) : Math.max(start, t);
        return sampler.sampleSnapshot(isolatedTrack, trackKeys, queryT);
    }

    private static double rotationErrorDegrees(CameraSample a, CameraSample b) {
        double dYaw = Math.abs(MathHelper.wrapDegrees(a.yaw() - b.yaw()));
        double dPitch = Math.abs(a.pitch() - b.pitch());
        double dRoll = Math.abs(MathHelper.wrapDegrees(a.roll() - b.roll()));
        return Math.max(dYaw, Math.max(dPitch, dRoll));
    }
}
