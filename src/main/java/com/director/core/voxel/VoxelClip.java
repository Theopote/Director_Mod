package com.director.core.voxel;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.clip.ClipKeyframe;
import java.util.BitSet;
import java.util.Objects;

public final class VoxelClip extends TimelineClip {
    private VoxelGraphic graphic;
    private transient VoxelMorph.Plan plan;
    private transient VoxelMorph.Frame lastFrame;
    private transient double lastProgress;
    private transient VoxelPaint.Sample lastSourcePaint, lastTargetPaint;

    private void invalidateMorph() {
        plan = null;
        lastFrame = null;
        lastSourcePaint = lastTargetPaint = null;
    }

    VoxelMorph.Frame morphFrame(VoxelClip next, double progress, VoxelGraphic.Pose pose, VoxelEffects.Morph mode,
                                VoxelPaint.Sample source, VoxelPaint.Sample target) {
        var pairing = planFor(next,mode);
        if (lastFrame == null || progress != lastProgress || !pose.equals(lastFrame.pose())
                || !Objects.equals(source,lastSourcePaint) || !Objects.equals(target,lastTargetPaint)) {
            lastFrame = VoxelMorph.interpolate(pairing,progress,pose,source,target);
            lastSourcePaint = source;
            lastTargetPaint = target;
            lastProgress = progress;
        }
        return lastFrame;
    }
    VoxelMorph.Plan planFor(VoxelClip next) { return planFor(next,effects.morph()); }

    VoxelMorph.Plan planFor(VoxelClip next, VoxelEffects.Morph mode) {
        if (plan == null || plan.source() != graphic || plan.target() != next.graphic()
                || plan.mode() != mode) {
            lastFrame = null;
            plan = VoxelMorph.plan(this,next,mode);
        }
        return plan;
    }

    private VoxelEffects effects = VoxelEffects.NONE;
    private byte[] groups;
    private int groupCount;
    public VoxelEffects effects() { return effects; }
    public void setEffects(VoxelEffects value) {
        effects = Objects.requireNonNull(value);
        invalidateMorph();
    }
    public double group(int i) {
        if (groups == null) return (i%graphic.width()+.5)/graphic.width();
        return (Byte.toUnsignedInt(groups[i])+.5)/groupCount;
    }

    private BitSet cells;
    private BitSet border;
    private byte[] sides, pixels;
    private int count;
    private java.util.Map<Integer,VoxelStructure.State> sparse;
    public VoxelStructure.State state(int i,int z) {
        if (z<0 || z>=graphic.depth() || i<0 || i>=graphic.width()*graphic.height()) return null;
        return sparse.get(i*VoxelStructure.SPAN+z);
    }
    private byte[] structureFaces;
    public int visibleFaces(int index) { return structureFaces[index]; }
    public int structureFaces(int i,int z) {
        int w=graphic.width();
        int faces=0;
        if (i%w==0 || state(i-1,z)==null) faces|=1;
        if (i%w==w-1 || state(i+1,z)==null) faces|=2;
        if (state(i-w,z)==null) faces|=4;
        if (state(i+w,z)==null) faces|=8;
        if (state(i,z-1)==null) faces|=16;
        if (state(i,z+1)==null) faces|=32;
        return faces;
    }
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
        effects = other.effects;
    }

    public void setGraphic(VoxelGraphic value) {
        invalidateMorph();
        Objects.requireNonNull(value);
        if (graphic!=null && graphic.structure()!=null && graphic.structure()==value.structure()
                && graphic.width()==value.width() && graphic.height()==value.height() && graphic.depth()==value.depth()) {
            graphic=value;
            return;
        }
        graphic = value;
        structureFaces = null;
        cells = value.cells();
        border = BitSet.valueOf(java.util.Base64.getDecoder().decode(value.border()));
        pixels = value.image() == null ? null : value.image().data();
        count = 0;
        sides = new byte[cells.length()];
        int w = value.width();
        sparse=null;
        if (value.structure()!=null) {
            sparse=new java.util.HashMap<>();
            var shape=value.structure();
            for (var c : shape.cells()) sparse.put(c.column(w,value.height())*VoxelStructure.SPAN+c.z(),
                    shape.palette().get(c.material()));
            count=sparse.size();
            structureFaces=new byte[count];
            int cursor=0;
            for (var c : shape.cells())
                structureFaces[cursor++] = (byte)structureFaces(c.column(w,value.height()),c.z());
            groups=null;
            return;
        }
        var ids = java.util.Base64.getDecoder().decode(value.glyphs());
        groups = ids.length==0 ? null : new byte[cells.length()];
        var ranks = new int[256];
        for (byte id : ids) ranks[Byte.toUnsignedInt(id)] = 1;
        groupCount = 0;
        for (int i=0; i<ranks.length; i++) if (ranks[i]!=0) ranks[i]=groupCount++;
        int index=0;
        for (int i = nextCell(0); i >= 0; i = nextCell(i+1)) {
            if (groups!=null) groups[i]=(byte)ranks[Byte.toUnsignedInt(ids[index++])];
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
        effects = voxel.effects;
    }
    @Override public boolean hasSameStateAs(TimelineClip other) {
        return other instanceof VoxelClip voxel && effects.equals(voxel.effects) && graphic.equals(voxel.graphic) && super.hasSameStateAs(other);
    }
}
