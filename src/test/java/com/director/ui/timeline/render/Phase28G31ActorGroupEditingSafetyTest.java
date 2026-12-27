package com.director.ui.timeline.render;

import com.director.actor.*;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.persistence.ActorRegistryPersistence;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.actor.ActorProjectEditing;
import com.director.ui.actor.gizmo.ActorGizmoController;
import com.director.ui.actor.group.ActorGroupTimelineCommandService;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-G.3.1 — Actor Group Editing Safety, Delete Commands &amp; Selection State Closure (T01–T16).
 *
 * <p>Exercises real production command paths ({@link ActorProjectEditing},
 * {@link ActorGroupTimelineFolders}, {@link ActorGroupTimelineCommandService},
 * {@link TimelineCommandHistory}) without mocking away business logic.</p>
 */
class Phase28G31ActorGroupEditingSafetyTest {

    private TimelineModel model;
    private TimelineCommandHistory history;
    private ActorRegistry registry;
    private ActorGroupTimelineFolders folders;

    @BeforeEach
    void setUp() {
        registry = ActorRegistryManager.getInstance();
        registry.clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        PropertyContextService.get().clear();
        ActorGizmoController.getInstance().clearTarget();

        model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(60f);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        folders = new ActorGroupTimelineFolders();
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        PropertyContextService.get().clear();
        ActorGizmoController.getInstance().clearTarget();
        registry.clear();
        AnimationAssetLibrary.getEditorInstance().clear();
    }

    private record ActorSetup(Actor actor, TimelineTrack track, ActorTrack payload, EntitySpawnClip spawn) {}

    private ActorSetup createActorOnTimeline(String name) {
        Actor actor = new Actor(name, ActorType.PLAYER);
        registry.registerActor(actor);
        TimelineTrack track = new TimelineTrack("Actor: " + name, TrackType.ACTOR);
        ActorTrack payload = new ActorTrack(name);
        payload.setActorRef(new ActorRef(actor.getActorId()));
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn_" + name, 0f, 10f);
        payload.addClip(spawn);
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        return new ActorSetup(actor, track, payload, spawn);
    }

    private ActorGroup createGroupWith(String name, ActorSetup... members) {
        ActorGroup group = new ActorGroup(name);
        for (ActorSetup m : members) group.addActor(m.actor().getActorId());
        registry.registerGroup(group);
        return group;
    }

    // ==================== T01: Delete group only preserves members & tracks ====================

    @Test
    void t01_deleteGroupOnlyPreservesMembersTracksClipsAndSupportsUndoRedo() {
        var a = createActorOnTimeline("MemberA");
        var b = createActorOnTimeline("MemberB");
        ActorGroup group = createGroupWith("Squad", a, b);

        assertTrue(folders.executeDeleteGroup(model, group, false));
        assertTrue(registry.getGroup(group.getGroupId()).isEmpty(), "Group must be removed");
        assertTrue(registry.contains(a.actor().getActorId()), "Member A must be preserved");
        assertTrue(registry.contains(b.actor().getActorId()), "Member B must be preserved");
        assertTrue(model.getAllTracks().contains(a.track()), "Member A track must be preserved");
        assertTrue(model.getAllTracks().contains(b.track()), "Member B track must be preserved");

        assertTrue(history.canUndo());
        history.undo();
        assertTrue(registry.getGroup(group.getGroupId()).isPresent(), "Undo must restore group");
        assertEquals(2, registry.getGroup(group.getGroupId()).orElseThrow().getActorIds().size());

        history.redo();
        assertTrue(registry.getGroup(group.getGroupId()).isEmpty(), "Redo must re-delete group");
        assertTrue(registry.contains(a.actor().getActorId()));
    }

    // ==================== T02 & T15: Delete group + members cleans tracks/refs, keeps shared actors & assets ====================

