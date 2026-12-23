package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.rig.skeleton.LimbBendMode;
import com.director.core.DirectorServices;
import com.director.persistence.ProjectWorldBinding;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.ui.actor.ActorAppearanceEditing;
import com.director.ui.actor.ActorProjectEditing;
import com.director.ui.actor.ActorPropertyEditing;
import com.director.ui.commands.impl.ProjectCommandsImpl;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.timeline.state.AutoSaveManager;
import com.director.util.WorldIdentifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-B — B01 Dirty / persistence (B-T01 — B-T04).
 * Uses real actor edit entry points ({@link ActorPropertyEditing}, {@link ActorProjectEditing},
 * {@link ActorAppearanceEditing}) wired to the same AutoSave dirty contract as TimelinePanel.
 */
class Phase28BActorDirtyPersistenceTest {

    private static final ProjectWorldBinding.Binding WORLD = ProjectWorldBinding.Binding.reliable(
            "world-uuid:28b00000-0000-0000-0000-000000000001", "minecraft:overworld", "Phase28B", "sess-28b-1");

    @TempDir
    Path tempDir;

    private TimelineModel model;
    private AutoSaveManager autoSave;
    private TimelineCommandHistory history;
    private ActorRegistry registry;
    private Path worldDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() throws Exception {
        ProjectCommandsImpl.clearActiveProjectArchive();
        ProjectWorldBinding.overrideForTesting(WORLD);
        worldDir = tempDir.resolve("world");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);
        com.director.actor.path.ActorPathLibraryManager.reloadForCurrentWorld();
        com.director.actor.rig.skeleton.CustomRigPersistence.loadFromWorld(
                com.director.actor.rig.skeleton.CustomRigLibrary.getInstance());
        com.director.actor.animation.asset.AnimationAssetPersistence.loadFromWorld(
                com.director.actor.animation.asset.AnimationAssetLibrary.getEditorInstance());
        com.director.actor.model.CustomModelPersistence.loadFromWorld(
                com.director.actor.model.CustomModelLibrary.getInstance());

