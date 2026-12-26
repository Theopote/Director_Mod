package com.director.ui.actor;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.prop.ActorPropSlot;
import com.director.actor.prop.SoundResourceSearchIndex;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.actor.runtime.ActorEditorOverrides;
import com.director.actor.runtime.ActorRuntimeController;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.entity.EntityTimelineClip;
import com.director.timeline.playback.TimelineSamplingContext;
import com.director.ui.actor.pose.ActorActionPropLinkage;
import com.director.ui.actor.pose.ActorAnimationTryOnSession;
import com.director.ui.actor.sound.ActorSoundPreviewPlayer;
import com.director.ui.actor.track.ActorTrackClipAuthoringService;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.Identifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-F.2 behavioral regression suite:
 * - F2-01: Non-destructive animation try-on vs formal apply, playback & export isolation, context cleanup.
 * - F2-02: Cached sound resource search (vanilla + resource packs, keywords, namespace, reload invalidation).
 * - F2-03: Non-stacking sound preview playback, volume/pitch fidelity, export & exit cleanup.
 * - F2-04: Read-only action + prop/grip linkage advisories without mutating user grip settings.
 */
class Phase28F2CreativeEfficiencyTest {

    private TimelineModel model;
    private TimelineCommandHistory history;
    private Actor actor;
    private TimelineTrack track;
    private ActorTrack payload;
    private EntitySpawnClip spawn;

    @BeforeEach
    void setUp() {
        ActorRegistryManager.getInstance().clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        ActorAnimationTryOnSession.getInstance().stop();
        ActorSoundPreviewPlayer.getInstance().stop();
        ActorRuntimeController.getInstance().setExportSessionActive(false, false);
        ActorEditorOverrides.install(new UiActorEditorOverrideProvider());

        model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(20f);
        model.setCurrentTime(2.0f);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);

        actor = new Actor("BuilderA", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(actor);

        track = new TimelineTrack("Actor: BuilderA", TrackType.ACTOR);
        payload = new ActorTrack("BuilderA");
        payload.setActorRef(new ActorRef(actor.getActorId()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);

        spawn = new EntitySpawnClip("Spawn1", 0f, 10f);
        payload.addClip(spawn);
        track.addClip(new EntityTimelineClip(spawn, payload.getColorRgba()));
    }

    @AfterEach
    void tearDown() {
        ActorRuntimeController.getInstance().setExportSessionActive(false, false);
        ActorAnimationTryOnSession.getInstance().stop();
        ActorSoundPreviewPlayer.getInstance().stop();
        TimelineCommandBridge.bind(null);
        AnimationAssetLibrary.getEditorInstance().clear();
        ActorRegistryManager.getInstance().clear();
    }

    // ==================== F2-01: Action Asset Try-On ====================

    @Test
    void actionTryOnProducesLiveRigPoseWithoutDirtyingModelOrCreatingClips() {
        var asset = new AnimationAsset("project:hammer_swing", "Hammer Swing",
                ArticulatedPlayerRig.DEFINITION, 1.2f, AnimationLoopMode.LOOP);
        AnimationAssetLibrary.getEditorInstance().register(asset);

        long revBefore = model.getEditRevision();
        int clipCountBefore = payload.getClips().size();
        int undoBefore = history.getUndoSize();

        AtomicLong clock = new AtomicLong(1_000_000_000L);
        var tryOn = ActorAnimationTryOnSession.withClock(clock::get);

        assertTrue(tryOn.start(model, actor.getActorId(), asset.id()));
        assertTrue(tryOn.isTrying(actor.getActorId(), asset.id()));

        // Preview draft reuses existing RigPose sampling
        var draft0 = tryOn.previewDraft(actor.getActorId());
        assertNotNull(draft0);
        assertEquals(asset.id(), draft0.animationId());
        assertNotNull(draft0.authoredPose());

        // Advance clock -> still valid, still zero model mutation / dirty / undo
        clock.addAndGet(500_000_000L);
        assertNotNull(tryOn.previewDraft(actor.getActorId()));
        assertEquals(revBefore, model.getEditRevision());
        assertEquals(clipCountBefore, payload.getClips().size());
        assertEquals(undoBefore, history.getUndoSize());
        assertNull(spawn.getPreset());

        // Formal playback terminates try-on and does NOT resurrect after stopping playback (F.2-R Task 04)
        model.setPlaying(true);
        assertNull(tryOn.previewDraft(actor.getActorId()));
        assertFalse(tryOn.isActive());
        model.setPlaying(false);
        assertNull(tryOn.previewDraft(actor.getActorId()));

        // Re-start for export & context tests
        assertTrue(tryOn.start(model, actor.getActorId(), asset.id()));
        // Video export terminates try-on
        ActorRuntimeController.getInstance().setExportSessionActive(true, false);
        assertNull(tryOn.previewDraft(actor.getActorId()));
        assertFalse(tryOn.isActive());
        ActorRuntimeController.getInstance().setExportSessionActive(false, false);
        assertNull(tryOn.previewDraft(actor.getActorId()));

        // Export sampling context terminates try-on
        assertTrue(tryOn.start(model, actor.getActorId(), asset.id()));
        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
            assertNull(tryOn.previewDraft(actor.getActorId()));
        }
        assertFalse(tryOn.isActive());

        // Switching actor or project clears try-on automatically
        assertTrue(tryOn.start(model, actor.getActorId(), asset.id()));
        var otherActor = new Actor("Other", ActorType.VILLAGER);
        ActorRegistryManager.getInstance().registerActor(otherActor);
        tryOn.onContextChanged(model, otherActor.getActorId());
        assertFalse(tryOn.isActive());
        assertNull(tryOn.previewDraft(actor.getActorId()));

        // Cross-humanoid try-on (ArticulatedPlayerRig asset on VILLAGER) promotes to VillagerRig cleanly
        assertTrue(tryOn.start(model, otherActor.getActorId(), asset.id()));
        var villagerDraft = tryOn.previewDraft(otherActor.getActorId());
        assertNotNull(villagerDraft);
        assertEquals(com.director.actor.rig.skeleton.VillagerRig.DEFINITION.id(), villagerDraft.rig().id());
        assertTrue(com.director.actor.rig.ActorRigCompatibility.accepts(otherActor, villagerDraft.rig().id()));
        tryOn.stop();
    }

