package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.prop.ActorPropSlot;
import com.director.actor.prop.ActorPropTimelineSampler;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.actor.rig.skeleton.PoseBlendSettings;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.TimelineSamplingContext;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.ui.actor.UiActorEditorOverrideProvider;
import com.director.ui.actor.pose.ActorAnimationEditingLifecycle;
import com.director.ui.actor.pose.ActorAnimationTryOnSession;
import com.director.ui.actor.pose.ActorPoseGalleryEditing;
import com.director.ui.properties.actor.ActorWorldToolStatus;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-G.1 deterministic correctness, resource-bound, and F.3-patch regression suite
 * (Tasks 07 &amp; 08). Zero timing assertions — 100% deterministic.
 */
class Phase28G1CorrectnessAndStabilityTest {

    @BeforeEach
    void setUp() {
        ActorPerformanceMetrics.get().setEnabled(false);
        ActorPerformanceMetrics.get().reset();
        ActorRegistryManager.getInstance().clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        ActorPathLibraryManager.getInstance().clear();
        ActorAnimationEditingLifecycle.cancelTransientWork();
        ActorRuntimeController.getInstance().setExportSessionActive(false, false);
        ActorEditorOverrides.install(new UiActorEditorOverrideProvider());
    }

    @AfterEach
    void tearDown() {
        ActorPerformanceMetrics.get().setEnabled(false);
        ActorPerformanceMetrics.get().reset();
        ActorAnimationEditingLifecycle.cancelTransientWork();
        ActorRuntimeController.getInstance().setExportSessionActive(false, false);
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.getInstance().clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        ActorPathLibraryManager.getInstance().clear();
    }

    // ==================== Task 02: Disabled Metrics Zero Side Effects ====================

    @Test
    void disabledPerformanceMetricsDoesNotRecordOrDirty() {
        var scene = ActorPerformanceStressFixture.build(ActorPerformanceStressFixture.Tier.S);
        long revBefore = scene.model().getEditRevision();
        var cache = new ActorTrackSampleCache(scene.payloads().get(0),
                new EntityClipSampler(scene.payloads().get(0)), ActorRegistryManager.getInstance());
        cache.sampleClips(5.0f, 0L, false);
        ActorPropTimelineSampler.heldAt(scene.payloads().get(0), 5.0f);

        assertFalse(ActorPerformanceMetrics.get().isEnabled());
        assertEquals(0L, ActorPerformanceMetrics.get().clipCacheMisses.get());
        assertEquals(0L, ActorPerformanceMetrics.get().propHistoryRebuildCount.get());
        assertEquals(revBefore, scene.model().getEditRevision());
    }

    // ==================== Task 07: Evaluation Determinism & Cache Bounds ====================

    @Test
    void repeatedSeekContinuousPlaybackAndReverseSeekProduceIdenticalResults() {
        var scene = ActorPerformanceStressFixture.build(ActorPerformanceStressFixture.Tier.S);
        ActorTrack payload = scene.payloads().get(0);
        var sampler = new EntityClipSampler(payload);

        // 1. Direct jump to t=12.0s
        var directSample = sampler.sampleSnapshot(12.0f);
        var directProps = ActorPropTimelineSampler.heldAt(payload, 12.0f);

        // 2. Continuous forward stepping 0 -> 12.0s
        for (float t = 0f; t <= 12.0f; t += 0.5f) {
            sampler.sampleAt(t);
            ActorPropTimelineSampler.heldAt(payload, t);
        }
        var continuousSample = sampler.sampleSnapshot(12.0f);
        var continuousProps = ActorPropTimelineSampler.heldAt(payload, 12.0f);

        // 3. Forward past 12s then reverse seek back to 12.0s
        sampler.sampleAt(25.0f);
        ActorPropTimelineSampler.heldAt(payload, 25.0f);
        var reverseSample = sampler.sampleSnapshot(12.0f);
        var reverseProps = ActorPropTimelineSampler.heldAt(payload, 12.0f);

        assertEquals(directSample.position, continuousSample.position);
        assertEquals(directSample.position, reverseSample.position);
        assertEquals(directProps, continuousProps);
        assertEquals(directProps, reverseProps);
    }

