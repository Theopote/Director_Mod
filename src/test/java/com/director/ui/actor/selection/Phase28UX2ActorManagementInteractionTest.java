package com.director.ui.actor.selection;

import com.director.actor.*;
import com.director.core.DirectorServices;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.actor.ActorDeletionService;
import com.director.ui.actor.ActorProjectEditing;
import com.director.ui.actor.group.ActorGroupTimelineCommandService;
import com.director.ui.actor.placement.ActorPlacementEditing;
import com.director.ui.actor.pose.ActorBoneSelectionController;
import com.director.ui.commands.impl.ToolCommandsImpl;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.selection.SelectionType;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-UX.2 — actor management & scene interaction (T01–T26).
 * ImGui / Minecraft visuals: MANUAL_REQUIRED in delivery report.
 */
class Phase28UX2ActorManagementInteractionTest {

    private ActorRegistry registry;
    private TimelineModel model;
    private TimelineCommandHistory history;
    private PropertyContextService pcs;
    private Consumer<Object> listener;
    private final AtomicInteger listenerFires = new AtomicInteger();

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
        listenerFires.set(0);
        listener = x -> listenerFires.incrementAndGet();
        DirectorServices.get().uiSelection().addSelectionChangedListener(listener);
    }

    @AfterEach
    void tearDown() {
        if (listener != null) {
            DirectorServices.get().uiSelection().removeSelectionChangedListener(listener);
        }
        ActorSelectionHub.clearSelection();
        pcs.clear();
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
        DirectorServices.get().containerTimeline().setTimelineModel(null);
        DirectorServices.get().uiSelection().clearSelection();
        ActorBoneSelectionController.getInstance().deactivate();
    }

    @Test void t01_createIdentityDoesNotCreateTrack() {
        Actor actor = new Actor("IdentityOnly", ActorType.PLAYER);
        ActorProjectEditing.createIdentity(model, registry, actor);
        assertTrue(registry.contains(actor.getActorId()));
        assertTrue(model.getAllTracks().isEmpty());
        assertTrue(history.undo());
        assertFalse(registry.contains(actor.getActorId()));
    }

    @Test void t02_createAndPlaceCombo() {
        Actor actor = new Actor("CreatePlace", ActorType.PLAYER);
        var track = ActorPlacementEditing.create(model, registry, actor, new Vector3f(1, 2, 3), new Vector3f(45, 10, 0));
        assertTrue(registry.contains(actor.getActorId()));
        assertEquals(1, model.getAllTracks().size());
        var spawn = (EntitySpawnClip) track.getActorTrackPayload().getClips().getFirst();
        assertEquals(0f, spawn.getPitchDeg());
        assertEquals(45f, spawn.getYawDeg());
        assertFalse(ActorPlacementEditing.success(actor.getActorId()).isBlank());
    }

    @Test void t03_addAppearanceForExistingActor() {
        Actor actor = placeActor("A");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        EntitySpawnClip first = (EntitySpawnClip) track.getActorTrackPayload().getClips().getFirst();
        Vector3f original = new Vector3f(first.getPosition());
        model.setCurrentTime(7f);
        ActorPlacementEditing.place(model, registry, actor, new Vector3f(9, 9, 9), new Vector3f(90, 0, 0));
        assertEquals(2, track.getActorTrackPayload().getClips().size());
        assertEquals(original, first.getPosition());
    }

    @Test void t04_relocateDoesNotAddSpawn() {
        Actor actor = placeActor("A");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        int before = track.getActorTrackPayload().getClips().size();
        model.setCurrentTime(2f);
        ActorPlacementEditing.relocate(model, registry, actor, new Vector3f(4, 5, 6), new Vector3f(30, 0, 0));
        assertEquals(before, track.getActorTrackPayload().getClips().size());
    }

    @Test void t05_overlapAppendsWithFeedback() {
        Actor actor = placeActor("A");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        EntitySpawnClip first = (EntitySpawnClip) track.getActorTrackPayload().getClips().getFirst();
        model.setCurrentTime(2f);
        ActorPlacementEditing.place(model, registry, actor, new Vector3f(8, 8, 8), new Vector3f());
        EntitySpawnClip second = (EntitySpawnClip) track.getActorTrackPayload().getClips().get(1);
        assertEquals(first.getEndTime(), second.getStartTime());
        assertEquals(second.getStartTime(), model.getCurrentTime(), 1e-4f);
        assertTrue(ActorPlacementEditing.success(actor.getActorId()).contains("添加"));
    }

    @Test void t06_spawnBoundaryAdjacentAllowed() {
        Actor actor = placeActor("A");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        EntitySpawnClip first = (EntitySpawnClip) track.getActorTrackPayload().getClips().getFirst();
        model.setCurrentTime(first.getEndTime());
        ActorPlacementEditing.place(model, registry, actor, new Vector3f(1), new Vector3f());
        assertEquals(2, track.getActorTrackPayload().getClips().size());
    }

    @Test void t07_placeAtProjectEnd() {
        Actor actor = placeActor("A");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        EntitySpawnClip first = (EntitySpawnClip) track.getActorTrackPayload().getClips().getFirst();
        model.setCurrentTime(first.getEndTime() + 10f);
        ActorPlacementEditing.place(model, registry, actor, new Vector3f(2), new Vector3f());
        EntitySpawnClip second = (EntitySpawnClip) track.getActorTrackPayload().getClips().get(1);
        assertEquals(first.getEndTime() + 10f, second.getStartTime(), 1e-3f);
    }

    @Test void t08_invalidPlaceNoDataChange() {
        Actor actor = placeActor("A");
        model.setPlaying(true);
        long rev = model.getEditRevision();
        int clips = ActorSelectionTarget.resolve(model, actor.getActorId()).getActorTrackPayload().getClips().size();
        assertThrows(IllegalArgumentException.class,
                () -> ActorPlacementEditing.place(model, registry, actor, new Vector3f(1), new Vector3f()));
        assertEquals(clips, ActorSelectionTarget.resolve(model, actor.getActorId()).getActorTrackPayload().getClips().size());
        assertEquals(rev, model.getEditRevision());
        model.setPlaying(false);
    }

    @Test void t09_confirmDoesNotDoubleSubmitViaHistorySize() {
        Actor actor = placeActor("A");
        model.setCurrentTime(8f);
        int before = history.getUndoSize();
        ActorPlacementEditing.place(model, registry, actor, new Vector3f(1), new Vector3f());
        assertEquals(before + 1, history.getUndoSize());
    }

    @Test void t10_cancelPlaceNoSpawn() {
        Actor actor = placeActor("A");
        int clips = ActorSelectionTarget.resolve(model, actor.getActorId()).getActorTrackPayload().getClips().size();
        ActorSelectionHub.beginPlace(actor);
        new ToolCommandsImpl().clearSelection();
        assertFalse(ActorSelectionHub.isPlacingActor());
        assertEquals(clips, ActorSelectionTarget.resolve(model, actor.getActorId()).getActorTrackPayload().getClips().size());
    }

    @Test void t11_defaultPlaceUpright() {
        Actor actor = placeActor("A");
        model.setCurrentTime(8f);
        ActorPlacementEditing.place(model, registry, actor, new Vector3f(1), new Vector3f(12, 34, 56));
        var spawn = (EntitySpawnClip) ActorSelectionTarget.resolve(model, actor.getActorId())
                .getActorTrackPayload().getClips().get(1);
        assertEquals(12f, spawn.getYawDeg());
        assertEquals(0f, spawn.getPitchDeg());
        assertEquals(0f, spawn.getRollDeg());
    }

    @Test void t12_previewCommitUsesSameUprightParams() {
        // Headless: commit params match upright() contract used by preview (yaw-only).
        Vector3f facing = new Vector3f(90, 45, 10);
        Actor actor = new Actor("P", ActorType.PLAYER);
        ActorPlacementEditing.create(model, registry, actor, new Vector3f(1, 2, 3), facing);
        var spawn = (EntitySpawnClip) model.getAllTracks().getFirst().getActorTrackPayload().getClips().getFirst();
        assertEquals(90f, spawn.getYawDeg());
        assertEquals(0f, spawn.getPitchDeg());
    }

    @Test void t13_cloneKeepsIndependentIdentity() {
        Actor source = placeActor("Source");
        Actor clone = ActorProjectEditing.cloneActor(model, registry, source);
        assertNotEquals(source.getActorId(), clone.getActorId());
        assertTrue(registry.contains(clone.getActorId()));
        assertEquals(1, model.getAllTracks().size()); // clone has no track
    }

    @Test void t14_deleteActorFullUndoRedo() {
        Actor actor = placeActor("Del");
        UUID id = actor.getActorId();
        ActorSelectionHub.selectActor(id);
        pcs.inspectActorObject(actor);
        ActorDeletionService.delete(model, registry, id);
        assertFalse(registry.contains(id));
        assertTrue(history.undo());
        assertTrue(registry.contains(id));
        assertTrue(history.redo());
        assertFalse(registry.contains(id));
    }

    @Test void t15_groupAddAppearance() {
        Actor a = placeActor("GA");
        Actor b = placeActor("GB");
        ActorGroup group = ActorProjectEditing.createGroup(model, registry, "G");
        ActorProjectEditing.addMembers(model, registry, group, java.util.List.of(a.getActorId(), b.getActorId()));
        model.setCurrentTime(8f);
        int before = history.getUndoSize();
        int placed = ActorGroupTimelineCommandService.getInstance()
                .placeGroupAppearances(model, group, new Vec3d(10, 2, 3), 0f);
        assertEquals(2, placed);
        assertEquals(before + 1, history.getUndoSize());
        assertEquals(2, ActorSelectionTarget.resolve(model, a.getActorId()).getActorTrackPayload().getClips().size());
        var startA = ((EntitySpawnClip) ActorSelectionTarget.resolve(model, a.getActorId())
                .getActorTrackPayload().getClips().get(1)).getStartTime();
        var startB = ((EntitySpawnClip) ActorSelectionTarget.resolve(model, b.getActorId())
                .getActorTrackPayload().getClips().get(1)).getStartTime();
        assertEquals(startA, startB, 1e-4f);
    }

    @Test void t16_groupPartialFailureSkipsControlled() {
        Actor a = placeActor("CA");
        Actor b = placeActor("CB");
        ActorGroup group = ActorProjectEditing.createGroup(model, registry, "Controlled");
        ActorProjectEditing.addMembers(model, registry, group, java.util.List.of(a.getActorId(), b.getActorId()));
        TimelineTrack trackA = ActorSelectionTarget.resolve(model, a.getActorId());
        var transform = new EntityTransformClip("Move", 0, 10);
        trackA.getActorTrackPayload().addClip(transform);
        trackA.addClip(new EntityTimelineClip(transform, trackA.getActorTrackPayload().getColorRgba()));
        // relocate preview skips controlled; add-appearance still places both via place()
        var preview = ActorGroupTimelineCommandService.getInstance().previewPlacement(model, group);
        assertTrue(preview.skipped().stream().anyMatch(s -> s.actorId().equals(a.getActorId())));
    }

    @Test void t17_deleteGroupDoesNotDeleteMembers() {
        Actor a = placeActor("Mem");
        ActorGroup group = ActorProjectEditing.createGroup(model, registry, "Temp");
        ActorProjectEditing.addMembers(model, registry, group, java.util.List.of(a.getActorId()));
        ActorProjectEditing.deleteGroup(model, registry, group, () -> {});
        assertFalse(registry.getGroup(group.getGroupId()).isPresent());
        assertTrue(registry.contains(a.getActorId()));
    }

    @Test void t18_selectA_placeB_deleteA_keepsPlaceB() {
        Actor a = placeActor("A");
        Actor b = placeActor("B");
        ActorSelectionHub.selectActor(a.getActorId());
        ActorSelectionHub.beginPlace(b);
        assertTrue(ActorSelectionHub.isPlacingActor());
        ActorDeletionService.delete(model, registry, a.getActorId());
        assertTrue(ActorSelectionHub.isPlacingActor());
        assertEquals(b.getActorId(), ActorSelectionHub.getPendingActor().getActorId());
        assertNull(ActorSelectionHub.getSelectedActorId());
    }

    @Test void t19_selectB_placeA_deleteA_cancelsPlaceKeepsB() {
        Actor a = placeActor("A");
        Actor b = placeActor("B");
        ActorSelectionHub.selectActor(b.getActorId());
        pcs.inspectActorObject(b);
        ActorSelectionHub.beginPlace(a);
        ActorDeletionService.delete(model, registry, a.getActorId());
        assertFalse(ActorSelectionHub.isPlacingActor());
        assertEquals(b.getActorId(), ActorSelectionHub.getSelectedActorId());
        assertSame(b, pcs.getActorInspection());
    }

    @Test void t20_deleteA_doesNotCancelBBoneSelection() {
        Actor a = placeActor("A");
        Actor b = placeActor("B");
        ActorBoneSelectionController bones = ActorBoneSelectionController.getInstance();
        bones.activate(b.getActorId());
        assertTrue(bones.isActive());
        assertEquals(b.getActorId(), bones.getActorId());
        ActorDeletionService.delete(model, registry, a.getActorId());
        assertTrue(bones.isActive());
        assertEquals(b.getActorId(), bones.getActorId());
    }

    @Test void t21_deleteA_doesNotClearBTransformGizmoTarget() {
        Actor a = placeActor("A");
        Actor b = placeActor("B");
        var gizmo = com.director.ui.actor.gizmo.ActorGizmoController.getInstance();
        gizmo.setTargetActor(b.getActorId());
        assertEquals(b.getActorId(), gizmo.getTargetActorId());
        ActorDeletionService.delete(model, registry, a.getActorId());
        assertEquals(b.getActorId(), gizmo.getTargetActorId());
    }

    @Test void t22_undoDoesNotStealTimelineClipContext() {
        Actor a = placeActor("A");
        Actor b = placeActor("B");
        ActorSelectionHub.selectActor(a.getActorId());
        ActorDeletionService.delete(model, registry, a.getActorId());
        TimelineTrack trackB = ActorSelectionTarget.resolve(model, b.getActorId());
        EntityTimelineClip wrapper = (EntityTimelineClip) trackB.getClips().getFirst();
        DirectorServices.get().uiSelection().selectClip(wrapper.getEntityClip());
        assertEquals(SelectionType.CLIP, DirectorServices.get().uiSelection().getSelectionType());
        assertTrue(history.undo());
        assertTrue(registry.contains(a.getActorId()));
        assertEquals(SelectionType.CLIP, DirectorServices.get().uiSelection().getSelectionType());
        assertNull(ActorSelectionHub.getSelectedActorId());
    }

    @Test void t23_selectionDoesNotMutateData() {
        Actor actor = placeActor("A");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        EntitySpawnClip spawn = (EntitySpawnClip) track.getActorTrackPayload().getClips().getFirst();
        Vector3f before = new Vector3f(spawn.getPosition());
        long rev = model.getEditRevision();
        ActorSelectionHub.selectActor(actor.getActorId());
        pcs.inspectActorObject(actor);
        assertEquals(before, spawn.getPosition());
        assertEquals(rev, model.getEditRevision());
    }

    @Test void t24_toolClearLeavesNoPendingPlace() {
        Actor actor = placeActor("A");
        ActorSelectionHub.beginPlace(actor);
        new ToolCommandsImpl().clearSelection();
        assertFalse(ActorSelectionHub.isPlacingActor());
        assertNull(ActorSelectionHub.getPendingActor());
    }

    @Test void t25_mutedSpawnStillBlocksOverlap() {
        Actor actor = placeActor("A");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        EntitySpawnClip first = (EntitySpawnClip) track.getActorTrackPayload().getClips().getFirst();
        first.setMuted(true);
        model.setCurrentTime(2f);
        ActorPlacementEditing.place(model, registry, actor, new Vector3f(3), new Vector3f());
        EntitySpawnClip second = (EntitySpawnClip) track.getActorTrackPayload().getClips().get(1);
        assertEquals(first.getEndTime(), second.getStartTime());
    }

    @Test void t26_ux1r1SelectionConsistencyRegression() {
        Actor a = placeActor("A");
        Actor b = placeActor("B");
        pcs.inspectActorObject(a);
        ActorSelectionHub.selectActor(b.getActorId());
        assertSame(b, pcs.getActorInspection());
        ActorSelectionHub.selectActor(a.getActorId());
        pcs.inspectActorObject(a);
        ActorDeletionService.delete(model, registry, a.getActorId());
        assertTrue(history.undo());
        ActorSelectionHub.selectActor(b.getActorId());
        pcs.inspectActorObject(b);
        assertTrue(history.redo());
        assertEquals(b.getActorId(), ActorSelectionHub.getSelectedActorId());
        assertSame(b, pcs.getActorInspection());
    }

    private Actor placeActor(String name) {
        Actor actor = new Actor(name, ActorType.PLAYER);
        model.setCurrentTime(1f);
        ActorPlacementEditing.create(model, registry, actor, new Vector3f(1, 2, 3), new Vector3f(0, 0, 0));
        return actor;
    }
}
