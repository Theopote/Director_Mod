package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.VisibilityKeyframe;

/**
 * Adds a visibility keyframe with same-slot replace semantics that undo can reverse.
 * Stores independent copies so later mutation of the caller's object cannot pollute history.
 */
public final class AddVisibilityKeyframeCommand extends BaseTimelineCommand {
    private final TimelineClip clip;
    private final VisibilityKeyframe keyframeSnapshot;
    private VisibilityKeyframe previousSnapshot;
    private boolean applied;

    public AddVisibilityKeyframeCommand(TimelineModel model, TimelineClip clip, VisibilityKeyframe keyframe) {
        super(model, "visibility_keyframe_added");
        this.clip = clip;
        this.keyframeSnapshot = keyframe == null ? null : keyframe.copy();
    }

    @Override
    protected void doExecute() {
        if (clip == null || keyframeSnapshot == null || model == null) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        TimelineTrack track = model.findTrackForClip(clip);
        if (track == null || clip.getParentTrack() != track || !track.getClips().contains(clip)) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        if (track.isLocked()) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        float length = clip.getLength();
        if (keyframeSnapshot.getTime() < 0f || keyframeSnapshot.getTime() > length) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }

        VisibilityKeyframe existing = clip.findVisibilityKeyframeNear(keyframeSnapshot.getTime());
        previousSnapshot = existing == null ? null : existing.copy();
        if (previousSnapshot != null
                && Float.compare(previousSnapshot.getAlpha(), keyframeSnapshot.getAlpha()) == 0
                && previousSnapshot.getMode() == keyframeSnapshot.getMode()) {
            // Same slot + same values — even if exact float times differ within epsilon.
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }

        VisibilityKeyframe toInsert = keyframeSnapshot.copy();
        if (!clip.addVisibilityKeyframe(toInsert)) {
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
        TimelineTrack track = model != null ? model.findTrackForClip(clip) : null;
        if (track == null || track.isLocked()) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        clip.removeVisibilityKeyframeAt(keyframeSnapshot.getTime());
        if (previousSnapshot != null) {
            clip.addVisibilityKeyframe(previousSnapshot.copy());
        }
        applied = false;
    }

    @Override
    public String getDescription() {
        return String.format("可见性关键帧: %s @ %.2fs",
                clip != null ? clip.getLabel() : "?",
                keyframeSnapshot != null ? keyframeSnapshot.getTime() : 0f);
    }

    @Override
    public boolean canUndo() {
        return applied;
    }
}
