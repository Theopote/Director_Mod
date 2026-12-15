package com.director.core.voxel;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.clip.ClipKeyframe;
import java.util.BitSet;
import java.util.Objects;

public final class VoxelClip extends TimelineClip {
    private VoxelGraphic graphic;
    private BitSet cells;

    public VoxelClip(String label, float start, float end, VoxelGraphic graphic) {
        super(label, start, end, TrackType.VOXEL.getClipColor());
        setGraphic(graphic);
    }

    private VoxelClip(VoxelClip other) {
        super(other);
        setGraphic(other.graphic);
    }

    public void setGraphic(VoxelGraphic value) {
        graphic = Objects.requireNonNull(value);
        cells = value.cells();
    }

    public VoxelGraphic graphic() { return graphic; }
    public int nextCell(int index) { return cells.nextSetBit(index); }
    public int count() { return cells.cardinality() * graphic.depth(); }
    public VoxelGraphic.Pose sample(float time) {
        var pose = graphic.from();
        float start = getStartTime();
        var interpolation = TimelineInterpolation.LINEAR;
        for (var item : getClipKeyframes()) {
            var key = (VoxelKeyframe)item;
            if (time < key.getTime()) return between(pose, key.value(), start, key.getTime(), time, interpolation);
            pose = key.value();
            start = key.getTime();
            interpolation = key.getInterpolation();
        }
        return between(pose, graphic.to(), start, getEndTime(), time, interpolation);
    }

    private static VoxelGraphic.Pose between(VoxelGraphic.Pose a, VoxelGraphic.Pose b, float start, float end,
                                             float time, TimelineInterpolation interpolation) {
        if (end <= start || time <= start) return a;
        if (time >= end) return b;
        if (interpolation == TimelineInterpolation.STEP) return a;
        double t = ((double)time-start) / ((double)end-start);
        if (interpolation == TimelineInterpolation.SMOOTH) t = t*t*(3-2*t);
        return a.interpolate(b, t);
    }

    @Override public void addKeyframe(float time) {
        if (containsTime(time) && findKeyframeAt(time, .0001f) == null) addKeyframe(new VoxelKeyframe(time, sample(time)));
    }

    @Override public void addKeyframe(ClipKeyframe key) {
        if (!(key instanceof VoxelKeyframe)) throw new IllegalArgumentException("Expected voxel pose");
        super.addKeyframe(key);
    }

    @Override public VoxelClip duplicateShallow() { return new VoxelClip(this); }
    @Override public VoxelClip snapshot() {
        var copy = new VoxelClip(this);
        copy.restoreStateFrom(this);
        return copy;
    }
    @Override public void restoreStateFrom(TimelineClip source) {
        if (!(source instanceof VoxelClip voxel)) throw new IllegalArgumentException();
        super.restoreStateFrom(source);
        setGraphic(voxel.graphic);
    }
    @Override public boolean hasSameStateAs(TimelineClip other) {
        return other instanceof VoxelClip voxel && graphic.equals(voxel.graphic) && super.hasSameStateAs(other);
    }
}
