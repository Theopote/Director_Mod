package com.director.ui.actor.path;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorType;
import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibrary;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.model.entity.ActorTrack;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 1.6 DIR-015-00: referenced paths stay editable; delete/redo re-check refs. */
class ActorPathEditAvailabilityTest {
    private TimelineModel model;
    private TimelineCommandHistory history;
    private ActorPathLibrary library;
    private ActorPathDefinition path;

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        history = new TimelineCommandHistory();
        history.setModel(model);
        TimelineCommandBridge.bind(history);
        library = new ActorPathLibrary();
        path = new ActorPathDefinition("Road");
        path.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(1, 0, 0)));
        library.add(path);
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
    }

    @Test
    void referencedPathAllowsEditButBlocksDelete() {
        bindRoute(path);
        assertTrue(ActorPathEditAvailability.editReason(model, path).isEmpty());
        assertFalse(ActorPathEditAvailability.deleteReason(model, path).isEmpty());
    }

    @Test
    void referencedPathCanBeRenamed() {
        bindRoute(path);
        ActorPathEditing.rename(model, library, path, "Renamed Road", () -> {});
        assertEquals("Renamed Road", path.getName());
        assertEquals(1, history.getUndoSize());
    }

    @Test
    void deleteRedoRevalidatesReferences() {
        ActorPathEditing.remove(model, library, path, () -> {});
        assertNull(library.get(path.getId()));
        assertTrue(history.undo());
        assertSame(path, library.get(path.getId()));

        bindRoute(path);
        assertThrows(IllegalArgumentException.class, history::redo);
        assertSame(path, library.get(path.getId()));
        assertEquals(0, history.getUndoSize());
        assertEquals(1, history.getRedoSize());
    }

    private void bindRoute(ActorPathDefinition target) {
        ActorRegistry registry = new ActorRegistry();
        Actor actor = registry.createActor("Walker", ActorType.PLAYER);
        ActorTrack payload = new ActorTrack();
        payload.setActorRef(new ActorRef(actor.getActorId()));
        ActorRouteClip route = new ActorRouteClip("Walk", 0f, 2f);
        route.setSourcePathId(target.getId());
        payload.addClip(route);
        TimelineTrack track = new TimelineTrack("Actor", TrackType.ACTOR);
        track.setActorTrackPayload(payload);
        model.addTrack(track);
    }
}
