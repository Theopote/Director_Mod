package com.director.core.voxel;

import static com.director.core.voxel.VoxelEffects.*;
import static com.director.core.voxel.VoxelEffects.Kind.*;

/** Presets expand into regular phases. Projects never depend on a preset name or ordinal. */
public enum VoxelPreset {
    TITLE("presetTitle", new Phase(TYPE,1,12,false), new Phase(DISSOLVE,.65f,12,true)),
    BUILD("presetBuild", new Phase(GROW,1.4f,12,false), new Phase(FALL,1,12,true)),
    SCANNER("presetScanner", new Phase(SCAN,.8f,12,false), new Phase(SCAN,.8f,12,true)),
    ASSEMBLE("presetAssemble", new Phase(FLY,1.2f,12,false), new Phase(BURST,.85f,16,false)),
    RIPPLE("presetRipple", new Phase(WAVE,1,4,false), new Phase(WAVE,1,4,true)),
    VORTEX("presetVortex", new Phase(SWIRL,1.5f,8,false), new Phase(SWIRL,1.2f,8,true)),
    CLEAR("presetClear", OFF, OFF);

    public final String key;
    private final Phase entrance, exit;

    VoxelPreset(String key, Phase entrance, Phase exit) {
        this.key = key;
        this.entrance = entrance;
        this.exit = exit;
    }

    public VoxelEffects apply(VoxelEffects current) {
        return new VoxelEffects(entrance,exit,current.seed(),current.morph(),current.seconds(),current.paint(),current.layerPaints(),current.flow());
    }

    public boolean matches(VoxelEffects effects) {
        return entrance.equals(effects.entrance()) && exit.equals(effects.exit());
    }
}
