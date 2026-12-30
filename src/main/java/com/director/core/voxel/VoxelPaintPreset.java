package com.director.core.voxel;

import static com.director.core.voxel.VoxelGraphic.Material.*;
import static com.director.core.voxel.VoxelPaint.*;

/** A preset replaces only the focused material animation. */
public enum VoxelPaintPreset {
    GOLD_SWEEP(new VoxelPaint(Mode.SWEEP,GOLD_BLOCK,2,0,null,Axis.X,null,
            new Timing(1,0,0,20,Easing.SMOOTH))),
    ICE_WAVE(new VoxelPaint(Mode.WAVE,WHITE,3,0,java.util.List.of(BLUE,CYAN,DIAMOND_BLOCK,WHITE,CYAN),Axis.Y)),
    PULSE(new VoxelPaint(Mode.BREATH,GLOWSTONE,1.5f,0,null,null,null,
            new Timing(1,.25f,3,15,Easing.SMOOTH))),
    REVEAL(new VoxelPaint(Mode.RISE,EMERALD_BLOCK,2,0,null,null,null,
            new Timing(1,.5f,1,15,Easing.OUT)));

    private final VoxelPaint paint;
    VoxelPaintPreset(VoxelPaint paint) { this.paint = paint; }
    public VoxelPaint paint() { return paint; }
}
