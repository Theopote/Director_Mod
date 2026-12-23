package com.director.ui.actor.selection;

import com.director.actor.*;
import com.director.core.DirectorServices;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.actor.ActorDeletionService;
import com.director.ui.actor.placement.ActorPlacementEditing;
import com.director.ui.commands.impl.ToolCommandsImpl;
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
 * Phase 2.8-UX.1-R1 — selection consistency & delete Undo/Redo hardening (R1-T01–T16).
 */
class Phase28UX1R1SelectionConsistencyTest {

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

    /** R1-T01: inspect A, then SM select B → properties must not stay on A. */
    @Test void r1t01_smSelectBAfterInspectA_dropsAInspection() {
        Actor a = placeActor("A");
        Actor b = placeActor("B");
        pcs.inspectActorObject(a);
        assertSame(a, pcs.getActorInspection());
        DirectorServices.get().uiSelection().selectActor(b.getActorId());
        Object insp = pcs.getActorInspection();
        assertNotSame(a, insp);
        assertTrue(insp == null || insp == b || (insp instanceof Actor x && x.getActorId().equals(b.getActorId())));
        assertEquals(b.getActorId(), DirectorServices.get().uiSelection().getSelectedActorId());
    }

    /** R1-T02: inspect A, Hub select B. */
    @Test void r1t02_hubSelectBAfterInspectA_showsB() {
        Actor a = placeActor("A");
        Actor b = placeActor("B");
        pcs.inspectActorObject(a);
        ActorSelectionHub.selectActor(b.getActorId());
        Object insp = pcs.getActorInspection();
        assertNotSame(a, insp);
        assertEquals(b.getActorId(), ActorSelectionHub.getSelectedActorId());
        assertSame(b, insp);
    }

    /** R1-T03: reselect same actor keeps legal inspection. */
    @Test void r1t03_reselectSameActorKeepsInspection() {
        Actor a = placeActor("A");
        pcs.inspectActorObject(a);
        ActorSelectionHub.selectActor(a.getActorId());
        DirectorServices.get().uiSelection().selectActor(a.getActorId());
        assertSame(a, pcs.getActorInspection());
    }

    /** R1-T04: ActorGroup vs Actor identity. */
    @Test void r1t04_actorIdentityClearsGroupInspection() {
        Actor a = placeActor("A");
        ActorGroup group = registry.createGroup("G1");
        group.addActor(a.getActorId());
        pcs.inspectActorObject(group);
        assertSame(group, pcs.getActorInspection());
        ActorSelectionHub.selectActor(a.getActorId());
        Object insp = pcs.getActorInspection();
        assertNotSame(group, insp);
        assertSame(a, insp);
    }

    /** R1-T05: same UUID, different Registry instance → old inspection invalid. */
    @Test void r1t05_registryReplaceInvalidatesOldInspectionInstance() {
        Actor a = placeActor("A");
        UUID id = a.getActorId();
        // Inspect without Hub/SM selection so fallback cannot revive the new instance by UUID alone.
        pcs.inspectActorObject(a);
        Actor replacement = new Actor(id, "A-replaced", ActorType.PLAYER);
        registry.registerActor(replacement);
        assertNotSame(a, pcs.getActorInspection());
        assertNull(pcs.getActorInspection());
        ActorSelectionHub.selectActor(id);
        pcs.inspectActorObject(replacement);
        assertSame(replacement, pcs.getActorInspection());
    }

    /** R1-T06: select A, delete A, Undo, select B, Redo → B stays selected. */
    @Test void r1t06_redoDeleteA_doesNotClearB() {
        Actor a = placeActor("A");
        Actor b = placeActor("B");
        ActorSelectionHub.selectActor(a.getActorId());
        pcs.inspectActorObject(a);
        ActorDeletionService.delete(model, registry, a.getActorId());
        assertTrue(history.undo());
        ActorSelectionHub.selectActor(b.getActorId());
        pcs.inspectActorObject(b);
        assertTrue(history.redo());
        assertFalse(registry.contains(a.getActorId()));
        assertEquals(b.getActorId(), ActorSelectionHub.getSelectedActorId());
        assertSame(b, pcs.getActorInspection());
    }

    /** R1-T07: select B, delete A, Undo, select A, Redo → A selection cleared. */
    @Test void r1t07_redoDeleteA_whileASelected_clearsA() {
        Actor a = placeActor("A");
        Actor b = placeActor("B");
        ActorSelectionHub.selectActor(b.getActorId());
        pcs.inspectActorObject(b);
        ActorDeletionService.delete(model, registry, a.getActorId());
        assertEquals(b.getActorId(), ActorSelectionHub.getSelectedActorId());
        assertTrue(history.undo());
        ActorSelectionHub.selectActor(a.getActorId());
        pcs.inspectActorObject(a);
        assertTrue(history.redo());
        assertFalse(registry.contains(a.getActorId()));
        assertNull(ActorSelectionHub.getSelectedActorId());
        assertNull(pcs.getActorInspection());
    }

    /** R1-T08: delete A does not cancel B's PLACE. */
    @Test void r1t08_deleteA_doesNotCancelPlaceB() {
        Actor a = placeActor("A");
        Actor b = placeActor("B");
        ActorSelectionHub.selectActor(b.getActorId());
        ActorSelectionHub.beginPlace(b);
        assertTrue(ActorSelectionHub.isPlacingActor());
        ActorDeletionService.delete(model, registry, a.getActorId());
        assertTrue(ActorSelectionHub.isPlacingActor());
        assertEquals(b.getActorId(), ActorSelectionHub.getPendingActor().getActorId());
        assertEquals(b.getActorId(), ActorSelectionHub.getSelectedActorId());
    }

