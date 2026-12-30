package com.director.ui.properties.adapters;

import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelGraphic.Pose;
import com.director.core.voxel.VoxelKeyframe;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;

/** Only poses change. Resolve by persistent ID because undo can recreate key objects. */
record VoxelKeyDraft(Map<UUID, Pose> before, Map<UUID, Pose> after) {
    VoxelKeyDraft {
        before = Map.copyOf(before);
        after = Map.copyOf(after);
    }

    static VoxelKeyDraft capture(VoxelClip clip) {
        Map<UUID, Pose> values = new HashMap<>();
        for (var item : clip.getClipKeyframes())
            values.put(item.getId(), ((VoxelKeyframe)item).value());
        return new VoxelKeyDraft(values, values);
    }

    boolean matches(VoxelClip clip) {
        if (clip.getClipKeyframes().size() != before.size()) return false;
        for (var item : clip.getClipKeyframes())
            if (!((VoxelKeyframe)item).value().equals(before.get(item.getId()))) return false;
        return true;
    }

    VoxelKeyDraft transform(UnaryOperator<Pose> op) {
        if (after.isEmpty()) return this;
        Map<UUID, Pose> values = new HashMap<>();
        after.forEach((id, pose) -> values.put(id, op.apply(pose)));
        return new VoxelKeyDraft(before, values);
    }

    boolean changed() { return !before.equals(after); }

    void install(VoxelClip clip, boolean forward) {
        var values = forward ? after : before;
        for (var item : clip.getClipKeyframes()) {
            var pose = values.get(item.getId());
            if (pose != null) ((VoxelKeyframe)item).setValue(pose);
        }
    }
}
