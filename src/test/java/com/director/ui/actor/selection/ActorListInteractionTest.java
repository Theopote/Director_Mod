package com.director.ui.actor.selection;

import com.director.actor.*;
import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.ui.actor.placement.ActorPlacementEditing;
import com.director.ui.properties.PropertyContext;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.selection.SelectionType;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.tools.ToolRegistry;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import static org.junit.jupiter.api.Assertions.*;

/** List click keeps the current tool. Identity editing is a separate gesture. */
class ActorListInteractionTest {
    private ActorRegistry registry;
    private TimelineModel model;
    private PropertyContextService pcs;

    @BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        registry = new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineCommandBridge.bind(new TimelineCommandHistory());
        pcs = PropertyContextService.get();
        pcs.clear();
        ActorSelectionHub.clearSelection();
        DirectorServices.get().uiSelection().clearSelection();
        DirectorServices.get().containerTimeline().setTimelineModel(model);
        ToolRegistry.get().clearNonSelectionActiveTool();
    }

    @AfterEach
    void tearDown() {
        ToolRegistry.get().clearNonSelectionActiveTool();
        ActorSelectionHub.clearSelection();
        pcs.clear();
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
        DirectorServices.get().containerTimeline().setTimelineModel(null);
        DirectorServices.get().uiSelection().clearSelection();
    }

    @Test void rowClickWithoutToolOpensTheTrack() {
        Actor actor = placeActor("A");
        ActorListInteraction.selectRow(actor);
        var selection = DirectorServices.get().uiSelection();
        assertEquals(SelectionType.TRACK, selection.getSelectionType());
        assertEquals(actor.getActorId(), ActorSelectionHub.getSelectedActorId());
        assertNull(pcs.getActorInspection());
        assertEquals(PropertyContext.TIMELINE, pcs.getCurrentContext());
    }

    @Test void rowClickKeepsPoseToolAndEditOpensIdentity() throws Exception {
        var tools = ToolRegistry.get();
        tools.initializeIfNeeded();
        // Pose activation asks Minecraft for a world. The list gesture only needs the active tool id.
        var active = ToolRegistry.class.getDeclaredField("activeNonSelectionToolId");
        active.setAccessible(true);
        active.set(tools, ToolRegistry.ACTOR_POSE_TOOL_ID);
        pcs.onToolActivated(ToolRegistry.ACTOR_POSE_TOOL_ID);
        assertTrue(tools.hasNonSelectionActiveTool());
        Actor first = placeActor("A");
        Actor second = placeActor("B");
        pcs.inspectActorObject(first);
        ActorListInteraction.selectRow(second);
        assertNull(pcs.getActorInspection());
        assertEquals(second.getActorId(), ActorSelectionHub.getSelectedActorId());
        assertEquals(PropertyContext.TOOL, pcs.getCurrentContext());
        ActorListInteraction.edit(first);
        assertSame(first, pcs.getActorInspection());
    }

    private Actor placeActor(String name) {
        Actor actor = new Actor(name, ActorType.PLAYER);
        model.setCurrentTime(1f);
        ActorPlacementEditing.create(model, registry, actor, new Vector3f(1, 2, 3), new Vector3f(0, 0, 0));
        return actor;
    }
}