    @Test
    void lifecycleExitExportAndProjectSwitchClearGlobalTransientPreviews() {
        var asset = new AnimationAsset("project:wave_test", "Wave Test",
                ArticulatedPlayerRig.DEFINITION, 1.0f, AnimationLoopMode.LOOP);
        AnimationAssetLibrary.getEditorInstance().register(asset);

        // 1. Exiting Director editor session clears active try-on
        assertTrue(ActorAnimationTryOnSession.getInstance().start(model, actor.getActorId(), asset.id()));
        ActorRuntimeController.getInstance().setEditorSessionActive(true);
        ActorRuntimeController.getInstance().setEditorSessionActive(false);
        assertFalse(ActorAnimationTryOnSession.getInstance().isActive());

        // 2. Starting export clears active try-on
        assertTrue(ActorAnimationTryOnSession.getInstance().start(model, actor.getActorId(), asset.id()));
        ActorRuntimeController.getInstance().setExportSessionActive(true, false);
        assertFalse(ActorAnimationTryOnSession.getInstance().isActive());
        ActorRuntimeController.getInstance().setExportSessionActive(false, false);

        // 3. Switching project (binding a different TimelineModel) clears active try-on
        assertTrue(ActorAnimationTryOnSession.getInstance().start(model, actor.getActorId(), asset.id()));
        var otherModel = new TimelineModel(new TimelineViewportState(), false);
        ActorRuntimeController.getInstance().bind(otherModel, ActorRegistryManager.getInstance());
        assertFalse(ActorAnimationTryOnSession.getInstance().isActive());
    }

    // ==================== F2-02: Cached Sound Resource Search ====================

    @Test
    void soundSearchIndexCachesCatalogSupportsKeywordsAndRefreshesOnReload() {
        AtomicReference<List<String>> source = new AtomicReference<>(List.of(
                "minecraft:block.stone.break",
                "minecraft:block.stone.step",
                "minecraft:block.anvil.land",
                "custompack:workshop.hammer"
        ));
        var index = SoundResourceSearchIndex.forCatalog(source::get);

        // First search builds cache once
        var stoneHits = index.search("stone break", 20);
        assertEquals(List.of("minecraft:block.stone.break"), stoneHits);
        assertEquals(1, index.rebuildCount());

        // Repeated searches do NOT rebuild catalog
        var nsHits = index.search("custompack:", 20);
        assertEquals(List.of("custompack:workshop.hammer"), nsHits);
        var exactHit = index.search("minecraft:block.anvil.land", 20);
        assertEquals(List.of("minecraft:block.anvil.land"), exactHit);
        assertEquals(1, index.rebuildCount());

        // Resource pack reload adds a new sound -> invalidate() refreshes catalog once
        source.set(List.of(
                "minecraft:block.stone.break",
                "custompack:workshop.hammer",
                "custompack:workshop.saw_loop"
        ));
        index.invalidate();
        var reloadedHits = index.search("saw", 20);
        assertEquals(List.of("custompack:workshop.saw_loop"), reloadedHits);
        assertEquals(2, index.rebuildCount());
    }

