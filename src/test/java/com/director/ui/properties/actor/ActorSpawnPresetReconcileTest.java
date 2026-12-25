package com.director.ui.properties.actor;

import com.director.actor.rig.skeleton.PoseBlendSettings;
import com.director.actor.rig.skeleton.PoseLayer;
import com.director.actor.rig.skeleton.RigPose;
import com.director.timeline.model.entity.ActorPresetBinding;
import com.director.timeline.model.entity.EntitySpawnClip;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** N-1 & N-2 regression: reconcile only runs on explicit user interaction and reports downgrade. */
class ActorSpawnPresetReconcileTest {

    private static ActorPresetBinding overrideBinding(String id, float weight) {
        return new ActorPresetBinding(id, true, 1f,
                new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE, weight, RigPose.ALL_CHANNELS, true, Set.of()));
    }

    @Test
    void openingInspectorWithoutUserInteractionNeverMutatesConflictingDraft() {
        var draft = new EntitySpawnClip("spawn", 0f, 5f);
        var primary = overrideBinding("wave", 1f);
        var conflictingSecondary = overrideBinding("attack", 0.8f);
        draft.setPreset(primary);
        draft.setSecondaryPreset(conflictingSecondary);

        // N-2: Passive inspection frame must NOT mutate secondary or trigger commit/undo.
        assertFalse(ActorSpawnPresetPropertyUI.reconcileSecondaryAgainstPrimary(draft, primary, false));
        assertEquals(conflictingSecondary, draft.getSecondaryPreset());
        assertEquals(PoseLayer.BlendMode.OVERRIDE, draft.getSecondaryPreset().blend().mode());
        assertEquals(0.8f, draft.getSecondaryPreset().blend().weight(), 1e-6f);
    }

    @Test
    void userInteractionDowngradesConflictingSecondaryToAdditiveCappedAtHalfWeight() {
        var draft = new EntitySpawnClip("spawn", 0f, 5f);
        var primary = overrideBinding("wave", 1f);
        var conflictingSecondary = overrideBinding("attack", 0.9f);
        draft.setPreset(primary);
        draft.setSecondaryPreset(conflictingSecondary);

        // N-1: User interaction triggers downgrade and returns true so UI displays primary_blocked notice.
        assertTrue(ActorSpawnPresetPropertyUI.reconcileSecondaryAgainstPrimary(draft, primary, true));
        var downgraded = draft.getSecondaryPreset();
        assertNotNull(downgraded);
        assertEquals(PoseLayer.BlendMode.ADDITIVE, downgraded.blend().mode());
        assertEquals(0.5f, downgraded.blend().weight(), 1e-6f);

        // Subsequent call with already-additive secondary is a no-op.
        assertFalse(ActorSpawnPresetPropertyUI.reconcileSecondaryAgainstPrimary(draft, primary, true));
    }

    @Test
    void preservesLowerWeightWhenDowngrading() {
        var draft = new EntitySpawnClip("spawn", 0f, 5f);
        var primary = overrideBinding("wave", 1f);
        var lowWeightConflict = overrideBinding("attack", 0.3f);
        draft.setPreset(primary);
        draft.setSecondaryPreset(lowWeightConflict);

        assertTrue(ActorSpawnPresetPropertyUI.reconcileSecondaryAgainstPrimary(draft, primary, true));
        assertEquals(PoseLayer.BlendMode.ADDITIVE, draft.getSecondaryPreset().blend().mode());
        assertEquals(0.3f, draft.getSecondaryPreset().blend().weight(), 1e-6f);
    }
}
