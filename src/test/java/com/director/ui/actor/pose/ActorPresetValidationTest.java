package com.director.ui.actor.pose;

import com.director.actor.rig.skeleton.PoseBlendSettings;
import com.director.actor.rig.skeleton.PoseLayer;
import com.director.actor.rig.skeleton.RigPose;
import com.director.timeline.model.entity.ActorPresetBinding;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ActorPresetValidationTest {
    @Test
    void rejectsOverlappingOverrideAcrossActions() {
        var primary = new ActorPresetBinding("walk", false, 1f,
                new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE, 1f, RigPose.ROTATION, false, Set.of("head")));
        var secondary = new ActorPresetBinding("wave", false, 1f,
                new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE, 1f, RigPose.ROTATION, false, Set.of("head")));
        assertThrows(IllegalArgumentException.class,
                () -> ActorPresetValidation.requireDistinctOverride(primary, secondary));
    }

    @Test
    void allowsDifferentActionAdditive() {
        var primary = new ActorPresetBinding("walk", false, 1f, PoseBlendSettings.DEFAULT);
        var secondary = new ActorPresetBinding("wave", false, 1f,
                new PoseBlendSettings(PoseLayer.BlendMode.ADDITIVE, .5f, RigPose.ROTATION, false, Set.of("head")));
        assertDoesNotThrow(() -> ActorPresetValidation.requireDistinctOverride(primary, secondary));
    }

    @Test
    void allowsZeroWeightOverride() {
        var primary = new ActorPresetBinding("walk", false, 1f, PoseBlendSettings.DEFAULT);
        var secondary = new ActorPresetBinding("walk", false, 1f,
                new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE, 0f, RigPose.ALL_CHANNELS, true, Set.of()));
        assertDoesNotThrow(() -> ActorPresetValidation.requireDistinctOverride(primary, secondary));
    }

    @Test
    void sameActionCanUseDisjointOverrideScopes() {
        var primary = new ActorPresetBinding("walk", false, 1f,
                new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE, 1f, RigPose.ROTATION, false, Set.of("left_leg")));
        var secondary = new ActorPresetBinding("walk", false, 1f,
                new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE, .8f, RigPose.ROTATION, false, Set.of("head")));
        assertDoesNotThrow(() -> ActorPresetValidation.requireDistinctOverride(primary, secondary));
    }
}
