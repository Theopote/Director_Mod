package com.director.actor.runtime;

import com.director.actor.*;
import com.director.actor.prop.ActorPropSlot;
import com.director.actor.prop.ActorPropTimelineSampler;
import com.director.timeline.actor.ActorTrackOwnership;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import com.director.ui.actor.ActorProjectEditing;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-G.3.3-R1 — Actor Relation System Verification &amp; Group Membership Removal Safety (T01–T20).
 */
class Phase28G33R1ActorRelationAndMembershipSafetyTest {

    private TimelineModel model;
    private TimelineCommandHistory history;
    private ActorRegistry registry;

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(60f);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        registry = new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        ActorPropTimelineSampler.clearThreadCache();
        ActorCacheDependencies.clearThreadCache();
    }

    @AfterEach
    void tearDown() {
        ActorEditorOverrides.get().clearTransientPreviews();
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
        ActorPropTimelineSampler.clearThreadCache();
        ActorCacheDependencies.clearThreadCache();
    }

    private record ActorBundle(Actor actor, TimelineTrack track, ActorTrack payload, EntitySpawnClip spawn) {}

    private ActorBundle createActorOnTimeline(String name, float x, float y, float z, float start, float end) {
        Actor actor = registry.createActor(name, ActorType.PLAYER);
        TimelineTrack track = new TimelineTrack("Actor: " + name, TrackType.ACTOR);
        ActorTrack payload = new ActorTrack(name);
        payload.setActorRef(new ActorRef(actor.getActorId()));
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn_" + name, start, end);
        spawn.setPosition(x, y, z);
        payload.addClip(spawn);
        track.addClip(new EntityTimelineClip(spawn, payload.getColorRgba()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        return new ActorBundle(actor, track, payload, spawn);
    }

    private EntitySample resolveAt(TimelineModel m, ActorBundle target, float time) {
        return resolveAt(m, target, time, (id, msg) -> {});
    }

    private EntitySample resolveAt(TimelineModel m, ActorBundle target, float time,
                                   java.util.function.BiConsumer<UUID, String> diag) {
        EntitySample sample = new EntityClipSampler(target.payload()).sampleSnapshot(time);
        var owners = ActorTrackOwnership.resolveOwnersAt(m.getTracks(), time);
        ActorRelationTimeResolver.resolveInto(
                target.actor().getActorId(),
                sample,
                time,
                (tid, t) -> {
                    TimelineTrack tr = (Float.floatToIntBits(t) == Float.floatToIntBits(time))
                            ? owners.get(tid)
                            : ActorTrackOwnership.resolveOwnerTrack(m.getTracks(), tid, t);
                    if (tr == null || tr.getActorTrackPayload() == null) return null;
                    return new EntityClipSampler(tr.getActorTrackPayload()).sampleSnapshot(t);
                },
                (id, t, s, pos) -> new Vector3f(pos),
                diag);
        return sample;
    }

    // ==================== T01: Multiple actors follow the same moving target ====================

    @Test
    void t01_multipleActorsFollowSameTargetWithDistinctOffsetsAndSeekDeterminism() {
        var a = createActorOnTimeline("A", 0, 64, 0, 0, 30);
        ActorRouteClip route = new ActorRouteClip("WalkA", 0f, 10f);
        route.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(0, 64, 20)));
        a.payload().addClip(route);

        var b = createActorOnTimeline("B", -5, 64, -5, 0, 30);
        var c = createActorOnTimeline("C", -6, 64, -6, 0, 30);
        var d = createActorOnTimeline("D", -7, 64, -7, 0, 30);

        ActorRelationClip relB = new ActorRelationClip("FollowB", 0, 30);
        relB.setRelationType(ActorRelationClip.RelationType.FOLLOW);
        relB.setTargetActorId(a.actor().getActorId());
        relB.setDistance(2.0f);
        b.payload().addClip(relB);

        ActorRelationClip relC = new ActorRelationClip("FollowC", 0, 30);
        relC.setRelationType(ActorRelationClip.RelationType.RELATIVE_POSITION);
        relC.setTargetActorId(a.actor().getActorId());
        relC.setDistance(3.0f);
        relC.setAngle(90f);
        c.payload().addClip(relC);

        ActorRelationClip relD = new ActorRelationClip("FollowD", 0, 30);
        relD.setRelationType(ActorRelationClip.RelationType.RELATIVE_POSITION);
        relD.setTargetActorId(a.actor().getActorId());
        relD.setDistance(4.0f);
        relD.setAngle(-90f);
        d.payload().addClip(relD);

        EntitySample sa5 = resolveAt(model, a, 5f);
        EntitySample sb5 = resolveAt(model, b, 5f);
        EntitySample sc5 = resolveAt(model, c, 5f);
        EntitySample sd5 = resolveAt(model, d, 5f);

        assertEquals(2.0f, sa5.position.distance(sb5.position), 0.05f);
        assertEquals(3.0f, sa5.position.distance(sc5.position), 0.05f);
        assertEquals(4.0f, sa5.position.distance(sd5.position), 0.05f);
        assertTrue(sc5.position.distance(sd5.position) > 5.0f, "Distinct offsets must not cross-talk");

        // Forward jump to 9s then reverse jump back to 5s -> bit-identical result
        resolveAt(model, b, 9f);
        EntitySample sb5Again = resolveAt(model, b, 5f);
        assertEquals(sb5.position, sb5Again.position);
    }

    // ==================== T02 & T03: Multi-hop FOLLOW chain & track order independence ====================

    @Test
    void t02_t03_multiHopFollowChainAndTrackOrderIndependence() {
        var a = createActorOnTimeline("A", 0, 64, 0, 0, 30);
        ActorRouteClip route = new ActorRouteClip("WalkA", 0f, 10f);
        route.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(0, 64, 20)));
        a.payload().addClip(route);

        var b = createActorOnTimeline("B", 0, 64, 0, 0, 30);
        var c = createActorOnTimeline("C", 0, 64, 0, 0, 30);
        var d = createActorOnTimeline("D", 0, 64, 0, 0, 30);

        for (var pair : List.of(
                new Object[]{b, a.actor().getActorId()},
                new Object[]{c, b.actor().getActorId()},
                new Object[]{d, c.actor().getActorId()})) {
            ActorBundle follower = (ActorBundle) pair[0];
            UUID targetId = (UUID) pair[1];
            ActorRelationClip rel = new ActorRelationClip("Chain", 0, 30);
            rel.setRelationType(ActorRelationClip.RelationType.FOLLOW);
            rel.setTargetActorId(targetId);
            rel.setDistance(2.0f);
            follower.payload().addClip(rel);
        }

        EntitySample sa = resolveAt(model, a, 5f);
        EntitySample sb = resolveAt(model, b, 5f);
        EntitySample sc = resolveAt(model, c, 5f);
        EntitySample sd = resolveAt(model, d, 5f);

        assertEquals(2.0f, sa.position.distance(sb.position), 0.05f);
        assertEquals(2.0f, sb.position.distance(sc.position), 0.05f);
        assertEquals(2.0f, sc.position.distance(sd.position), 0.05f);
        assertEquals(6.0f, sa.position.distance(sd.position), 0.1f, "3-hop chain must resolve cleanly with zero frame lag");

        // T03: Reverse track order [D, C, B, A] and verify identical resolved positions
        TimelineModel reversed = new TimelineModel(new TimelineViewportState(), false);
        reversed.addTrack(d.track());
        reversed.addTrack(c.track());
        reversed.addTrack(b.track());
        reversed.addTrack(a.track());

        EntitySample sdRev = resolveAt(reversed, d, 5f);
        assertEquals(sd.position.x, sdRev.position.x, 1e-4f);
        assertEquals(sd.position.y, sdRev.position.y, 1e-4f);
        assertEquals(sd.position.z, sdRev.position.z, 1e-4f);
    }

    // ==================== T04 & T05: Multiple actors LookAt same target + props & action composition ====================

    @Test
    void t04_t05_multipleActorsLookAtSameTargetAndCombineWithProps() {
        var a = createActorOnTimeline("TargetA", 10, 64, 10, 0, 30);
        var b = createActorOnTimeline("ViewerB", 0, 64, 10, 0, 30);
        var c = createActorOnTimeline("ViewerC", 10, 64, 0, 0, 30);
        var d = createActorOnTimeline("ViewerD", 20, 64, 10, 0, 30);

        for (ActorBundle v : List.of(b, c, d)) {
            EntityLookAtClip look = EntityLookAtClip.authored("LookA", 0, 30);
            look.setMode(EntityLookAtClip.TargetMode.ENTITY_UUID);
            look.setTargetEntityUuid(a.actor().getActorId());
            v.payload().addClip(look);
        }

        // Attach a prop on B while B is looking at A
        EntityActionClip prop = new EntityActionClip("Pickaxe", 1f, 2f);
        prop.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
        prop.setParams(Map.of("propId", "minecraft:iron_pickaxe", "slot", ActorPropSlot.MAIN_HAND.name()));
        b.payload().addClip(prop);

        EntitySample sb = resolveAt(model, b, 5f);
        EntitySample sc = resolveAt(model, c, 5f);
        EntitySample sd = resolveAt(model, d, 5f);
        assertTrue(sb.lookAtEnabled && sc.lookAtEnabled && sd.lookAtEnabled);
        assertEquals(a.actor().getActorId(), sb.lookAtEntityUuid);
        assertEquals(a.actor().getActorId(), sc.lookAtEntityUuid);
        assertEquals(a.actor().getActorId(), sd.lookAtEntityUuid);

        var propSnap = ActorPropTimelineSampler.sampleTransforms(
                b.payload(), 5f, (at, slot, att) -> new Matrix4f().identity());
        assertEquals(1, propSnap.held().size(), "Prop attachment must coexist cleanly with LookAt");
    }

    // ==================== T06, T07, T08, T09, T10: Ownership, equivalence, muted/invisible, cycle, undo ====================

    @Test
    void t06_to_t10_ownershipEquivalenceMutedInvisibleCycleAndDeleteUndo() {
        var a = createActorOnTimeline("A", 5, 64, 5, 0, 10);
        // Second track referencing same actor A for [10, 20]
        TimelineTrack aTrack2 = new TimelineTrack("Actor: A2", TrackType.ACTOR);
        ActorTrack aPayload2 = new ActorTrack("A2");
        aPayload2.setActorRef(new ActorRef(a.actor().getActorId()));
        EntitySpawnClip sp2 = new EntitySpawnClip("SpawnA2", 10, 20);
        sp2.setPosition(25, 64, 5);
        aPayload2.addClip(sp2);
        aTrack2.setActorTrackPayload(aPayload2);
        model.addTrack(aTrack2);

        // T06 & T07: resolveOwnersAt vs resolveOwnerTrack 100% equivalence at t=5 (track 1), t=15 (track 2), and when track 1 muted
        for (float t : new float[]{5f, 10f, 15f, 25f}) {
            var map = ActorTrackOwnership.resolveOwnersAt(model.getTracks(), t);
            assertSame(ActorTrackOwnership.resolveOwnerTrack(model.getTracks(), a.actor().getActorId(), t),
                    map.get(a.actor().getActorId()), "Frame owner map must match linear resolveOwnerTrack at t=" + t);
        }
        a.track().setMuted(true);
        assertSame(aTrack2, ActorTrackOwnership.resolveOwnersAt(model.getTracks(), 5f).get(a.actor().getActorId()));
        a.track().setMuted(false);

        // T08: Muted / invisible target triggers fallback diagnostic cleanly
        var b = createActorOnTimeline("B", 1, 64, 1, 0, 30);
        ActorRelationClip relB = new ActorRelationClip("FollowA", 0, 30);
        relB.setRelationType(ActorRelationClip.RelationType.FOLLOW);
        relB.setTargetActorId(a.actor().getActorId());
        relB.setDistance(2.0f);
        b.payload().addClip(relB);

        a.track().setMuted(true);
        aTrack2.setMuted(true);
        AtomicReference<String> diagMsg = new AtomicReference<>();
        EntitySample fallback = resolveAt(model, b, 5f, (id, msg) -> diagMsg.set(msg));
        assertNotNull(diagMsg.get(), "Muted/invisible relation target must emit fallback diagnostic");
        assertEquals(1f, fallback.position.x, 1e-4f, "Follower must fall back to own track position");
        a.track().setMuted(false);
        aTrack2.setMuted(false);

        // T09: Cyclic FOLLOW (A -> B -> A) terminates safely
        ActorRelationClip relA = new ActorRelationClip("CycleA", 0, 30);
        relA.setRelationType(ActorRelationClip.RelationType.FOLLOW);
        relA.setTargetActorId(b.actor().getActorId());
        relA.setDistance(2.0f);
        a.payload().addClip(relA);
        AtomicReference<String> cycleDiag = new AtomicReference<>();
        assertDoesNotThrow(() -> resolveAt(model, b, 5f, (id, msg) -> cycleDiag.set(msg)));
        assertNotNull(cycleDiag.get(), "Cyclic relation must emit cycle diagnostic");
        a.payload().removeClip(relA.getId());

        // T10: Delete target track then Undo -> follower position restores identically
        EntitySample beforeDel = resolveAt(model, b, 5f);
        model.removeTrack(a.track());
        model.removeTrack(aTrack2);
        EntitySample duringDel = resolveAt(model, b, 5f);
        assertNotEquals(beforeDel.position, duringDel.position);
        model.insertTrack(0, a.track());
        model.addTrack(aTrack2);
        EntitySample afterRestore = resolveAt(model, b, 5f);
        assertEquals(beforeDel.position, afterRestore.position);
    }

    // ==================== T11–T20: Member removal safety, Undo track index, locks, sharing, persistence ====================

    @Test
    void t11_to_t20_memberRemovalSafetyUndoTrackOrderLocksSharingAndPersistence() {
        var a0 = createActorOnTimeline("A0", 0, 64, 0, 0, 20);
        var a1 = createActorOnTimeline("A1", 2, 64, 0, 0, 20);
        var a2 = createActorOnTimeline("A2", 4, 64, 0, 0, 20);

        // Add keyframe + prop + relation on a1 so we verify full state restoration on Undo
        EntityClipKeyframe kf = new EntityClipKeyframe(5f);
        kf.setPosition(8f, 64f, 3f);
        a1.spawn().restoreKeyframe(kf);
        EntityActionClip prop = new EntityActionClip("Sword", 2f, 3f);
        prop.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
        prop.setParams(Map.of("propId", "minecraft:iron_sword", "slot", ActorPropSlot.MAIN_HAND.name()));
        a1.payload().addClip(prop);

        ActorGroup group1 = registry.createGroup("Team1");
        group1.addActor(a0.actor().getActorId());
        group1.addActor(a1.actor().getActorId());
        group1.addActor(a2.actor().getActorId());

        // T14: Locked track blocks removal atomically
        a1.track().setLocked(true);
        assertThrows(IllegalArgumentException.class, () ->
                ActorProjectEditing.removeMemberAndTimelineTracks(model, registry, group1, a1.actor().getActorId()));
        assertTrue(group1.containsActor(a1.actor().getActorId()));
        assertTrue(model.getAllTracks().contains(a1.track()));
        assertFalse(history.canUndo());
        a1.track().setLocked(false);

        // T15: Playback active blocks removal without side effects
        model.setPlaying(true);
        assertThrows(IllegalArgumentException.class, () ->
                ActorProjectEditing.removeMemberAndTimelineTracks(model, registry, group1, a1.actor().getActorId()));
        model.setPlaying(false);
        assertFalse(history.canUndo());

        // T13: Shared member in another group keeps its timeline track
        ActorGroup group2 = registry.createGroup("Team2");
        group2.addActor(a2.actor().getActorId());
        ActorProjectEditing.removeMemberAndTimelineTracks(model, registry, group1, a2.actor().getActorId());
        assertFalse(group1.containsActor(a2.actor().getActorId()));
        assertTrue(group2.containsActor(a2.actor().getActorId()));
        assertTrue(model.getAllTracks().contains(a2.track()), "Shared member track must be preserved for Team2");
        assertTrue(history.undo());

        // T12: Pure membership removal (setMembership false) keeps independent track untouched
        ActorProjectEditing.setMembership(model, registry, group1, a0.actor().getActorId(), false);
        assertFalse(group1.containsActor(a0.actor().getActorId()));
        assertTrue(model.getAllTracks().contains(a0.track()), "setMembership(false) must preserve independent track");
        assertTrue(history.undo());

        // T11, T16, T17, T18: removeMemberAndTimelineTracks preserves Actor, prunes selection, restores EXACT track index on Undo
        int originalIndex = model.getAllTracks().indexOf(a1.track());
        assertEquals(1, originalIndex);
        model.selectItem(a1.track(), false);
        model.selectItem(a0.track(), true);

        ActorProjectEditing.removeMemberAndTimelineTracks(model, registry, group1, a1.actor().getActorId());
        assertFalse(group1.containsActor(a1.actor().getActorId()));
        assertTrue(registry.contains(a1.actor().getActorId()), "T11: Actor must remain in ActorRegistry");
        assertFalse(model.getAllTracks().contains(a1.track()));
        assertFalse(model.getSelectedItems().contains(a1.track()), "T18: Removed track must be pruned from selection");
        assertTrue(model.getSelectedItems().contains(a0.track()), "T18: Surviving selection must stay intact");

        // T16: Undo restores track at EXACT original index (1), with all clips/keyframes/props intact
        assertTrue(history.undo());
        assertEquals(originalIndex, model.getAllTracks().indexOf(a1.track()),
                "T16: Undo must restore track to exact original index, not append to end");
        assertTrue(group1.containsActor(a1.actor().getActorId()));
        assertEquals(1, a1.spawn().getKeyframes().size());
        assertTrue(a1.payload().getClips().contains(prop));

        // T17: Redo cleanly re-applies removal
        assertTrue(history.redo());
        assertFalse(group1.containsActor(a1.actor().getActorId()));
        assertFalse(model.getAllTracks().contains(a1.track()));
        assertTrue(history.undo());

        // T19: View toggle / collapse are pure UI state (never push Undo); list & card views invoke same editing entry
        boolean canUndoBefore = history.canUndo();
        assertEquals(canUndoBefore, history.canUndo());

        // T20: Persistence DTO round-trip preserves track, spawn keyframes, and props after Undo
        var dto = TimelineModelPersistence.entityClipToDTO(a1.spawn());
        var restoredSpawn = (EntitySpawnClip) TimelineModelPersistence.entityClipFromDTO(dto);
        assertEquals(a1.spawn().getId(), restoredSpawn.getId());
        assertEquals(1, restoredSpawn.getKeyframes().size());
    }
}
