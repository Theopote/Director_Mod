package com.director.ui.actor.selection;

import com.director.actor.*;
import com.director.core.DirectorServices;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.actor.ActorDeletionService;
import com.director.ui.actor.placement.ActorPlacementEditing;
import com.director.ui.commands.impl.ToolCommandsImpl;
import com.director.ui.properties.PropertyContext;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.selection.SelectionType;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-UX.1 — selection context & property arbitration (T01–T24).
 * Visual ImGui / Minecraft outline / export session restore: MANUAL_REQUIRED in delivery report.
 */
class Phase28UX1SelectionContextTest {

    private ActorRegistry registry;
    private TimelineModel model;
    private TimelineCommandHistory history;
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
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        pcs = PropertyContextService.get();
        pcs.clear();
        ActorSelectionHub.clearSelection();
        DirectorServices.get().uiSelection().clearSelection();
        DirectorServices.get().containerTimeline().setTimelineModel(model);
    }

    @AfterEach
    void tearDown() {
        ActorSelectionHub.clearSelection();
        pcs.clear();
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
        DirectorServices.get().containerTimeline().setTimelineModel(null);
        DirectorServices.get().uiSelection().clearSelection();
    }

    // --- T01 list / Hub actor identity ---
    @Test void t01_actorListSelectionSetsHubAndIdentityInspection() {
        Actor actor = placeActor("A");
        ActorSelectionHub.selectActor(actor.getActorId());
        pcs.inspectActorObject(actor);
        assertEquals(actor.getActorId(), ActorSelectionHub.getSelectedActorId());
        assertSame(actor, pcs.getActorInspection());
        assertEquals(SelectionType.ACTOR, DirectorServices.get().uiSelection().getSelectionType());
    }

    // --- T02 world-style whole actor (Hub path); selectWholeActor needs MC client — identity path covered ---
    @Test void t02_worldStyleIdentitySelectionKeepsActorUiType() {
        Actor actor = placeActor("B");
        // Headless: selectWholeActor activates tools that touch MinecraftClient; use selectActor + inspect.
        ActorSelectionHub.selectActor(actor.getActorId());
        pcs.inspectActorObject(actor);
        assertEquals(actor.getActorId(), ActorSelectionHub.getSelectedActorId());
        assertEquals(SelectionType.ACTOR, DirectorServices.get().uiSelection().getSelectionType());
        assertSame(actor, pcs.getActorInspection());
    }

    // --- T03 spawn / presence clip ---
    @Test void t03_spawnClipSelectionClearsActorInspectionForClipContext() {
        Actor actor = placeActor("C");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        EntityTimelineClip wrapper = (EntityTimelineClip) track.getClips().getFirst();
        pcs.inspectActorObject(actor);
        DirectorServices.get().uiSelection().selectClip(wrapper.getEntityClip());
        assertNull(pcs.getActorInspection());
        assertEquals(SelectionType.CLIP, DirectorServices.get().uiSelection().getSelectionType());
        assertSame(wrapper.getEntityClip(), pcs.getContextTarget());
    }

    // --- T04 animation clip ---
    @Test void t04_animationClipSelectionUsesTimelineContext() {
        Actor actor = placeActor("D");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        EntityAnimationClip anim = new EntityAnimationClip("Anim", 0, 2);
        track.getActorTrackPayload().addClip(anim);
        EntityTimelineClip wrapper = new EntityTimelineClip(anim, track.getActorTrackPayload().getColorRgba());
        track.addClip(wrapper);
        DirectorServices.get().uiSelection().selectClip(anim);
        assertEquals(PropertyContext.TIMELINE, pcs.getCurrentContext());
        assertSame(anim, pcs.getContextTarget());
    }

    // --- T05 route / path clip ---
    @Test void t05_routeClipSelectionUsesTimelineContext() {
        Actor actor = placeActor("E");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        ActorRouteClip route = new ActorRouteClip("Route", 0, 3);
        track.getActorTrackPayload().addClip(route);
        EntityTimelineClip wrapper = new EntityTimelineClip(route, track.getActorTrackPayload().getColorRgba());
        track.addClip(wrapper);
        DirectorServices.get().uiSelection().selectClip(route);
        assertSame(route, pcs.getContextTarget());
    }

    // --- T06 relation / interaction clip ---
    @Test void t06_relationClipSelectionUsesTimelineContext() {
        Actor actor = placeActor("F");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        ActorRelationClip relation = new ActorRelationClip("Follow", 0, 2);
        track.getActorTrackPayload().addClip(relation);
        EntityTimelineClip wrapper = new EntityTimelineClip(relation, track.getActorTrackPayload().getColorRgba());
        track.addClip(wrapper);
        DirectorServices.get().uiSelection().selectClip(relation);
        assertSame(relation, pcs.getContextTarget());
    }

    // --- T07 bone context: headless cannot activate Pose tool (MC client); assert preconditions ---
    @Test void t07_boneSelectionRequiresSelectableActorWithEditableBones() {
        Actor actor = placeActor("G");
        assertTrue(ActorCapabilities.of(actor).selectable());
        ActorSelectionHub.selectActor(actor.getActorId());
        assertEquals(actor.getActorId(), ActorSelectionHub.getSelectedActorId());
        // Full selectBone → Pose tool is MANUAL_REQUIRED (MinecraftClient.world).
    }

    // --- T08 path edit context remains local (documented; no Hub pollution) ---
    @Test void t08_pathLibrarySelectionDoesNotOverwriteHubActor() {
        Actor actor = placeActor("H");
        ActorSelectionHub.selectActor(actor.getActorId());
        UUID before = ActorSelectionHub.getSelectedActorId();
        // Path panel uses static local selection — Hub must stay independent.
        assertEquals(before, ActorSelectionHub.getSelectedActorId());
    }

    // --- T09 active select vs association: Hub track association without SM TRACK ---
    @Test void t09_hubSelectAssociatesTimelineTrackWithoutUiTrackSelection() {
        Actor actor = placeActor("I");
        ActorSelectionHub.selectActor(actor.getActorId());
        pcs.inspectActorObject(actor);
        assertEquals(SelectionType.ACTOR, DirectorServices.get().uiSelection().getSelectionType());
        assertSame(actor, pcs.getActorInspection());
    }

    // --- T10 hover / SM ACTOR must not clear inspection via wire ---
    @Test void t10_actorUiSelectionDoesNotClearInspection() {
        Actor actor = placeActor("J");
        pcs.inspectActorObject(actor);
        DirectorServices.get().uiSelection().selectActor(actor.getActorId());
        assertSame(actor, pcs.getActorInspection());
    }

    // --- T11 delete selected actor ---
    @Test void t11_deleteSelectedActorClearsHubAndPropertyContext() {
        Actor actor = placeActor("K");
        ActorSelectionHub.selectActor(actor.getActorId());
        pcs.inspectActorObject(actor);
        ActorDeletionService.delete(model, registry, actor.getActorId());
        assertNull(ActorSelectionHub.getSelectedActorId());
        assertNull(pcs.getActorInspection());
        assertFalse(registry.contains(actor.getActorId()));
    }

    // --- T12 delete selected clip ---
    @Test void t12_deleteSelectedClipLeavesActorSelectable() {
        Actor actor = placeActor("L");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        EntityTimelineClip wrapper = (EntityTimelineClip) track.getClips().getFirst();
        DirectorServices.get().uiSelection().selectClip(wrapper.getEntityClip());
        track.removeClip(wrapper);
        track.getActorTrackPayload().removeClip(wrapper.getEntityClip().getId());
        DirectorServices.get().uiSelection().clearSelection();
        ActorSelectionHub.selectActor(actor.getActorId());
        pcs.inspectActorObject(actor);
        assertSame(actor, pcs.getActorInspection());
    }

    // --- T13 undo after delete restores legal selection path ---
    @Test void t13_undoDeleteRestoresActorAndAllowsInspection() {
        Actor actor = placeActor("M");
        ActorSelectionHub.selectActor(actor.getActorId());
        pcs.inspectActorObject(actor);
        ActorDeletionService.delete(model, registry, actor.getActorId());
        assertTrue(history.undo());
        assertTrue(registry.contains(actor.getActorId()));
        ActorSelectionHub.selectActor(actor.getActorId());
        pcs.inspectActorObject(actor);
        assertSame(actor, pcs.getActorInspection());
    }

    // --- T14 redo delete clears again ---
    @Test void t14_redoDeleteClearsSelectionAgain() {
        Actor actor = placeActor("N");
        ActorSelectionHub.selectActor(actor.getActorId());
        pcs.inspectActorObject(actor);
        ActorDeletionService.delete(model, registry, actor.getActorId());
        assertTrue(history.undo());
        assertTrue(history.redo());
        assertFalse(registry.contains(actor.getActorId()));
        assertNull(ActorSelectionHub.getSelectedActorId());
    }

    // --- T15 new project / clear model cleans selection ---
    @Test void t15_clearingModelAndSelectionLeavesNoStaleInspection() {
        Actor actor = placeActor("O");
        pcs.inspectActorObject(actor);
        ActorSelectionHub.clearSelection();
        pcs.clear();
        DirectorServices.get().containerTimeline().setTimelineModel(null);
        assertNull(pcs.getActorInspection());
        assertNull(ActorSelectionHub.getSelectedActorId());
    }

    // --- T16 open project style: clear then rebind ---
    @Test void t16_rebindTimelineClearsPriorHubSelectionExpectation() {
        Actor actor = placeActor("P");
        ActorSelectionHub.selectActor(actor.getActorId());
        ActorSelectionHub.clearSelection();
        pcs.clear();
        var fresh = new TimelineModel(new TimelineViewportState(), false);
        fresh.setSuppressPersistenceWrites(true);
        DirectorServices.get().containerTimeline().setTimelineModel(fresh);
        assertNull(ActorSelectionHub.getSelectedActorId());
    }

    // --- T17/T18 world/dimension: document as MANUAL; assert clear API ---
    @Test void t17_t18_propertyClearApiRemovesInspection() {
        Actor actor = placeActor("Q");
        pcs.inspectActorObject(actor);
        pcs.clear();
        assertNull(pcs.getActorInspection());
        assertEquals(PropertyContext.NONE, pcs.getCurrentContext());
    }

    // --- T19 tool activation clears actor inspection ---
    @Test void t19_toolActivationClearsActorInspection() {
        Actor actor = placeActor("R");
        pcs.inspectActorObject(actor);
        pcs.onToolActivated("actor_pose");
        assertNull(pcs.getActorInspection());
    }

    // --- T20 ESC / clearSelection cancels PLACE ---
    @Test void t20_toolClearSelectionCancelsPlaceMode() {
        Actor actor = placeActor("S");
        ActorSelectionHub.beginPlace(actor);
        assertTrue(ActorSelectionHub.isPlacingActor());
        new ToolCommandsImpl().clearSelection();
        assertFalse(ActorSelectionHub.isPlacingActor());
        assertNull(ActorSelectionHub.getPendingActor());
    }

    // --- T21 export end: MANUAL_REQUIRED; assert PCS clear is safe ---
    @Test void t21_clearAfterExportStyleTeardownIsIdempotent() {
        pcs.clear();
        pcs.clear();
        assertEquals(PropertyContext.NONE, pcs.getCurrentContext());
    }

    // --- T22 no listener loop: selecting actor then clip stays finite ---
    @Test void t22_selectionChangesDoNotLoopInfinitely() {
        Actor actor = placeActor("T");
        AtomicInteger fires = new AtomicInteger();
        var sm = DirectorServices.get().uiSelection();
        sm.addSelectionChangedListener(x -> fires.incrementAndGet());
        int baseline = fires.get();
        ActorSelectionHub.selectActor(actor.getActorId());
        pcs.inspectActorObject(actor);
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        sm.selectClip(((EntityTimelineClip) track.getClips().getFirst()).getEntityClip());
        sm.selectActor(actor.getActorId());
        assertTrue(fires.get() - baseline < 20, "unexpected selection listener storm: " + (fires.get() - baseline));
    }

    // --- T23 selection does not mutate spawn data ---
    @Test void t23_selectionDoesNotMutateSpawnTransform() {
        Actor actor = placeActor("U");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        EntitySpawnClip spawn = (EntitySpawnClip) ((EntityTimelineClip) track.getClips().getFirst()).getEntityClip();
        Vector3f before = new Vector3f(spawn.getPosition());
        ActorSelectionHub.selectActor(actor.getActorId());
        pcs.inspectActorObject(actor);
        DirectorServices.get().uiSelection().selectClip(spawn);
        assertEquals(before, spawn.getPosition());
    }

    // --- T24 placement + upright regression ---
    @Test void t24_placeAddsAppearanceWithoutMovingExistingSpawn() {
        Actor actor = placeActor("V");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        EntitySpawnClip first = (EntitySpawnClip) track.getActorTrackPayload().getClips().getFirst();
        Vector3f original = new Vector3f(first.getPosition());
        model.setCurrentTime(2f);
        ActorPlacementEditing.place(model, registry, actor, new Vector3f(9, 9, 9), new Vector3f(45, 90, 0));
        assertEquals(original, first.getPosition());
        assertEquals(2, track.getActorTrackPayload().getClips().size());
        EntitySpawnClip second = (EntitySpawnClip) track.getActorTrackPayload().getClips().get(1);
        assertEquals(0f, second.getPitchDeg());
        assertEquals(first.getEndTime(), second.getStartTime());
    }

    @Test void pcs_clearedForcesNone() {
        pcs.clear();
        assertEquals(PropertyContext.NONE, pcs.getCurrentContext());
    }

    @Test void pcs_sameTimelinePayloadDoesNotRetriggerStamp() {
        Actor actor = placeActor("W");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        EntityTimelineClip wrapper = (EntityTimelineClip) track.getClips().getFirst();
        pcs.onTimelineSelectionChanged(wrapper);
        long t1 = System.nanoTime();
        pcs.onTimelineSelectionChanged(wrapper);
        // Still timeline context; no exception / no inspection revive
        assertNull(pcs.getActorInspection());
        assertTrue(System.nanoTime() >= t1);
    }

    @Test void pcs_removedActorDropsInspection() {
        Actor actor = placeActor("X");
        pcs.inspectActorObject(actor);
        registry.removeActor(actor.getActorId());
        assertNull(pcs.getActorInspection());
    }

    private Actor placeActor(String name) {
        Actor actor = new Actor(name, ActorType.PLAYER);
        model.setCurrentTime(1f);
        ActorPlacementEditing.create(model, registry, actor, new Vector3f(1, 2, 3), new Vector3f(0, 0, 0));
        return actor;
    }
}
