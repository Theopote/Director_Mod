package com.director.core.voxel;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.clip.ClipKeyframe;
import java.util.BitSet;
import java.util.Objects;

public final class VoxelClip extends TimelineClip {
    private VoxelGrid grid;
    public VoxelGrid grid() { return grid; }
    public void setGrid(VoxelGrid value) { grid=Objects.requireNonNull(value); }
    private boolean hidden;
    public boolean hidden() { return hidden; }
    public void setHidden(boolean value) { hidden = value; }
    private java.util.UUID sourceAsset;
    public java.util.UUID sourceAsset() { return sourceAsset; }
    public void bindAsset(java.util.UUID id) { sourceAsset = id; }
    private VoxelGraphic graphic;
    private transient VoxelMorph.Plan plan;
    private transient VoxelMorph.Frame lastFrame;
    private transient double lastProgress;
    private transient VoxelPaint.Frame lastSourcePaint, lastTargetPaint;

    private void invalidateMorph() {
        plan = null;
        lastFrame = null;
        lastSourcePaint = lastTargetPaint = null;
    }

    VoxelMorph.Frame morphFrame(VoxelClip next, double progress, VoxelGraphic.Pose pose, VoxelEffects.Morph mode,
                                VoxelPaint.Frame source, VoxelPaint.Frame target) {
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
    private it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap sparse;

    /** Stable index into both the baked cells and the current frame's material array. */
    public int cellIndex(int i,int z) {
        if (sparse==null || z<0 || z>=graphic.depth() || i<0 || i>=graphic.width()*graphic.height()) return -1;
        return sparse.get(i*VoxelStructure.SPAN+z);
    }

    public VoxelStructure.State state(int i,int z) {
        int index=cellIndex(i,z);
        if (index<0) return null;
        var shape=graphic.structure();
        return shape.palette().get(shape.cells().get(index).material());
    }
    private VoxelSurface[][] layered;
    public VoxelSurface layerMaterial(int i,int z) { return layered[i][z]; }

    VoxelLayers.Slot paintSlot(int i,int z,boolean animateEdges,int cellIndex) {
        if (graphic.structure()==null)
            return VoxelLayers.textSlot(graphic.depth(),z,isBorder(i));
        boolean edges = animateEdges || graphic.layers()!=null
                && graphic.layers().overrides().containsKey(VoxelLayers.Slot.EDGE);
        int mask = cellIndex<0 ? structureFaces(i,z) : visibleFaces(cellIndex);
        return VoxelLayers.geometrySlot((mask&32)!=0,(mask&16)!=0,(mask&3)!=0,(mask&12)!=0,edges);
    }

    private byte[] structureFaces;
    public int visibleFaces(int index) { return structureFaces[index]; }
    public int structureFaces(int i,int z) {
        int w=graphic.width();
        int faces=0;
        if (i%w==0 || cellIndex(i-1,z)<0) faces|=1;
        if (i%w==w-1 || cellIndex(i+1,z)<0) faces|=2;
        if (cellIndex(i-w,z)<0) faces|=4;
        if (cellIndex(i+w,z)<0) faces|=8;
        if (cellIndex(i,z-1)<0) faces|=16;
        if (cellIndex(i,z+1)<0) faces|=32;
        return faces;
    }
    private static final VoxelGraphic.Material[] MATERIALS = VoxelGraphic.Material.values();
    public int layers(int i) { return pixels == null ? graphic.depth() : pixels[2*i+1]; }
    public VoxelSurface pixel(int i) {
        int index = pixels[2*i];
        var colors = graphic.image().swatches();
        return colors.isEmpty() ? MATERIALS[index] : colors.get(index).block();
    }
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
        grid=VoxelGrid.defaults(graphic);
        setGraphic(graphic);
    }