    @Test
    void boundedTimeCacheEnforcesExplicitCapacityCeiling() {
        var cache = new BoundedTimeCache<String>(16);
        for (int i = 0; i < 100; i++) {
            cache.put(i, "v" + i);
        }
        assertEquals(16, cache.size(), "BoundedTimeCache must never grow unbounded");
        assertFalse(cache.containsKey(0));
        assertTrue(cache.containsKey(99));
    }

    @Test
    void propHandoffNeitherDropsNorDuplicatesPropsAcrossTwoActors() {
        Actor giver = new Actor("Giver", ActorType.PLAYER);
        Actor receiver = new Actor("Receiver", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(giver);
        ActorRegistryManager.getInstance().registerActor(receiver);

        ActorTrack giverTrack = new ActorTrack("Giver");
        giverTrack.setActorRef(new ActorRef(giver.getActorId()));
        giverTrack.addClip(new EntitySpawnClip("S1", 0f, 10f));
        var attach = new EntityActionClip("Attach", 1f, 1.2f);
        attach.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
        attach.setParams(Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "stone"));
        var detach = new EntityActionClip("Detach", 5f, 5.2f);
        detach.setActionType(EntityActionClip.ActionType.DETACH_PROP);
        detach.setParams(Map.of("slot", ActorPropSlot.MAIN_HAND.name()));
        giverTrack.addClip(attach);
        giverTrack.addClip(detach);

        ActorTrack receiverTrack = new ActorTrack("Receiver");
        receiverTrack.setActorRef(new ActorRef(receiver.getActorId()));
        receiverTrack.addClip(new EntitySpawnClip("S2", 0f, 10f));
        var receive = new EntityActionClip("Receive", 5f, 5.2f);
        receive.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
        receive.setParams(Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "stone"));
        receiverTrack.addClip(receive);

        // Before handoff (t=3.0s): giver holds stone, receiver holds nothing
        assertEquals("stone", ActorPropTimelineSampler.heldAt(giverTrack, 3.0f).get(ActorPropSlot.MAIN_HAND).propId());
        assertTrue(ActorPropTimelineSampler.heldAt(receiverTrack, 3.0f).isEmpty());

