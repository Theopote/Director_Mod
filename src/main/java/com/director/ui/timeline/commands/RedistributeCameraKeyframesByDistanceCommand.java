package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.playback.camera.TimelineCameraController;

import java.util.ArrayList;
import java.util.List;

/**
 * Phase 2.9-C.2 (3.4): 按相邻关键帧之间的空间弧长重新分配连续关键帧范围内的时间。
 * <ul>
 *   <li>首尾关键帧时间保持严格不变；</li>
 *   <li>空间路径形状、关键帧顺序及范围外关键帧保持不变；</li>
 *   <li>尊重最小时间间隔 ({@link #MIN_INTERVAL_SECONDS})，零长度区间安全保留最小间隔；</li>
 *   <li>单次操作对应单次原子 Undo/Redo；不满足合法条件时拒绝并提供明确原因。</li>
 * </ul>
 */
public final class RedistributeCameraKeyframesByDistanceCommand extends BaseTimelineCommand {

    public static final float MIN_INTERVAL_SECONDS = 0.05f;

    private final TimelineTrack ownerTrack;
    private final CustomPathClip clip;
    private final int startIndex;
    private final int endIndex;

    private final List<CameraKeyframe> rangeKeys = new ArrayList<>();
    private final List<Float> oldTimes = new ArrayList<>();
    private final List<Float> newTimes = new ArrayList<>();
    private String rejectReason;
    private boolean applied;

    public RedistributeCameraKeyframesByDistanceCommand(
            TimelineModel model, TimelineTrack ownerTrack, CustomPathClip clip) {
        this(model, ownerTrack, clip, 0, clip != null ? clip.getKeyframes().size() - 1 : -1);
    }

    public RedistributeCameraKeyframesByDistanceCommand(
            TimelineModel model, TimelineTrack ownerTrack, CustomPathClip clip, int startIndex, int endIndex) {
        super(model, "camera_keyframes_redistributed_by_distance");
        this.ownerTrack = ownerTrack;
        this.clip = clip;
        this.startIndex = startIndex;
        this.endIndex = endIndex;
    }

    public String getRejectReason() {
        return rejectReason;
    }

    @Override
    protected void doExecute() {
        applied = false;
        rejectReason = null;
        rangeKeys.clear();
        oldTimes.clear();
        newTimes.clear();

        if (clip == null) {
            reject("gui.director.camera.custom.redistribute_err_no_clip");
            return;
        }
        if (ownerTrack != null && ownerTrack.isLocked()) {
            reject("gui.director.camera.custom.redistribute_err_locked");
            return;
        }

        List<CameraKeyframe> all = clip.getKeyframes();
        if (startIndex < 0 || endIndex >= all.size() || endIndex - startIndex < 2) {
            reject("gui.director.camera.custom.redistribute_err_too_few");
            return;
        }

        int count = endIndex - startIndex + 1;
        int segCount = count - 1;
        for (int i = startIndex; i <= endIndex; i++) {
            CameraKeyframe k = all.get(i);
            if (k == null || !Float.isFinite(k.getTime())) {
                reject("gui.director.camera.custom.redistribute_err_invalid_time");
                return;
            }
            rangeKeys.add(k);
            oldTimes.add(k.getTime());
        }

        float tStart = oldTimes.getFirst();
        float tEnd = oldTimes.getLast();
        float totalSpan = tEnd - tStart;
        float minRequired = segCount * MIN_INTERVAL_SECONDS;
        if (!Float.isFinite(totalSpan) || totalSpan < minRequired - 1e-5f) {
            reject("gui.director.camera.custom.redistribute_err_span_too_short");
            return;
        }

        CameraKeyframe.SegmentPathType defaultInterp = ownerTrack != null
                ? ownerTrack.getCameraDefaultInterpolation()
                : CameraKeyframe.SegmentPathType.CATMULL_ROM;

        double[] lengths = new double[segCount];
        double totalLength = 0.0;
        for (int s = 0; s < segCount; s++) {
            float len = clip.measureSegmentArcLength(startIndex + s, defaultInterp);
            double clean = (Float.isFinite(len) && len > 1e-6f) ? len : 0.0;
            lengths[s] = clean;
            totalLength += clean;
        }
        if (totalLength <= 1e-6) {
            reject("gui.director.camera.custom.redistribute_err_zero_length");
            return;
        }

        // 每个区间先保底分配 MIN_INTERVAL_SECONDS（确保零长度区间与极短区间均合法），
        // 再将剩余时间按空间弧长比例分配。
        double distributable = Math.max(0.0, totalSpan - minRequired);
        newTimes.add(tStart);
        double cursor = tStart;
        for (int s = 0; s < segCount - 1; s++) {
            double dt = MIN_INTERVAL_SECONDS + distributable * (lengths[s] / totalLength);
            cursor += dt;
            newTimes.add((float) cursor);
        }
        newTimes.add(tEnd);

        boolean anyChanged = false;
        for (int i = 0; i < count; i++) {
            if (Math.abs(newTimes.get(i) - oldTimes.get(i)) > 1e-5f) {
                anyChanged = true;
                break;
            }
        }
        if (!anyChanged) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }

        applyTimes(newTimes);
        applied = true;
    }

    @Override
    protected void doUndo() {
        if (!applied) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        applyTimes(oldTimes);
        applied = false;
    }

    private void applyTimes(List<Float> times) {
        for (int i = 0; i < rangeKeys.size(); i++) {
            rangeKeys.get(i).setTime(times.get(i));
        }
        clip.onKeyframeChanged();
        TimelineCameraController.getInstance().onKeyframeChanged();
    }

    private void reject(String reasonKey) {
        this.rejectReason = reasonKey;
        setResult(TimelineCommand.Result.REJECTED);
    }

    @Override
    public boolean canUndo() {
        return applied;
    }

    @Override
    public String getDescription() {
        return "按距离重分布摄像机关键帧时间";
    }
}
