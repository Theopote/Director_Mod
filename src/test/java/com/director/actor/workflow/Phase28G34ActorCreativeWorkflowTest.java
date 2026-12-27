package com.director.actor.workflow;

import com.director.actor.Actor;
import com.director.actor.ActorGroup;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.group.ActorGroupClipInheritance;
import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.persistence.ActorRegistryPersistence;
import com.director.actor.prop.ActorPropSlot;
import com.director.actor.prop.ActorPropTimelineSampler;
import com.director.actor.rig.skeleton.HumanoidRig;
import com.director.actor.runtime.ActorCacheDependencies;
import com.director.export.video.VideoExportManager;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import com.director.ui.actor.ActorProjectEditing;
import com.director.ui.actor.group.ActorGroupSubClipService;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-G.3.4 automated verification suite covering T01–T24 and deterministic
 * multi-actor creative showcase scenarios (Construction, City, Story).
 */
class Phase28G34ActorCreativeWorkflowTest {

    private TimelineModel model;
    private TimelineCommandHistory history;
    private ActorRegistry registry;

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        registry = new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        ActorPathLibraryManager.getInstance().clear();
        ActorPropTimelineSampler.clearThreadCache();
        ActorCacheDependencies.clearThreadCache();
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
        ActorPathLibraryManager.getInstance().clear();
        ActorPropTimelineSampler.clearThreadCache();
        ActorCacheDependencies.clearThreadCache();
    }

    private TimelineTrack addActorTrack(Actor actor, float start, float end, Vector3f pos) {
        TimelineTrack track = new TimelineTrack("Actor: " + actor.getName(), TrackType.ACTOR);
        ActorTrack payload = new ActorTrack(actor.getName());
        payload.setActorRef(new ActorRef(actor.getActorId()));
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", start, end);
        spawn.setPosition(pos.x, pos.y, pos.z);
        payload.addClip(spawn);
        track.addClip(new EntityTimelineClip(spawn, payload.getColorRgba()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        return track;
    }

    // ==================== T01–T07: Inheritance, Override, Path Completion, LookAt, Follow ====================

    @Test
    void t01_t02_t03_groupAnimationInheritanceLocalOverrideAndIndependentChannels() {
        Actor a1 = registry.createActor("BuilderA", ActorType.PLAYER);
        Actor a2 = registry.createActor("BuilderB", ActorType.PLAYER);
        ActorGroup group = registry.createGroup("Builders");
        group.addActor(a1.getActorId());
        group.addActor(a2.getActorId());
        TimelineTrack t1 = addActorTrack(a1, 0f, 20f, new Vector3f(0, 64, 0));
        TimelineTrack t2 = addActorTrack(a2, 0f, 20f, new Vector3f(2, 64, 0));

        // Group animation [0, 20] + Group LookAt [0, 20]
        assertNotNull(ActorGroupSubClipService.applyGroupAnimation(
                model, group, "mine", "Mine", EntityAnimationClip.AnimationSource.BUILT_IN, 0f, 20f, true));
        assertNotNull(ActorGroupSubClipService.applyGroupLookAt(
                model, group, EntityLookAtClip.TargetMode.WORLD_POINT, new Vector3f(10, 65, 10), null, 0f, 20f));

        // T02: BuilderB overrides animation ONLY during [5, 10]
        EntityAnimationClip solo = new EntityAnimationClip("Wave", 5f, 10f);
        solo.setAnimationId("wave");
        solo.setSource(EntityAnimationClip.AnimationSource.BUILT_IN);
        t2.getActorTrackPayload().addClip(solo);

        // T01: BuilderA inherits group animation throughout
        var s1 = new EntityClipSampler(t1.getActorTrackPayload()).sampleSnapshot(7f);
        assertEquals("mine", s1.animationId);
        assertTrue(s1.lookAtEnabled);

        // T02 & T03: BuilderB uses "wave" during [5,10], resumes "mine" before/after, AND keeps group LookAt throughout
        var s2Before = new EntityClipSampler(t2.getActorTrackPayload()).sampleSnapshot(3f);
        var s2During = new EntityClipSampler(t2.getActorTrackPayload()).sampleSnapshot(7f);
        var s2After = new EntityClipSampler(t2.getActorTrackPayload()).sampleSnapshot(12f);
        assertEquals("mine", s2Before.animationId);
        assertEquals("wave", s2During.animationId);
        assertEquals("mine", s2After.animationId);
        assertTrue(s2During.lookAtEnabled, "Overriding animation must NOT cancel inherited group LookAt");
        assertEquals("WORLD_POINT", s2During.lookAtMode);
    }

    @Test
    void t04_t05_groupRouteFormationOffsetOverrideAndCompletedRouteRetention() {
        Actor a1 = registry.createActor("Walker1", ActorType.PLAYER);
        Actor a2 = registry.createActor("Walker2", ActorType.PLAYER);
        ActorGroup group = registry.createGroup("Marchers");
        group.setFormationType(ActorGroup.FormationType.LINE);
        group.setFormationSpacing(3.0f);
        group.addActor(a1.getActorId());
        group.addActor(a2.getActorId());
        TimelineTrack t1 = addActorTrack(a1, 0f, 20f, new Vector3f(0, 64, 0));
        TimelineTrack t2 = addActorTrack(a2, 0f, 20f, new Vector3f(0, 64, 3));

        ActorPathDefinition path = new ActorPathDefinition("Plaza");
        path.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(10, 64, 0)));
        ActorPathLibraryManager.getInstance().add(path);

        assertNotNull(ActorGroupSubClipService.applyGroupPath(
                model, group, path.getId(), 0f, 8f, ActorGroupSubClipService.GroupRouteMode.FORMATION_OFFSET));

        // T04: At t=4s, both walk along the path with distinct lateral formation offsets (z differs)
        var s1Mid = new EntityClipSampler(t1.getActorTrackPayload()).sampleSnapshot(4f);
        var s2Mid = new EntityClipSampler(t2.getActorTrackPayload()).sampleSnapshot(4f);
        assertEquals(5.0f, s1Mid.position.x, 0.3f);
        assertEquals(5.0f, s2Mid.position.x, 0.3f);
        assertNotEquals(s1Mid.position.z, s2Mid.position.z, 0.5f,
                "Formation members must maintain distinct formation-offset tracks");

        // T05: At t=12s (after group route [0,8] completed, spawn [0,20] still active),
        // members MUST remain at the route's formation-offset endpoint (x=10), NOT snap back to x=0!
        var s1Done = new EntityClipSampler(t1.getActorTrackPayload()).sampleSnapshot(12f);
        var s2Done = new EntityClipSampler(t2.getActorTrackPayload()).sampleSnapshot(12f);
        assertEquals(10.0f, s1Done.position.x, 0.2f);
        assertEquals(10.0f, s2Done.position.x, 0.2f);
        assertEquals(s1Mid.position.z, s1Done.position.z, 0.2f);
        assertEquals(s2Mid.position.z, s2Done.position.z, 0.2f);

        // Forward/reverse scrub determinism
        var s1Rewind = new EntityClipSampler(t1.getActorTrackPayload()).sampleSnapshot(4f);
        assertEquals(s1Mid.position.x, s1Rewind.position.x, 1e-4f);
    }

    @Test
    void t06_t07_groupLookAtAndLeaderFollow() {
        Actor leader = registry.createActor("Leader", ActorType.PLAYER);
        Actor f1 = registry.createActor("Follower1", ActorType.PLAYER);
        Actor f2 = registry.createActor("Follower2", ActorType.PLAYER);
        ActorGroup group = registry.createGroup("Patrol");
        group.setFormationType(ActorGroup.FormationType.FOLLOW_LEADER);
        group.addActor(leader.getActorId());
        group.addActor(f1.getActorId());
        group.addActor(f2.getActorId());
        TimelineTrack tL = addActorTrack(leader, 0f, 20f, new Vector3f(0, 64, 0));
        TimelineTrack tF1 = addActorTrack(f1, 0f, 20f, new Vector3f(-2, 64, 0));
        TimelineTrack tF2 = addActorTrack(f2, 0f, 20f, new Vector3f(-4, 64, 0));

        ActorPathDefinition path = new ActorPathDefinition("Street");
        path.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(12, 64, 0)));
        ActorPathLibraryManager.getInstance().add(path);

        assertNotNull(ActorGroupSubClipService.applyGroupPath(
                model, group, path.getId(), 0f, 10f, ActorGroupSubClipService.GroupRouteMode.LEADER_FOLLOW));
        assertNotNull(ActorGroupSubClipService.applyGroupLookAt(
                model, group, EntityLookAtClip.TargetMode.ENTITY_UUID, null, leader.getActorId(), 0f, 10f));

        // T06: Followers look at leader, leader does NOT look at itself
        var sL = new EntityClipSampler(tL.getActorTrackPayload()).sampleSnapshot(5f);
        var sF1 = new EntityClipSampler(tF1.getActorTrackPayload()).sampleSnapshot(5f);
        var sF2 = new EntityClipSampler(tF2.getActorTrackPayload()).sampleSnapshot(5f);
        assertFalse(sL.lookAtEnabled, "Leader must not self-LookAt");
        assertTrue(sF1.lookAtEnabled && leader.getActorId().equals(sF1.lookAtEntityUuid));
        assertTrue(sF2.lookAtEnabled && leader.getActorId().equals(sF2.lookAtEntityUuid));

        // T07: Followers have FOLLOW relation chain
        assertTrue(sF1.relationEnabled && leader.getActorId().equals(sF1.relationTargetActorId));
        assertTrue(sF2.relationEnabled && f1.getActorId().equals(sF2.relationTargetActorId));
    }

    // ==================== T08–T12: Shared Member Control & Precise Cache Invalidation ====================

    @Test
    void t08_sharedMemberMultiGroupDeterministicPriorityAndDisjointComposition() {
        Actor shared = registry.createActor("SharedActor", ActorType.PLAYER);
        TimelineTrack tShared = addActorTrack(shared, 0f, 20f, new Vector3f(0, 64, 0));

        // Fixed UUIDs so groupA < groupB regardless of insertion order
        ActorGroup groupB = new ActorGroup(UUID.fromString("22222222-2222-2222-2222-222222222222"), "GroupB");
        ActorGroup groupA = new ActorGroup(UUID.fromString("11111111-1111-1111-1111-111111111111"), "GroupA");
        registry.registerGroup(groupB); // Inserted B first intentionally!
        registry.registerGroup(groupA);
        groupA.addActor(shared.getActorId());
        groupB.addActor(shared.getActorId());

        // Both have LookAt -> GroupA (smaller UUID) deterministically wins
        assertNotNull(ActorGroupSubClipService.applyGroupLookAt(
                model, groupA, EntityLookAtClip.TargetMode.CAMERA, null, null, 0f, 10f));
        assertNotNull(ActorGroupSubClipService.applyGroupLookAt(
                model, groupB, EntityLookAtClip.TargetMode.WORLD_POINT, new Vector3f(5, 65, 5), null, 0f, 10f));
        // Only GroupB has Animation -> disjoint channel composes!
        assertNotNull(ActorGroupSubClipService.applyGroupAnimation(
                model, groupB, "wave", "Wave", EntityAnimationClip.AnimationSource.BUILT_IN, 0f, 10f, true));

        var s = new EntityClipSampler(tShared.getActorTrackPayload()).sampleSnapshot(5f);
        assertEquals("CAMERA", s.lookAtMode, "GroupA (lower UUID) must deterministically win LookAt over GroupB");
        assertEquals("wave", s.animationId, "Disjoint channel from GroupB must still be inherited");

        // Deleting GroupA immediately hands LookAt control to GroupB
        registry.removeGroup(groupA.getGroupId());
        var sAfterDelete = new EntityClipSampler(tShared.getActorTrackPayload()).sampleSnapshot(5f);
        assertEquals("WORLD_POINT", sAfterDelete.lookAtMode);
    }

    @Test
    void t09_t10_t11_t12_cacheInvalidationOnGroupSwitchParamEditAndSharedAssets() {
        Actor member = registry.createActor("Member", ActorType.PLAYER);
        Actor outsider = registry.createActor("Outsider", ActorType.PLAYER);
        TimelineTrack tMem = addActorTrack(member, 0f, 20f, new Vector3f(0, 64, 0));
        TimelineTrack tOut = addActorTrack(outsider, 0f, 20f, new Vector3f(10, 64, 0));

        ActorGroup gA = registry.createGroup("GroupA");
        ActorGroup gB = registry.createGroup("GroupB");
        gA.addActor(member.getActorId());

        // T09: Moving member from GroupA to GroupB (even with identical revision numbers) changes GroupCacheKey!
        var keyA = ActorGroupClipInheritance.cacheKeyForActor(registry, member.getActorId());
        var outBefore = ActorGroupClipInheritance.cacheKeyForActor(registry, outsider.getActorId());
        gA.removeActor(member.getActorId());
        gB.addActor(member.getActorId());
        var keyB = ActorGroupClipInheritance.cacheKeyForActor(registry, member.getActorId());
        assertNotEquals(keyA, keyB, "Switching groups must produce a distinct structured GroupCacheKey");
        assertEquals(outBefore, ActorGroupClipInheritance.cacheKeyForActor(registry, outsider.getActorId()));

        // T10: Internal parameter edit on group clip bumps GroupCacheKey for member only
        UUID lookId = ActorGroupSubClipService.applyGroupLookAt(
                model, gB, EntityLookAtClip.TargetMode.CAMERA, null, null, 0f, 10f);
        var keyBeforeParam = ActorGroupClipInheritance.cacheKeyForActor(registry, member.getActorId());
        var sub = ActorGroupSubClipService.findSubClip(model, gB, lookId).orElseThrow();
        assertTrue(ActorGroupSubClipService.updateGroupLookAtTarget(
                model, sub, EntityLookAtClip.TargetMode.WORLD_POINT, new Vector3f(7, 65, 7), null));
        assertNotEquals(keyBeforeParam, ActorGroupClipInheritance.cacheKeyForActor(registry, member.getActorId()));

        // T11: Shared AnimationAsset referenced ONLY by group clip is tracked in ActorCacheDependencies!
        String animId = "g34_shared_group_anim";
        AnimationAsset asset = new AnimationAsset(animId, "SharedWork", HumanoidRig.DEFINITION, 1.0f,
                com.director.actor.animation.asset.AnimationLoopMode.LOOP);
        AnimationAssetLibrary.getInstance().register(asset);
        try {
            assertNotNull(ActorGroupSubClipService.applyGroupAnimation(
                    model, gB, animId, "SharedWork", EntityAnimationClip.AnimationSource.CUSTOM, 0f, 10f, true));
            var deps = ActorCacheDependencies.of(tMem.getActorTrackPayload());
            assertTrue(deps.animationIds().contains(animId),
                    "Group-owned animation asset ID must be included in member's TrackDeps");
            long sig1 = ActorCacheDependencies.animationAssetSignature(deps);
            AnimationAssetLibrary.getInstance().register(
                    new AnimationAsset(animId, "SharedWorkV2", HumanoidRig.DEFINITION, 2.0f,
                            com.director.actor.animation.asset.AnimationLoopMode.LOOP));
            long sig2 = ActorCacheDependencies.animationAssetSignature(deps);
            assertNotEquals(sig1, sig2, "Updating shared animation asset must change member's asset signature");
            // Unrelated outsider has 0 dependency on animId
            assertFalse(ActorCacheDependencies.of(tOut.getActorTrackPayload()).animationIds().contains(animId));
        } finally {
            AnimationAssetLibrary.getInstance().remove(animId);
        }

        // T12: Shared ActorPathDefinition referenced ONLY by group route is tracked in ActorCacheDependencies!
        ActorPathDefinition path = new ActorPathDefinition("SharedRoute");
        path.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(8, 64, 0)));
        ActorPathLibraryManager.getInstance().add(path);
        assertNotNull(ActorGroupSubClipService.applyGroupPath(
                model, gB, path.getId(), 0f, 10f, ActorGroupSubClipService.GroupRouteMode.FORMATION_OFFSET));
        var depsWithPath = ActorCacheDependencies.of(tMem.getActorTrackPayload());
        assertTrue(depsWithPath.pathIds().contains(path.getId()),
                "Group-owned path ID must be included in member's TrackDeps");
        long pSig1 = ActorCacheDependencies.pathSignature(depsWithPath);
        path.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(16, 64, 4)));
        long pSig2 = ActorCacheDependencies.pathSignature(depsWithPath);
        assertNotEquals(pSig1, pSig2, "Updating shared path geometry must change member's path signature");
    }

    // ==================== T13–T16: Prop Slot Isolation, Reverse Determinism, Persistence, Undo/Redo ====================

    @Test
    void t13_t14_propSlotIsolationSoundNonInterferenceAndForwardReverseDeterminism() {
        Actor a1 = registry.createActor("Worker", ActorType.PLAYER);
        ActorGroup group = registry.createGroup("Crew");
        group.addActor(a1.getActorId());
        TimelineTrack t1 = addActorTrack(a1, 0f, 20f, new Vector3f(0, 64, 0));

        // Group equips MAIN_HAND iron_pickaxe at t=1s AND plays sound at t=1s
        assertNotNull(ActorGroupSubClipService.applyGroupProp(
                model, group, "iron_pickaxe", "Pickaxe", "MAIN_HAND", 1f, 15f));
        EntityActionClip groupSound = new EntityActionClip("HammerSound", 1f, 2f);
        groupSound.setActionType(EntityActionClip.ActionType.PLAY_SOUND);
        groupSound.setParams(Map.of("soundId", "minecraft:block.stone.hit", "volume", 1.0f, "pitch", 1.0f));
        group.addGroupClip(groupSound);

        // Member equips OFF_HAND shield at t=1s -> must NOT override MAIN_HAND or PLAY_SOUND!
        EntityActionClip offHand = new EntityActionClip("OffHand", 1f, 15f);
        offHand.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
        offHand.setParams(Map.of("propId", "iron_sword", "slot", "OFF_HAND"));
        t1.getActorTrackPayload().addClip(offHand);

        // T13: Both MAIN_HAND (inherited) and OFF_HAND (member) are held, AND PLAY_SOUND is NOT suppressed
        var heldAt5 = ActorPropTimelineSampler.heldAt(t1.getActorTrackPayload(), 5f);
        assertEquals("iron_pickaxe", heldAt5.get(ActorPropSlot.MAIN_HAND).propId());
        assertEquals("iron_sword", heldAt5.get(ActorPropSlot.OFF_HAND).propId());
        var sounds = ActorEventSources.collect(t1.getActorTrackPayload(), 0f, 3f,
                t -> t == EntityActionClip.ActionType.PLAY_SOUND, true);
        assertEquals(1, sounds.size(), "Member prop event must NOT suppress group PLAY_SOUND at same timestamp");

        // Member switches MAIN_HAND to iron_sword at t=8s
        EntityActionClip switchMain = new EntityActionClip("Switch", 8f, 10f);
        switchMain.setActionType(EntityActionClip.ActionType.SWITCH_PROP);
        switchMain.setParams(Map.of("newPropId", "iron_sword", "newSlot", "MAIN_HAND"));
        t1.getActorTrackPayload().addClip(switchMain);

        // T14: Forward then reverse jump determinism
        var fwd10 = ActorPropTimelineSampler.heldAt(t1.getActorTrackPayload(), 10f);
        assertEquals("iron_sword", fwd10.get(ActorPropSlot.MAIN_HAND).propId());
        var rev4 = ActorPropTimelineSampler.heldAt(t1.getActorTrackPayload(), 4f);
        assertEquals("iron_pickaxe", rev4.get(ActorPropSlot.MAIN_HAND).propId());
        var fwd12 = ActorPropTimelineSampler.heldAt(t1.getActorTrackPayload(), 12f);
        assertEquals("iron_sword", fwd12.get(ActorPropSlot.MAIN_HAND).propId());
    }

    @Test
    void t15_t16_groupClipsPersistenceLegacyCompatAndUndoRedo(@TempDir Path tempDir) {
        Actor a1 = registry.createActor("A1", ActorType.PLAYER);
        ActorGroup group = registry.createGroup("G1");
        group.addActor(a1.getActorId());
        addActorTrack(a1, 0f, 20f, new Vector3f(0, 64, 0));

        UUID lookId = ActorGroupSubClipService.applyGroupLookAt(
                model, group, EntityLookAtClip.TargetMode.CAMERA, null, null, 2f, 6f);
        assertNotNull(lookId);
        assertEquals(1, group.getGroupClips().size());

        // T16: Undo & Redo
        assertTrue(history.undo());
        assertTrue(group.getGroupClips().isEmpty());
        assertTrue(history.redo());
        assertEquals(1, group.getGroupClips().size());

        // T15: Save & Reload
        Path file = tempDir.resolve("actors.json");
        assertTrue(ActorRegistryPersistence.saveToFile(registry, file));
        ActorRegistry reloaded = new ActorRegistry();
        ActorRegistryPersistence.loadFromFile(reloaded, file);
        ActorGroup restored = reloaded.getGroup(group.getGroupId()).orElseThrow();
        assertEquals(1, restored.getGroupClips().size());
        assertInstanceOf(EntityLookAtClip.class, restored.getGroupClips().getFirst());
    }

    // ==================== T17–T22: Auto-Staging, Failure Atomicity, Safety, Project Switch ====================

    @Test
    void t17_t18_t19_t20_autoStageNoDuplicateAtomicFailureAndLockedProtection() {
        Actor a1 = registry.createActor("A1", ActorType.PLAYER);
        Actor a2 = registry.createActor("A2", ActorType.PLAYER);
        Actor a3 = registry.createActor("A3", ActorType.PLAYER);
        ActorGroup group = registry.createGroup("PlacedGroup");
        group.setFormationType(ActorGroup.FormationType.LINE);
        group.addActor(a1.getActorId());
        TimelineTrack t1 = addActorTrack(a1, 2f, 14f, new Vector3f(10, 64, 10));
        // a2 already has its own independent track
        TimelineTrack t2 = addActorTrack(a2, 0f, 30f, new Vector3f(50, 64, 50));

        // T17 & T18: Adding a2 (has track) and a3 (no track) stages ONLY a3, without duplicating a2!
        ActorProjectEditing.addMembers(model, registry, group, List.of(a2.getActorId(), a3.getActorId()));
        assertEquals(3, model.getAllTracks().size(), "Must create track for a3 only, not duplicate a2");
        assertTrue(group.containsActor(a3.getActorId()));
        assertTrue(history.undo());
        assertEquals(2, model.getAllTracks().size(), "Undo must cleanly remove auto-staged track");
        assertFalse(group.containsActor(a3.getActorId()));
        assertTrue(history.redo());
        assertEquals(3, model.getAllTracks().size());

        // T19: Failure atomicity when one UUID in batch does not exist
        int trackCountBefore = model.getAllTracks().size();
        int memberCountBefore = group.getActorIds().size();
        Actor a4 = registry.createActor("A4", ActorType.PLAYER);
        assertThrows(IllegalArgumentException.class, () ->
                ActorProjectEditing.addMembers(model, registry, group, List.of(a4.getActorId(), UUID.randomUUID())));
        assertEquals(trackCountBefore, model.getAllTracks().size(), "Failed add must not leave orphan tracks");
        assertEquals(memberCountBefore, group.getActorIds().size(), "Failed add must not leave partial members");

        // T20: Shared member + locked track protection on removal
        ActorGroup otherGroup = registry.createGroup("OtherGroup");
        otherGroup.addActor(a2.getActorId());
        t1.setLocked(true);
        assertThrows(IllegalArgumentException.class, () ->
                ActorProjectEditing.removeMemberAndTimelineTracks(model, registry, group, a1.getActorId()),
                "Locked member track must block destructive removal");
        t1.setLocked(false);

        // Removing shared member a2 from PlacedGroup must preserve a2's track because OtherGroup still uses a2
        ActorProjectEditing.removeMemberAndTimelineTracks(model, registry, group, a2.getActorId());
        assertTrue(model.getAllTracks().contains(t2), "Shared member's track must be preserved");
        assertTrue(otherGroup.containsActor(a2.getActorId()));
    }

    @Test
    void t21_t22_multiSelectionConsistencyAndProjectSwitchCacheCleanup() {
        Actor a1 = registry.createActor("M1", ActorType.PLAYER);
        Actor a2 = registry.createActor("M2", ActorType.PLAYER);
        TimelineTrack t1 = addActorTrack(a1, 0f, 10f, new Vector3f(0, 64, 0));
        TimelineTrack t2 = addActorTrack(a2, 0f, 10f, new Vector3f(2, 64, 0));

        // T21: Timeline multi-selection highlights both clips consistently
        model.addItemsToSelection(List.of(t1.getClips().getFirst(), t2.getClips().getFirst()), true);
        assertTrue(model.isSelected(t1.getClips().getFirst()));
        assertTrue(model.isSelected(t2.getClips().getFirst()));

        // T22: Switching registry / project clears group cache cleanly
        ActorGroup g = registry.createGroup("OldProjGroup");
        g.addActor(a1.getActorId());
        assertNotNull(ActorGroupSubClipService.applyGroupProp(
                model, g, "iron_sword", "Sword", "MAIN_HAND", 0f, 10f));
        assertEquals("iron_sword", ActorPropTimelineSampler.heldAt(t1.getActorTrackPayload(), 2f)
                .get(ActorPropSlot.MAIN_HAND).propId());

        ActorRegistry newProjectRegistry = new ActorRegistry();
        ActorRegistryManager.setRegistry(newProjectRegistry);
        ActorPropTimelineSampler.clearThreadCache();
        ActorCacheDependencies.clearThreadCache();
        assertTrue(ActorPropTimelineSampler.heldAt(t1.getActorTrackPayload(), 2f).isEmpty(),
                "After project switch, old group clips must NOT bleed into new registry");
    }

    // ==================== T23–T24: 3 Creative Showcase Scenarios & Export Recovery ====================

    @Test
    void t23_t24_creativeShowcaseScenariosDeterministicSamplingAndExportRecovery() {
        // Scene A: Actor_Showcase_Construction (10 actors: 5 builders, 4 transporters, 1 leader, 40s)
        ActorGroup builders = registry.createGroup("Construction_Builders");
        ActorGroup transporters = registry.createGroup("Construction_Transporters");
        transporters.setFormationType(ActorGroup.FormationType.LINE);
        transporters.setFormationSpacing(2.0f);
        for (int i = 0; i < 5; i++) {
            Actor a = registry.createActor("Builder_" + i, ActorType.PLAYER);
            builders.addActor(a.getActorId());
            addActorTrack(a, 0f, 40f, new Vector3f(i * 2f, 64, 0));
        }
        for (int i = 0; i < 4; i++) {
            Actor a = registry.createActor("Hauler_" + i, ActorType.PLAYER);
            transporters.addActor(a.getActorId());
            addActorTrack(a, 0f, 40f, new Vector3f(i * 2f, 64, 10));
        }
        Actor foreman = registry.createActor("Foreman", ActorType.PLAYER);
        TimelineTrack tForeman = addActorTrack(foreman, 0f, 40f, new Vector3f(5, 64, -4));

        ActorPathDefinition haulPath = new ActorPathDefinition("HaulRoute");
        haulPath.setWaypoints(List.of(new Vector3f(0, 64, 10), new Vector3f(12, 64, 2)));
        ActorPathLibraryManager.getInstance().add(haulPath);
        assertNotNull(ActorGroupSubClipService.applyGroupPath(
                model, transporters, haulPath.getId(), 5f, 5f, ActorGroupSubClipService.GroupRouteMode.FORMATION_OFFSET));
        assertNotNull(ActorGroupSubClipService.applyGroupAnimation(
                model, builders, "mine", "BuildWork", EntityAnimationClip.AnimationSource.BUILT_IN, 10f, 15f, true));
        assertNotNull(ActorGroupSubClipService.applyGroupProp(
                model, builders, "iron_pickaxe", "Pickaxe", "MAIN_HAND", 0f, 40f));

        // Deterministic sampling across Scene A timeline (forward + reverse)
        TimelineTrack firstBuilder = model.getAllTracks().getFirst();
        EntitySample aAt15 = new EntityClipSampler(firstBuilder.getActorTrackPayload()).sampleSnapshot(15f);
        assertEquals("mine", aAt15.animationId);
        EntitySample aAt30 = new EntityClipSampler(firstBuilder.getActorTrackPayload()).sampleSnapshot(30f);
        assertNull(aAt30.animationId);
        EntitySample aAt15Again = new EntityClipSampler(firstBuilder.getActorTrackPayload()).sampleSnapshot(15f);
        assertEquals(aAt15.animationId, aAt15Again.animationId);
        assertNotNull(tForeman);

        // Scene B: Actor_Showcase_City (16 pedestrians with staggered spawns + group LookAt)
        ActorGroup pedestrians = registry.createGroup("City_Pedestrians");
        for (int i = 0; i < 16; i++) {
            Actor p = registry.createActor("Ped_" + i, ActorType.PLAYER);
            pedestrians.addActor(p.getActorId());
            addActorTrack(p, (i % 4) * 5f, 50f, new Vector3f(20 + i, 64, 20));
        }
        assertNotNull(ActorGroupSubClipService.applyGroupLookAt(
                model, pedestrians, EntityLookAtClip.TargetMode.CAMERA, null, null, 10f, 20f));

        // Scene C: Actor_Showcase_Story (Classic + Slim actors)
        Actor hero = registry.createActor("Story_Hero", ActorType.PLAYER);
        Actor companion = registry.createActor("Story_Companion", ActorType.PLAYER);
        companion.setPlayerModel(Actor.PlayerModel.SLIM);
        addActorTrack(hero, 0f, 25f, new Vector3f(-10, 64, 0));
        addActorTrack(companion, 0f, 25f, new Vector3f(-8, 64, 0));

        // Verify all 28 tracks sample cleanly without exception across 0..50s
        for (float t : new float[]{0f, 7.5f, 15f, 25f, 38f, 49f}) {
            for (TimelineTrack track : model.getAllTracks()) {
                EntitySample sample = new EntityClipSampler(track.getActorTrackPayload()).sampleSnapshot(t);
                assertNotNull(sample);
                assertTrue(Float.isFinite(sample.position.x) && Float.isFinite(sample.position.y)
                        && Float.isFinite(sample.position.z));
            }
        }

        // T24: VideoExportManager remains cleanly idle & recoverable
        assertFalse(VideoExportManager.getInstance().isExporting());
    }

    @Test
    void lockedGroupBlocksUngroupFormationMemberEditsAndDeleteShortcutUntilUnlocked() {
        Actor a1 = registry.createActor("LockA", ActorType.PLAYER);
        Actor a2 = registry.createActor("LockB", ActorType.PLAYER);
        Actor extra = registry.createActor("Extra", ActorType.PLAYER);
        ActorGroup group = registry.createGroup("LockedSquad");
        group.addActor(a1.getActorId());
        group.addActor(a2.getActorId());
        TimelineTrack t1 = addActorTrack(a1, 0f, 15f, new Vector3f(0, 64, 0));
        TimelineTrack t2 = addActorTrack(a2, 0f, 15f, new Vector3f(2, 64, 0));

        // Lock group (both tracks, or even a single member track)
        t1.setLocked(true);
        assertTrue(ActorProjectEditing.hasAnyLockedMemberTrack(model, group));

        // Ungroup (deleteGroup) and deleteGroupWithMembers are BOTH blocked
        assertThrows(IllegalArgumentException.class, () ->
                ActorProjectEditing.deleteGroup(model, registry, group, null));
        assertThrows(IllegalArgumentException.class, () ->
                ActorProjectEditing.deleteGroupWithMembers(model, registry, group, null));
        assertTrue(registry.getGroup(group.getGroupId()).isPresent());

        // Formation/name edit, add/move/remove/clone/batchCreate/setMembership(false) are ALL blocked
        var before = ActorProjectEditing.GroupState.capture(group);
        assertThrows(IllegalArgumentException.class, () ->
                ActorProjectEditing.updateGroup(model, registry, group, before, before.withName("Renamed")));
        assertThrows(IllegalArgumentException.class, () ->
                ActorProjectEditing.setMembership(model, registry, group, a2.getActorId(), false));
        assertThrows(IllegalArgumentException.class, () ->
                ActorProjectEditing.addMembers(model, registry, group, List.of(extra.getActorId())));
        assertThrows(IllegalArgumentException.class, () ->
                ActorProjectEditing.moveMember(model, registry, group, a2.getActorId(), -1));
        assertThrows(IllegalArgumentException.class, () ->
                ActorProjectEditing.removeMemberAndTimelineTracks(model, registry, group, a2.getActorId()));
        assertThrows(IllegalArgumentException.class, () ->
                ActorProjectEditing.createAndAddMembers(model, registry, group, ActorType.PLAYER, 1));
        assertThrows(IllegalArgumentException.class, () ->
                ActorProjectEditing.cloneAndAddMembers(model, registry, group, a1, 1, false));

        // Delete shortcut on locked group does NOT open delete confirmation modal
        var folders = new com.director.ui.timeline.render.ActorGroupTimelineFolders();
        folders.prepare(model);
        folders.selectGroupOnTimeline(group.getGroupId());
        assertTrue(folders.handleDeleteCommand(model, true, false, false));
        assertNull(folders.getPendingDeleteGroupId(), "Locked group must not open delete confirmation");

        // Unlocking restores normal editing & ungrouping
        t1.setLocked(false);
        assertFalse(ActorProjectEditing.hasAnyLockedMemberTrack(model, group));
        ActorProjectEditing.deleteGroup(model, registry, group, null);
        assertTrue(registry.getGroup(group.getGroupId()).isEmpty());
        assertTrue(model.getAllTracks().contains(t1) && model.getAllTracks().contains(t2));
    }
}