        // After handoff (t=6.0s): giver holds nothing, receiver holds stone (no loss, no duplication)
        assertTrue(ActorPropTimelineSampler.heldAt(giverTrack, 6.0f).isEmpty());
        assertEquals("stone", ActorPropTimelineSampler.heldAt(receiverTrack, 6.0f).get(ActorPropSlot.MAIN_HAND).propId());
    }

    @Test
    void projectSwitchAndExportIsolateTransientTryOnAndClearCaches() {
        var scene = ActorPerformanceStressFixture.build(ActorPerformanceStressFixture.Tier.S);
        Actor a0 = scene.actors().get(0);
        assertTrue(ActorAnimationTryOnSession.getInstance().start(
                scene.model(), a0.getActorId(), scene.sharedAnim().id()));
        assertTrue(ActorAnimationTryOnSession.getInstance().isActive());

        // Export context never sees try-on
        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
            assertNull(ActorAnimationTryOnSession.getInstance().previewDraft(a0.getActorId()));
        }
        assertFalse(ActorAnimationTryOnSession.getInstance().isActive());

        // Project switch (binding a fresh model) clears transient try-on cleanly
        assertTrue(ActorAnimationTryOnSession.getInstance().start(
                scene.model(), a0.getActorId(), scene.sharedAnim().id()));
        var nextModel = new TimelineModel(new TimelineViewportState(), false);
        ActorRuntimeController.getInstance().bind(nextModel, ActorRegistryManager.getInstance());
        assertFalse(ActorAnimationTryOnSession.getInstance().isActive());
    }

    // ==================== Task 08: Regression for F.3 patch b5b60c3 & i18n ====================

    @Test
    void incompatibleAnimationBlockedFromTryOnAndSpawnBindAndTypeChangeUsesI18n() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        TimelineCommandHistory history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);

        Actor cow = new Actor("CowTarget", ActorType.COW);
        Actor player = new Actor("PlayerSource", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(cow);
        ActorRegistryManager.getInstance().registerActor(player);

        TimelineTrack cowTrack = new TimelineTrack("Cow", TrackType.ACTOR);
        ActorTrack cowPayload = new ActorTrack("Cow");
        cowPayload.setActorRef(new ActorRef(cow.getActorId()));
        cowTrack.setActorTrackPayload(cowPayload);
        EntitySpawnClip cowSpawn = new EntitySpawnClip("CowSpawn", 0f, 10f);
        cowPayload.addClip(cowSpawn);
        cowTrack.addClip(new EntityTimelineClip(cowSpawn, cowPayload.getColorRgba()));
        model.addTrack(cowTrack);

        TimelineTrack playerTrack = new TimelineTrack("Player", TrackType.ACTOR);
        ActorTrack playerPayload = new ActorTrack("Player");
        playerPayload.setActorRef(new ActorRef(player.getActorId()));
        playerTrack.setActorTrackPayload(playerPayload);
        EntitySpawnClip playerSpawn = new EntitySpawnClip("PlayerSpawn", 0f, 10f);
        playerPayload.addClip(playerSpawn);
        playerTrack.addClip(new EntityTimelineClip(playerSpawn, playerPayload.getColorRgba()));
        model.addTrack(playerTrack);

        AnimationAsset playerAnim = new AnimationAsset("g1:player_only", "Player Only",
                ArticulatedPlayerRig.DEFINITION, 1.0f, AnimationLoopMode.LOOP);
        AnimationAssetLibrary.getEditorInstance().register(playerAnim);

        // 1. Incompatible animation cannot start try-on or bind to Cow's Spawn
        assertFalse(ActorAnimationTryOnSession.getInstance().start(model, cow.getActorId(), playerAnim.id()));
        assertFalse(ActorPoseGalleryEditing.bind(model, cow.getActorId(), cowSpawn, playerAnim.id()));
        assertNull(cowSpawn.getPreset());
        assertEquals(0, history.getUndoSize());

        // 2. Type change diagnostics use i18n keys (present in both zh_cn and en_us) and report blocking animation
        playerSpawn.setPreset(new ActorPresetBinding(playerAnim.id(), true, 1f, PoseBlendSettings.DEFAULT));
        var check = ActorRigCompatibility.diagnoseTypeChange(model, player.getActorId(), ActorType.COW);
        assertFalse(check.allowed());
        assertFalse(check.reason().isBlank());
        assertFalse(check.suggestion().isBlank());
        assertTrue(check.blockingAnimations().get(0).contains("Player Only"));

        // 3. World tool status resolves active modes and i18n resource files contain real bindings
        var place = ActorWorldToolStatus.resolve(true, false, false, false, false);
        assertEquals(ActorWorldToolStatus.Mode.PLACE_ACTOR, place.mode());
        var draw = ActorWorldToolStatus.resolve(false, false, true, true, false);
        assertEquals(ActorWorldToolStatus.Mode.DRAW_PATH, draw.mode());
        try (var zhIn = getClass().getClassLoader().getResourceAsStream("assets/director/lang/zh_cn.json");
             var enIn = getClass().getClassLoader().getResourceAsStream("assets/director/lang/en_us.json")) {
            assertNotNull(zhIn);
            assertNotNull(enIn);
            String zh = new String(zhIn.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            String en = new String(enIn.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(zh.contains("gui.director.actor.type_change.incompatible_animations"));
            assertTrue(en.contains("gui.director.actor.type_change.incompatible_animations"));
            assertTrue(zh.contains("右键确认放置"));
            assertTrue(zh.contains("Enter 完成绘制"));
            assertTrue(en.contains("Right-click to place"));
            assertTrue(en.contains("Enter to finish"));
        } catch (java.io.IOException e) {
            fail(e);
        }
    }
}
