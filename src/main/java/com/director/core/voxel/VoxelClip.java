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
    private BitSet border;
    private byte[] sides, pixels;
    private int count;
    private static final VoxelGraphic.Material[] MATERIALS = VoxelGraphic.Material.values();
    public int layers(int i) { return pixels == null ? graphic.depth() : pixels[2*i+1]; }
    public VoxelGraphic.Material pixel(int i) { return MATERIALS[pixels[2*i]]; }
    public int sides(int i, int z) {
        int result = sides[i];
        if (pixels == null || z == 0) return result;
        int w = graphic.width();
        if ((result&1)==0 && layers(i-1)<=z) result |= 1;
        if ((result&2)==0 && layers(i+1)<=z) result |= 2;
        if ((result&4)==0 && layers(i-w)<=z) result |= 4;
        if ((result&8)==0 && layers(i+w)<=z) result |= 8;
        return result;
    }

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
        border = BitSet.valueOf(java.util.Base64.getDecoder().decode(value.border()));
        pixels = value.image() == null ? null : value.image().data();
        count = 0;
        sides = new byte[cells.length()];
        int w = value.width();
        for (int i = nextCell(0); i >= 0; i = nextCell(i+1)) {
            count += layers(i);
            if (i % w == 0 || !cells.get(i-1)) sides[i] |= 1;
            if (i % w == w-1 || !cells.get(i+1)) sides[i] |= 2;
            if (i < w || !cells.get(i-w)) sides[i] |= 4;
            if (!cells.get(i+w)) sides[i] |= 8;
        }
    }

    public VoxelGraphic graphic() { return graphic; }
    public boolean occupied(int i) { return cells.get(i); }
    public int nextCell(int index) { return cells.nextSetBit(index); }
    public boolean isBorder(int i) { return border.get(i); }
    public int sides(int i) { return sides[i]; }
    public int count() { return count; }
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
