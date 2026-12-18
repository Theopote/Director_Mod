package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.VisibilityKeyframe;

/**
 * Adds a visibility keyframe with same-time replace semantics that undo can reverse.
 * Captures the previous key at that timestamp (if any) so undo restores it instead of
 * merely deleting the newly written key.
 */
public final class AddVisibilityKeyframeCommand extends BaseTimelineCommand {
    private final TimelineClip clip;
    private final VisibilityKeyframe keyframe;
    private VisibilityKeyframe previous;
    private boolean applied;

    public AddVisibilityKeyframeCommand(TimelineModel model, TimelineClip clip, VisibilityKeyframe keyframe) {
        super(model, "visibility_keyframe_added");
        this.clip = clip;
        this.keyframe = keyframe;
    }

    @Override
    protected void doExecute() {
        if (clip == null || keyframe == null) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        float length = clip.getLength();
        if (keyframe.getTime() < 0f || keyframe.getTime() > length) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        previous = null;
        for (VisibilityKeyframe existing : clip.getVisibilityKeyframes()) {
            if (Math.abs(existing.getTime() - keyframe.getTime()) < 0.001f) {
                previous = existing.copy();
                break;
            }
        }
        if (previous != null
                && Float.compare(previous.getAlpha(), keyframe.getAlpha()) == 0
                && previous.getMode() == keyframe.getMode()) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        if (!clip.addVisibilityKeyframe(keyframe)) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        applied = true;
    }

    @Override
    protected void doUndo() {
        if (!applied) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        clip.removeVisibilityKeyframeAt(keyframe.getTime());
        if (previous != null) {
            clip.addVisibilityKeyframe(previous);
        }
        applied = false;
    }

    @Override
    public String getDescription() {
        return String.format("可见性关键帧: %s @ %.2fs",
                clip != null ? clip.getLabel() : "?",
                keyframe != null ? keyframe.getTime() : 0f);
    }

    @Override
    public boolean canUndo() {
        return applied;
    }
}
