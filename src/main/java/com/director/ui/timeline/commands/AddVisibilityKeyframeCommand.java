package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.VisibilityKeyframe;

import java.util.ArrayList;
import java.util.List;

/**
 * Adds a visibility keyframe with same-slot replace semantics that undo can reverse.
 * Snapshots <em>all</em> keys in the epsilon slot so multi-key collapse restores fully.
 */
public final class AddVisibilityKeyframeCommand extends BaseTimelineCommand {
    private final TimelineClip clip;
    private final VisibilityKeyframe keyframeSnapshot;
    private List<VisibilityKeyframe> previousSnapshots = List.of();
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

        List<VisibilityKeyframe> matches = clip.findVisibilityKeyframesNear(keyframeSnapshot.getTime());
        List<VisibilityKeyframe> snapshots = new ArrayList<>(matches.size());
        for (VisibilityKeyframe match : matches) {
            snapshots.add(match.copy());
        }
        previousSnapshots = List.copyOf(snapshots);

        // NO_CHANGE only when exactly one candidate matches attributes (not multi-slot collapse).
        if (previousSnapshots.size() == 1) {
            VisibilityKeyframe only = previousSnapshots.getFirst();
            if (Float.compare(only.getAlpha(), keyframeSnapshot.getAlpha()) == 0
                    && only.getMode() == keyframeSnapshot.getMode()) {
                setResult(TimelineCommand.Result.NO_CHANGE);
                return;
            }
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
        List<VisibilityKeyframe> toRestore = new ArrayList<>(previousSnapshots.size());
        for (VisibilityKeyframe previous : previousSnapshots) {
            toRestore.add(previous.copy());
        }
        clip.restoreVisibilityKeyframesInSlot(keyframeSnapshot.getTime(), toRestore);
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