    @Test
    void t02_t15_deleteGroupWithMembersCleansExclusiveDataAndPreservesSharedMembersAndAssets() {
        var exclusive = createActorOnTimeline("Exclusive");
        var shared = createActorOnTimeline("Shared");
        var outsider = createActorOnTimeline("Outsider");

        // Shared AnimationAsset referenced by exclusive actor must NOT be deleted
        String assetId = "g31:shared_asset";
        AnimationAsset asset = new AnimationAsset(assetId, "SharedAnim",
                ArticulatedPlayerRig.DEFINITION, 2.0f, AnimationLoopMode.LOOP);
        AnimationAssetLibrary.getEditorInstance().register(asset);
        exclusive.spawn().setPreset(new ActorPresetBinding(assetId, true, 1.0f,
                com.director.actor.rig.skeleton.PoseBlendSettings.DEFAULT));

        // Outsider has FOLLOW relation + LOOK_AT pointing to exclusive member
        ActorRelationClip rel = new ActorRelationClip("FollowExcl", 0f, 10f);
        rel.setRelationType(ActorRelationClip.RelationType.FOLLOW);
        rel.setTargetActorId(exclusive.actor().getActorId());
        outsider.payload().addClip(rel);

        EntityLookAtClip look = new EntityLookAtClip("LookExcl", 0f, 10f);
        look.setMode(EntityLookAtClip.TargetMode.ENTITY_UUID);
        look.setTargetEntityUuid(exclusive.actor().getActorId());
        outsider.payload().addClip(look);

        ActorGroup groupA = createGroupWith("GroupA", exclusive, shared);
        ActorGroup groupB = createGroupWith("GroupB", shared);

        assertTrue(folders.executeDeleteGroup(model, groupA, true));

        assertTrue(registry.getGroup(groupA.getGroupId()).isEmpty());
        assertFalse(registry.contains(exclusive.actor().getActorId()), "Exclusive member must be deleted");
        assertFalse(model.getAllTracks().contains(exclusive.track()), "Exclusive track must be removed");
        assertTrue(registry.contains(shared.actor().getActorId()), "Actor shared with GroupB must be preserved");
        assertTrue(model.getAllTracks().contains(shared.track()), "Shared actor's track must be preserved");
        assertTrue(registry.getGroup(groupB.getGroupId()).isPresent());
        assertTrue(AnimationAssetLibrary.getEditorInstance().contains(assetId), "Shared AnimationAsset must NOT be deleted");
        assertNull(rel.getTargetActorId(), "Dangling FOLLOW target UUID must be cleared");
        assertNull(look.getTargetEntityUuid(), "Dangling LOOK_AT target UUID must be cleared");

        // T11: Single-step Undo restores group, exclusive actor, track, AND dangling references!
        history.undo();
        assertTrue(registry.getGroup(groupA.getGroupId()).isPresent());
        assertTrue(registry.contains(exclusive.actor().getActorId()));
        assertTrue(model.getAllTracks().contains(exclusive.track()));
        assertEquals(exclusive.actor().getActorId(), rel.getTargetActorId());
        assertEquals(exclusive.actor().getActorId(), look.getTargetEntityUuid());
    }

    // ==================== T03: Cancel confirmation makes zero changes ====================

    @Test
    void t03_cancelDeleteConfirmationLeavesProjectAndSelectionUntouched() {
        var a = createActorOnTimeline("CancelA");
        ActorGroup group = createGroupWith("CancelGroup", a);
        folders.selectGroupOnTimeline(group.getGroupId());
        PropertyContextService.get().inspectActorObject(group);

        assertTrue(folders.handleDeleteCommand(model, true, false, false));
        assertEquals(group.getGroupId(), folders.getPendingDeleteGroupId());
        assertTrue(registry.getGroup(group.getGroupId()).isPresent(), "Opening confirmation must NOT delete yet");

        folders.cancelDeleteConfirmation();
        assertNull(folders.getPendingDeleteGroupId());
        assertTrue(registry.getGroup(group.getGroupId()).isPresent());
        assertEquals(group.getGroupId(), folders.getSelectedGroupId(), "Cancel must preserve selection");
        assertFalse(history.canUndo(), "Cancel must not create any Undo record");
    }

