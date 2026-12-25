package com.director.ui.actor.group;

import com.director.actor.Actor;
import com.director.actor.ActorGroup;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.action.ActorActionType;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.timeline.commands.*;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ActorGroupTransactionsTest {
    private final TimelineModel model = new TimelineModel(new TimelineViewportState());
    private final TimelineCommandHistory history = new TimelineCommandHistory();
    private final ActorGroup group = new ActorGroup("Cast");
    private final ActorGroupTimelineCommandService service = ActorGroupTimelineCommandService.getInstance();
    @BeforeEach void setup() {
        ActorRegistryManager.setRegistry(null);
        ActorRegistryManager.setRegistry(new ActorRegistry());
        TimelineCommandBridge.bind(history);
        model.setCurrentTime(2);
    }
    @AfterEach void cleanup() { TimelineCommandBridge.bind(null); ActorRegistryManager.setRegistry(null); }
    private TimelineTrack member(ActorType type) {
        var actor = new Actor("Member", type);
        ActorRegistryManager.getInstance().registerActor(actor);
        group.addActor(actor.getActorId());
        var payload = new ActorTrack(); payload.setActorRef(new ActorRef(actor.getActorId()));
        var track = new TimelineTrack(actor.getName(), TrackType.ACTOR); track.setActorTrackPayload(payload);
        model.addTrack(track); return track;
    }
    private EntityTimelineClip attach(TimelineTrack track, EntityClip clip) {
        track.getActorTrackPayload().addClip(clip);
        var wrapper = new EntityTimelineClip(clip, track.getActorTrackPayload().getColorRgba());
        track.addClip(wrapper); return wrapper;
    }
    private EntitySpawnClip actionSpawn(TimelineTrack track) {
        var spawn = new EntitySpawnClip("Performance", 0, 10);
        attach(track, spawn);
        return spawn;
    }

    @Test void preflightReportsUnplacedHeterogeneousLockedAndMissingMembersWithoutMutation() {
        var player = member(ActorType.PLAYER);
        var spawn = actionSpawn(player);
        var cow = member(ActorType.COW);
        member(ActorType.PLAYER);
        var locked = member(ActorType.PLAYER); locked.setLocked(true);
        var noTrack = new Actor("Unused", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(noTrack); group.addActor(noTrack.getActorId());
        group.addActor(UUID.randomUUID());
        var preview = service.previewActions(model, group, ActorActionType.DANCE, 2);
        assertEquals(1, preview.eligible().size()); assertEquals(5, preview.skipped().size());
        assertEquals(5, preview.skipped().stream().map(ActorGroupTimelineCommandService.SkippedMember::reason).distinct().count());
        assertTrue(spawn.getActionIntervals().isEmpty());
        assertEquals(1, service.createActionClips(model, group, ActorActionType.DANCE, 2, 1, true));
        assertTrue(cow.getClips().isEmpty()); assertTrue(locked.getClips().isEmpty());
        assertTrue(history.undo()); assertTrue(spawn.getActionIntervals().isEmpty()); assertFalse(history.undo());
    }

    @Test void actionUndoRestoresOriginalOwnedIntervalsForEntireGroup() {
        var a = member(ActorType.PLAYER); var b = member(ActorType.COW);
        var spawn = actionSpawn(a);
        var other = actionSpawn(b);
        var old = new ActorActionClip("Old", 0, 10);
        old.setActionType(ActorActionType.IDLE);
        spawn.addActionInterval(old);
        assertEquals(1, service.previewActions(model, group, ActorActionType.WALK, 2).overwrittenMembers());
        assertEquals(2, service.createActionClips(model, group, ActorActionType.WALK, 2, 1, true));
        var generated = spawn.getActionIntervals();
        assertEquals(3, generated.size());
        assertEquals(1, a.getClips().size());
        assertTrue(history.undo());
        assertEquals(List.of(old), spawn.getActionIntervals());
        assertTrue(other.getActionIntervals().isEmpty()); assertFalse(history.undo());
        assertTrue(history.redo()); assertEquals(generated, spawn.getActionIntervals());
        assertEquals(1, other.getActionIntervals().size());
    }
    @Test void routeSkipsSourceAndConflictingOrLockedTracksAndUndoKeepsSource() {
        var sourceTrack = member(ActorType.PLAYER); var target = member(ActorType.COW);
        var conflicting = member(ActorType.PLAYER); var locked = member(ActorType.PLAYER); locked.setLocked(true);
        var source = new ActorRouteClip("Road", 0, 8); source.setWaypoints(List.of(new Vector3f(),new Vector3f(5,0,0)));
        source.setSmoothTravel(true);source.setEndpointTurnDuration(.7f);source.setLoopMode(ActorRouteClip.LoopMode.PING_PONG);
        var sourceWrapper = attach(sourceTrack, source);
        var transform = new EntityTransformClip("Move", 1, 4); attach(conflicting, transform);
        UUID sourceId = sourceTrack.getActorTrackPayload().getActorRef().getActorId();
        var preview = service.previewRoutes(model, group, sourceId);
        assertEquals(1, preview.eligible().size()); assertEquals(3, preview.skipped().size());
        assertEquals(1, service.copyLatestRouteFromActor(model, group, sourceId));
        var copy = target.getActorTrackPayload().getClips().getFirst();
        assertTrue(history.undo()); assertTrue(target.getClips().isEmpty()); assertTrue(target.getActorTrackPayload().getClips().isEmpty());
        assertEquals(List.of(source), sourceTrack.getActorTrackPayload().getClips()); assertSame(sourceWrapper, source.getTimelineClip());
        assertTrue(history.redo()); assertSame(copy, target.getActorTrackPayload().getClips().getFirst());
        assertTrue(((ActorRouteClip)copy).isSmoothTravel());assertEquals(.7f,((ActorRouteClip)copy).getEndpointTurnDuration());
        assertFalse(service.previewRoutes(model, group, sourceId).canExecute());
    }
    @Test void groupAddAppearanceKeepsExistingSpawnAndUndoesAtomically() {
        var a = member(ActorType.PLAYER); var b = member(ActorType.COW);
        var spawn = new EntitySpawnClip("Original", 0, 9); spawn.setPosition(1,2,3); spawn.setYawDeg(20); spawn.setPitchDeg(10);
        var originalWrapper = attach(a, spawn);
        model.setCurrentTime(2f); // inside original → common free start after 9
        int before = history.getUndoSize();
        assertEquals(2, service.placeGroupAppearances(model, group, new Vec3d(10,20,30), 60));
        assertEquals(before + 1, history.getUndoSize());
        assertEquals(new Vector3f(1,2,3), spawn.getPosition());
        assertSame(originalWrapper, spawn.getTimelineClip());
        assertEquals(2, a.getActorTrackPayload().getClips().size());
        var addedA = (EntitySpawnClip) a.getActorTrackPayload().getClips().get(1);
        var addedB = (EntitySpawnClip) b.getActorTrackPayload().getClips().getFirst();
        assertEquals(addedA.getStartTime(), addedB.getStartTime(), 1e-4f);
        assertEquals(0f, addedA.getPitchDeg());
        assertTrue(history.undo());
        assertEquals(1, a.getActorTrackPayload().getClips().size());
        assertTrue(b.getActorTrackPayload().getClips().isEmpty());
        assertTrue(history.redo());
        assertEquals(2, a.getActorTrackPayload().getClips().size());
        assertEquals(1, b.getActorTrackPayload().getClips().size());
    }
    @Test void relocateGroupSkipsAnimatedMemberWithoutChangingItsSpawn() {
        var animated = member(ActorType.PLAYER); var plain = member(ActorType.PLAYER);
        var spawn = new EntitySpawnClip("Spawn", 0, 10); spawn.setPosition(1, 2, 3); attach(animated, spawn);
        var plainSpawn = new EntitySpawnClip("Plain", 0, 10); plainSpawn.setPosition(4, 2, 3); attach(plain, plainSpawn);
        var transform = new EntityTransformClip("Move", 0, 10);
        transform.setFromPos(10, 2, 3); transform.setToPos(10, 2, 3); attach(animated, transform);
        var preview = service.previewPlacement(model, group);
        assertEquals(1, preview.eligible().size());
        assertEquals(ActorGroupTimelineCommandService.SkipReason.PLACEMENT_CONTROLLED, preview.skipped().getFirst().reason());
        assertEquals(1, service.relocateGroup(model, group, new Vec3d(100, 2, 3), 0));
        assertEquals(new Vector3f(1, 2, 3), spawn.getPosition());
        assertEquals(new Vector3f(100, 2, 3), plainSpawn.getPosition());
        assertTrue(history.undo());
        assertEquals(new Vector3f(4, 2, 3), plainSpawn.getPosition());
        assertTrue(history.redo());
        assertEquals(new Vector3f(1, 2, 3), spawn.getPosition());
    }
    @Test void groupAddAppearanceUsesFormationYawAndUndoesAtomically() {
        var a = member(ActorType.PLAYER); var b = member(ActorType.PLAYER);
        group.setFormationType(ActorGroup.FormationType.CIRCLE);
        model.setCurrentTime(0f);
        assertEquals(2, service.placeGroupAppearances(model, group, new Vec3d(0, 2, 0), 30));
        // Inward-facing circle: 2 members stand opposite each other and face one another (120 deg & -60 deg).
        assertEquals(120f, ((EntitySpawnClip)a.getActorTrackPayload().getClips().getFirst()).getYawDeg(), 0.01f);
        assertEquals(-60f, ((EntitySpawnClip)b.getActorTrackPayload().getClips().getFirst()).getYawDeg(), 0.01f);
        assertTrue(history.undo()); assertTrue(a.getClips().isEmpty()); assertTrue(b.getClips().isEmpty());
        assertTrue(history.redo());
        assertEquals(-60f, ((EntitySpawnClip)b.getActorTrackPayload().getClips().getFirst()).getYawDeg(), 0.01f);
    }
    @Test void groupAddAppearanceRejectsPlaybackAndMutedTracks() {
        var track = member(ActorType.PLAYER); model.setPlaying(true);
        assertFalse(service.previewAddAppearance(model, group).canExecute());
        model.setPlaying(false); track.setMuted(true);
        assertFalse(service.previewAddAppearance(model, group).canExecute());
        assertEquals(0, service.placeGroupAppearances(model, group, Vec3d.ZERO, 0));
        assertFalse(history.undo());
    }
    @Test void freeRelocatePreservesOffsetsAndSeparatesNewMembers() {
        var a = member(ActorType.PLAYER); var b = member(ActorType.PLAYER); var c = member(ActorType.PLAYER);
        var first = new EntitySpawnClip("First", 0, 10); first.setPosition(1, 2, 3); attach(a, first);
        var second = new EntitySpawnClip("Second", 0, 10); second.setPosition(5, 3, 8); attach(b, second);
        // c has no spawn under playhead → relocate skips; only a+b rewritten
        assertEquals(2, service.relocateGroup(model, group, new Vec3d(10, 20, 30), 0));
        assertEquals(new Vector3f(10, 20, 30), first.getPosition());
        assertEquals(new Vector3f(14, 21, 35), second.getPosition());
        assertTrue(c.getActorTrackPayload().getClips().isEmpty());
        assertTrue(history.undo()); assertEquals(new Vector3f(5, 3, 8), second.getPosition());
        assertTrue(history.redo());
        assertEquals(new Vector3f(14, 21, 35), second.getPosition());
    }
    @Test void routeBeforeAllClipsUsesNearestFutureRoute() {
        var source = member(ActorType.PLAYER); var target = member(ActorType.PLAYER);
        var first = new ActorRouteClip("First", 5, 10); first.setWaypoints(List.of(new Vector3f(), new Vector3f(2,0,0))); attach(source, first);
        var last = new ActorRouteClip("Last", 20, 25); last.setWaypoints(List.of(new Vector3f(), new Vector3f(3,0,0))); attach(source, last);
        var id = source.getActorTrackPayload().getActorRef().getActorId();
        assertSame(first, service.findLatestRouteClip(model, id));
        assertEquals(1, service.copyLatestRouteFromActor(model, group, id));
        assertEquals("First", target.getActorTrackPayload().getClips().getFirst().getName());
        assertTrue(history.undo()); assertTrue(target.getClips().isEmpty());
    }
    @Test void actionLoopChoiceSurvivesUndoRedo() {
        var track = member(ActorType.PLAYER);
        var spawn = actionSpawn(track);
        for (boolean loop : new boolean[]{false, true}) {
            assertEquals(1, service.createActionClips(model, group, ActorActionType.WALK, 2, 1, loop));
            assertEquals(loop, spawn.getActionIntervals().getFirst().isLoop());
            assertTrue(history.undo()); assertTrue(spawn.getActionIntervals().isEmpty());
            assertTrue(history.redo());
            assertEquals(loop, spawn.getActionIntervals().getFirst().isLoop());
            assertTrue(history.undo());
        }
    }
    @Test void explicitRouteWinsAndRemovedRouteDoesNotFallBack() {
        var source = member(ActorType.PLAYER); var target = member(ActorType.PLAYER);
        var first = new ActorRouteClip("First", 0, 5); first.setWaypoints(List.of(new Vector3f(), new Vector3f(2,0,0))); attach(source, first);
        var chosen = new ActorRouteClip("Chosen", 10, 15); chosen.setWaypoints(List.of(new Vector3f(), new Vector3f(3,0,0))); attach(source, chosen);
        var id = source.getActorTrackPayload().getActorRef().getActorId();
        assertEquals(1, service.copyRouteFromActor(model, group, id, chosen.getId()));
        assertEquals("Chosen", target.getActorTrackPayload().getClips().getFirst().getName());
        assertTrue(history.undo()); assertTrue(target.getClips().isEmpty());
        source.getActorTrackPayload().removeClip(chosen.getId());
        assertFalse(service.previewRoutes(model, group, id, chosen.getId()).canExecute());
        assertEquals(0, service.copyRouteFromActor(model, group, id, chosen.getId()));
        assertTrue(target.getClips().isEmpty());
    }
    @Test void playheadRouteCopyKeepsDurationAndFreeOffsetsAndChecksShiftedConflicts() {
        var source = member(ActorType.PLAYER); var target = member(ActorType.PLAYER);
        var a = new EntitySpawnClip("A", 0, 30); a.setPosition(1, 2, 3); attach(source, a);
        var b = new EntitySpawnClip("B", 0, 30); b.setPosition(5, 3, 8); attach(target, b);
        var route = new ActorRouteClip("Route", 10, 15); route.setWaypoints(List.of(new Vector3f(1,2,3), new Vector3f(1,2,10))); attach(source, route);
        var id = source.getActorTrackPayload().getActorRef().getActorId();
        var conflict = new EntityTransformClip("Conflict", 3, 4); attach(target, conflict);
        assertFalse(service.previewRoutes(model, group, id, route.getId(), true).canExecute());
        conflict.setMuted(true);
        assertEquals(1, service.copyRouteFromActor(model, group, id, route.getId(), true));
        var copy = target.getActorTrackPayload().getClips().stream().filter(c -> c instanceof ActorRouteClip).map(c -> (ActorRouteClip)c).findFirst().orElseThrow();
        assertEquals(2, copy.getStartTime()); assertEquals(7, copy.getEndTime());
        assertEquals(new Vector3f(5,3,8), copy.getWaypoints().getFirst());
        assertTrue(history.undo()); assertFalse(target.getActorTrackPayload().getClips().contains(copy));
        assertTrue(history.redo()); assertTrue(target.getActorTrackPayload().getClips().contains(copy));
    }
    @Test void groupUndoRejectsReplacedTrackPayloadWithoutChangingData() {
        var track = member(ActorType.PLAYER);
        var spawn = actionSpawn(track);
        assertEquals(1, service.createActionClips(model, group, ActorActionType.WALK, 2, 1, true));
        var original = track.getActorTrackPayload(); var replacement = new ActorTrack();
        track.setActorTrackPayload(replacement);
        assertThrows(IllegalArgumentException.class, history::undo);
        assertEquals(1, spawn.getActionIntervals().size()); assertTrue(replacement.getClips().isEmpty());
        track.setActorTrackPayload(original); assertTrue(history.undo()); assertTrue(spawn.getActionIntervals().isEmpty());
    }
    @Test void failedGroupUndoRestoresAlreadyUndoneMembers() {
        int[] values = {0,0}; boolean[] fail = {false};
        ActorGroupEditCommand.execute(model, "Undo failure", List.of(
                new ActorGroupEditCommand.Change(() -> {values[0]=0; if(fail[0]) throw new IllegalStateException();}, () -> values[0]=1),
                new ActorGroupEditCommand.Change(() -> values[1]=0, () -> values[1]=1)));
        fail[0]=true; assertThrows(IllegalStateException.class, history::undo);
        assertArrayEquals(new int[]{1,1}, values);
        fail[0]=false; assertTrue(history.undo()); assertArrayEquals(new int[]{0,0}, values);
    }
    @Test void groupUndoRejectsModifiedActionValuesWithoutOverwritingThem() {
        var track = member(ActorType.PLAYER);
        var spawn = actionSpawn(track);
        assertEquals(1, service.createActionClips(model, group, ActorActionType.WALK, 2, 1, true));
        var action = spawn.getActionIntervals().getFirst();
        action.setIntensity(.25f);
        assertThrows(IllegalArgumentException.class, history::undo);
        assertEquals(.25f, action.getIntensity());
        action.setIntensity(1); assertTrue(history.undo()); assertTrue(spawn.getActionIntervals().isEmpty());
    }
    @Test void relocateUndoRejectsInPlacePositionModification() {
        var track = member(ActorType.PLAYER);
        var spawn = new EntitySpawnClip("Spawn", 0, 10); attach(track, spawn);
        assertEquals(1, service.relocateGroup(model, group, new Vec3d(10,20,30), 0));
        var detachedPosition = spawn.getPosition();
        detachedPosition.x = 99;
        assertEquals(10, spawn.getPosition().x);
        spawn.setPosition(99, spawn.getPosition().y, spawn.getPosition().z);
        assertThrows(IllegalArgumentException.class, history::undo);
        assertEquals(99, spawn.getPosition().x);
        spawn.setPosition(10, spawn.getPosition().y, spawn.getPosition().z);
        assertTrue(history.undo()); assertEquals(0, spawn.getPosition().x);
    }
    @Test void followRouteUsesLeaderHistoryAroundCorner() {
        var leader = member(ActorType.PLAYER); var follower = member(ActorType.PLAYER);
        group.setFormationType(ActorGroup.FormationType.FOLLOW_LEADER); group.setFormationSpacing(2);
        var route = new ActorRouteClip("Corner", 0, 10);
        route.setWaypoints(List.of(new Vector3f(0,64,0),new Vector3f(0,64,10),new Vector3f(10,64,10)));
        attach(leader, route);
        var id = leader.getActorTrackPayload().getActorRef().getActorId();
        assertEquals(1, service.copyRouteFromActor(model, group, id, route.getId()));
        var copy = (ActorRouteClip) follower.getActorTrackPayload().getClips().getFirst();
        assertEquals(1, copy.getStartTime()); assertEquals(11, copy.getEndTime());
        var expected = new com.director.timeline.playback.entity.EntityClipSampler(leader.getActorTrackPayload()).sampleSnapshot(6).position;
        var actual = new com.director.timeline.playback.entity.EntityClipSampler(follower.getActorTrackPayload()).sampleSnapshot(7).position;
        assertEquals(expected, actual);
        assertTrue(history.undo()); assertTrue(follower.getClips().isEmpty()); assertTrue(history.redo());
    }
    @Test void failedMemberRollsBackEvenItsPartialWriteAndDoesNotEnterHistory() {
        int[] values = {0,0};
        assertThrows(IllegalStateException.class, () -> ActorGroupEditCommand.execute(model, "Failure", List.of(
                new ActorGroupEditCommand.Change(() -> values[0]=0, () -> values[0]=1),
                new ActorGroupEditCommand.Change(() -> values[1]=0, () -> {values[1]=1; throw new IllegalStateException();}))));
        assertArrayEquals(new int[]{0,0}, values); assertFalse(history.undo());
    }
    @Test void invalidInputOrAllLockedMakesNoUndoEntry() {
        var track = member(ActorType.PLAYER);
        assertEquals(0,service.createActionClips(model,group,ActorActionType.WALK,Float.NaN,1,true));
        assertEquals(0,service.createActionClips(model,group,ActorActionType.WALK,2,Float.NaN,true));
        track.setLocked(true);
        assertEquals(0,service.createActionClips(model,group,ActorActionType.WALK,2,1,true));
        assertEquals(0,service.placeGroupAppearances(model,group,new Vec3d(1,2,3),0));
        assertTrue(track.getClips().isEmpty()); assertFalse(history.undo());
    }
    @Test void groupAddAppearanceHonorsSequentialDelayWithoutOverlap() {
        var a = member(ActorType.PLAYER); var b = member(ActorType.PLAYER); var c = member(ActorType.PLAYER);
        group.setDelayPolicy(ActorGroup.DelayPolicy.SEQUENTIAL);
        group.setDelayStepSeconds(0.5f);
        model.setCurrentTime(1f);
        assertEquals(3, service.placeGroupAppearances(model, group, new Vec3d(0, 64, 0), 0));
        assertEquals(1.0f, a.getActorTrackPayload().getClips().getFirst().getStartTime(), 1e-4f);
        assertEquals(1.5f, b.getActorTrackPayload().getClips().getFirst().getStartTime(), 1e-4f);
        assertEquals(2.0f, c.getActorTrackPayload().getClips().getFirst().getStartTime(), 1e-4f);
        assertTrue(history.undo());
        assertTrue(a.getClips().isEmpty() && b.getClips().isEmpty() && c.getClips().isEmpty());
    }
    @Test void editingUnrelatedActorTrackDoesNotBlockGroupUndo() {
        var groupMember = member(ActorType.PLAYER);
        var spawn = actionSpawn(groupMember);
        // Add an unrelated actor track not in the group
        var outsiderActor = new Actor("Outsider", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(outsiderActor);
        var outsiderPayload = new ActorTrack();
        outsiderPayload.setActorRef(new ActorRef(outsiderActor.getActorId()));
        var outsiderTrack = new TimelineTrack("Outsider", TrackType.ACTOR);
        outsiderTrack.setActorTrackPayload(outsiderPayload);
        model.addTrack(outsiderTrack);
        var outsiderSpawn = actionSpawn(outsiderTrack);

        assertEquals(1, service.createActionClips(model, group, ActorActionType.WALK, 2, 1, true));
        // Modify the unrelated track after the group command
        outsiderSpawn.setPosition(42, 64, 99);
        assertTrue(history.undo());
        assertTrue(spawn.getActionIntervals().isEmpty());
        assertEquals(42f, outsiderSpawn.getPosition().x);
    }
}
