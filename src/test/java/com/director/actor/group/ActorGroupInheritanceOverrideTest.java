package com.director.actor.group;

import com.director.actor.Actor;
import com.director.actor.ActorGroup;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.persistence.ActorRegistryPersistence;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.ui.actor.group.ActorGroupSubClipService;
import com.director.ui.actor.group.ActorGroupTimelineCommandService;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for true group-level sub-clips ({@link ActorGroup#getGroupClips()})
 * and per-channel / per-time-window member override inheritance.
 */
class ActorGroupInheritanceOverrideTest {

    private TimelineModel model;
    private TimelineCommandHistory history;
    private ActorRegistry registry;
    private ActorGroup group;
    private Actor a1, a2, a3, outsider;
    private TimelineTrack t1, t2, t3, tOutsider;

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        registry = new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        ActorPathLibraryManager.getInstance().clear();

        a1 = registry.createActor("Member1", ActorType.PLAYER);
        a2 = registry.createActor("Member2", ActorType.PLAYER);
        a3 = registry.createActor("Member3", ActorType.PLAYER);
        outsider = registry.createActor("Outsider", ActorType.PLAYER);

        group = registry.createGroup("Squad");
        group.setFormationType(ActorGroup.FormationType.LINE);
        group.setFormationSpacing(2.0f);
        group.addActor(a1.getActorId());
        group.addActor(a2.getActorId());
        group.addActor(a3.getActorId());

        t1 = addActorTrack(a1, 0f, 20f);
        t2 = addActorTrack(a2, 0f, 20f);
        t3 = addActorTrack(a3, 0f, 20f);
        tOutsider = addActorTrack(outsider, 0f, 20f);
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
        ActorPathLibraryManager.getInstance().clear();
    }

    private TimelineTrack addActorTrack(Actor actor, float start, float end) {
        TimelineTrack track = new TimelineTrack("Actor: " + actor.getName(), TrackType.ACTOR);
        ActorTrack payload = new ActorTrack(actor.getName());
        payload.setActorRef(new ActorRef(actor.getActorId()));
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", start, end);
        payload.addClip(spawn);
        track.addClip(new EntityTimelineClip(spawn, payload.getColorRgba()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        return track;
    }

    @Test
    void lookAtInheritedByAllMembersWithPerTimeWindowMemberOverride() {
        // Group LookAt: WORLD_POINT(10, 65, 10) during [0, 10]
        UUID lookId = ActorGroupSubClipService.applyGroupLookAt(
                model, group, EntityLookAtClip.TargetMode.WORLD_POINT, new Vector3f(10f, 65f, 10f), null, 0f, 10f);
        assertNotNull(lookId);
        assertEquals(1, group.getGroupClips().size());
        // Member tracks must NOT have duplicate LookAt clips
        assertEquals(1, t1.getActorTrackPayload().getClips().size());
        assertEquals(1, t2.getActorTrackPayload().getClips().size());

        // Member 2 authors its own LookAt: CAMERA during [3, 6]
        EntityLookAtClip memberOverride = EntityLookAtClip.authored("SoloCam", 3f, 6f);
        memberOverride.setMode(EntityLookAtClip.TargetMode.CAMERA);
        t2.getActorTrackPayload().addClip(memberOverride);

        // Count overridden members -> exactly 1 (Member 2)
        var sub = ActorGroupSubClipService.findSubClip(model, group, lookId).orElseThrow();
        assertEquals(1, ActorGroupSubClipService.countOverriddenMembers(model, group, sub));

        // Sample Member 1 at t=4s -> inherits group WORLD_POINT
        var s1 = new EntityClipSampler(t1.getActorTrackPayload()).sampleSnapshot(4.0f);
        assertNotNull(s1);
        assertTrue(s1.lookAtEnabled);
        assertEquals("WORLD_POINT", s1.lookAtMode);
        assertEquals(10f, s1.lookAtPoint.x, 1e-4f);

        // Sample Member 2 at t=1s (before override) -> inherits group WORLD_POINT
        var s2Before = new EntityClipSampler(t2.getActorTrackPayload()).sampleSnapshot(1.0f);
        assertNotNull(s2Before);
        assertTrue(s2Before.lookAtEnabled);
        assertEquals("WORLD_POINT", s2Before.lookAtMode);

        // Sample Member 2 at t=4.5s (inside override) -> uses member's CAMERA override
        var s2During = new EntityClipSampler(t2.getActorTrackPayload()).sampleSnapshot(4.5f);
        assertNotNull(s2During);
        assertTrue(s2During.lookAtEnabled);
        assertEquals("CAMERA", s2During.lookAtMode);

        // Sample Member 2 at t=8s (after override) -> seamlessly resumes group WORLD_POINT
        var s2After = new EntityClipSampler(t2.getActorTrackPayload()).sampleSnapshot(8.0f);
        assertNotNull(s2After);
        assertTrue(s2After.lookAtEnabled);
        assertEquals("WORLD_POINT", s2After.lookAtMode);

        // Outsider is completely unaffected
        var sOut = new EntityClipSampler(tOutsider.getActorTrackPayload()).sampleSnapshot(4.0f);
        assertNotNull(sOut);
        assertFalse(sOut.lookAtEnabled);
    }

    @Test
    void perChannelOverridePreservesInheritanceOnOtherChannels() {
        // Group has BOTH Route [0, 10] AND LookAt [0, 10]
        ActorPathDefinition path = new ActorPathDefinition("March");
        path.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(10, 64, 0)));
        ActorPathLibraryManager.getInstance().add(path);

        assertNotNull(ActorGroupSubClipService.applyGroupPath(
                model, group, path.getId(), 0f, 10f, ActorGroupSubClipService.GroupRouteMode.FORMATION_OFFSET));
        assertNotNull(ActorGroupSubClipService.applyGroupLookAt(
                model, group, EntityLookAtClip.TargetMode.CAMERA, null, null, 0f, 10f));

        // Member 2 overrides ONLY LookAt during [0, 10]
        EntityLookAtClip memberLook = EntityLookAtClip.authored("CustomPt", 0f, 10f);
        memberLook.setMode(EntityLookAtClip.TargetMode.WORLD_POINT);
        memberLook.setWorldPoint(99f, 70f, 99f);
        t2.getActorTrackPayload().addClip(memberLook);

        var s2 = new EntityClipSampler(t2.getActorTrackPayload()).sampleSnapshot(5.0f);
        assertNotNull(s2);
        // LookAt uses member override
        assertEquals("WORLD_POINT", s2.lookAtMode);
        assertEquals(99f, s2.lookAtPoint.x, 1e-4f);
        // Route is STILL inherited from group with formation offset!
        assertNotNull(s2.routeClip);
        assertEquals(5.0f, s2.position.x, 0.25f);
    }

    @Test
    void newlyAddedMemberAutomaticallyInheritsExistingGroupClips() {
        assertNotNull(ActorGroupSubClipService.applyGroupLookAt(
                model, group, EntityLookAtClip.TargetMode.CAMERA, null, null, 0f, 10f));

        Actor newcomer = registry.createActor("Newcomer", ActorType.PLAYER);
        TimelineTrack tNew = addActorTrack(newcomer, 0f, 20f);
        group.addActor(newcomer.getActorId());

        var sample = new EntityClipSampler(tNew.getActorTrackPayload()).sampleSnapshot(5.0f);
        assertNotNull(sample);
        assertTrue(sample.lookAtEnabled);
        assertEquals("CAMERA", sample.lookAtMode);
    }

    @Test
    void groupPropInheritedAndMemberSameSlotOverrides() {
        UUID propClipId = ActorGroupSubClipService.applyGroupProp(
                model, group, "iron_sword", "Iron Sword", "MAIN_HAND", 1f, 8f);
        assertNotNull(propClipId);

        // Member 1 inherits iron_sword
        var actions1 = ActorEventSources.collect(t1.getActorTrackPayload(), 0f, 5f, t -> true, true);
        assertTrue(actions1.stream().anyMatch(o -> o.action().type() == EntityActionClip.ActionType.ATTACH_PROP
                && "iron_sword".equals(o.action().params().get("propId"))));

        // Member 2 authors its own MAIN_HAND prop at t=1f -> overrides group prop on MAIN_HAND
        EntityActionClip memberProp = new EntityActionClip("Diamond Axe", 1f, 8f);
        memberProp.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
        memberProp.setParams(java.util.Map.of("propId", "diamond_axe", "slot", "MAIN_HAND"));
        t2.getActorTrackPayload().addClip(memberProp);

        var actions2 = ActorEventSources.collect(t2.getActorTrackPayload(), 0f, 5f, t -> true, true);
        assertTrue(actions2.stream().anyMatch(o -> "diamond_axe".equals(o.action().params().get("propId"))));
        assertFalse(actions2.stream().anyMatch(o -> "iron_sword".equals(o.action().params().get("propId"))),
                "Member's own MAIN_HAND prop must override group's MAIN_HAND prop");
    }

    @Test
    void shorteningGroupSpawnTrimsGroupClipsAndComputeTimeRangePrefersSpawns() {
        UUID lookId = ActorGroupSubClipService.applyGroupLookAt(
                model, group, EntityLookAtClip.TargetMode.CAMERA, null, null, 2f, 16f);
        assertNotNull(lookId);
        var sub = ActorGroupSubClipService.findSubClip(model, group, lookId).orElseThrow();
        assertEquals(18f, sub.endTime(), 1e-4f);

        // Shorten group spawns from 20s -> 10s
        int updated = ActorGroupTimelineCommandService.getInstance().setGroupSpawnDuration(model, group, 10f);
        assertEquals(3, updated);

        sub = ActorGroupSubClipService.findSubClip(model, group, lookId).orElseThrow();
        assertTrue(sub.endTime() <= 10.001f, "Group sub-clip must be trimmed when spawn shrinks, was " + sub.endTime());

        // Undo restores both spawns and group sub-clip end time
        assertTrue(history.undo());
        sub = ActorGroupSubClipService.findSubClip(model, group, lookId).orElseThrow();
        assertEquals(18f, sub.endTime(), 1e-4f);
    }

    @Test
    void groupRevisionOnlyChangesForOwningGroupNotUnrelatedActors() {
        long r1Before = ActorGroupClipInheritance.groupRevisionForActor(registry, a1.getActorId());
        long rOutBefore = ActorGroupClipInheritance.groupRevisionForActor(registry, outsider.getActorId());

        assertNotNull(ActorGroupSubClipService.applyGroupLookAt(
                model, group, EntityLookAtClip.TargetMode.CAMERA, null, null, 1f, 4f));

        long r1After = ActorGroupClipInheritance.groupRevisionForActor(registry, a1.getActorId());
        long rOutAfter = ActorGroupClipInheritance.groupRevisionForActor(registry, outsider.getActorId());

        assertNotEquals(r1Before, r1After, "Group member revision must advance on group clip edit");
        assertEquals(rOutBefore, rOutAfter, "Unrelated actor revision must stay untouched (0% cache invalidation)");
    }

    @Test
    void groupClipsSurviveActorRegistryPersistenceRoundTrip(@TempDir Path tempDir) throws Exception {
        assertNotNull(ActorGroupSubClipService.applyGroupLookAt(
                model, group, EntityLookAtClip.TargetMode.WORLD_POINT, new Vector3f(4f, 65f, 8f), null, 1f, 5f));
        assertNotNull(ActorGroupSubClipService.applyGroupAnimation(
                model, group, "wave", "Wave", EntityAnimationClip.AnimationSource.BUILT_IN, 2f, 4f, true));
        assertEquals(2, group.getGroupClips().size());

        Path file = tempDir.resolve("actors.json");
        assertTrue(ActorRegistryPersistence.saveToFile(registry, file));

        ActorRegistry loaded = new ActorRegistry();
        ActorRegistryPersistence.loadFromFile(loaded, file);
        ActorGroup restoredGroup = loaded.getGroup(group.getGroupId()).orElseThrow();
        assertEquals(2, restoredGroup.getGroupClips().size());
        assertTrue(restoredGroup.getGroupClips().stream().anyMatch(c -> c instanceof EntityLookAtClip));
        assertTrue(restoredGroup.getGroupClips().stream().anyMatch(c -> c instanceof EntityAnimationClip));
    }

    @Test
    void freeAndFollowLeaderFormationGroupRoutesNeverCollapseMembersIntoSingleActor() {
        ActorPathDefinition path = new ActorPathDefinition("FreeMarch");
        path.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(10, 64, 0)));
        ActorPathLibraryManager.getInstance().add(path);

        // Default FREE formation must spread members instead of stacking all on the exact same coordinate
        group.setFormationType(ActorGroup.FormationType.FREE);
        group.setFormationSpacing(2.0f);
        assertNotNull(ActorGroupSubClipService.applyGroupPath(
                model, group, path.getId(), 0f, 10f, ActorGroupSubClipService.GroupRouteMode.FORMATION_OFFSET));

        var s1 = new EntityClipSampler(t1.getActorTrackPayload()).sampleSnapshot(5f);
        var s2 = new EntityClipSampler(t2.getActorTrackPayload()).sampleSnapshot(5f);
        var s3 = new EntityClipSampler(t3.getActorTrackPayload()).sampleSnapshot(5f);
        assertTrue(s1.position.distance(s2.position) >= 1.0f, "FREE formation members must stay separated along route");
        assertTrue(s2.position.distance(s3.position) >= 1.0f, "FREE formation members must stay separated along route");

        // FOLLOW_LEADER formation also maintains distinct column offsets along the route
        group.setFormationType(ActorGroup.FormationType.FOLLOW_LEADER);
        var f1 = new EntityClipSampler(t1.getActorTrackPayload()).sampleSnapshot(5f);
        var f2 = new EntityClipSampler(t2.getActorTrackPayload()).sampleSnapshot(5f);
        var f3 = new EntityClipSampler(t3.getActorTrackPayload()).sampleSnapshot(5f);
        assertTrue(f1.position.distance(f2.position) >= 1.0f, "FOLLOW_LEADER members must stay separated along route");
        assertTrue(f2.position.distance(f3.position) >= 1.0f, "FOLLOW_LEADER members must stay separated along route");
    }
}
