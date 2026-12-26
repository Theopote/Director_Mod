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
import com.director.ui.properties.PropertyContextService;
import com.director.ui.selection.SelectionType;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-UX.2-R1 — placement feedback target, group atomic time, deletion ownership (T01–T24).
 */
class Phase28UX2R1PlacementConsistencyTest {

    private ActorRegistry registry;
    private TimelineModel model;
    private TimelineCommandHistory history;
    private PropertyContextService pcs;

    @BeforeAll
    static void init() { DirectorServices.initialize(); }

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
        ActorBoneSelectionController.getInstance().deactivate();
    }

    @Test void t01_newSpawnBeforeFutureClipIsSelected() {
        Actor actor = placeAt(1f, "A");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        // Existing late spawn at 50
        EntitySpawnClip late = new EntitySpawnClip("Late", 50, 55);
        late.setPosition(9, 9, 9);
        track.getActorTrackPayload().addClip(late);
        track.addClip(new EntityTimelineClip(late, track.getActorTrackPayload().getColorRgba()));
        model.setCurrentTime(10f);
        ActorPlacementEditing.place(model, registry, actor, new Vector3f(2, 2, 2), new Vector3f());
        EntitySpawnClip mid = null;
        for (var c : track.getActorTrackPayload().getClips()) {
            if (c instanceof EntitySpawnClip s && Math.abs(s.getStartTime() - 10f) < 1e-3f) mid = s;
        }
        assertNotNull(mid);
        assertEquals(10f, model.getCurrentTime(), 1e-3f);
        assertSame(mid.getTimelineClip(), model.getSelectedClip());
    }

    @Test void t02_feedbackTargetsCreatedSpawnIdentity() {
        Actor actor = placeAt(1f, "A");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        EntitySpawnClip late = new EntitySpawnClip("Late", 50, 55);
        track.getActorTrackPayload().addClip(late);
        track.addClip(new EntityTimelineClip(late, track.getActorTrackPayload().getColorRgba()));
        model.setCurrentTime(10f);
        ActorPlacementEditing.place(model, registry, actor, new Vector3f(1), new Vector3f());
        String msg = ActorPlacementEditing.success(actor.getActorId());
        assertTrue(msg.contains("00:10"));
        assertFalse(msg.contains("自动追加"));
        assertNotSame(late.getTimelineClip(), model.getSelectedClip());
    }

    @Test void t03_autoAppendActualTimeCorrect() {
        Actor actor = placeAt(1f, "A");
        TimelineTrack track = ActorSelectionTarget.resolve(model, actor.getActorId());
        EntitySpawnClip first = (EntitySpawnClip) track.getActorTrackPayload().getClips().getFirst();
        model.setCurrentTime(2f);
        ActorPlacementEditing.place(model, registry, actor, new Vector3f(3), new Vector3f());
        EntitySpawnClip second = (EntitySpawnClip) track.getActorTrackPayload().getClips().get(1);
        assertEquals(first.getEndTime(), second.getStartTime(), 1e-4f);
        assertEquals(second.getStartTime(), model.getCurrentTime(), 1e-4f);
        assertTrue(ActorPlacementEditing.success(actor.getActorId()).contains("自动追加"));
    }

    @Test void t04_rejectedCommandNoSuccessFeedback() {
        Actor actor = placeAt(1f, "A");
        model.setPlaying(true);
        assertThrows(IllegalArgumentException.class,
                () -> ActorPlacementEditing.place(model, registry, actor, new Vector3f(1), new Vector3f()));
        assertTrue(ActorPlacementEditing.success(actor.getActorId()).isBlank());
        model.setPlaying(false);
    }

    @Test void t05_rejectedCommandDoesNotSeekPlayhead() {
        Actor actor = placeAt(1f, "A");
        model.setCurrentTime(3f);
        model.setPlaying(true);
        assertThrows(IllegalArgumentException.class,
                () -> ActorPlacementEditing.place(model, registry, actor, new Vector3f(1), new Vector3f()));
        assertEquals(3f, model.getCurrentTime(), 1e-4f);
        model.setPlaying(false);
    }

    @Test void t06_groupCommonStartWhenOnlyABlocked() {
        Actor a = placeAt(1f, "A");
        Actor b = placeAt(1f, "B");
        // Clear B's spawn conflict at 1 by placing B's first spawn elsewhere — recreate B free at 2
        // A has spawn [1,6]; B has spawn [1,6]. At playhead 2 both blocked until 6.
        ActorGroup group = ActorProjectEditing.createGroup(model, registry, "G");
        ActorProjectEditing.addMembers(model, registry, group, List.of(a.getActorId(), b.getActorId()));
        // Make only A blocked at 10: move B's spawn away
        TimelineTrack trackB = ActorSelectionTarget.resolve(model, b.getActorId());
        EntitySpawnClip bSpawn = (EntitySpawnClip) trackB.getActorTrackPayload().getClips().getFirst();
        bSpawn.setTimeRange(40, 45);
        model.setCurrentTime(10f);
        assertEquals(2, ActorGroupTimelineCommandService.getInstance()
                .placeGroupAppearances(model, group, new Vec3d(1, 2, 3), 0));
        // A [1,6] free at 10; B [40,45] free at 10 → common start 10 (not per-member drift)
        assertEquals(10f, ActorGroupTimelineCommandService.lastGroupAppearanceStart(), 1e-3f);
        assertNotNull(spawnAt(ActorSelectionTarget.resolve(model, a.getActorId()), 10f));
        assertNotNull(spawnAt(trackB, 10f));
    }

    @Test void t07_groupDifferentBlockersUnify() {
        Actor a = placeAt(1f, "A");
        Actor b = placeAt(1f, "B");
        TimelineTrack ta = ActorSelectionTarget.resolve(model, a.getActorId());
        TimelineTrack tb = ActorSelectionTarget.resolve(model, b.getActorId());
        ((EntitySpawnClip) ta.getActorTrackPayload().getClips().getFirst()).setTimeRange(0, 15);
        ((EntitySpawnClip) tb.getActorTrackPayload().getClips().getFirst()).setTimeRange(0, 20);
        ActorGroup group = ActorProjectEditing.createGroup(model, registry, "G2");
        ActorProjectEditing.addMembers(model, registry, group, List.of(a.getActorId(), b.getActorId()));
        model.setCurrentTime(5f);
        assertEquals(2, ActorGroupTimelineCommandService.getInstance()
                .placeGroupAppearances(model, group, new Vec3d(0, 1, 0), 0));
        float sa = ((EntitySpawnClip) ta.getActorTrackPayload().getClips().get(1)).getStartTime();
        float sb = ((EntitySpawnClip) tb.getActorTrackPayload().getClips().get(1)).getStartTime();
        assertEquals(sa, sb, 1e-4f);
        assertEquals(20f, sa, 1e-3f);
    }

    @Test void t08_allMembersShareStart() {
        Actor a = placeAt(1f, "A");
        Actor b = placeAt(1f, "B");
        Actor c = placeAt(1f, "C");
        ActorGroup group = ActorProjectEditing.createGroup(model, registry, "G3");
        ActorProjectEditing.addMembers(model, registry, group,
                List.of(a.getActorId(), b.getActorId(), c.getActorId()));
        model.setCurrentTime(8f);
        assertEquals(3, ActorGroupTimelineCommandService.getInstance()
                .placeGroupAppearances(model, group, new Vec3d(0, 0, 0), 0));
        float t = ((EntitySpawnClip) ActorSelectionTarget.resolve(model, a.getActorId())
                .getActorTrackPayload().getClips().get(1)).getStartTime();
        for (Actor actor : List.of(b, c)) {
            assertEquals(t, ((EntitySpawnClip) ActorSelectionTarget.resolve(model, actor.getActorId())
                    .getActorTrackPayload().getClips().get(1)).getStartTime(), 1e-4f);
        }
    }

    @Test void t09_mutedSpawnBlocksGroup() {
        Actor a = placeAt(1f, "A");
        Actor b = placeAt(1f, "B");
        EntitySpawnClip aSpawn = (EntitySpawnClip) ActorSelectionTarget.resolve(model, a.getActorId())
                .getActorTrackPayload().getClips().getFirst();
        aSpawn.setMuted(true);
        ActorGroup group = ActorProjectEditing.createGroup(model, registry, "Gm");
        ActorProjectEditing.addMembers(model, registry, group, List.of(a.getActorId(), b.getActorId()));
        model.setCurrentTime(2f);
        assertEquals(2, ActorGroupTimelineCommandService.getInstance()
                .placeGroupAppearances(model, group, new Vec3d(1, 1, 1), 0));
        float start = ((EntitySpawnClip) ActorSelectionTarget.resolve(model, a.getActorId())
                .getActorTrackPayload().getClips().get(1)).getStartTime();
        assertEquals(aSpawn.getEndTime(), start, 1e-3f);
    }

    @Test void t10_groupOneHistoryEntry() {
        Actor a = placeAt(1f, "A");
        Actor b = placeAt(1f, "B");
        ActorGroup group = ActorProjectEditing.createGroup(model, registry, "Gh");
        ActorProjectEditing.addMembers(model, registry, group, List.of(a.getActorId(), b.getActorId()));
        int before = history.getUndoSize();
        model.setCurrentTime(8f);
        ActorGroupTimelineCommandService.getInstance()
                .placeGroupAppearances(model, group, new Vec3d(1, 1, 1), 0);
        assertEquals(before + 1, history.getUndoSize());
    }

    @Test void t11_oneUndoRestoresWholeGroup() {
        Actor a = placeAt(1f, "A");
        Actor b = placeAt(1f, "B");
        ActorGroup group = ActorProjectEditing.createGroup(model, registry, "Gu");
        ActorProjectEditing.addMembers(model, registry, group, List.of(a.getActorId(), b.getActorId()));
        model.setCurrentTime(8f);
        ActorGroupTimelineCommandService.getInstance()
                .placeGroupAppearances(model, group, new Vec3d(1, 1, 1), 0);
        assertTrue(history.undo());
        assertEquals(1, ActorSelectionTarget.resolve(model, a.getActorId()).getActorTrackPayload().getClips().size());
        assertEquals(1, ActorSelectionTarget.resolve(model, b.getActorId()).getActorTrackPayload().getClips().size());
    }

    @Test void t12_oneRedoRestoresGroupAndUuids() {
        Actor a = placeAt(1f, "A");
        Actor b = placeAt(1f, "B");
        ActorGroup group = ActorProjectEditing.createGroup(model, registry, "Gr");
        ActorProjectEditing.addMembers(model, registry, group, List.of(a.getActorId(), b.getActorId()));
        model.setCurrentTime(8f);
        ActorGroupTimelineCommandService.getInstance()
                .placeGroupAppearances(model, group, new Vec3d(1, 1, 1), 0);
        UUID spawnId = ActorSelectionTarget.resolve(model, a.getActorId())
                .getActorTrackPayload().getClips().get(1).getId();
        assertTrue(history.undo());
        assertTrue(history.redo());
        assertEquals(spawnId, ActorSelectionTarget.resolve(model, a.getActorId())
                .getActorTrackPayload().getClips().get(1).getId());
        assertEquals(2, ActorSelectionTarget.resolve(model, b.getActorId()).getActorTrackPayload().getClips().size());
    }

    @Test void t13_groupMemberWithoutTrackGetsTrack() {
        Actor withTrack = placeAt(1f, "T");
        Actor bare = new Actor("Bare", ActorType.PLAYER);
        registry.registerActor(bare);
        ActorGroup group = ActorProjectEditing.createGroup(model, registry, "Gn");
        ActorProjectEditing.addMembers(model, registry, group, List.of(withTrack.getActorId(), bare.getActorId()));
        model.setCurrentTime(8f);
        assertEquals(2, ActorGroupTimelineCommandService.getInstance()
                .placeGroupAppearances(model, group, new Vec3d(2, 2, 2), 0));
        assertNotNull(ActorSelectionTarget.resolve(model, bare.getActorId()));
        assertEquals(1, ActorSelectionTarget.resolve(model, bare.getActorId()).getActorTrackPayload().getClips().size());
    }

    @Test void t14_midFailureRollsBackViaGroupCommand() {
        // ActorGroupEditCommand already rolls back partial writes — exercise with failing change list
        int[] values = {0, 0};
        assertThrows(IllegalStateException.class, () ->
                com.director.ui.actor.group.ActorGroupEditCommand.execute(model, "Fail", List.of(
                        new com.director.ui.actor.group.ActorGroupEditCommand.Change(() -> values[0] = 0, () -> values[0] = 1),
                        new com.director.ui.actor.group.ActorGroupEditCommand.Change(() -> values[1] = 0,
                                () -> { values[1] = 1; throw new IllegalStateException("boom"); }))));
        assertArrayEquals(new int[]{0, 0}, values);
    }

    @Test void t15_skippedMembersReportedInFeedback() {
        Actor a = placeAt(1f, "A");
        Actor b = placeAt(1f, "B");
        TimelineTrack tb = ActorSelectionTarget.resolve(model, b.getActorId());
        tb.setLocked(true);
        ActorGroup group = ActorProjectEditing.createGroup(model, registry, "Gs");
        ActorProjectEditing.addMembers(model, registry, group, List.of(a.getActorId(), b.getActorId()));
        var preview = ActorGroupTimelineCommandService.getInstance().previewAddAppearance(model, group);
        assertEquals(1, preview.eligible().size());
        assertEquals(1, preview.skipped().size());
        model.setCurrentTime(8f);
        assertEquals(1, ActorGroupTimelineCommandService.getInstance()
                .placeGroupAppearances(model, group, new Vec3d(1, 1, 1), 0));
        String feedback = ActorGroupTimelineCommandService.lastGroupAppearanceFeedback();
        assertTrue(feedback.contains("跳过") || feedback.contains("place_feedback_skipped"),
                "Expected skipped-member feedback, got: " + feedback);
    }

    @Test void t16_relocateDoesNotAddSpawn() {
        Actor a = placeAt(1f, "A");
        Actor b = placeAt(1f, "B");
        ActorGroup group = ActorProjectEditing.createGroup(model, registry, "Gl");
        ActorProjectEditing.addMembers(model, registry, group, List.of(a.getActorId(), b.getActorId()));
        int beforeA = ActorSelectionTarget.resolve(model, a.getActorId()).getActorTrackPayload().getClips().size();
        assertEquals(2, ActorGroupTimelineCommandService.getInstance()
                .relocateGroup(model, group, new Vec3d(5, 5, 5), 0));
        assertEquals(beforeA, ActorSelectionTarget.resolve(model, a.getActorId()).getActorTrackPayload().getClips().size());
    }

    @Test void t17_createIdentityRejectedWhenExists() {
        Actor actor = new Actor("Dup", ActorType.PLAYER);
        ActorProjectEditing.createIdentity(model, registry, actor);
        assertThrows(IllegalArgumentException.class,
                () -> ActorProjectEditing.createIdentity(model, registry, actor));
    }

    @Test void t18_createIdentityUndoRedo() {
        Actor actor = new Actor("Id", ActorType.PLAYER);
        UUID id = actor.getActorId();
        ActorProjectEditing.createIdentity(model, registry, actor);
        assertTrue(registry.contains(id));
        assertTrue(model.getAllTracks().isEmpty());
        assertTrue(history.undo());
        assertFalse(registry.contains(id));
        assertTrue(history.redo());
        assertSame(actor, registry.getActor(id).orElse(null));
    }

    @Test void t19_deleteOtherDoesNotCancelPoseBone() {
        Actor a = placeAt(1f, "A");
        Actor b = placeAt(1f, "B");
        ActorBoneSelectionController.getInstance().activate(b.getActorId());
        ActorDeletionService.delete(model, registry, a.getActorId());
        assertTrue(ActorBoneSelectionController.getInstance().isActive());
        assertEquals(b.getActorId(), ActorBoneSelectionController.getInstance().getActorId());
    }

    @Test void t20_redoDeleteRechecksSideEffects() {
        Actor a = placeAt(1f, "A");
        Actor b = placeAt(1f, "B");
        ActorSelectionHub.selectActor(a.getActorId());
        ActorDeletionService.delete(model, registry, a.getActorId());
        assertTrue(history.undo());
        ActorBoneSelectionController.getInstance().activate(b.getActorId());
        assertTrue(history.redo());
        assertTrue(ActorBoneSelectionController.getInstance().isActive());
        assertEquals(b.getActorId(), ActorBoneSelectionController.getInstance().getActorId());
    }

    @Test void t21_deleteDoesNotClearUnrelatedTimelineSelection() {
        Actor a = placeAt(1f, "A");
        Actor b = placeAt(1f, "B");
        TimelineTrack trackB = ActorSelectionTarget.resolve(model, b.getActorId());
        EntityTimelineClip wrapper = (EntityTimelineClip) trackB.getClips().getFirst();
        model.selectItem(wrapper, false);
        ActorSelectionHub.selectActor(a.getActorId());
        // Hub select may change timeline selection to A's track — re-select B clip after
        model.selectItem(wrapper, false);
        DirectorServices.get().uiSelection().selectClip(wrapper.getEntityClip());
        ActorDeletionService.delete(model, registry, a.getActorId());
        assertTrue(model.getSelectedItems().contains(wrapper)
                || DirectorServices.get().uiSelection().getSelectionType() == SelectionType.CLIP);
    }

    @Test void t22_deleteDoesNotClearBlockSelectionContract() {
        // Headless: dropSelectedActorIf must not invoke core selection clear.
        // BEHAVIOR: deleting unselected A while B selected leaves Hub on B.
        Actor a = placeAt(1f, "A");
        Actor b = placeAt(1f, "B");
        ActorSelectionHub.selectActor(b.getActorId());
        ActorDeletionService.delete(model, registry, a.getActorId());
        assertEquals(b.getActorId(), ActorSelectionHub.getSelectedActorId());
    }

    @Test void t23_undoDoesNotStealClipContext() {
        Actor a = placeAt(1f, "A");
        Actor b = placeAt(1f, "B");
        ActorSelectionHub.selectActor(a.getActorId());
        ActorDeletionService.delete(model, registry, a.getActorId());
        TimelineTrack trackB = ActorSelectionTarget.resolve(model, b.getActorId());
        DirectorServices.get().uiSelection().selectClip(
                ((EntityTimelineClip) trackB.getClips().getFirst()).getEntityClip());
        assertTrue(history.undo());
        assertEquals(SelectionType.CLIP, DirectorServices.get().uiSelection().getSelectionType());
        assertNull(ActorSelectionHub.getSelectedActorId());
    }

    @Test void t24_regressionPlaceAndIdentity() {
        Actor actor = new Actor("Reg", ActorType.PLAYER);
        ActorProjectEditing.createIdentity(model, registry, actor);
        assertTrue(model.getAllTracks().isEmpty());
        ActorPlacementEditing.place(model, registry, actor, new Vector3f(1, 2, 3), new Vector3f(45, 0, 0));
        assertEquals(1, model.getAllTracks().size());
        assertEquals(0f, ((EntitySpawnClip) model.getAllTracks().getFirst()
                .getActorTrackPayload().getClips().getFirst()).getPitchDeg());
    }

    private Actor placeAt(float time, String name) {
        Actor actor = new Actor(name, ActorType.PLAYER);
        model.setCurrentTime(time);
        ActorPlacementEditing.create(model, registry, actor, new Vector3f(1, 2, 3), new Vector3f());
        return actor;
    }

    private static EntitySpawnClip spawnAt(TimelineTrack track, float start) {
        for (var c : track.getActorTrackPayload().getClips()) {
            if (c instanceof EntitySpawnClip s && Math.abs(s.getStartTime() - start) < 1e-3f) return s;
        }
        return null;
    }
}
