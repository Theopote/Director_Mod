package com.director.ui.actor.placement;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorType;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;

/** Phase 2.1 DIR-016-00: placement refuses unsafe editor/project context before mutating. */
class ActorPlacementEditingSafetyTest {

    @Test
    void createRejectsNonCurrentRegistryEvenWhenPaused() {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setPlaying(false);
        var actor = new Actor(UUID.randomUUID(), "hero", ActorType.PLAYER);
        assertThrows(IllegalArgumentException.class,
                () -> ActorPlacementEditing.create(model, new ActorRegistry(), actor,
                        new Vector3f(0, 64, 0), new Vector3f(0, 0, 0)));
    }
}
