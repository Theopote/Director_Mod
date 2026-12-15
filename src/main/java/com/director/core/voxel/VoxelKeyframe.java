package com.director.core.voxel;
import com.director.timeline.model.clip.ClipKeyframe;
import com.director.timeline.model.TimelineInterpolation;
import java.util.Objects;
public final class VoxelKeyframe extends ClipKeyframe {
    private VoxelGraphic.Pose value;
    public VoxelKeyframe(float time,VoxelGraphic.Pose value) { super(time);this.value=Objects.requireNonNull(value); }
    private VoxelKeyframe(java.util.UUID id,float time,VoxelGraphic.Pose value) { super(id,time,TimelineInterpolation.LINEAR);this.value=Objects.requireNonNull(value); }
    public VoxelGraphic.Pose value() { return value; }
    public void setValue(VoxelGraphic.Pose value) { this.value=Objects.requireNonNull(value); }
    @Override public VoxelKeyframe copy() {
        var copy=new VoxelKeyframe(getTime(),value);copy.setInterpolation(getInterpolation());return copy;
    }
    @Override public VoxelKeyframe snapshot() {
        var copy=new VoxelKeyframe(getId(),getTime(),value);copy.setInterpolation(getInterpolation());return copy;
    }
    @Override public boolean hasSameStateAs(ClipKeyframe other) {
        return super.hasSameStateAs(other) && value.equals(((VoxelKeyframe) other).value());
    }
}
