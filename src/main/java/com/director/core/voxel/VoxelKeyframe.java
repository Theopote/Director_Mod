package com.director.core.voxel;
import com.director.timeline.model.clip.ClipKeyframe;
import com.director.timeline.model.TimelineInterpolation;
import java.util.Objects;
public final class VoxelKeyframe extends ClipKeyframe {
    private VoxelGraphic.Pose value;
    private VoxelChannels channels=VoxelChannels.ALL;
    public VoxelChannels channels() { return channels; }
    public void setChannels(VoxelChannels value) { channels=Objects.requireNonNull(value); }
    public VoxelKeyframe(float time,VoxelGraphic.Pose value) { super(time);this.value=Objects.requireNonNull(value); }
    private VoxelKeyframe(java.util.UUID id,float time,VoxelGraphic.Pose value) { super(id,time,TimelineInterpolation.LINEAR);this.value=Objects.requireNonNull(value); }
    public VoxelGraphic.Pose value() { return value; }
    public void setValue(VoxelGraphic.Pose value) { this.value=Objects.requireNonNull(value); }
    @Override public VoxelKeyframe copy() {
        var copy=new VoxelKeyframe(getTime(),value);copy.channels=channels;copy.setInterpolation(getInterpolation());return copy;
    }
    @Override public VoxelKeyframe snapshot() {
        var copy=new VoxelKeyframe(getId(),getTime(),value);copy.channels=channels;copy.setInterpolation(getInterpolation());return copy;
    }
    @Override public boolean hasSameStateAs(ClipKeyframe other) {
        return super.hasSameStateAs(other) && channels.equals(((VoxelKeyframe)other).channels) && value.equals(((VoxelKeyframe) other).value());
    }
}
