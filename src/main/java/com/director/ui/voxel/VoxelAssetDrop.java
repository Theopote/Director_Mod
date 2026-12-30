package com.director.ui.voxel;

import com.director.core.voxel.*;
import com.director.timeline.model.*;

public record VoxelAssetDrop(Object session,VoxelAsset asset) {
    public static final String TYPE="DIRECTOR_VOXEL";

    public boolean insert(TimelineModel model,TimelineTrack track,float start,boolean linked) {
        if (model.voxelSession()!=session || asset.kind()==VoxelAsset.Kind.STYLE
                || linked && !model.getVoxelAssets().contains(asset)
                || model.isScrubbing()) return false;
        try {
            return VoxelCreation.insert(model,track,asset.instantiate(Math.max(0,start),VoxelCreation.cameraAnchor(),linked));
        } catch (IllegalArgumentException invalid) { return false; }
    }
}
