package com.director.ui.timeline.commands;

import com.director.core.voxel.*;
import com.director.timeline.model.*;
import java.util.UUID;

/** A removal or clip restore can recreate a key object with the same persistent identity. */
public final class EditVoxelKeyCommand extends BaseTimelineCommand {
    private final VoxelClip clip;
    private final UUID id;
    private final VoxelGraphic.Pose before, after;
    private final TimelineInterpolation oldMode, newMode;
    private final VoxelChannels oldChannels,newChannels;

    public EditVoxelKeyCommand(TimelineModel model, VoxelClip clip, VoxelKeyframe key,
                               VoxelGraphic.Pose pose, TimelineInterpolation mode) {
        this(model,clip,key,pose,mode,key.channels());
    }

    public EditVoxelKeyCommand(TimelineModel model,VoxelClip clip,VoxelKeyframe key,
                               VoxelGraphic.Pose pose,TimelineInterpolation mode,VoxelChannels channels) {
        super(model, "editor_transform");
        oldChannels=key.channels();
        newChannels=channels;
        this.clip = clip;
        id = key.getId();
        before = key.value();
        oldMode = key.getInterpolation();
        after = pose;
        newMode = mode;
    }

    private void apply(VoxelGraphic.Pose pose, TimelineInterpolation mode,VoxelChannels channels) {
        for (var item : clip.getClipKeyframes()) {
            if (item instanceof VoxelKeyframe key && id.equals(key.getId())) {
                key.setValue(pose);
                key.setChannels(channels);
                key.setInterpolation(mode);
                return;
            }
        }
        setResult(Result.NO_CHANGE);
    }

    @Override protected void doExecute() { apply(after, newMode,newChannels); }
    @Override protected void doUndo() { apply(before, oldMode,oldChannels); }
    @Override public String getDescription() { return clip.getLabel(); }
}