    // ==================== F2-03: Non-Stacking Sound Preview ====================

    @Test
    void soundPreviewDoesNotStackRespectsVolumePitchAndIsolatesFromTimelineAndExport() {
        List<String> played = new ArrayList<>();
        List<Object> stopped = new ArrayList<>();
        AtomicLong handleSeq = new AtomicLong(0);
        var player = ActorSoundPreviewPlayer.withBackend(new ActorSoundPreviewPlayer.Backend() {
            @Override
            public Object play(Identifier soundId, float volume, float pitch) {
                String handle = "h" + handleSeq.incrementAndGet();
                played.add(handle + ":" + soundId + ":" + volume + ":" + pitch);
                return handle;
            }

            @Override
            public void stop(Object handle) {
                stopped.add(handle);
            }
        });

        long revBefore = model.getEditRevision();
        float timeBefore = model.getCurrentTime();
        int clipsBefore = payload.getClips().size();
        int undoBefore = history.getUndoSize();

        // First preview plays h1
        assertTrue(player.preview("minecraft:block.stone.break", 1.2f, 0.9f));
        assertTrue(player.isPlayingPreview());
        assertEquals(1, played.size());
        assertTrue(played.get(0).contains("minecraft:block.stone.break:1.2:0.9"));
        assertTrue(stopped.isEmpty());

        // Second rapid preview MUST stop h1 before playing h2 (never stacks!)
        assertTrue(player.preview("minecraft:block.anvil.land", 0.6f, 1.4f));
        assertEquals(List.of("h1"), stopped);
        assertEquals(2, played.size());
        assertEquals("minecraft:block.anvil.land", player.activeSoundId());

        // Zero side effects on timeline, playhead, clips, or undo history
        assertEquals(revBefore, model.getEditRevision());
        assertEquals(timeBefore, model.getCurrentTime(), 1e-4f);
        assertEquals(clipsBefore, payload.getClips().size());
        assertEquals(undoBefore, history.getUndoSize());

        // Blocked during video export (and stops any active preview)
        ActorRuntimeController.getInstance().setExportSessionActive(true, false);
        assertFalse(player.preview("minecraft:block.bell.use", 1.0f, 1.0f));
        assertEquals(List.of("h1", "h2"), stopped);
        assertFalse(player.isPlayingPreview());
        ActorRuntimeController.getInstance().setExportSessionActive(false, false);

        // Blocked in EXPORT sampling context
        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
            assertFalse(player.preview("minecraft:block.bell.use", 1.0f, 1.0f));
        }