    /** R1-T09: Undo, PLACE A, Redo delete A → PLACE exits. */
    @Test void r1t09_redoDeleteWhilePlacingA_cancelsPlace() {
        Actor a = placeActor("A");
        ActorSelectionHub.selectActor(a.getActorId());
        ActorDeletionService.delete(model, registry, a.getActorId());
        assertTrue(history.undo());
        ActorSelectionHub.beginPlace(a);
        assertTrue(ActorSelectionHub.isPlacingActor());
        assertTrue(history.redo());
        assertFalse(ActorSelectionHub.isPlacingActor());
        assertNull(ActorSelectionHub.getPendingActor());
        assertFalse(registry.contains(a.getActorId()));
    }

    /** R1-T10: delete unselected A does not destroy B's property context. */
    @Test void r1t10_deleteUnselectedA_preservesBInspection() {
        Actor a = placeActor("A");
        Actor b = placeActor("B");
        ActorSelectionHub.selectActor(b.getActorId());
        pcs.inspectActorObject(b);
        ActorDeletionService.delete(model, registry, a.getActorId());
        assertEquals(b.getActorId(), ActorSelectionHub.getSelectedActorId());
        assertSame(b, pcs.getActorInspection());
    }

    /** R1-T11: Undo must not steal later active selection of B. */
    @Test void r1t11_undoDoesNotStealLaterSelectionOfB() {
        Actor a = placeActor("A");
        Actor b = placeActor("B");
        ActorSelectionHub.selectActor(a.getActorId());
        pcs.inspectActorObject(a);
        ActorDeletionService.delete(model, registry, a.getActorId());
        ActorSelectionHub.selectActor(b.getActorId());
        pcs.inspectActorObject(b);
        assertTrue(history.undo());
        assertTrue(registry.contains(a.getActorId()));
        assertEquals(b.getActorId(), ActorSelectionHub.getSelectedActorId());
        assertSame(b, pcs.getActorInspection());
    }

    /** R1-T12: Hub actor association stays SM ACTOR (not TRACK). */
    @Test void r1t12_hubSelectStaysActorNotTrack() {
        Actor a = placeActor("A");
        ActorSelectionHub.selectActor(a.getActorId());
        pcs.inspectActorObject(a);
        assertEquals(SelectionType.ACTOR, DirectorServices.get().uiSelection().getSelectionType());
        assertSame(a, pcs.getActorInspection());
    }

    /** R1-T13: repeated selection does not loop listeners. */
    @Test void r1t13_reselectDoesNotLoopListeners() {
        Actor a = placeActor("A");
        AtomicInteger fires = new AtomicInteger();
        var sm = DirectorServices.get().uiSelection();
        sm.addSelectionChangedListener(x -> fires.incrementAndGet());
        int baseline = fires.get();
        for (int i = 0; i < 5; i++) {
            ActorSelectionHub.selectActor(a.getActorId());
            pcs.inspectActorObject(a);
            sm.selectActor(a.getActorId());
        }
        assertTrue(fires.get() - baseline < 40, "listener storm: " + (fires.get() - baseline));
    }

    /** R1-T14: Hub clearSelection → SM PROJECT → wireUiSelection clears inspection (no manual pcs.clear). */
    @Test void r1t14_clearSelectionDropsInspection() {
        Actor a = placeActor("A");
        ActorSelectionHub.selectActor(a.getActorId());
        pcs.inspectActorObject(a);
        assertSame(a, pcs.getActorInspection());
        ActorSelectionHub.clearSelection();
        assertNull(ActorSelectionHub.getSelectedActorId());
        assertNull(DirectorServices.get().uiSelection().getSelectedActorId());
        assertNull(pcs.getActorInspection());
    }

    /** R1-T15: ESC / ToolCommandsImpl.clearSelection cancels PLACE. */
    @Test void r1t15_escCancelsPlaceViaToolCommands() {
        Actor a = placeActor("A");
        ActorSelectionHub.beginPlace(a);
        long rev = model.getEditRevision();
        new ToolCommandsImpl().clearSelection();
        assertFalse(ActorSelectionHub.isPlacingActor());
        assertNull(ActorSelectionHub.getPendingActor());
        assertEquals(rev, model.getEditRevision());
    }

    /** R1-T16: selection switch does not bump editRevision or mutate spawn. */
    @Test void r1t16_selectionDoesNotMutateTimelineOrSpawn() {
        Actor a = placeActor("A");
        Actor b = placeActor("B");
        TimelineTrack track = ActorSelectionTarget.resolve(model, a.getActorId());
        EntitySpawnClip spawn = (EntitySpawnClip) track.getActorTrackPayload().getClips().getFirst();
        Vector3f before = new Vector3f(spawn.getPosition());
        long rev = model.getEditRevision();
        ActorSelectionHub.selectActor(a.getActorId());
        pcs.inspectActorObject(a);
        ActorSelectionHub.selectActor(b.getActorId());
        pcs.inspectActorObject(b);
        DirectorServices.get().uiSelection().selectActor(a.getActorId());
        assertEquals(rev, model.getEditRevision());
        assertEquals(before, spawn.getPosition());
    }

    private Actor placeActor(String name) {
        Actor actor = new Actor(name, ActorType.PLAYER);
        model.setCurrentTime(1f);
        ActorPlacementEditing.create(model, registry, actor, new Vector3f(1, 2, 3), new Vector3f(0, 0, 0));
        return actor;
    }
}