    private VoxelClip(VoxelClip other) {
        super(other);
        setGraphic(other.graphic);
        grid=other.grid;
        hidden = other.hidden;
        sourceAsset = other.sourceAsset;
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
        layered = value.layers()!=null && value.structure()==null ? new VoxelSurface[cells.length()][] : null;
        sparse=null;
        if (value.structure()!=null) {
            var shape=value.structure();
            sparse=new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap(shape.cells().size());
            sparse.defaultReturnValue(-1);
            int index=0;
            for (var c : shape.cells()) sparse.put(c.column(w,value.height())*VoxelStructure.SPAN+c.z(),index++);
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
            if (layered!=null) {
                layered[i] = new VoxelSurface[value.depth()];
                for (int z=0;z<value.depth();z++)
                    layered[i][z] = value.layers().text(value,i,z,isBorder(i));
            }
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
        return sample(time,graphic.from(),graphic.to());
    }

    /** Preview endpoints use the owner's actual duration, keys and interpolation. */
    public VoxelGraphic.Pose sample(float time,VoxelGraphic.Pose from,VoxelGraphic.Pose to) {
        return sample(time,from,to,java.util.Map.of());
    }

    public VoxelGraphic.Pose sample(float time, VoxelGraphic.Pose from, VoxelGraphic.Pose to,
                                    java.util.Map<java.util.UUID,VoxelGraphic.Pose> overrides) {
        VoxelKeyframe p0=null,r0=null,s0=null,p1=null,r1=null,s1=null;
        for (var item:getClipKeyframes()) {
            var key=(VoxelKeyframe)item;
            var channels=key.channels();
            if (key.getTime()<=time) {
                if (channels.position()!=null) p0=key;
                if (channels.rotation()!=null) r0=key;
                if (channels.scale()!=null) s0=key;
            } else {
                if (p1==null && channels.position()!=null) p1=key;
                if (r1==null && channels.rotation()!=null) r1=key;
                if (s1==null && channels.scale()!=null) s1=key;
                if (p1!=null && r1!=null && s1!=null) break;
            }
        }
        var position=channel(0,p0,p1,time,from,to,overrides);
        // Common case: all three tracks use the same segment and easing.
        if (p0==r0 && p0==s0 && p1==r1 && p1==s1 && (p0==null ||
                p0.channels().position().equals(p0.channels().rotation()) &&
                p0.channels().position().equals(p0.channels().scale()))) return position;
        var rotation=channel(1,r0,r1,time,from,to,overrides);
        var scale=channel(2,s0,s1,time,from,to,overrides);
        return new VoxelGraphic.Pose(position.x(),position.y(),position.z(),rotation.yaw(),scale.scale(),
                rotation.pitch(),rotation.roll(),scale.scaleY(),scale.scaleZ());
    }

    private VoxelGraphic.Pose channel(int index,VoxelKeyframe a,VoxelKeyframe b,float time,
                                     VoxelGraphic.Pose from,VoxelGraphic.Pose to,
                                     java.util.Map<java.util.UUID,VoxelGraphic.Pose> overrides) {
        float start=a==null ? getStartTime() : a.getTime();
        float end=b==null ? getEndTime() : b.getTime();
        if (a!=null) from=overrides.getOrDefault(a.getId(),a.value());
        if (b!=null) to=overrides.getOrDefault(b.getId(),b.value());
        if (end<=start || time<=start) return from;
        if (time>=end) return to;
        double t=((double)time-start)/((double)end-start);
        return from.interpolate(to,a==null ? t : a.channels().get(index).fraction(t,a.getInterpolation()));
    }

    @Override public void addKeyframe(float time) {
        if (containsTime(time) && findKeyframeAt(time, .0001f) == null) addKeyframe(new VoxelKeyframe(time, grid.snap(graphic,sample(time))));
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
        grid=voxel.grid;
        hidden = voxel.hidden;
        sourceAsset = voxel.sourceAsset;
        effects = voxel.effects;
    }
    @Override public boolean hasSameStateAs(TimelineClip other) {
        return other instanceof VoxelClip voxel && grid.equals(voxel.grid) && hidden==voxel.hidden && Objects.equals(sourceAsset,voxel.sourceAsset) && effects.equals(voxel.effects) && graphic.equals(voxel.graphic) && super.hasSameStateAs(other);
    }
}
