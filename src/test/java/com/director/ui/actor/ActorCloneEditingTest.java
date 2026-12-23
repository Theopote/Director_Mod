package com.director.ui.actor;

import com.director.actor.*;
import com.director.actor.rig.skeleton.LimbBendMode;
import com.director.timeline.model.*;
import com.director.ui.timeline.commands.*;
import org.junit.jupiter.api.*;

import static org.junit.jupiter.api.Assertions.*;

class ActorCloneEditingTest {
    @BeforeEach void setup() { ActorRegistryManager.setRegistry(new ActorRegistry()); }
    @AfterEach void cleanup() { TimelineCommandBridge.bind(null); ActorRegistryManager.setRegistry(null); }

    @Test
    void cloneCreatesNewUuidWithCopiedAppearanceAndUndoRemovesClone() {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        var history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        history.setModel(model);

        var registry = ActorRegistryManager.getInstance();
        Actor source = registry.createActor("Hero", ActorType.PLAYER);
        source.setPlayerModel(Actor.PlayerModel.SLIM);
        source.setLimbBendMode(LimbBendMode.SHARP);
        source.setSkinFileName("skins/hero.png");
        source.getRigProfile().getStyle().tempo = 1.25f;
        source.getRigProfile().getStyle().motionScale = 1.4f;

        Actor clone = ActorProjectEditing.cloneActor(model, registry, source);

        assertNotEquals(source.getActorId(), clone.getActorId());
        assertEquals("Hero1", clone.getName());
        assertEquals(Actor.PlayerModel.SLIM, clone.getPlayerModel());
        assertEquals(LimbBendMode.SHARP, clone.getLimbBendMode());
        assertEquals("skins/hero.png", clone.getSkinFileName());
        assertEquals(1.25f, clone.getRigProfile().getStyle().tempo, 1e-4f);
        assertEquals(1.4f, clone.getRigProfile().getStyle().motionScale, 1e-4f);
        assertSame(clone, registry.getActor(clone.getActorId()).orElse(null));
        assertNotSame(source.getRigProfile(), clone.getRigProfile());

        // Mutating clone style must not affect source
        clone.getRigProfile().getStyle().tempo = 0.8f;
        assertEquals(1.25f, source.getRigProfile().getStyle().tempo, 1e-4f);

        assertTrue(history.undo());
        assertTrue(registry.getActor(clone.getActorId()).isEmpty());
        assertSame(source, registry.getActor(source.getActorId()).orElse(null));

        assertTrue(history.redo());
        assertSame(clone, registry.getActor(clone.getActorId()).orElse(null));
    }

    @Test
    void cloneDoesNotCreateTimelineTrack() {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineCommandBridge.bind(new TimelineCommandHistory());
        var registry = ActorRegistryManager.getInstance();
        Actor source = registry.createActor("Solo", ActorType.PLAYER);
        int tracksBefore = model.getTrackCount();
        ActorProjectEditing.cloneActor(model, registry, source);
        assertEquals(tracksBefore, model.getTrackCount(), "Clone must not auto-create a track");
    }
}