    // ==================== T04, T05, T13: Lock blocks destructive delete; Muted != Locked; No dirty/Undo on reject ====================

    @Test
    void t04_t05_t13_lockedMemberBlocksDestructiveDeleteAtomicallyWhileMutedIsAllowed() {
        var a = createActorOnTimeline("LockA");
        var b = createActorOnTimeline("LockB");
        ActorGroup group = createGroupWith("LockGroup", a, b);
        folders.selectGroupOnTimeline(group.getGroupId());

        // T04: Lock member B -> destructive delete MUST fail atomically (no partial delete of A or group!)
        b.track().setLocked(true);
        assertTrue(ActorProjectEditing.hasLockedMemberTrack(model, registry, group));
        assertFalse(folders.executeDeleteGroup(model, group, true), "Locked member must block deleteGroupWithMembers");
        assertFalse(folders.getLastDeleteError().isEmpty(), "Rejection must expose concise error feedback");
        assertTrue(registry.getGroup(group.getGroupId()).isPresent(), "Group must remain intact on reject");
        assertTrue(registry.contains(a.actor().getActorId()), "Member A must NOT be partially deleted");
        assertTrue(registry.contains(b.actor().getActorId()), "Locked member B must remain intact");
        assertEquals(group.getGroupId(), folders.getSelectedGroupId(), "Failed delete must not wipe selection");
        // T13: Rejected operation produces 0 Undo entries
        assertFalse(history.canUndo(), "Rejected delete must not push Undo entry");

        // T05: Unlock B and mute BOTH A & B -> muted is NOT locked, so deletion succeeds!
        b.track().setLocked(false);
        a.track().setMuted(true);
        b.track().setMuted(true);
        assertFalse(ActorProjectEditing.hasLockedMemberTrack(model, registry, group), "Muted tracks are NOT locked");
        assertTrue(folders.executeDeleteGroup(model, group, true), "Muted (unlocked) group must delete normally");
        assertTrue(registry.getGroup(group.getGroupId()).isEmpty());
    }

    // ==================== T06, T07, T08, T10: Shortcut context guards & single-consumption ====================

    @Test
    void t06_t07_t08_t10_deleteShortcutGuardsPlaybackScrubFocusTextInputModalAndPropertyOnly() {
        var a = createActorOnTimeline("GuardA");
        ActorGroup group = createGroupWith("GuardGroup", a);

        // T07a: PropertyContextService alone (without explicit timeline selection) MUST NOT trigger delete!
        PropertyContextService.get().inspectActorObject(group);
        assertFalse(folders.handleDeleteCommand(model, true, false, false),
                "Property panel inspecting a group must NOT authorize timeline Delete");
        assertNull(folders.getPendingDeleteGroupId());

        // Explicit timeline selection
        folders.selectGroupOnTimeline(group.getGroupId());

        // T07b: Non-timeline focus -> ignored
        assertFalse(folders.handleDeleteCommand(model, false, false, false));
        assertNull(folders.getPendingDeleteGroupId());

        // T08: Text input active -> ignored
        assertFalse(folders.handleDeleteCommand(model, true, true, false));
        assertNull(folders.getPendingDeleteGroupId());

        // Modal already open -> ignored (prevents double consumption)
        assertFalse(folders.handleDeleteCommand(model, true, false, true));
        assertNull(folders.getPendingDeleteGroupId());

        // T06: Playing or scrubbing -> ignored AND command layer rejects directly too
        model.setPlaying(true);
        assertFalse(folders.handleDeleteCommand(model, true, false, false));
        assertThrows(IllegalArgumentException.class,
                () -> ActorProjectEditing.deleteGroupWithMembers(model, registry, group, () -> {}));
        model.setPlaying(false);

        model.setScrubbing(true);
        assertFalse(folders.handleDeleteCommand(model, true, false, false));
        assertThrows(IllegalArgumentException.class,
                () -> ActorProjectEditing.deleteGroup(model, registry, group, () -> {}));
        model.setScrubbing(false);

        // T10: Valid Delete opens confirmation once and consumes input (never silently deletes)
        assertTrue(folders.handleDeleteCommand(model, true, false, false));
        assertEquals(group.getGroupId(), folders.getPendingDeleteGroupId());
        assertTrue(registry.getGroup(group.getGroupId()).isPresent());
        assertFalse(history.canUndo());
    }

