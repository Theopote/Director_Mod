package com.director.ui.actor;
import com.director.actor.*;
import com.director.timeline.model.*;
import com.director.ui.timeline.commands.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class ActorProjectEditingTest {
    final TimelineModel model = new TimelineModel(new TimelineViewportState());
    final TimelineCommandHistory history = new TimelineCommandHistory();
    final ActorRegistry registry = new ActorRegistry();
    @BeforeEach void setup() { ActorRegistryManager.setRegistry(registry); TimelineCommandBridge.bind(history); }
    @AfterEach void cleanup() { TimelineCommandBridge.bind(null); ActorRegistryManager.setRegistry(null); }
    @Test void groupPropertiesMembershipAndDeletionUndoInOrder() {
        var group = ActorProjectEditing.createGroup(model, registry, "Cast");
        var actor = registry.createActor("Player", ActorType.PLAYER);
        ActorProjectEditing.setMembership(model, registry, group, actor.getActorId(), true);
        var before = ActorProjectEditing.GroupState.capture(group);
        ActorProjectEditing.updateGroup(model, registry, group, before, before.withName("New").withSpacing(3));
        ActorProjectEditing.deleteGroup(model, registry, group, () -> {});
        assertTrue(registry.getGroup(group.getGroupId()).isEmpty());
        assertTrue(history.undo()); assertSame(group, registry.getGroup(group.getGroupId()).orElseThrow());
        assertTrue(history.undo()); assertEquals(before, ActorProjectEditing.GroupState.capture(group));
        assertTrue(history.undo()); assertFalse(group.containsActor(actor.getActorId()));
        assertTrue(history.undo()); assertTrue(registry.getGroup(group.getGroupId()).isEmpty());
        assertTrue(history.redo()); assertTrue(history.redo()); assertTrue(history.redo());
        assertEquals("New", group.getName()); assertEquals(3, group.getFormationSpacing());
        assertTrue(group.containsActor(actor.getActorId()));
    }
    @Test void memberOrderIsUndoableAndControlsSequentialDelay() {
        var group = registry.createGroup("Cast");
        var a = registry.createActor("A", ActorType.PLAYER).getActorId();
        var b = registry.createActor("B", ActorType.PLAYER).getActorId();
        group.addActor(a); group.addActor(b);
        group.setDelayPolicy(ActorGroup.DelayPolicy.SEQUENTIAL); group.setDelayStepSeconds(.5f);
        ActorProjectEditing.moveMember(model, registry, group, b, -1);
        assertEquals(java.util.List.of(b, a), group.getActorIds());
        var triggers = com.director.actor.group.ActorGroupController.getInstance().applyDelayPolicy(group, com.director.actor.action.ActorActionType.IDLE, 2);
        assertEquals(b, triggers.getFirst().actorId()); assertEquals(2, triggers.getFirst().triggerTime());
        assertTrue(history.undo()); assertEquals(java.util.List.of(a, b), group.getActorIds());
        assertTrue(history.redo()); assertEquals(java.util.List.of(b, a), group.getActorIds());
    }
    @Test void memberOrderBoundaryAndPlaybackDoNotCreateCommands() {
        var group = registry.createGroup("Cast");
        var a = registry.createActor("A", ActorType.PLAYER).getActorId(); group.addActor(a);
        ActorProjectEditing.moveMember(model, registry, group, a, -1);
        assertFalse(history.undo());
        model.setPlaying(true);
        assertThrows(IllegalArgumentException.class, () -> ActorProjectEditing.moveMember(model, registry, group, a, 1));
        assertEquals(java.util.List.of(a), group.getActorIds()); assertFalse(history.undo());
    }
    @Test void batchAddPreservesOrderDeduplicatesAndUndoesTogether() {
        var group = registry.createGroup("Cast");
        var a = registry.createActor("A", ActorType.PLAYER).getActorId();
        var b = registry.createActor("B", ActorType.PLAYER).getActorId();
        var c = registry.createActor("C", ActorType.PLAYER).getActorId();
        group.addActor(a);
        ActorProjectEditing.addMembers(model, registry, group, java.util.List.of(b, a, b, c));
        assertEquals(java.util.List.of(a, b, c), group.getActorIds());
        assertTrue(history.undo()); assertEquals(java.util.List.of(a), group.getActorIds()); assertFalse(history.undo());
        assertTrue(history.redo()); assertEquals(java.util.List.of(a, b, c), group.getActorIds());
    }
    @Test void batchAddRejectsMissingActorWithoutPartialMutation() {
        var group = registry.createGroup("Cast");
        var a = registry.createActor("A", ActorType.PLAYER).getActorId();
        assertThrows(IllegalArgumentException.class, () -> ActorProjectEditing.addMembers(model, registry, group, java.util.List.of(a, java.util.UUID.randomUUID())));
        assertTrue(group.getActorIds().isEmpty()); assertFalse(history.undo());
    }
    @Test void randomSeedChangesDelayAndUndoRestoresExactSchedule() {
        var group = registry.createGroup("Cast");
        group.addActor(registry.createActor("A", ActorType.PLAYER).getActorId());
        group.addActor(registry.createActor("B", ActorType.PLAYER).getActorId());
        group.setDelayPolicy(ActorGroup.DelayPolicy.RANDOM); group.setDelayStepSeconds(1);
        var controller = com.director.actor.group.ActorGroupController.getInstance();
        var action = com.director.actor.action.ActorActionType.IDLE;
        var before = ActorProjectEditing.GroupState.capture(group);
        var schedule = controller.applyDelayPolicy(group, action, 0);
        ActorProjectEditing.updateGroup(model, registry, group, before, before.withSeed(before.seed() + 1));
        var changed = controller.applyDelayPolicy(group, action, 0);
        assertNotEquals(schedule, changed);
        assertEquals(changed, controller.applyDelayPolicy(group, action, 0));
        assertTrue(history.undo()); assertEquals(schedule, controller.applyDelayPolicy(group, action, 0));
        assertTrue(history.redo()); assertEquals(changed, controller.applyDelayPolicy(group, action, 0));
    }
    @Test void appearanceUndoRetainsPreviousSkinBinding() {
        var actor = registry.createActor("P", ActorType.PLAYER); actor.setSkinFileName("old.png");
        var before = ActorProjectEditing.Appearance.capture(actor);
        ActorProjectEditing.appearance(model, registry, actor, before.withSkin("new.png"), () -> {});
        assertEquals("new.png", actor.getSkinFileName());
        assertTrue(history.undo()); assertEquals(before, ActorProjectEditing.Appearance.capture(actor));
        assertTrue(history.redo()); assertEquals("new.png", actor.getSkinFileName());
    }
    @Test void staleGroupSnapshotCannotOverwriteNewProperties() {
        var group = registry.createGroup("Cast"); var before = ActorProjectEditing.GroupState.capture(group);
        group.setName("Other");
        assertThrows(IllegalArgumentException.class, () -> ActorProjectEditing.updateGroup(model, registry, group, before, before.withSpacing(4)));
        assertEquals("Other", group.getName()); assertFalse(history.undo());
    }
    @Test void removeMemberFromGroupRemovesTimelineTrackButKeepsActorInRegistry() {
        var group = registry.createGroup("Squad");
        var actor = registry.createActor("Member1", ActorType.PLAYER);
        group.addActor(actor.getActorId());

        var track = new TimelineTrack("Actor: Member1", TrackType.ACTOR);
        var payload = new com.director.timeline.model.entity.ActorTrack("Member1");
        payload.setActorRef(new ActorRef(actor.getActorId()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);

        ActorProjectEditing.removeMemberAndTimelineTracks(model, registry, group, actor.getActorId());

        assertFalse(group.containsActor(actor.getActorId()), "Actor must be removed from group");
        assertTrue(registry.contains(actor.getActorId()), "Actor must remain in project Actors panel");
        assertFalse(model.getAllTracks().contains(track), "Standalone actor track must not remain on timeline");

        assertTrue(history.undo());
        assertTrue(group.containsActor(actor.getActorId()));
        assertTrue(model.getAllTracks().contains(track));

        assertTrue(history.redo());
        assertFalse(group.containsActor(actor.getActorId()));
        assertFalse(model.getAllTracks().contains(track));
    }

    @Test void addingMembersToAlreadyPlacedGroupAutoStagesTracksAndUndoesCleanly() {
        var group = registry.createGroup("Squad");
        var leader = registry.createActor("Leader", ActorType.PLAYER);
        group.addActor(leader.getActorId());

        // Stage leader on timeline (group is now placed in the world)
        var leaderTrack = new TimelineTrack("Leader", TrackType.ACTOR);
        var leaderPayload = new com.director.timeline.model.entity.ActorTrack("Leader");
        leaderPayload.setActorRef(new ActorRef(leader.getActorId()));
        leaderPayload.setSurfaceFollow(true);
        var spawn = new com.director.timeline.model.entity.EntitySpawnClip("Spawn", 2f, 15f);
        spawn.setPosition(10f, 64f, 5f);
        leaderPayload.addClip(spawn);
        leaderTrack.setActorTrackPayload(leaderPayload);
        leaderTrack.addClip(new com.director.timeline.model.entity.EntityTimelineClip(spawn, leaderPayload.getColorRgba()));
        model.addTrack(leaderTrack);

        // Batch create 2 new members -> must auto-stage 2 new tracks on timeline immediately
        var created = ActorProjectEditing.createAndAddMembers(model, registry, group, ActorType.PLAYER, 2);
        assertEquals(2, created.size());
        assertEquals(3, model.getAllTracks().size(), "Newly created members must immediately appear on timeline/world");
        assertTrue(model.getAllTracks().get(1).getActorTrackPayload().isSurfaceFollow(),
                "Auto-staged tracks must inherit group surfaceFollow");

        // Single Undo removes both new members and their auto-staged tracks
        assertTrue(history.undo());
        assertEquals(1, model.getAllTracks().size());
        assertEquals(1, group.size());
    }
}
