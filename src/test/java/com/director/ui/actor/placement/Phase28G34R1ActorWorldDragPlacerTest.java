package com.director.ui.actor.placement;

import com.director.actor.Actor;
import com.director.actor.ActorGroup;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-G.3.4-R1 automated tests covering T01–T15 for actor drag-to-world placement.
 */
class Phase28G34R1ActorWorldDragPlacerTest {

    private TimelineModel model;
    private TimelineCommandHistory history;
    private ActorRegistry registry;
    private ActorWorldDragPlacer placer;

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        registry = new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        placer = ActorWorldDragPlacer.getInstance();
        placer.cancel();
    }

    @AfterEach
    void tearDown() {
        placer.cancel();
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
    }

    @Test
    void t01_t02_t12_singleAndMultiDragStartSnapshotAndCancelWithoutProjectMutation() {
        Actor a1 = registry.createActor("A1", ActorType.PLAYER);
        Actor a2 = registry.createActor("A2", ActorType.PLAYER);

        // T01: Single actor start & Escape cancel
        placer.beginDrag(List.of(a1.getActorId()));
        assertTrue(placer.isDragging());
        assertEquals(1, placer.draggedCount());
        var outEsc = placer.stepFrame(true, false, false, true, false, true,
                new Vec3d(1, 64, 1), 0f, null, () -> fail("Escape must not commit"));
        assertEquals(ActorWorldDragPlacer.StepOutcome.CANCELLED, outEsc);
        assertFalse(placer.isDragging());

        // T01: Right-click cancel
        placer.beginDrag(List.of(a1.getActorId()));
        var outRight = placer.stepFrame(false, true, false, true, false, true,
                new Vec3d(1, 64, 1), 0f, null, () -> fail("Right-click must not commit"));
        assertEquals(ActorWorldDragPlacer.StepOutcome.CANCELLED, outRight);
        assertFalse(placer.isDragging());

        // T02: Multi-actor snapshot deduplicates IDs while preserving order
        placer.beginDrag(List.of(a1.getActorId(), a2.getActorId(), a1.getActorId()));
        assertEquals(List.of(a1.getActorId(), a2.getActorId()), placer.getDraggingActorIds());
        placer.cancel();

        // T12: Cancel leaves 0 tracks and 0 Undo records
        assertTrue(model.getAllTracks().isEmpty());
        assertFalse(history.canUndo());
    }

    @Test
    void t03_t04_t05_uiWorldTransitionsInvalidDropAndSingleCommitOnValidRelease() {
        Actor a1 = registry.createActor("Runner", ActorType.PLAYER);
        AtomicInteger commits = new AtomicInteger();

        placer.beginDrag(List.of(a1.getActorId()));
        // Over UI panel -> no drop preview
        assertEquals(ActorWorldDragPlacer.StepOutcome.DRAGGING_OVER_UI,
                placer.stepFrame(false, false, false, true, true, true, new Vec3d(5, 64, 5), 0f, null, commits::incrementAndGet));
        assertFalse(placer.isOverWorld());
        assertTrue(placer.getPreviewDropPoints().isEmpty());

        // Enter world with valid hit -> valid preview
        assertEquals(ActorWorldDragPlacer.StepOutcome.DRAGGING_OVER_WORLD_VALID,
                placer.stepFrame(false, false, false, true, false, true, new Vec3d(5, 64, 5), 45f, null, commits::incrementAndGet));
        assertTrue(placer.isOverWorld());
        assertEquals(1, placer.getPreviewDropPoints().size());

        // Return to UI -> preview hidden
        assertEquals(ActorWorldDragPlacer.StepOutcome.DRAGGING_OVER_UI,
                placer.stepFrame(false, false, false, true, true, true, new Vec3d(5, 64, 5), 45f, null, commits::incrementAndGet));
        assertTrue(placer.getPreviewDropPoints().isEmpty());

        // T04: Re-enter world with null hit (sky/invalid) and release -> does NOT commit
        assertEquals(ActorWorldDragPlacer.StepOutcome.CANCELLED,
                placer.stepFrame(false, false, false, true, false, false, null, 45f, null, commits::incrementAndGet));
        assertEquals(0, commits.get());
        assertFalse(placer.isDragging());

        // T05: Valid release commits exactly once; subsequent frame is IDLE
        placer.beginDrag(List.of(a1.getActorId()));
        assertEquals(ActorWorldDragPlacer.StepOutcome.COMMITTED,
                placer.stepFrame(false, false, false, true, false, false, new Vec3d(10, 64, 12), 90f, null,
                        () -> {
                            commits.incrementAndGet();
                            assertTrue(placer.commitPlacement(model, registry));
                        }));
        assertEquals(1, commits.get());
        assertFalse(placer.isDragging());
        assertEquals(1, model.getAllTracks().size());
        assertEquals(ActorWorldDragPlacer.StepOutcome.IDLE,
                placer.stepFrame(false, false, false, true, false, false, new Vec3d(10, 64, 12), 90f, null, commits::incrementAndGet));
        assertEquals(1, commits.get());
    }

    @Test
    void t06_t07_singleAndMultiDropPositionsWithSurfaceSnap() {
        Actor a1 = registry.createActor("P1", ActorType.PLAYER);
        Actor a2 = registry.createActor("P2", ActorType.PLAYER);
        Actor a3 = registry.createActor("P3", ActorType.PLAYER);

        // T06: Single actor snaps exact anchor with surface snapper
        placer.beginDrag(List.of(a1.getActorId()));
        placer.stepFrame(false, false, false, true, false, true,
                new Vec3d(3.5, 64.0, -2.5), 0f, (x, z, refY) -> 66.0, null);
        assertEquals(1, placer.getPreviewDropPoints().size());
        assertEquals(new Vec3d(3.5, 66.0, -2.5), placer.getPreviewDropPoints().getFirst());
        placer.cancel();

        // T07: Multi-actor grid produces 3 distinct well-spaced points
        placer.beginDrag(List.of(a1.getActorId(), a2.getActorId(), a3.getActorId()));
        placer.stepFrame(false, false, false, true, false, true,
                new Vec3d(0.0, 64.0, 0.0), 30f, (x, z, refY) -> 64.0, null);
        var pts = placer.getPreviewDropPoints();
        assertEquals(3, pts.size());
        assertTrue(pts.get(0).distanceTo(pts.get(1)) > 1.0);
        assertTrue(pts.get(1).distanceTo(pts.get(2)) > 1.0);
        assertTrue(pts.get(0).distanceTo(pts.get(2)) > 1.0);
    }

    @Test
    void t08_t09_t10_t11_existingActorSemanticsLockedGuardAtomicBatchUndoAndFailureRecovery() {
        Actor a1 = registry.createActor("Hero1", ActorType.PLAYER);
        Actor a2 = registry.createActor("Hero2", ActorType.PLAYER);
        Actor a3 = registry.createActor("Hero3", ActorType.PLAYER);
        ActorGroup group = registry.createGroup("Squad");
        group.addActor(a1.getActorId());
        group.addActor(a2.getActorId());

        // First place a1 manually
        TimelineTrack t1 = ActorPlacementEditing.place(model, registry, a1, new Vector3f(0, 64, 0), new Vector3f(0, 0, 0));
        assertEquals(1, model.getAllTracks().size());
        assertEquals(1, t1.getActorTrackPayload().getClips().size());

        // T09: Lock a1's track -> batch drag of [a1, a2] MUST fail atomically (no track created for a2!)
        t1.setLocked(true);
        placer.beginDrag(List.of(a1.getActorId(), a2.getActorId()));
        placer.stepFrame(false, false, false, true, false, true, new Vec3d(8, 64, 8), 0f, null, null);
        assertFalse(placer.commitPlacement(model, registry), "Locked member track must block batch drop");
        assertEquals(1, model.getAllTracks().size(), "Failed batch drop must not create orphan track for a2");
        assertEquals(1, t1.getActorTrackPayload().getClips().size());
        placer.cancel();
        t1.setLocked(false);

        // T08 & T10: Unlock -> batch drag of [a1 (existing), a2 (new)] appends non-overlapping spawn on a1 AND creates track for a2 in 1 Undo!
        placer.beginDrag(List.of(a1.getActorId(), a2.getActorId()));
        placer.stepFrame(false, false, false, true, false, true, new Vec3d(12, 64, 12), 45f, null, null);
        assertTrue(placer.commitPlacement(model, registry));
        placer.cancel();

        assertEquals(2, model.getAllTracks().size(), "Must reuse a1's track and create 1 new track for a2");
        long a1Spawns = t1.getActorTrackPayload().getClips().stream().filter(EntitySpawnClip.class::isInstance).count();
        assertEquals(2, a1Spawns, "Existing actor gets a second non-overlapping spawn appearance");
        assertTrue(group.containsActor(a1.getActorId()) && group.containsActor(a2.getActorId()),
                "Group membership must remain intact");

        // Single Undo reverts BOTH a1's appended spawn and a2's new track
        assertTrue(history.undo());
        assertEquals(1, model.getAllTracks().size());
        assertEquals(1, t1.getActorTrackPayload().getClips().stream().filter(EntitySpawnClip.class::isInstance).count());

        // Single Redo restores BOTH
        assertTrue(history.redo());
        assertEquals(2, model.getAllTracks().size());
        assertEquals(2, t1.getActorTrackPayload().getClips().stream().filter(EntitySpawnClip.class::isInstance).count());

        // T11: Batch containing a deleted/missing actor fails cleanly with 0 side effects
        int tracksBefore = model.getAllTracks().size();
        placer.beginDrag(List.of(a3.getActorId(), UUID.randomUUID()));
        placer.stepFrame(false, false, false, true, false, true, new Vec3d(20, 64, 20), 0f, null, null);
        assertFalse(placer.commitPlacement(model, registry));
        assertEquals(tracksBefore, model.getAllTracks().size());
    }

    @Test
    void t13_t14_t15_projectSwitchExportCancelAndManualPlaceCoexistence() {
        Actor a1 = registry.createActor("Solo", ActorType.PLAYER);

        // T14: Export starting cancels active drag
        placer.beginDrag(List.of(a1.getActorId()));
        assertEquals(ActorWorldDragPlacer.StepOutcome.CANCELLED,
                placer.stepFrame(false, false, true, true, false, true, new Vec3d(4, 64, 4), 0f, null, null));
        assertFalse(placer.isDragging());

        // T13: Registry / project switch automatically cancels active drag
        placer.beginDrag(List.of(a1.getActorId()));
        assertTrue(placer.isDragging());
        ActorRegistry newReg = new ActorRegistry();
        ActorRegistryManager.setRegistry(newReg);
        assertFalse(placer.isDragging(), "Switching project registry must clear drag state");

        // T15: Manual placement still works cleanly after drag cancel
        Actor fresh = newReg.createActor("ManualActor", ActorType.PLAYER);
        TimelineTrack manualTrack = ActorPlacementEditing.place(
                model, newReg, fresh, new Vector3f(5, 64, 5), new Vector3f(180f, 0f, 0f));
        assertNotNull(manualTrack);
        assertEquals(1, model.getAllTracks().size());
    }
}