        // Invalid sound ID rejected cleanly
        assertFalse(player.preview("NOT A VALID SOUND", 1.0f, 1.0f));
    }

    // ==================== F2-04: Action + Prop/Grip Linkage ====================

    @Test
    void actionPropLinkageReportsAdvisoriesWithoutMutatingUserGripParams() {
        // 1. Single-hand prop + two-hand oriented action -> advises switching to BOTH_HANDS
        model.setCurrentTime(1.0f);
        var propWrapper = ActorTrackClipAuthoringService.getInstance()
                .createPropEvent(model, track, EntityActionClip.ActionType.ATTACH_PROP);
        assertNotNull(propWrapper);
        var propClip = (EntityActionClip) propWrapper.getEntityClip();
        propClip.setParam("slot", ActorPropSlot.MAIN_HAND.name());
        propClip.setParam("propId", "iron_pickaxe");

        long revBefore = model.getEditRevision();
        var r1 = ActorActionPropLinkage.inspect(payload, 2.0f, true,
                ActorActionPropLinkage.isTwoHandOrientedAnimation("project:mine_pickaxe"));
        assertTrue(r1.hasHeldProps());
        assertSame(propClip, r1.primaryPropClip());
        assertTrue(r1.advisories().contains(
                ActorActionPropLinkage.AdvisoryKind.SINGLE_HAND_PROP_WITH_TWO_HAND_ACTION));
        assertEquals(ActorPropSlot.MAIN_HAND.name(), propClip.getParam("slot"),
                "Linkage inspection must never overwrite user slot");
        assertEquals(revBefore, model.getEditRevision());

        // 2. BOTH_HANDS with grip disabled -> advises enabling grip IK
        propClip.setParam("slot", ActorPropSlot.BOTH_HANDS.name());
        propClip.setParam("gripEnabled", false);
        propClip.setParam("gripWeight", 0.75f);
        var r2 = ActorActionPropLinkage.inspect(payload, 2.0f, true, true);
        assertTrue(r2.advisories().contains(ActorActionPropLinkage.AdvisoryKind.BOTH_HANDS_GRIP_DISABLED));
        assertEquals(Boolean.FALSE, propClip.getParam("gripEnabled"));
        assertEquals(0.75f, ((Number) propClip.getParam("gripWeight")).floatValue(), 1e-4f);

        // 3. BOTH_HANDS with grip enabled + active action -> informational blend notice, params preserved
        propClip.setParam("gripEnabled", true);
        var r3 = ActorActionPropLinkage.inspect(payload, 2.0f, true, true);
        assertTrue(r3.advisories().contains(ActorActionPropLinkage.AdvisoryKind.BOTH_HANDS_GRIP_ACTIVE_WITH_ACTION));
        assertFalse(r3.advisories().contains(ActorActionPropLinkage.AdvisoryKind.BOTH_HANDS_GRIP_DISABLED));
        assertEquals(0.75f, ((Number) propClip.getParam("gripWeight")).floatValue(), 1e-4f);
    }

    @Test
    void deletingSpawnCascadesOwnedPropEventsWithAtomicUndoAndKeepsOtherSpawnsAndSounds() {
        // Add a second Spawn [12, 18]
        var spawn2 = new EntitySpawnClip("Spawn2", 12f, 18f);
        payload.addClip(spawn2);
        var spawn2Wrapper = new EntityTimelineClip(spawn2, payload.getColorRgba());
        track.addClip(spawn2Wrapper);

        // Prop1 on Spawn1, Sound1 on Spawn1, Prop2 on Spawn2
        model.setCurrentTime(2.0f);
        var prop1Wrapper = ActorTrackClipAuthoringService.getInstance()
                .createPropEvent(model, track, EntityActionClip.ActionType.ATTACH_PROP);
        var sound1Wrapper = ActorTrackClipAuthoringService.getInstance()
                .createSoundEvent(model, track, "minecraft:block.stone.break", 0.8f, 1.0f);
        model.setCurrentTime(14.0f);
        var prop2Wrapper = ActorTrackClipAuthoringService.getInstance()
                .createPropEvent(model, track, EntityActionClip.ActionType.ATTACH_PROP);
        assertNotNull(prop1Wrapper);
        assertNotNull(sound1Wrapper);
        assertNotNull(prop2Wrapper);

        // Delete Spawn1 via DeleteClipCommand
        var spawn1Wrapper = spawn.getTimelineClip();
        history.executeCommand(new com.director.ui.timeline.commands.DeleteClipCommand(
                model, spawn1Wrapper, track.getClips()));

        // Spawn1 and its prop1 are deleted; prop2 (on Spawn2) and sound1 are preserved
        assertFalse(payload.getClips().contains(spawn));
        assertFalse(payload.getClips().contains(prop1Wrapper.getEntityClip()));
        assertFalse(track.getClips().contains(prop1Wrapper));
        assertTrue(payload.getClips().contains(prop2Wrapper.getEntityClip()));
        assertTrue(track.getClips().contains(prop2Wrapper));
        assertTrue(payload.getClips().contains(sound1Wrapper.getEntityClip()));

        // Undo restores both Spawn1 and prop1 atomically
        history.undo();
        assertTrue(payload.getClips().contains(spawn));
        assertTrue(payload.getClips().contains(prop1Wrapper.getEntityClip()));
        assertTrue(track.getClips().contains(prop1Wrapper));

        // Redo removes both again
        history.redo();
        assertFalse(payload.getClips().contains(spawn));
        assertFalse(payload.getClips().contains(prop1Wrapper.getEntityClip()));
        assertFalse(track.getClips().contains(prop1Wrapper));
    }
}
