package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.playback.camera.TimelineCameraController;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * 为一个或多个摄像机关键帧一键应用缓动预设（线性 / 缓入 / 缓出 / 缓入缓出 / 保持），支持单步 Undo/Redo。
 */
public final class ApplyCameraKeyframeEasingCommand extends BaseTimelineCommand {

    public enum EasingPreset {
        LINEAR("线性"),
        EASE_IN("缓入"),
        EASE_OUT("缓出"),
        EASE_IN_OUT("缓入缓出"),
        HOLD("保持");

        private final String label;

        EasingPreset(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    private record Snapshot(
            CameraKeyframe key,
            CameraKeyframe.KeyType keyType,
            CameraKeyframe.SegmentPathType segmentType,
            CameraKeyframe.HandleMode handleMode,
            Vector3f inHandle,
            Vector3f outHandle
    ) {
        static Snapshot capture(CameraKeyframe key) {
            return new Snapshot(
                    key,
                    key.getKeyType(),
                    key.getSegmentPathType(),
                    key.getHandleMode(),
                    new Vector3f(key.getBezierInHandle()),
                    new Vector3f(key.getBezierOutHandle())
            );
        }

        void restore() {
            key.setKeyType(keyType);
            key.setSegmentPathType(segmentType);
            key.setHandleMode(handleMode);
            key.setBezierInHandle(new Vector3f(inHandle));
            key.setBezierOutHandle(new Vector3f(outHandle));
        }
    }

    private final List<CameraKeyframe> allTrackKeys;
    private final List<Snapshot> targets = new ArrayList<>();
    private final EasingPreset preset;
    private boolean applied;

    public ApplyCameraKeyframeEasingCommand(TimelineModel model,
                                            List<CameraKeyframe> allTrackKeys,
                                            List<CameraKeyframe> targetKeys,
                                            EasingPreset preset) {
        super(model, "camera_keyframe_easing_preset");
        this.allTrackKeys = allTrackKeys != null ? new ArrayList<>(allTrackKeys) : List.of();
        this.preset = preset;
        if (targetKeys != null) {
            for (CameraKeyframe key : targetKeys) {
                if (key != null) {
                    targets.add(Snapshot.capture(key));
                }
            }
        }
    }

    @Override
    protected void doExecute() {
        if (preset == null || targets.isEmpty()) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        for (Snapshot snap : targets) {
            applyPresetToKey(snap.key, allTrackKeys, preset);
        }
        applied = true;
        TimelineCameraController.getInstance().onKeyframeChanged();
    }

    @Override
    protected void doUndo() {
        if (!applied) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        for (int i = targets.size() - 1; i >= 0; i--) {
            targets.get(i).restore();
        }
        applied = false;
        TimelineCameraController.getInstance().onKeyframeChanged();
    }

    @Override
    public boolean canUndo() {
        return applied;
    }

    @Override
    public String getDescription() {
        return "应用缓动预设: " + (preset == null ? "?" : preset.label());
    }

    static void applyPresetToKey(CameraKeyframe key, List<CameraKeyframe> orderedKeys, EasingPreset preset) {
        int idx = orderedKeys.indexOf(key);
        CameraKeyframe prev = idx > 0 ? orderedKeys.get(idx - 1) : null;
        CameraKeyframe next = (idx >= 0 && idx + 1 < orderedKeys.size()) ? orderedKeys.get(idx + 1) : null;

        switch (preset) {
            case LINEAR -> {
                key.setKeyType(CameraKeyframe.KeyType.CORNER);
                key.setSegmentPathType(CameraKeyframe.SegmentPathType.LINEAR);
                key.setHandleMode(CameraKeyframe.HandleMode.AUTO);
                key.setBezierInHandle(new Vector3f(0f, 0f, 0f));
                key.setBezierOutHandle(new Vector3f(0f, 0f, 0f));
            }
            case HOLD -> {
                key.setKeyType(CameraKeyframe.KeyType.HOLD);
                key.setSegmentPathType(CameraKeyframe.SegmentPathType.HOLD);
                key.setHandleMode(CameraKeyframe.HandleMode.AUTO);
                key.setBezierInHandle(new Vector3f(0f, 0f, 0f));
                key.setBezierOutHandle(new Vector3f(0f, 0f, 0f));
            }
            case EASE_IN -> {
                // 到达本帧时切线水平（减速进入），离开本帧沿线性方向自然过渡
                key.setKeyType(CameraKeyframe.KeyType.MANUAL_BEZIER);
                key.setSegmentPathType(CameraKeyframe.SegmentPathType.BEZIER);
                key.setHandleMode(CameraKeyframe.HandleMode.FREE);
                key.setBezierInHandle(new Vector3f(0f, 0f, 0f));
                Vector3f out = next != null
                        ? new Vector3f(next.getPosition()).sub(key.getPosition()).mul(1f / 3f)
                        : new Vector3f(0f, 0f, 0f);
                key.setBezierOutHandle(out);
            }
            case EASE_OUT -> {
                // 到达本帧沿线性方向，离开本帧时切线水平（缓慢起步）
                key.setKeyType(CameraKeyframe.KeyType.MANUAL_BEZIER);
                key.setSegmentPathType(CameraKeyframe.SegmentPathType.BEZIER);
                key.setHandleMode(CameraKeyframe.HandleMode.FREE);
                Vector3f in = prev != null
                        ? new Vector3f(prev.getPosition()).sub(key.getPosition()).mul(1f / 3f)
                        : new Vector3f(0f, 0f, 0f);
                key.setBezierInHandle(in);
                key.setBezierOutHandle(new Vector3f(0f, 0f, 0f));
            }
            case EASE_IN_OUT -> {
                // 进出切线均水平（标准 S 曲线缓入缓出）
                key.setKeyType(CameraKeyframe.KeyType.MANUAL_BEZIER);
                key.setSegmentPathType(CameraKeyframe.SegmentPathType.BEZIER);
                key.setHandleMode(CameraKeyframe.HandleMode.ALIGNED);
                key.setBezierInHandle(new Vector3f(0f, 0f, 0f));
                key.setBezierOutHandle(new Vector3f(0f, 0f, 0f));
            }
        }
    }
}
