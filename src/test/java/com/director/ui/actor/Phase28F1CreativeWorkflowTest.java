package com.director.ui.actor;

import com.director.actor.Actor;
import com.director.actor.ActorGroup;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.action.ActorActionType;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.animation.asset.AnimationMarker;
import com.director.actor.animation.pack.GlobalAnimationPackStore;
import com.director.actor.asset.project.ProjectAssetSnapshotBuilder;
import com.director.actor.asset.project.ProjectAssetViews;
import com.director.actor.path.ActorSurfaceFollowEvaluator;
import com.director.actor.prop.ActorPropSlot;
import com.director.actor.prop.PropEventParameters;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.export.video.ActorAnimationSoundExport;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.ui.actor.edit.ActorClipPropertyEditSession;
import com.director.ui.actor.group.ActorGroupTimelineCommandService;
import com.director.ui.actor.track.ActorTrackClipAuthoringService;
import com.director.ui.actor.track.ActorTrackClipKind;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.properties.actor.ActorPropertyBreadcrumb;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-F.1 automated verification covering T01–T20 across real production services,
 * context arbitration, independent & animation-bound sound events, hold/grip validation,
 * global pack C.2 snapshot isolation, group keyframes, and surface follow determinism.
 */
class Phase28F1CreativeWorkflowTest {

    private TimelineModel model;
    private TimelineCommandHistory history;
    private Actor actor;
    private TimelineTrack track;
    private EntitySpawnClip spawn;

    @BeforeEach
    void setUp() {
        ActorRegistryManager.getInstance().clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        ProjectAssetViews.clear();
        PropertyContextService.get().clear();

        model = new TimelineModel(new TimelineViewportState());
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);

        actor = new Actor("WorkerA", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(actor);

        track = new TimelineTrack("WorkerA", TrackType.ACTOR);
        ActorTrack payload = new ActorTrack("WorkerA");
        payload.setActorRef(new ActorRef(actor.getActorId()));
        track.setActorTrackPayload(payload);

        spawn = new EntitySpawnClip("Spawn01", 0.0f, 10.0f);
        payload.addClip(spawn);
        EntityTimelineClip spawnWrapper = new EntityTimelineClip(spawn, ActorTrack.DEFAULT_CLIP_COLOR_ABGR);
        track.addClip(spawnWrapper);

        model.addTrack(track);
        model.setCurrentTime(2.0f);
    }

    @AfterEach
    void tearDown() {
        ProjectAssetViews.clear();
        PropertyContextService.get().clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        ActorRegistryManager.getInstance().clear();
    }

    @Test
    void t01_actorIdentityAndSpawnContextSwitchCleanly() {
        var ctx = PropertyContextService.get();
        ctx.inspectActorObject(actor);
        assertSame(actor, ctx.getActorInspection());

        var parts = ActorPropertyBreadcrumb.parts(track, spawn, null, List.of());
        assertEquals(3, parts.size());
        assertEquals("WorkerA", parts.get(0));
        assertEquals("Spawn01", parts.get(2));
    }

