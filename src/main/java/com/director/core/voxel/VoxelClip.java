package com.director.core.voxel;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TrackType;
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
        return graphic.from().interpolate(graphic.to(), ((double)time-getStartTime()) / ((double)getEndTime()-getStartTime()));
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