    // ==================== T09: Group keyframe delete does NOT delete group ====================

    @Test
    void t09_groupKeyframeDeleteRemovesOnlyKeyframeAndNeverDeletesGroup() {
        var a = createActorOnTimeline("KfA");
        ActorGroup group = createGroupWith("KfGroup", a);
        model.setCurrentTime(2.0f);
        ActorGroupTimelineCommandService.getInstance().recordGroupKeyframeAtPlayhead(model, group);
        folders.selectGroupKeyframeOnTimeline(group.getGroupId(), 2.0f);

        assertTrue(folders.handleDeleteCommand(model, true, false, false));
        assertNull(folders.getPendingDeleteGroupId(), "Single keyframe delete must not open group delete modal");
        assertTrue(registry.getGroup(group.getGroupId()).isPresent(), "Group must NOT be deleted when deleting keyframe");
    }

    // ==================== T12 & T16: Selection/Gizmo/Isolation cleanup & repeated Delete/Undo/Redo ====================

    @Test
    void t12_t16_cleanupLeavesZeroDanglingReferencesAndRepeatedUndoRedoHasNoDuplicates() {
        var a = createActorOnTimeline("CycleA");
        var b = createActorOnTimeline("CycleB");
        ActorGroup group = createGroupWith("CycleGroup", a, b);

        folders.selectGroupOnTimeline(group.getGroupId());
        folders.enterGroup(group.getGroupId());
        PropertyContextService.get().inspectActorObject(group);

        assertTrue(folders.executeDeleteGroup(model, group, true));

        // T12: Zero dangling references after delete
        assertNull(folders.getSelectedGroupId());
        assertNull(folders.getIsolatedGroupId());
        assertFalse(folders.isInGroupIsolation());
        assertNull(PropertyContextService.get().getActorInspection());
        assertNull(ActorGizmoController.getInstance().getTargetActorId());

        // T16: Repeated Undo/Redo x5 leaves zero duplicate actors, tracks, or groups
        for (int i = 0; i < 5; i++) {
            history.undo();
            assertEquals(1, registry.getAllGroups().size());
            assertEquals(2, registry.getAllActors().size());
            assertEquals(2, model.getAllTracks().size());

            history.redo();
            assertEquals(0, registry.getAllGroups().size());
            assertEquals(0, registry.getAllActors().size());
            assertEquals(0, model.getAllTracks().size());
        }
    }

    // ==================== T14: Save & reload consistency after group deletion ====================

    @Test
    void t14_saveAndReloadAfterGroupDeletionIsConsistent(@TempDir Path tempDir) {
        var a = createActorOnTimeline("PersistA");
        var keep = createActorOnTimeline("PersistKeep");
        ActorGroup group = createGroupWith("PersistGroup", a);

        assertTrue(folders.executeDeleteGroup(model, group, true));

        Path actorsFile = tempDir.resolve("actors.json");
        assertTrue(ActorRegistryPersistence.saveToFile(registry, actorsFile));

        ActorRegistry reloaded = new ActorRegistry();
        ActorRegistryPersistence.loadFromFile(reloaded, actorsFile);
        assertTrue(reloaded.getGroup(group.getGroupId()).isEmpty(), "Deleted group must stay deleted after reload");
        assertFalse(reloaded.contains(a.actor().getActorId()), "Deleted member must stay deleted after reload");
        assertTrue(reloaded.contains(keep.actor().getActorId()), "Surviving actor must persist cleanly");
    }
}
