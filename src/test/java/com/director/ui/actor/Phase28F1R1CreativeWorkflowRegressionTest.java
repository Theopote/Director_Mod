package com.director.ui.actor;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.animation.pack.AnimationPackIO;
import com.director.actor.animation.pack.GlobalAnimationPackStore;
import com.director.actor.asset.project.ProjectAssetSnapshotBuilder;
import com.director.actor.asset.project.ProjectAssetViews;
import com.director.actor.prop.SoundResourceDiagnostics;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.AnimationEvent;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.model.entity.EntityAnimationClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.entity.EntityTimelineClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.timeline.playback.entity.EntityActionEvent;
import com.director.ui.actor.edit.ActorClipPropertyEditSession;
import com.director.ui.actor.track.ActorEventTimeBounds;
import com.director.ui.actor.track.ActorTrackClipAuthoringService;
import com.director.ui.properties.adapters.EntityActionClipPropertyAdapter;
import com.director.ui.timeline.commands.MoveClipCommand;
import com.director.ui.timeline.commands.ResizeClipCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-F.1-R1 behavioral regression suite:
 * F1-R01 unified sound-event Spawn bounds (authoring, edit session, MoveClipCommand, ResizeClipCommand, multi-Spawn),
 * F1-R02 sound ID input sync (Undo/Redo, preset, typing protection, invalid recovery, empty protection),
 * F1-R03 prop vs sound category isolation,
 * F1-R04 non-destructive sound resource diagnostics,
 * F1-R05 global pack snapshot isolation (active/inactive ProjectAssetViews, read-only export snapshot, same-ID priority).
 */
class Phase28F1R1CreativeWorkflowRegressionTest {

    private TimelineModel model;
    private TimelineCommandHistory history;
    private TimelineTrack track;
    private ActorTrack payload;
    private EntitySpawnClip spawn1;
    private Actor actor;

    @BeforeEach
    void setUp() {
        ProjectAssetViews.clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        ActorRegistryManager.getInstance().clear();

        model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(30f);
        model.setCurrentTime(2.0f);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);

