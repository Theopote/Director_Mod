package com.director.ui.actor.group;

import com.director.actor.Actor;
import com.director.actor.ActorGroup;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.timeline.render.ActorGroupTimelineFolders;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ActorGroupSubClipTest {

    private TimelineModel model;
    private TimelineCommandHistory history;
    private ActorRegistry registry;
    private ActorGroup group;
    private TimelineTrack t1, t2, t3;
    private Actor a1, a2, a3;

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        registry = new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        ActorPathLibraryManager.getInstance().clear();
        ActorGroupTimelineFolders.clearSelectedGroupSubClip();

        a1 = registry.createActor("Worker1", ActorType.PLAYER);
        a2 = registry.createActor("Worker2", ActorType.PLAYER);
        a3 = registry.createActor("Worker3", ActorType.PLAYER);
        group = registry.createGroup("Builders");
        group.setFormationType(ActorGroup.FormationType.LINE);
        group.setFormationSpacing(2.0f);
        group.addActor(a1.getActorId());
        group.addActor(a2.getActorId());
        group.addActor(a3.getActorId());

        t1 = addActorTrack(a1);
        t2 = addActorTrack(a2);
        t3 = addActorTrack(a3);
    }

    @AfterEach
    void tearDown() {
        ActorGroupTimelineFolders.clearSelectedGroupSubClip();
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
        ActorPathLibraryManager.getInstance().clear();
    }

    private TimelineTrack addActorTrack(Actor actor) {
        TimelineTrack track = new TimelineTrack("Actor: " + actor.getName(), TrackType.ACTOR);
        ActorTrack payload = new ActorTrack(actor.getName());
        payload.setActorRef(new ActorRef(actor.getActorId()));
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", 0f, 30f);
        payload.addClip(spawn);
        track.addClip(new EntityTimelineClip(spawn, payload.getColorRgba()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        return track;
    }

    private ActorPathDefinition registerSamplePath() {
        ActorPathDefinition path = new ActorPathDefinition("PlazaWalk");
        path.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(10, 64, 0), new Vector3f(20, 64, 5)));
        ActorPathLibraryManager.getInstance().add(path);
        return path;
    }

    @Test
    void groupBatchIdSurvivesPersistenceRoundTripAndLegacyNullIsSafe() {
        UUID batchId = UUID.randomUUID();
        EntityLookAtClip look = EntityLookAtClip.authored("LookCam", 1f, 5f);
        look.setGroupBatchId(batchId);
        var dto = TimelineModelPersistence.entityClipToDTO(look);
        assertEquals(batchId.toString(), dto.groupBatchId);
        var restored = TimelineModelPersistence.entityClipFromDTO(dto);
        assertEquals(batchId, restored.getGroupBatchId());

        // Legacy DTO with null groupBatchId loads cleanly
        dto.groupBatchId = null;
        var legacy = TimelineModelPersistence.entityClipFromDTO(dto);
        assertNull(legacy.getGroupBatchId());
    }

    @Test
    void applyGroupPathFormationOffsetAndLeaderFollowAreAtomicAndUndoable() {
        ActorPathDefinition path = registerSamplePath();
        group.setDelayPolicy(ActorGroup.DelayPolicy.SEQUENTIAL);
        group.setDelayStepSeconds(0.5f);

        UUID batch1 = ActorGroupSubClipService.applyGroupPath(
                model, group, path.getId(), 2.0f, 6.0f, ActorGroupSubClipService.GroupRouteMode.FORMATION_OFFSET);
        assertNotNull(batch1);
        var subs = ActorGroupSubClipService.collectGroupSubClips(model, group);
        assertEquals(1, subs.size());
        var sub = subs.getFirst();
        assertEquals(ActorGroupSubClipService.SubClipKind.ROUTE, sub.kind());
        assertTrue(sub.isGroupOwned(), "FORMATION_OFFSET route should be stored as a single group-owned clip");
        assertEquals(1, group.getGroupClips().size());
        assertEquals(3, sub.memberCount());
        assertEquals(2.0f, sub.startTime(), 1e-4f);
        assertEquals(8.0f, sub.endTime(), 1e-4f);

        assertTrue(history.undo());
        assertTrue(ActorGroupSubClipService.collectGroupSubClips(model, group).isEmpty());
        assertTrue(history.redo());
        assertEquals(1, ActorGroupSubClipService.collectGroupSubClips(model, group).size());

        // Leader + Follow mode
        group.setFormationType(ActorGroup.FormationType.FOLLOW_LEADER);
        UUID batch2 = ActorGroupSubClipService.applyGroupPath(
                model, group, path.getId(), 10.0f, 5.0f, ActorGroupSubClipService.GroupRouteMode.LEADER_FOLLOW);
        assertNotNull(batch2);
        var sub2 = ActorGroupSubClipService.findSubClip(model, group, batch2).orElseThrow();
        assertEquals(ActorGroupSubClipService.SubClipKind.ROUTE, sub2.kind());
        assertEquals(3, sub2.memberCount());
        long routeCount = sub2.clips().stream().filter(c -> c.clip() instanceof ActorRouteClip).count();
        long relCount = sub2.clips().stream().filter(c -> c.clip() instanceof ActorRelationClip).count();
        assertEquals(1, routeCount, "Leader gets the route clip");
        assertEquals(2, relCount, "Followers get FOLLOW relation clips");
    }

    @Test
    void applyLookAtShiftResizeUpdateDeleteAndLockedGuard() {
        UUID batchId = ActorGroupSubClipService.applyGroupLookAt(
                model, group, EntityLookAtClip.TargetMode.CAMERA, null, null, 3.0f, 4.0f);
        assertNotNull(batchId);
        var sub = ActorGroupSubClipService.findSubClip(model, group, batchId).orElseThrow();
        assertEquals(ActorGroupSubClipService.SubClipKind.LOOK_AT, sub.kind());
        assertEquals(3, sub.memberCount());

        // Shift +2.0s
        assertTrue(ActorGroupSubClipService.shiftGroupSubClip(model, sub, 2.0f));
        sub = ActorGroupSubClipService.findSubClip(model, group, batchId).orElseThrow();
        assertEquals(5.0f, sub.startTime(), 1e-4f);
        assertEquals(9.0f, sub.endTime(), 1e-4f);

        // Resize end +1.5s
        assertTrue(ActorGroupSubClipService.resizeGroupSubClip(model, sub, 0f, 1.5f));
        sub = ActorGroupSubClipService.findSubClip(model, group, batchId).orElseThrow();
        assertEquals(10.5f, sub.endTime(), 1e-4f);

        // Update LookAt target to WORLD_POINT
        assertTrue(ActorGroupSubClipService.updateGroupLookAtTarget(
                model, sub, EntityLookAtClip.TargetMode.WORLD_POINT, new Vector3f(12, 65, -8), null));
        assertTrue(sub.isGroupOwned());
        var look = (EntityLookAtClip) sub.groupClip();
        assertEquals(EntityLookAtClip.TargetMode.WORLD_POINT, look.getMode());
        assertEquals(12f, look.getWorldPoint().x, 1e-4f);

        // Locked member blocks shift/resize/delete
        t2.setLocked(true);
        assertTrue(sub.hasLockedTrack());
        assertFalse(ActorGroupSubClipService.shiftGroupSubClip(model, sub, 1.0f));
        assertFalse(ActorGroupSubClipService.deleteGroupSubClip(model, sub));
        t2.setLocked(false);

        // Delete sub-clip removes all 3 member clips in 1 Undo (group stays intact)
        assertTrue(ActorGroupSubClipService.deleteGroupSubClip(model, sub));
        assertTrue(ActorGroupSubClipService.collectGroupSubClips(model, group).isEmpty());
        assertTrue(registry.getGroup(group.getGroupId()).isPresent());

        assertTrue(history.undo());
        assertEquals(1, ActorGroupSubClipService.collectGroupSubClips(model, group).size());
    }

    @Test
    void foldersExpandHeightDeleteSubClipAndPruneStaleSelectionOnSwitch() {
        UUID batchId = ActorGroupSubClipService.applyGroupLookAt(
                model, group, EntityLookAtClip.TargetMode.CAMERA, null, null, 1.0f, 3.0f);
        assertNotNull(batchId);

        ActorGroupTimelineFolders folders = new ActorGroupTimelineFolders();
        folders.prepare(model);
        assertEquals(32.0, folders.compoundRowHeight(model, t1, 32.0f), 1e-4);

        folders.setSubLanesExpanded(group.getGroupId(), true);
        assertEquals(32.0 + ActorGroupTimelineFolders.SUB_LANE_HEIGHT,
                folders.compoundRowHeight(model, t1, 32.0f), 1e-4);

        // Delete key with selected sub-clip deletes sub-clip, NOT the group
        folders.selectGroupOnTimeline(group.getGroupId());
        ActorGroupTimelineFolders.selectGroupSubClip(group.getGroupId(), batchId);
        assertTrue(folders.handleDeleteCommand(model, true, false, false));
        assertTrue(ActorGroupSubClipService.collectGroupSubClips(model, group).isEmpty());
        assertNull(folders.getPendingDeleteGroupId(), "Deleting a sub-clip must not open group delete confirmation");
        assertTrue(registry.getGroup(group.getGroupId()).isPresent());

        // Project switch (empty model) prunes stale selectedGroupId & sub-clip selection
        folders.selectGroupOnTimeline(group.getGroupId());
        ActorGroupTimelineFolders.selectGroupSubClip(group.getGroupId(), batchId);
        TimelineModel emptyProject = new TimelineModel(new TimelineViewportState(), false);
        folders.prepare(emptyProject);
        assertNull(folders.getSelectedGroupId(), "Stale selectedGroupId must be pruned on project switch");
        assertNull(ActorGroupTimelineFolders.getSelectedSubClipBatchId(), "Stale sub-clip selection must be pruned");
    }

    @Test
    void sameKindExclusiveSubClipsShareOneLaneAndNeverOverlap() {
        UUID b1 = ActorGroupSubClipService.applyGroupLookAt(
                model, group, EntityLookAtClip.TargetMode.CAMERA, null, null, 1.0f, 3.0f);
        assertNotNull(b1);
        // Second LookAt requested inside [1.0, 4.0] is automatically placed non-overlapping at [4.0, 7.0]
        UUID b2 = ActorGroupSubClipService.applyGroupLookAt(
                model, group, EntityLookAtClip.TargetMode.WORLD_POINT, new Vector3f(5, 64, 5), null, 2.0f, 3.0f);
        assertNotNull(b2);
        var sub1 = ActorGroupSubClipService.findSubClip(model, group, b1).orElseThrow();
        var sub2 = ActorGroupSubClipService.findSubClip(model, group, b2).orElseThrow();
        assertTrue(sub2.startTime() >= sub1.endTime() - 1e-4f, "Second LookAt must not overlap first LookAt");

        // Shifting sub2 left into sub1 is rejected
        assertFalse(ActorGroupSubClipService.shiftGroupSubClip(model, sub2, -1.0f));

        // Both LookAt sub-clips share 1 single lane (height = 32 + 1 * 24, NOT 32 + 2 * 24)
        ActorGroupTimelineFolders folders = new ActorGroupTimelineFolders();
        folders.prepare(model);
        folders.setSubLanesExpanded(group.getGroupId(), true);
        assertEquals(32.0 + ActorGroupTimelineFolders.SUB_LANE_HEIGHT,
                folders.compoundRowHeight(model, t1, 32.0f), 1e-4,
                "Multiple sub-clips of the same kind must share a single lane");
    }

    @Test
    void subClipShiftAndResizeStayStrictlyWithinGroupSpawnBounds() {
        // Spawns are [0, 30]
        UUID b = ActorGroupSubClipService.applyGroupLookAt(
                model, group, EntityLookAtClip.TargetMode.CAMERA, null, null, 25.0f, 3.0f);
        assertNotNull(b);
        var sub = ActorGroupSubClipService.findSubClip(model, group, b).orElseThrow();

        // Trying to shift +10s (would reach 38s > 30s) is clamped to [27, 30]
        assertTrue(ActorGroupSubClipService.shiftGroupSubClip(model, sub, 10.0f));
        sub = ActorGroupSubClipService.findSubClip(model, group, b).orElseThrow();
        assertEquals(27.0f, sub.startTime(), 1e-4f);
        assertEquals(30.0f, sub.endTime(), 1e-4f);

        // Trying to resize right edge +5s past 30s is rejected/clamped so group width never expands
        assertFalse(ActorGroupSubClipService.resizeGroupSubClip(model, sub, 0f, 5.0f));
        var range = ActorGroupTimelineCommandService.getInstance().computeGroupTimeRange(model, group);
        assertEquals(0.0f, range.startTime(), 1e-4f);
        assertEquals(30.0f, range.endTime(), 1e-4f, "Group span must never expand when dragging sub-clips");
    }
}
