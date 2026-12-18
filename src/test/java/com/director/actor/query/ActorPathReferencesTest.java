package com.director.actor.query;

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
import com.director.ui.actor.path.ActorPathEditing;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 1.5: path identity must not be deleted while timeline clips still bind it. */
class ActorPathReferencesTest {
    private TimelineModel model;
    private TimelineCommandHistory history;
    private ActorPathLibrary library;

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        history = new TimelineCommandHistory();
        history.setModel(model);
        TimelineCommandBridge.bind(history);
        library = new ActorPathLibrary();
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
    }

    @Test
    void referenceCountCountsRouteClips() {
        ActorPathDefinition path = new ActorPathDefinition("Road");
        library.add(path);
        assertEquals(0, ActorPathReferences.referenceCount(model, path.getId()));

        ActorRegistry registry = new ActorRegistry();
        Actor actor = registry.createActor("Walker", ActorType.PLAYER);
        ActorTrack payload = new ActorTrack();
        payload.setActorRef(new ActorRef(actor.getActorId()));
        ActorRouteClip route = new ActorRouteClip("Walk", 0f, 2f);
        route.setSourcePathId(path.getId());
        payload.addClip(route);
        TimelineTrack track = new TimelineTrack("Actor", TrackType.ACTOR);
        track.setActorTrackPayload(payload);
        model.addTrack(track);

        assertEquals(1, ActorPathReferences.referenceCount(model, path.getId()));
        assertEquals(0, ActorPathReferences.referenceCount(model, UUID.randomUUID()));
    }

    @Test
    void deleteReferencedPathIsRejectedWithoutMutation() {
        ActorPathDefinition path = new ActorPathDefinition("Road");
        path.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(1, 0, 0)));
        library.add(path);

        ActorRegistry registry = new ActorRegistry();
        Actor actor = registry.createActor("Walker", ActorType.PLAYER);
        ActorTrack payload = new ActorTrack();
        payload.setActorRef(new ActorRef(actor.getActorId()));
        ActorRouteClip route = new ActorRouteClip("Walk", 0f, 2f);
        route.setSourcePathId(path.getId());
        payload.addClip(route);
        TimelineTrack track = new TimelineTrack("Actor", TrackType.ACTOR);
        track.setActorTrackPayload(payload);
        model.addTrack(track);

        assertThrows(IllegalArgumentException.class,
                () -> ActorPathEditing.remove(model, library, path, () -> {}));
        assertSame(path, library.get(path.getId()));
        assertEquals(0, history.getUndoSize());
    }

    @Test
    void deleteUnreferencedPathSucceeds() {
        ActorPathDefinition path = new ActorPathDefinition("Unused");
        path.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(1, 0, 0)));
        library.add(path);

        ActorPathEditing.remove(model, library, path, () -> {});
        assertNull(library.get(path.getId()));
        assertEquals(1, history.getUndoSize());
        assertTrue(history.undo());
        assertSame(path, library.get(path.getId()));
    }
}