        actor = new Actor("WorkerA", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(actor);
        track = new TimelineTrack("Actor: WorkerA", TrackType.ACTOR);
        payload = new ActorTrack("WorkerA");
        payload.setActorRef(new ActorRef(actor.getActorId()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);

        spawn1 = new EntitySpawnClip("Spawn1", 0f, 5f);
        payload.addClip(spawn1);
        track.addClip(new EntityTimelineClip(spawn1, payload.getColorRgba()));
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        ProjectAssetViews.clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        ActorRegistryManager.getInstance().clear();
    }

    private EntityTimelineClip createSoundAt(float time, String soundId) {
        model.setCurrentTime(time);
        var wrapper = ActorTrackClipAuthoringService.getInstance()
                .createSoundEvent(model, track, soundId, 0.8f, 1.0f);
        assertNotNull(wrapper, "Sound event creation should succeed inside Spawn");
        return wrapper;
    }

    // ==================== F1-R01: Unified sound event time bounds ====================

    @Test
    void editSessionRejectsMovingSoundOutsideSpawnAndPreservesState() {
        var wrapper = createSoundAt(2.0f, "minecraft:block.stone.break");
        var sound = (EntityActionClip) wrapper.getEntityClip();
        int undoBefore = history.getUndoSize();

        var session = new ActorClipPropertyEditSession(model, sound);
        ((EntityActionClip) session.draft()).setTimeRange(7.5f, 8.0f);

        assertThrows(IllegalArgumentException.class, session::publishLive);
        assertThrows(IllegalArgumentException.class, session::commit);
        assertEquals(2.0f, sound.getStartTime(), 1e-4f);
        assertEquals(undoBefore, history.getUndoSize());
    }

    @Test
    void moveAndResizeCommandsRejectMovingSoundOutsideSpawnAndAllowInsideSpawn() {
        var wrapper = createSoundAt(2.0f, "minecraft:block.stone.break");
        var sound = (EntityActionClip) wrapper.getEntityClip();

        int undoBefore = history.getUndoSize();
        // Invalid Move outside Spawn -> REJECTED, clip unchanged, undo stack unchanged
        var badMove = new MoveClipCommand(model, wrapper, track, track,
                sound.getStartTime(), sound.getEndTime(), 8.0f, 8.5f);
        assertEquals(TimelineCommand.Result.REJECTED, badMove.executeResult());
        assertEquals(2.0f, sound.getStartTime(), 1e-4f);
        assertEquals(undoBefore, history.getUndoSize());

        // Invalid Resize left edge outside Spawn -> REJECTED, clip unchanged
        var badResize = new ResizeClipCommand(model, wrapper,
                sound.getStartTime(), sound.getEndTime(), 6.0f, 6.5f);
        assertEquals(TimelineCommand.Result.REJECTED, badResize.executeResult());
        assertEquals(2.0f, sound.getStartTime(), 1e-4f);
        assertEquals(undoBefore, history.getUndoSize());

        // Valid Move inside Spawn -> APPLIED + Undo/Redo restores cleanly
        var goodMove = new MoveClipCommand(model, wrapper, track, track,
                sound.getStartTime(), sound.getEndTime(), 3.5f, 4.0f);
        history.executeCommand(goodMove);
        assertEquals(undoBefore + 1, history.getUndoSize());
        assertEquals(3.5f, sound.getStartTime(), 1e-4f);

        history.undo();
        assertEquals(2.0f, sound.getStartTime(), 1e-4f);
        history.redo();
        assertEquals(3.5f, sound.getStartTime(), 1e-4f);
    }

    @Test
    void multiSpawnAllowsMovingSoundToSecondSpawnAndRejectsDeadGap() {
        var spawn2 = new EntitySpawnClip("Spawn2", 10f, 15f);
        payload.addClip(spawn2);
        track.addClip(new EntityTimelineClip(spawn2, payload.getColorRgba()));

        var wrapper = createSoundAt(2.0f, "minecraft:block.anvil.land");
        var sound = (EntityActionClip) wrapper.getEntityClip();

        // Moving to gap [6.5, 7.0] is rejected by both edit session and MoveClipCommand
        var gapSession = new ActorClipPropertyEditSession(model, sound);
        ((EntityActionClip) gapSession.draft()).setTimeRange(6.5f, 7.0f);
        assertThrows(IllegalArgumentException.class, gapSession::commit);
        assertEquals(2.0f, sound.getStartTime(), 1e-4f);

        // Moving into Spawn2 [12.0, 12.5] succeeds via edit session AND Undo/Redo restores to Spawn1
        var moveSession = new ActorClipPropertyEditSession(model, sound);
        ((EntityActionClip) moveSession.draft()).setTimeRange(12.0f, 12.5f);
        assertTrue(moveSession.commit());
        assertEquals(12.0f, sound.getStartTime(), 1e-4f);

        // Drag clamp helper snaps a gap candidate near Spawn2 into Spawn2 instead of locking to Spawn1
        float clampedNearSpawn2 = ActorEventTimeBounds.clampTriggerTimeToNearestSpawn(payload, 9.2f);
        assertEquals(10.0f, clampedNearSpawn2, 1e-4f);

        history.undo();
        assertEquals(2.0f, sound.getStartTime(), 1e-4f);
        history.redo();
        assertEquals(12.0f, sound.getStartTime(), 1e-4f);
    }

    @Test
    void shorteningSpawnDoesNotSilentlyDeleteSoundAndAllowsRealignment() {
        var wrapper = createSoundAt(4.0f, "minecraft:block.wood.place");
        var sound = (EntityActionClip) wrapper.getEntityClip();

        // User shortens Spawn1 from [0, 5] to [0, 3]: sound at 4.0s must NOT be deleted
        spawn1.setTimeRange(0f, 3f);
        assertTrue(payload.getClips().contains(sound));
        assertFalse(ActorEventTimeBounds.isValidSoundTriggerTime(payload, sound.getStartTime()));
        assertTrue(ActorEventSources.collect(payload, 0f, 10f,
                t -> t == EntityActionClip.ActionType.PLAY_SOUND, true).isEmpty());

        // Snapping back into the shortened Spawn succeeds and restores playback
        float snapped = ActorEventTimeBounds.clampTriggerTimeToNearestSpawn(payload, sound.getStartTime());
        assertTrue(ActorEventTimeBounds.isValidSoundTriggerTime(payload, snapped));
        var fixSession = new ActorClipPropertyEditSession(model, sound);
        ((EntityActionClip) fixSession.draft()).setTimeRange(snapped, snapped + 0.5f);
        assertTrue(fixSession.commit());
        assertEquals(1, ActorEventSources.collect(payload, 0f, 10f,
                t -> t == EntityActionClip.ActionType.PLAY_SOUND, true).size());
    }

    // ==================== F1-R02 & F1-R04: Sound ID sync & diagnostics ====================

    @Test
    void soundIdFieldSyncHandlesUndoRedoPresetTypingFailureAndRevert() {
        var wrapper = createSoundAt(1.5f, "minecraft:block.stone.break");
        var sound = (EntityActionClip) wrapper.getEntityClip();
        var sync = new EntityActionClipPropertyAdapter.SoundIdFieldSync();
        sync.reset((String) sound.getParam("soundId"));
        assertEquals("minecraft:block.stone.break", sync.text());

        // 1. User types while active -> syncFromModel must NOT overwrite active input
        sync.onUserInput("minecraft:block.anv");
        sync.syncFromModel((String) sound.getParam("soundId"), true);
        assertEquals("minecraft:block.anv", sync.text());

        // 2. Empty input rejected -> dirtyFromInvalid = true, explicit revert restores model value
        assertNull(sync.commitText("   ", (String) sound.getParam("soundId"), id -> true));
        assertTrue(sync.isDirtyFromInvalid());
        assertFalse(sync.validationError().isEmpty());
        sync.revertToModel((String) sound.getParam("soundId"));
        assertFalse(sync.isDirtyFromInvalid());
        assertEquals("minecraft:block.stone.break", sync.text());

        // 3. Invalid format rejected -> does not mutate model
        assertNull(sync.commitText("BAD ID WITH SPACES!", (String) sound.getParam("soundId"), id -> true));
        assertTrue(sync.isDirtyFromInvalid());

        // 4. Preset selected -> syncs buffer and commits via session
        sync.onPresetSelected("minecraft:block.anvil.land");
        assertEquals("minecraft:block.anvil.land", sync.text());
        var edit = new ActorClipPropertyEditSession(model, sound);
        ((EntityActionClip) edit.draft()).setParam("soundId", "minecraft:block.anvil.land");
        assertTrue(edit.commit());
        assertEquals("minecraft:block.anvil.land", sound.getParam("soundId"));

        // 5. Undo -> syncFromModel updates buffer back to stone.break!
        history.undo();
        assertEquals("minecraft:block.stone.break", sound.getParam("soundId"));
        sync.syncFromModel((String) sound.getParam("soundId"), false);
        assertEquals("minecraft:block.stone.break", sync.text());

        // 6. Redo -> syncFromModel updates buffer forward to anvil.land!
        history.redo();
        assertEquals("minecraft:block.anvil.land", sound.getParam("soundId"));
        sync.syncFromModel((String) sound.getParam("soundId"), false);
        assertEquals("minecraft:block.anvil.land", sync.text());
    }

    @Test
    void soundResourceDiagnosticsDistinguishesAllFourStatesAndPreservesMissingResourceId() {
        var empty = SoundResourceDiagnostics.diagnose("   ", id -> true);
        assertEquals(SoundResourceDiagnostics.Status.EMPTY, empty.status());
        assertFalse(empty.isSyntaxValid());

        var invalid = SoundResourceDiagnostics.diagnose("NOT VALID!", id -> true);
        assertEquals(SoundResourceDiagnostics.Status.INVALID_FORMAT, invalid.status());
        assertFalse(invalid.isSyntaxValid());

        var missing = SoundResourceDiagnostics.diagnose("custompack:construction.hammer", id -> false);
        assertEquals(SoundResourceDiagnostics.Status.MISSING_RESOURCE, missing.status());
        assertTrue(missing.isSyntaxValid());
        assertEquals("custompack:construction.hammer", missing.normalizedId());

        var valid = SoundResourceDiagnostics.diagnose("minecraft:block.stone.break",
                id -> id.toString().equals("minecraft:block.stone.break"));
        assertEquals(SoundResourceDiagnostics.Status.VALID, valid.status());
        assertTrue(valid.isSyntaxValid());

        // Missing resource pack sound can still be authored, committed, and saved without data loss
        var wrapper = createSoundAt(2.5f, "custompack:construction.hammer");
        var sound = (EntityActionClip) wrapper.getEntityClip();
        assertEquals("custompack:construction.hammer", sound.getParam("soundId"));
    }

    // ==================== F1-R03: Prop vs Sound category isolation ====================

    @Test
    void editSessionBlocksCrossCategoryConversionBetweenSoundAndProp() {
        var soundWrapper = createSoundAt(1.5f, "minecraft:block.stone.break");
        var sound = (EntityActionClip) soundWrapper.getEntityClip();
        int undoBefore = history.getUndoSize();

        // Sound -> Prop rejected
        var s2p = new ActorClipPropertyEditSession(model, sound);
        var s2pDraft = (EntityActionClip) s2p.draft();
        s2pDraft.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
        s2pDraft.setParams(Map.of("slot", "MAIN_HAND", "propId", "stone"));
        assertThrows(IllegalArgumentException.class, s2p::commit);
        assertEquals(EntityActionClip.ActionType.PLAY_SOUND, sound.getActionType());
        assertEquals("minecraft:block.stone.break", sound.getParam("soundId"));

        // Prop -> Sound rejected
        var propWrapper = ActorTrackClipAuthoringService.getInstance()
                .createPropEvent(model, track, EntityActionClip.ActionType.ATTACH_PROP);
        assertNotNull(propWrapper);
        var prop = (EntityActionClip) propWrapper.getEntityClip();
        var p2s = new ActorClipPropertyEditSession(model, prop);
        var p2sDraft = (EntityActionClip) p2s.draft();
        p2sDraft.setActionType(EntityActionClip.ActionType.PLAY_SOUND);
        p2sDraft.setParams(Map.of("soundId", "minecraft:block.stone.break", "volume", 0.8f, "pitch", 1.0f));
        assertThrows(IllegalArgumentException.class, p2s::commit);
        assertEquals(EntityActionClip.ActionType.ATTACH_PROP, prop.getActionType());
        assertEquals(undoBefore + 1, history.getUndoSize()); // only prop creation committed
    }

    // ==================== Playback: Coexistence, Mute, Despawn, Reverse Seek, Persistence ====================

    @Test
    void soundEventCoexistsWithAnimationSoundAndRespectsMuteDespawnAndReverseSeek() {
        // Independent sound at 1.5s
        var wrapper = createSoundAt(1.5f, "minecraft:block.anvil.land");
        var sound = (EntityActionClip) wrapper.getEntityClip();

        // Animation clip with internal sound marker at normalized 0.5 (2.0s in [0, 4])
        var anim = new EntityAnimationClip("WorkAnim", 0f, 4f);
        anim.setAnimationId("builtin:work");
        anim.addEvent(new AnimationEvent(0.5f, new EntityActionEvent(
                EntityActionClip.ActionType.PLAY_SOUND,
                Map.of("soundId", "minecraft:block.stone.break", "volume", 0.7f, "pitch", 1.0f))));
        payload.addClip(anim);

        // Forward window [0, 3]: both independent sound (1.5s) and animation sound (2.0s) fire
        var both = ActorEventSources.collect(payload, 0f, 3f,
                t -> t == EntityActionClip.ActionType.PLAY_SOUND, true);
        assertEquals(2, both.size());
        assertEquals("minecraft:block.anvil.land", both.get(0).action().params().get("soundId"));
        assertEquals("minecraft:block.stone.break", both.get(1).action().params().get("soundId"));

        // Reverse seek (from > to): no spurious events fired
        assertTrue(ActorEventSources.collect(payload, 3f, 1f,
                t -> t == EntityActionClip.ActionType.PLAY_SOUND, true).isEmpty());

        // Muted sound clip does not fire (only animation sound remains)
        sound.setMuted(true);
        var onlyAnim = ActorEventSources.collect(payload, 0f, 3f,
                t -> t == EntityActionClip.ActionType.PLAY_SOUND, true);
        assertEquals(1, onlyAnim.size());
        assertEquals("minecraft:block.stone.break", onlyAnim.get(0).action().params().get("soundId"));
        sound.setMuted(false);

        // Muted track suppresses all events
        payload.setEnabled(false);
        assertTrue(ActorEventSources.collect(payload, 0f, 3f,
                t -> t == EntityActionClip.ActionType.PLAY_SOUND, true).isEmpty());
        payload.setEnabled(true);

        // Despawned (muted Spawn): no events fire
        spawn1.setMuted(true);
        assertTrue(ActorEventSources.collect(payload, 0f, 3f,
                t -> t == EntityActionClip.ActionType.PLAY_SOUND, true).isEmpty());
        spawn1.setMuted(false);
    }

    @Test
    void soundEventSurvivesPersistenceRoundTripIncludingMissingResourceId() {
        var wrapper = createSoundAt(2.25f, "custompack:workshop.saw");
        var sound = (EntityActionClip) wrapper.getEntityClip();
        sound.setParam("volume", 1.25f);
        sound.setParam("pitch", 0.75f);

        var dto = TimelineModelPersistence.toDTO(model, model.getViewportState());
        var reloaded = new TimelineModel(new TimelineViewportState(), false);
        TimelineModelPersistence.fromDTO(dto, reloaded, reloaded.getViewportState());

        var reloadedTrack = reloaded.getTracks().stream()
                .filter(t -> t.getType() == TrackType.ACTOR)
                .findFirst().orElseThrow();
        var reloadedSound = reloadedTrack.getActorTrackPayload().getClips().stream()
                .filter(c -> c instanceof EntityActionClip ac && ac.getActionType() == EntityActionClip.ActionType.PLAY_SOUND)
                .map(c -> (EntityActionClip) c)
                .findFirst().orElseThrow();

        assertEquals(2.25f, reloadedSound.getStartTime(), 1e-4f);
        assertEquals("custompack:workshop.saw", reloadedSound.getParam("soundId"));
        assertEquals(1.25f, ((Number) reloadedSound.getParam("volume")).floatValue(), 1e-4f);
        assertEquals(0.75f, ((Number) reloadedSound.getParam("pitch")).floatValue(), 1e-4f);
    }

    // ==================== F1-R05: Global animation pack snapshot isolation ====================

    @Test
    void globalPackSyncIsolatesActiveInactiveProjectViewsAndReadOnlyExportSnapshots(@TempDir Path tempDir) throws Exception {
        // Prepare a global pack containing "anim:shared_id" (duration 1.0s) and "anim:global_only"
        var rig = ArticulatedPlayerRig.DEFINITION;
        var globalShared = new AnimationAsset("anim:shared_id", "Global Shared", rig, 1.0f, AnimationLoopMode.LOOP);
        var globalOnly = new AnimationAsset("anim:global_only", "Global Only", rig, 1.5f, AnimationLoopMode.LOOP);
        Path packFile = tempDir.resolve("test_global.dirpack");
        AnimationPackIO.exportPack(packFile, "pack:test", "Test Pack", "Tester", "1.0.0",
                "general", "desc", List.of("test"), List.of(globalShared, globalOnly));
        var store = GlobalAnimationPackStore.forDirectory(tempDir);

        // 1. Active ProjectAssetViews with project-local "anim:shared_id" (duration 2.5s)
        var projectSnap = ProjectAssetSnapshotBuilder.empty();
        ProjectAssetViews.install(projectSnap);
        var activeViewLib = AnimationAssetLibrary.getInstance();
        assertFalse(activeViewLib.acceptsGlobalPackSync());
        activeViewLib.register(new AnimationAsset("anim:shared_id", "Project Shared", rig, 2.5f, AnimationLoopMode.LOOP));

        // Syncing into active ProjectAssetViews redirects to editor library; project asset wins!
        int syncedActive = store.syncInto(activeViewLib);
        assertEquals(2, syncedActive);
        assertEquals(2.5f, activeViewLib.find("anim:shared_id").orElseThrow().duration(), 1e-4f);
        assertEquals("Project Shared", activeViewLib.find("anim:shared_id").orElseThrow().name());
        assertTrue(AnimationAssetLibrary.getEditorInstance().contains("anim:global_only"));

        // 2. Exited/inactive ProjectAssetViews still held by reference: syncInto must NOT throw or mutate it
        ProjectAssetViews.clear();
        assertFalse(activeViewLib.acceptsGlobalPackSync());
        assertDoesNotThrow(() -> store.syncInto(activeViewLib));

        // 3. Read-only export snapshot library (active or closed): syncInto redirects and never mutates snapshot
        var exportSnapshot = new AnimationAssetLibrary();
        exportSnapshot.register(new AnimationAsset("anim:shared_id", "Export Frozen", rig, 3.0f, AnimationLoopMode.LOOP));
        exportSnapshot.markReadOnlySnapshot();
        assertFalse(exportSnapshot.acceptsGlobalPackSync());
        assertThrows(UnsupportedOperationException.class,
                () -> exportSnapshot.register(new AnimationAsset("anim:bad", "Bad", rig, 1.0f, AnimationLoopMode.LOOP)));
        assertDoesNotThrow(() -> store.syncInto(exportSnapshot));
        assertEquals(1, exportSnapshot.size());
        assertEquals(3.0f, exportSnapshot.find("anim:shared_id").orElseThrow().duration(), 1e-4f);
        assertFalse(exportSnapshot.contains("anim:global_only"));

        // 4. Editing an asset synced into editor library does not mutate global store's cached instance
        var editorCopy = AnimationAssetLibrary.getEditorInstance().find("anim:global_only").orElseThrow();
        editorCopy.setName("Mutated In Editor");
        var freshLib = new AnimationAssetLibrary();
        store.syncInto(freshLib);
        assertEquals("Global Only", freshLib.find("anim:global_only").orElseThrow().name());
    }
}