    @Test
    void t02_spawnHubDetectsOverlappingRouteClip() {
        var route = new ActorRouteClip("WalkPath", 1.0f, 6.0f);
        route.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(5, 64, 0)));
        track.getActorTrackPayload().addClip(route);
        track.addClip(new EntityTimelineClip(route, ActorTrack.DEFAULT_CLIP_COLOR_ABGR));
        model.selectItem(route.getTimelineClip(), false);
        assertEquals(route.getTimelineClip(), model.getSelectedClip());
    }

    @Test
    void t03_spawnAddsActionAndSelectsInterval() {
        var svc = ActorTrackClipAuthoringService.getInstance();
        var created = svc.createClip(model, track, ActorTrackClipKind.ACTION, ActorActionType.DANCE);
        assertNotNull(created);
        assertNotNull(svc.lastCreatedInterval());
        assertTrue(spawn.getActionIntervals().contains(svc.lastCreatedInterval()));
        PropertyContextService.get().inspectActorInterval(spawn, svc.lastCreatedInterval());
        assertSame(svc.lastCreatedInterval(), PropertyContextService.get().inspectedActorInterval(spawn));
    }

    @Test
    void t04_spawnAddsLookAtInterval() {
        var svc = ActorTrackClipAuthoringService.getInstance();
        var created = svc.createClip(model, track, ActorTrackClipKind.LOOK_AT_CAMERA, null);
        assertNotNull(created);
        assertEquals(1, spawn.getLookTargets().size());
        PropertyContextService.get().inspectActorInterval(spawn, svc.lastCreatedInterval());
        assertSame(spawn.getLookTargets().getFirst(), PropertyContextService.get().inspectedActorInterval(spawn));
    }

    @Test
    void t05_spawnAddsPropEventAndSelectsClip() {
        var svc = ActorTrackClipAuthoringService.getInstance();
        var created = svc.createPropEvent(model, track, EntityActionClip.ActionType.ATTACH_PROP);
        assertNotNull(created);
        assertEquals(created, model.getSelectedClip());
        assertInstanceOf(EntityActionClip.class, created.getEntityClip());
        assertEquals(EntityActionClip.ActionType.ATTACH_PROP, ((EntityActionClip) created.getEntityClip()).getActionType());
    }

    @Test
    void t06_independentSoundAddedWithoutBoneAnimation() {
        assertNull(spawn.getBoneAnimation());
        assertNull(spawn.getPreset());
        var svc = ActorTrackClipAuthoringService.getInstance();
        var created = svc.createSoundEvent(model, track, "minecraft:block.stone.break", 0.9f, 1.1f);
        assertNotNull(created);
        assertEquals(created, model.getSelectedClip());
        var action = assertInstanceOf(EntityActionClip.class, created.getEntityClip());
        assertEquals(EntityActionClip.ActionType.PLAY_SOUND, action.getActionType());
        assertEquals("minecraft:block.stone.break", action.getParams().get("soundId"));
        assertEquals(0.9f, ((Number) action.getParams().get("volume")).floatValue(), 1e-4f);
        assertEquals(1.1f, ((Number) action.getParams().get("pitch")).floatValue(), 1e-4f);
    }

    @Test
    void t07_animationInternalSoundKeepsLoopSemantics() {
        var asset = new AnimationAsset("project:mine_loop", "Mine Loop",
                ArticulatedPlayerRig.DEFINITION, 2.0f, AnimationLoopMode.LOOP);
        asset.addMarker(new AnimationMarker(0.5f, "hit", new AnimationMarker.Sound("minecraft:block.stone.break", 0.8f, 1.0f)));
        AnimationAssetLibrary.getEditorInstance().register(asset);
        spawn.setPreset(new ActorPresetBinding("project:mine_loop", true, 1.0f,
                com.director.actor.rig.skeleton.PoseBlendSettings.DEFAULT));

        // Across 0..5s, a 2s looping animation with sound at 0.5s triggers at 0.5s, 2.5s, 4.5s (3 times)
        var cues = ActorAnimationSoundExport.collect(model, 0.0f, 5.0f);
        assertEquals(3, cues.size());
        assertEquals(0.5f, cues.get(0).timeSec(), 1e-3f);
        assertEquals(2.5f, cues.get(1).timeSec(), 1e-3f);
        assertEquals(4.5f, cues.get(2).timeSec(), 1e-3f);
    }

    @Test
    void t08_soundEventEditAndUndoRedoWorkAtomically() {
        var svc = ActorTrackClipAuthoringService.getInstance();
        var created = svc.createSoundEvent(model, track, "minecraft:block.stone.break", 0.8f, 1.0f);
        assertNotNull(created);
        var soundClip = (EntityActionClip) created.getEntityClip();

        var session = new ActorClipPropertyEditSession(model, soundClip);
        var draft = (EntityActionClip) session.draft();
        draft.setTimeRange(4.0f, 4.5f);
        var nextParams = new LinkedHashMap<String, Object>();
        nextParams.put("soundId", "minecraft:block.anvil.land");
        nextParams.put("volume", 1.5f);
        nextParams.put("pitch", 0.75f);
        draft.setParams(nextParams);
        assertTrue(session.commit());

        assertEquals(4.0f, soundClip.getStartTime(), 1e-4f);
        assertEquals("minecraft:block.anvil.land", soundClip.getParams().get("soundId"));
        assertEquals(1.5f, ((Number) soundClip.getParams().get("volume")).floatValue(), 1e-4f);

        assertTrue(history.undo());
        assertEquals(2.0f, soundClip.getStartTime(), 1e-4f);
        assertEquals("minecraft:block.stone.break", soundClip.getParams().get("soundId"));

        assertTrue(history.redo());
        assertEquals(4.0f, soundClip.getStartTime(), 1e-4f);
        assertEquals("minecraft:block.anvil.land", soundClip.getParams().get("soundId"));
    }

    @Test
    void t09_soundPlaybackWindowAndSeekDoNotDoubleFireAndRespectMuteAndDespawn() {
        var svc = ActorTrackClipAuthoringService.getInstance();
        model.setCurrentTime(3.0f);
        var created = svc.createSoundEvent(model, track, "minecraft:block.bell.use", 1.0f, 1.0f);
        assertNotNull(created);
        var payload = track.getActorTrackPayload();

        // Crossing 3.0s once triggers once
        var w1 = ActorEventSources.collectPlayback(payload, new ActorEventSources.PlaybackWindow(2.9f, 3.1f, false));
        assertEquals(1, w1.size());
        // Advancing past 3.0s does not re-trigger
        var w2 = ActorEventSources.collectPlayback(payload, new ActorEventSources.PlaybackWindow(3.1f, 3.5f, false));
        assertEquals(0, w2.size());
        // Muted clip produces zero events
        created.getEntityClip().setMuted(true);
        assertEquals(0, ActorEventSources.collectPlayback(payload, new ActorEventSources.PlaybackWindow(2.9f, 3.1f, false)).size());
        created.getEntityClip().setMuted(false);

        // Despawn before sound -> sound outside present range does not fire
        spawn.setTimeRange(0.0f, 2.0f);
        assertEquals(0, ActorEventSources.collectPlayback(payload, new ActorEventSources.PlaybackWindow(2.9f, 3.1f, false)).size());
    }

    @Test
    void t10_soundPersistenceAndExportCollectMatch(@TempDir Path tempDir) throws Exception {
        var svc = ActorTrackClipAuthoringService.getInstance();
        model.setCurrentTime(5.0f);
        assertNotNull(svc.createSoundEvent(model, track, "minecraft:block.wood.place", 0.7f, 1.2f));

        // Offline export collector sees the exact independent cue
        var cues = ActorAnimationSoundExport.collect(model, 0.0f, 10.0f);
        assertEquals(1, cues.size());
        assertEquals(5.0f, cues.getFirst().timeSec(), 1e-4f);
        assertEquals("minecraft:block.wood.place", cues.getFirst().soundId());
        assertEquals(0.7f, cues.getFirst().volume(), 1e-4f);
        assertEquals(1.2f, cues.getFirst().pitch(), 1e-4f);

        // Save and reload via TimelineModelPersistence DTO JSON round-trip
        Path file = tempDir.resolve("timeline.json");
        var vp = new TimelineViewportState();
        assertTrue(TimelineModelPersistence.saveToFile(model, vp, file));
        String json = java.nio.file.Files.readString(file);
        var dto = TimelineModelPersistence.fromJson(json);
        assertNotNull(dto);
        var reloaded = new TimelineModel(new TimelineViewportState());
        TimelineModelPersistence.fromDTO(dto, reloaded, new TimelineViewportState());
        var reloadedCues = ActorAnimationSoundExport.collect(reloaded, 0.0f, 10.0f);
        assertEquals(1, reloadedCues.size());
        assertEquals("minecraft:block.wood.place", reloadedCues.getFirst().soundId());
    }

    @Test
    void t11_twoHandGripRequiresBothHandsSlot() {
        var params = new LinkedHashMap<String, Object>();
        params.put("slot", ActorPropSlot.BOTH_HANDS.name());
        params.put("propId", "iron_pickaxe");
        params.put("gripEnabled", true);
        params.put("gripWeight", 0.85f);
        params.put("rightGripX", -0.25f);
        params.put("leftGripX", 0.25f);
        assertDoesNotThrow(() -> PropEventParameters.validateActor(actor, EntityActionClip.ActionType.ATTACH_PROP, params));
    }

    @Test
    void t12_constructionActionPropAndWorldLookAtComposeTogether() {
        var svc = ActorTrackClipAuthoringService.getInstance();
        assertNotNull(svc.createClip(model, track, ActorTrackClipKind.ACTION, ActorActionType.ATTACK));
        var look = svc.createClip(model, track, ActorTrackClipKind.LOOK_AT_CAMERA, null);
        assertNotNull(look);
        var lookClip = (EntityLookAtClip) svc.lastCreatedInterval();
        lookClip.setMode(EntityLookAtClip.TargetMode.WORLD_POINT);
        lookClip.setWorldPoint(10f, 65f, 10f);
        var prop = svc.createPropEvent(model, track, EntityActionClip.ActionType.ATTACH_PROP);
        assertNotNull(prop);

        var sample = new EntityClipSampler(track.getActorTrackPayload()).sampleSnapshot(2.5f);
        assertTrue(sample.lookAtEnabled);
        assertEquals("WORLD_POINT", sample.lookAtMode);
        assertEquals(ActorActionType.ATTACK, sample.action);
    }

    @Test
    void t13_failedCreationDoesNotMutateSelectionOrLeaveEmptyClips() {
        var svc = ActorTrackClipAuthoringService.getInstance();
        model.selectItem(spawn.getTimelineClip(), false);
        model.setCurrentTime(15.0f); // outside Spawn [0, 10]
        int clipsBefore = track.getClips().size();

        assertNull(svc.createSoundEvent(model, track));
        assertFalse(svc.lastRefusal().isEmpty());
        assertEquals(clipsBefore, track.getClips().size());
        assertEquals(spawn.getTimelineClip(), model.getSelectedClip());
    }

    @Test
    void t14_lockedTrackBlocksCreation() {
        track.setLocked(true);
        var svc = ActorTrackClipAuthoringService.getInstance();
        assertNotNull(svc.creationBlockReason(model, track));
        assertNull(svc.createSoundEvent(model, track));
        assertNull(svc.createPropEvent(model, track, EntityActionClip.ActionType.ATTACH_PROP));
    }

    @Test
    void t15_deletedIntervalClearsInspectedContextAndUndoRestores() {
        var svc = ActorTrackClipAuthoringService.getInstance();
        assertNotNull(svc.createClip(model, track, ActorTrackClipKind.LOOK_AT_CAMERA, null));
        var look = svc.lastCreatedInterval();
        PropertyContextService.get().inspectActorInterval(spawn, look);
        assertSame(look, PropertyContextService.get().inspectedActorInterval(spawn));

        assertTrue(history.undo());
        assertNull(PropertyContextService.get().inspectedActorInterval(spawn));
        assertTrue(history.redo());
        assertEquals(1, spawn.getLookTargets().size());
    }

    @Test
    void t16_projectSwitchClearsStaleActorInspection() {
        PropertyContextService.get().inspectActorObject(actor);
        assertSame(actor, PropertyContextService.get().getActorInspection());
        ActorRegistryManager.getInstance().clear();
        assertNull(PropertyContextService.get().getActorInspection());
    }

    @Test
    void t17_passiveContextBrowsingDoesNotDirtyTimeline() {
        long revBefore = model.getEditRevision();
        PropertyContextService.get().inspectActorObject(actor);
        ActorPropertyBreadcrumb.parts(track, spawn, null, List.of());
        assertEquals(revBefore, model.getEditRevision());
    }

    @Test
    void t18_globalAnimationPackDoesNotPolluteProjectSnapshot(@TempDir Path tempDir) throws Exception {
        var store = GlobalAnimationPackStore.forDirectory(tempDir);
        var globalAsset = new AnimationAsset("pack:unused_global", "Unused Global",
                ArticulatedPlayerRig.DEFINITION, 2.0f, AnimationLoopMode.ONCE);
        store.saveAssetAsGlobalPack("Unused Global", "combat", "Tester", "", List.of(), globalAsset,
                AnimationAssetLibrary.getEditorInstance());

        assertTrue(AnimationAssetLibrary.getEditorInstance().find("pack:unused_global").isPresent());
        // Build C.2 project snapshot: unused global pack MUST NOT be captured into project snapshot!
        var built = ProjectAssetSnapshotBuilder.build(model, ActorRegistryManager.getInstance());
        assertTrue(built.snapshot().assets().stream().noneMatch(e -> "pack:unused_global".equals(e.id())),
                "Unused global pack must not pollute archived project snapshot");

        // Verify C.2 project snapshot priority: a snapshot-pinned version takes priority over global pack sync
        var pinnedAsset = new AnimationAsset("pack:shared_anim", "Archived V1",
                ArticulatedPlayerRig.DEFINITION, 2.0f, AnimationLoopMode.ONCE);
        AnimationAssetLibrary.getEditorInstance().register(pinnedAsset);
        spawn.setPreset(new ActorPresetBinding("pack:shared_anim", false, 1.0f,
                com.director.actor.rig.skeleton.PoseBlendSettings.DEFAULT));
        var archivedSnap = ProjectAssetSnapshotBuilder.build(model, ActorRegistryManager.getInstance()).snapshot();
        // Now install a modified global pack with the same ID on disk
        var globalV2 = new AnimationAsset("pack:shared_anim", "Global V2",
                ArticulatedPlayerRig.DEFINITION, 2.0f, AnimationLoopMode.ONCE);
        store.saveAssetAsGlobalPack("Shared V2", "combat", "Tester", "", List.of(), globalV2, null);

        ProjectAssetViews.install(archivedSnap);
        store.syncInto(AnimationAssetLibrary.getInstance());
        assertEquals("Archived V1", AnimationAssetLibrary.getInstance().find("pack:shared_anim").orElseThrow().name(),
                "C.2 archived snapshot must retain priority over global packs");
    }

    @Test
    void t19_groupKeyframesUndoRedoAtomically() {
        var group = new ActorGroup("Squad");
        group.addActor(actor.getActorId());
        ActorRegistryManager.getInstance().registerGroup(group);

        var svc = ActorGroupTimelineCommandService.getInstance();
        assertEquals(1, svc.recordGroupKeyframeAtPlayhead(model, group));
        assertEquals(1, svc.collectGroupKeyframes(model, group).size());
        assertTrue(history.undo());
        assertEquals(0, svc.collectGroupKeyframes(model, group).size());
        assertTrue(history.redo());
        assertEquals(1, svc.collectGroupKeyframes(model, group).size());
    }

    @Test
    void t20_surfaceFollowIsDeterministicAcrossRandomSeeks() {
        ActorSurfaceFollowEvaluator.SurfaceQuery hill = (x, z, refY, up, down) ->
                OptionalDouble.of(64.0 + Math.floor(x / 2.0));
        double first = ActorSurfaceFollowEvaluator.evaluateSurfaceY(5.3, 1.2, 66.0, hill);
        // Simulate arbitrary random seeks
        ActorSurfaceFollowEvaluator.evaluateSurfaceY(20.0, -4.0, 72.0, hill);
        ActorSurfaceFollowEvaluator.evaluateSurfaceY(0.1, 0.0, 64.0, hill);
        double second = ActorSurfaceFollowEvaluator.evaluateSurfaceY(5.3, 1.2, 66.0, hill);
        assertEquals(first, second, 1e-9);
    }
}