        registry = new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);

        model = new TimelineModel(new TimelineViewportState(), false);
        // Persistence enabled so markDirty can attempt saves against the temp world.
        model.setSuppressPersistenceWrites(false);
        autoSave = new AutoSaveManager(model);
        AutoSaveManager.setExportActiveCheckerForTests(() -> false);
        history = new TimelineCommandHistory();
        history.setModel(model);
        TimelineCommandBridge.bind(history);

        // Mirror TimelinePanel B01 listener: model_changed marks workspace dirty without
        // double-bumping editRevision (must NOT call bumpEditRevision / markDataChanged).
        model.addModelChangeListener(changeType -> {
            if ("model_changed".equals(changeType)
                    || "timeline_reset".equals(changeType)
                    || "project_restored".equals(changeType)) {
                autoSave.markDirty();
            }
        });
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
        ActorRuntimeController.getInstance().bind(null, null);
        ProjectCommandsImpl.clearActiveProjectArchive();
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
        AutoSaveManager.setExportActiveCheckerForTests(null);
    }

    private Actor createBoundActor(String name) {
        Actor actor = registry.createActor(name, ActorType.PLAYER);
        TimelineTrack track = new TimelineTrack(name, TrackType.ACTOR);
        ActorTrack payload = new ActorTrack(name);
        payload.setActorRef(new ActorRef(actor.getActorId()));
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", 0f, 10f);
        spawn.setPosition(0f, 64f, 0f);
        payload.addClip(spawn);
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        return actor;
    }

    // B-T01: save throttle window keeps workspace Dirty after real actor edits
    // B-T02: delayed auto-save + reload preserves properties
    // B-T03: Reload / close guard sees unsaved edits (isDirty)
    @Test
    void bT01_bT02_bT03_throttledActorEditsKeepWorkspaceDirtyAndPersistViaAutoSave() throws Exception {
        Actor actor = createBoundActor("Hero");
        assertTrue(model.save(), "Baseline save must succeed");
        autoSave.clearDirty();
        long revAfterBaseline = model.getEditRevision();

        // First edit may flush immediately (lastSaveTime starts at 0); force a second edit
        // inside the 1s TimelineModel throttle window.
        ActorPropertyEditing.rename(model, actor, "HeroRenamed");
        assertTrue(model.getEditRevision() > revAfterBaseline, "[B-T01] editRevision must advance");
        assertTrue(autoSave.isDirty(), "[B-T01] workspace dirty after first actor rename");

        long revAfterFirst = model.getEditRevision();
        ActorProjectEditing.appearance(model, registry, actor,
                new ActorProjectEditing.Appearance(Actor.PlayerModel.SLIM, LimbBendMode.SMOOTH, "skins/test.png"),
                () -> {});
        assertTrue(model.getEditRevision() > revAfterFirst,
                "[B-T01] second edit inside throttle must still bump editRevision");
        assertTrue(autoSave.isDirty(),
                "[B-T01] AutoSave dirty must survive TimelineModel save throttle");
        assertEquals(Actor.PlayerModel.SLIM, actor.getPlayerModel());
        assertEquals("skins/test.png", actor.getSkinFileName());

        // B-T03: Reload / close protection reads workspace dirty, not silent false.
        assertTrue(autoSave.isDirty(), "[B-T03] unsaved actor edits must remain visible as dirty");

        // B-T02: delayed flush (AutoSaveManager.flushNow → model.save, bypasses throttle)
        assertTrue(autoSave.flushNow(), "[B-T02] delayed auto-save must flush");
        assertFalse(autoSave.isDirty(), "[B-T02] dirty clears after successful flush when revision matches");

        // Reload actor registry from disk and verify appearance persisted.
        assertTrue(ActorRegistryManager.saveImmediately(), "[B-T02] flush registry before reload");
        UUID actorId = actor.getActorId();
        ActorRegistryManager.createNewRegistry();
        Actor fromDisk = ActorRegistryManager.getInstance().getActor(actorId).orElse(null);
        assertNotNull(fromDisk, "[B-T02] actor must reload from world registry file");
        assertEquals("HeroRenamed", fromDisk.getName(), "[B-T02] renamed name must persist");
        assertEquals(Actor.PlayerModel.SLIM, fromDisk.getPlayerModel(), "[B-T02] playerModel must persist");
        assertEquals("skins/test.png", fromDisk.getSkinFileName(), "[B-T02] skinFileName must persist");
    }

    // B-T04: real actor edit commands Undo/Redo propagate revision + dirty
    @Test
    void bT04_realActorEditCommandsPropagateRevisionOnUndoRedo() {
        Actor actor = createBoundActor("Lead");
        autoSave.clearDirty();
        long rev0 = model.getEditRevision();

        ActorPropertyEditing.rename(model, actor, "LeadStar");
        assertEquals("LeadStar", actor.getName());
        long rev1 = model.getEditRevision();
        assertTrue(rev1 > rev0);
        assertTrue(autoSave.isDirty());

        var styleBefore = ActorAppearanceEditing.Style.capture(actor.getRigProfile().getStyle());
        var styleAfter = new ActorAppearanceEditing.Style(1.2f, 1.1f, 1.0f, 1.0f, 1.0f);
        ActorAppearanceEditing.style(model, actor, styleBefore, styleAfter);
        assertEquals(1.2f, actor.getRigProfile().getStyle().motionScale, 1e-4f);
        long rev2 = model.getEditRevision();
        assertTrue(rev2 > rev1);

        assertTrue(history.undo());
        assertEquals(1.0f, actor.getRigProfile().getStyle().motionScale, 1e-4f);
        assertTrue(model.getEditRevision() > rev2, "[B-T04] undo must bump editRevision");
        assertTrue(autoSave.isDirty(), "[B-T04] undo keeps workspace dirty until saved");

        long rev3 = model.getEditRevision();
        assertTrue(history.undo());
        assertEquals("Lead", actor.getName());
        assertTrue(model.getEditRevision() > rev3);

        long rev4 = model.getEditRevision();
        assertTrue(history.redo());
        assertEquals("LeadStar", actor.getName());
        assertTrue(model.getEditRevision() > rev4, "[B-T04] redo must bump editRevision");
        assertTrue(autoSave.isDirty());
    }
}
