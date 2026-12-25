package com.director.timeline.model.entity;

import com.director.actor.rig.skeleton.PoseBlendSettings;
import com.director.actor.rig.skeleton.PoseLayer;
import com.director.actor.rig.skeleton.RigPose;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** A-01: cross-action OVERRIDE bone fights must conflict. */
class ActorPresetConflictTest {

    @Test
    void differentActionsWithOverlappingOverrideConflict() {
        var wave = binding("wave", PoseLayer.BlendMode.OVERRIDE, 1f, RigPose.ALL_CHANNELS, true, Set.of());
        var attack = binding("attack", PoseLayer.BlendMode.OVERRIDE, 1f, RigPose.ALL_CHANNELS, true, Set.of());
        assertTrue(wave.conflictsWith(attack));
        assertTrue(attack.conflictsWith(wave));
    }

    @Test
    void additiveDoesNotConflictWithOverride() {
        var wave = binding("wave", PoseLayer.BlendMode.OVERRIDE, 1f, RigPose.ALL_CHANNELS, true, Set.of());
        var idle = binding("idle", PoseLayer.BlendMode.ADDITIVE, .5f, RigPose.ALL_CHANNELS, true, Set.of());
        assertFalse(wave.conflictsWith(idle));
        assertFalse(idle.conflictsWith(wave));
    }

    @Test
    void disjointBoneIdsDoNotConflict() {
        var left = binding("wave", PoseLayer.BlendMode.OVERRIDE, 1f, RigPose.ROTATION, false, Set.of("left_arm"));
        var right = binding("attack", PoseLayer.BlendMode.OVERRIDE, 1f, RigPose.ROTATION, false, Set.of("right_arm"));
        assertFalse(left.conflictsWith(right));
    }

    @Test
    void zeroWeightDoesNotConflict() {
        var wave = binding("wave", PoseLayer.BlendMode.OVERRIDE, 1f, RigPose.ALL_CHANNELS, true, Set.of());
        var muted = binding("attack", PoseLayer.BlendMode.OVERRIDE, 0f, RigPose.ALL_CHANNELS, true, Set.of());
        assertFalse(wave.conflictsWith(muted));
    }

    private static ActorPresetBinding binding(
            String id, PoseLayer.BlendMode mode, float weight, int channels, boolean allBones, Set<String> bones) {
        return new ActorPresetBinding(id, false, 1f, new PoseBlendSettings(mode, weight, channels, allBones, bones));
    }
}
