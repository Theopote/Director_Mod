package com.director.ui.timeline.commands;

import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelGraphic;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineClipCopies;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.clip.ClipKeyframe;
import com.director.timeline.model.entity.EntityTimelineClip;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits one ordinary clip at a time. Both sides stay at least {@link #MIN_SIDE} seconds.
 * Container clips and actor clips are refused so their internal clocks stay intact.
 */
public final class SplitClipCommand extends BaseTimelineCommand {
    public static final float MIN_SIDE = 0.05f;

    private final TimelineTrack track;
    private final TimelineClip clip;
    private final float time;
    private final float originalEnd;
    private final List<ClipKeyframe> originalKeys;
    private VoxelGraphic originalGraphic;
    private final java.util.Map<com.director.core.voxel.VoxelKeyframe,com.director.core.voxel.VoxelChannels> channels=new java.util.IdentityHashMap<>();
    private com.director.core.voxel.VoxelEffects originalEffects;
    private TimelineClip right;
    private boolean applied;

    public SplitClipCommand(TimelineModel model, TimelineTrack track, TimelineClip clip, float time) {
        super(model, "clip_split");
        this.track = track;
        this.clip = clip;
        this.time = time;
        this.originalEnd = clip != null ? clip.getEndTime() : 0f;
        this.originalKeys = clip == null ? List.of() : new ArrayList<>(clip.getClipKeyframes());
    }

    public static boolean canSplit(TimelineClip clip, float time) {
        if (clip == null || clip instanceof EntityTimelineClip || clip.getBoundContainerId() != null) return false;
        if (clip instanceof VoxelClip voxel) {
            if (com.director.core.voxel.VoxelMorph.active(voxel,time) || voxel.effects().frame(voxel,time) != null) return false;
        }
        TimelineTrack parent = clip.getParentTrack();
        if (parent != null && (parent.isLocked() || parent.getType() == TrackType.CONTAINER || parent.getType() == TrackType.ACTOR)) {
            return false;
        }
        return time >= clip.getStartTime() + MIN_SIDE && time <= clip.getEndTime() - MIN_SIDE;
    }

    @Override
    protected void doExecute() {
        if (track == null || !canSplit(clip, time) || clip.getParentTrack() != track) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        if (right == null) {
            right = TimelineClipCopies.copy(clip);
            right.setStartTime(time);
        }
        if (clip instanceof VoxelClip left && right instanceof VoxelClip next) {
            originalGraphic = left.graphic();
            originalEffects = left.effects();
            var off = com.director.core.voxel.VoxelEffects.OFF;
            left.setEffects(new com.director.core.voxel.VoxelEffects(originalEffects.entrance(),off,originalEffects.seed(),
                    com.director.core.voxel.VoxelEffects.Morph.OFF,1,originalEffects.paint(),originalEffects.layerPaints(),
                    originalEffects.flow()==null ? null : originalEffects.flow().before((double)time-left.getStartTime())));
            next.setEffects(new com.director.core.voxel.VoxelEffects(off,originalEffects.exit(),originalEffects.seed(),originalEffects.morph(),originalEffects.seconds(),
                    originalEffects.paint()==null ? null : originalEffects.paint().shifted((double)time-left.getStartTime()),
                    originalEffects.shiftedLayers((double)time-left.getStartTime()),
                    originalEffects.flow()==null ? null : originalEffects.flow().shifted((double)time-left.getStartTime())));
            var boundary = left.sample(time);
            for (var item:left.getClipKeyframes()) {
                var key=(com.director.core.voxel.VoxelKeyframe)item;
                channels.put(key,key.channels());
            }
            com.director.core.voxel.VoxelChannels.split(left,next,time,boundary);
            left.setGraphic(originalGraphic.withPoses(originalGraphic.from(), boundary));
            next.setGraphic(originalGraphic.withPoses(boundary, originalGraphic.to()));
        }
        clip.setEndTime(time);
        if (!track.addClip(right)) {
            restoreOriginal();
            right = null;
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        applied = true;
    }

    @Override
    protected void doUndo() {
        if (!applied || right == null) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        track.removeClip(right);
        restoreOriginal();
        applied = false;
    }

    @Override
    public boolean canUndo() {
        return applied && right != null;
    }

    @Override
    public String getDescription() {
        return "在播放头拆分片段";
    }

    public TimelineClip rightClip() {
        return right;
    }

    private void restoreOriginal() {
        clip.setEndTime(originalEnd);
        if (clip instanceof VoxelClip voxel) {
            channels.forEach(com.director.core.voxel.VoxelKeyframe::setChannels);
            voxel.setGraphic(originalGraphic);
            voxel.setEffects(originalEffects);
        }
        clip.clearKeyframes();
        for (ClipKeyframe key : originalKeys) clip.addKeyframe(key);
    }
}
