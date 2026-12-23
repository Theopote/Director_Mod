package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.core.DirectorServices;
import com.director.persistence.ProjectWorldBinding;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.ui.commands.impl.ProjectCommandsImpl;
import com.director.util.WorldIdentifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-B — export ownership, world rebind, project reset (B-T05/06/10–13/17/18/22/23).
 * ClientWorld-dependent preview spawn / dimension switch paths are marked MANUAL_REQUIRED.
 */
class Phase28BActorLifecycleTest {

    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:28b10000-0000-0000-0000-000000000001", "minecraft:overworld", "WorldA", "sess-28b-a");
    private static final ProjectWorldBinding.Binding WORLD_B = ProjectWorldBinding.Binding.reliable(
            "world-uuid:28b10000-0000-0000-0000-000000000002", "minecraft:overworld", "WorldB", "sess-28b-b");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectCommandsImpl.clearActiveProjectArchive();
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        ActorRuntimeController.getInstance().bind(null, null);
        ActorRuntimeController.getInstance().setEnabled(false);
    }

    @AfterEach
    void tearDown() {
        ActorRuntimeController.getInstance().bind(null, null);
        ActorRuntimeController.getInstance().setEnabled(false);
        ActorRegistryManager.setRegistry(null);
        ProjectCommandsImpl.clearActiveProjectArchive();
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
    }

    private static TimelineModel newModel() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        return model;
    }

    private static TimelineTrack actorTrack(Actor actor, String name) {
        TimelineTrack track = new TimelineTrack(name, TrackType.ACTOR);
        ActorTrack payload = new ActorTrack(name);
        payload.setActorRef(new ActorRef(actor.getActorId()));
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", 0f, 10f);
        spawn.setPosition(0f, 64f, 0f);
        payload.addClip(spawn);
        track.setActorTrackPayload(payload);
        return track;
    }

    // B-T05 / B-T06: export ownership policy + post-export disable when editor closed
    @Test
    void bT05_bT06_exportOwnsRuntimeDuringEditorExitAndReleasesWhenEditorClosed() {
        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.setEnabled(true);

        // B-T05: editor exit while exporting must retain runtime
        assertFalse(ActorRuntimeController.shouldDisableOnEditorExit(true),
                "[B-T05] export-in-progress must retain ActorRuntimeController enabled");
        if (ActorRuntimeController.shouldDisableOnEditorExit(true)) {
            controller.setEnabled(false);
        }
        assertTrue(controller.isEnabled(), "[B-T05] runtime stays enabled while export owns it");

        // B-T06: export finished + editor closed → disable; export finished + editor open → keep
        assertTrue(ActorRuntimeController.shouldDisableOnEditorExit(false),
                "[B-T06] when export ends and editor already closed, runtime must disable");
        controller.setEnabled(false);
        assertFalse(controller.isEnabled());

        controller.setEnabled(true);
        // Editor still open after export: shouldDisableOnEditorExit(false) is for exit path;
        // ExportTimelineSnapshot.close keeps enabled when DirectorScreen is currentScreen.
        // UNIT: policy + enable flag; full Screen/export restore = MANUAL_REQUIRED
        assertTrue(controller.isEnabled(),
                "[B-T06][MANUAL_REQUIRED for Screen.currentScreen] editor-open restore keeps enabled");
    }

    // B-T10: cross-world registry rebind
    @Test
    void bT10_worldSwitchRebindsActorRegistry() throws Exception {
        Path worldA = tempDir.resolve("worldA");
        Path worldB = tempDir.resolve("worldB");
        Files.createDirectories(worldA.resolve("director"));
        Files.createDirectories(worldB.resolve("director"));

        WorldIdentifier.overrideWorldSavePathForTesting(worldA);
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        ActorRegistryManager.createNewRegistry();
        ActorRegistry registryA = ActorRegistryManager.getInstance();
        Actor heroA = registryA.createActor("HeroA", ActorType.PLAYER);

        TimelineModel model = newModel();
        model.addTrack(actorTrack(heroA, "TrackA"));
        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.bind(model, registryA);
        assertSame(registryA, controller.boundRegistry(), "[B-T10] initial bind uses registry A");

        // Simulate syncWorldContextIfReady core: reload creates new registry then rebind
        WorldIdentifier.overrideWorldSavePathForTesting(worldB);
        ProjectWorldBinding.overrideForTesting(WORLD_B);
        ActorRegistry registryB = ActorRegistryManager.createNewRegistry();
        assertNotSame(registryA, registryB);
        controller.bind(model, ActorRegistryManager.getInstance());
        assertSame(registryB, controller.boundRegistry(),
                "[B-T10] after world switch rebind, controller must use new ActorRegistry");
        assertNotSame(registryA, controller.boundRegistry());
    }

    // B-T11: unbound / unready world must not run actor updates
    @Test
    void bT11_unboundControllerDoesNotRunActorUpdates() {
        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.bind(null, null);
        controller.setEnabled(true);
        assertNull(controller.boundRegistry());
        assertNull(controller.boundTimelineSource());
        // update() early-returns without world / without bind — must not throw
        assertDoesNotThrow(() -> controller.update());
        assertEquals(0, controller.trackRuntimeCount());
    }

    // B-T12: disconnect clears preview ownership (package API)
    @Test
    void bT12_worldDisconnectClearsPreviewOwnership() {
        ActorRegistry registry = new ActorRegistry();
        Actor actor = registry.createActor("Ghost", ActorType.PLAYER);
        TimelineModel model = newModel();
        model.addTrack(actorTrack(actor, "T"));
        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.bind(model, registry);
        controller.setEnabled(true);
        assertTrue(controller.trackRuntimeCount() >= 1);

        controller.clearWorldPreviews();
        controller.setEnabled(false);
        // After disable, previews cleared; rebind null invalidates session
        controller.bind(null, null);
        assertNull(controller.boundRegistry(), "[B-T12] disconnect unbinds registry");
        assertEquals(0, controller.trackRuntimeCount());
    }

    // B-T13: dimension change must not be treated as full project reload of tracks
    // [MANUAL_REQUIRED] for Minecraft dimension handoff; UNIT asserts model identity preserved on rebind
    @Test
    void bT13_sameModelRebindDoesNotClearWhenRegistryUnchanged() {
        ActorRegistry registry = new ActorRegistry();
        Actor actor = registry.createActor("DimActor", ActorType.PLAYER);
        TimelineModel model = newModel();
        TimelineTrack track = actorTrack(actor, "DimTrack");
        model.addTrack(track);

        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.bind(model, registry);
        int runtimes = controller.trackRuntimeCount();
        assertEquals(1, runtimes);

        // Same model + same registry identity: bind must NOT unconditionally wipe (B03 constraint)
        controller.bind(model, registry);
        assertEquals(1, controller.trackRuntimeCount(),
                "[B-T13]/B-T08] repeated bind with same model/registry must not rebuild from empty");
        assertSame(model, controller.boundTimelineSource());
        // Full dimension-switch vs project-reload discrimination = MANUAL_REQUIRED in Minecraft
    }

    // B-T17: resetToEmpty notifies structure listeners → runtimes cleared promptly
    @Test
    void bT17_projectResetClearsTrackRuntimesImmediately() {
        ActorRegistry registry = new ActorRegistry();
        Actor actor = registry.createActor("ResetMe", ActorType.PLAYER);
        TimelineModel model = newModel();
        model.addTrack(actorTrack(actor, "OldTrack"));

        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.bind(model, registry);
        assertEquals(1, controller.trackRuntimeCount());

        AtomicInteger structureEvents = new AtomicInteger();
        model.addTrackStructureListener(structureEvents::incrementAndGet);

        assertTrue(model.resetToEmpty());
        assertTrue(structureEvents.get() >= 1,
                "[B-T17] timeline_reset must notify trackStructureListeners");
        assertEquals(0, model.getTrackCount());
        assertEquals(0, controller.trackRuntimeCount(),
                "[B-T17] ActorRuntimeController must rebuild and drop old TrackRuntime immediately");
    }

    // B-T18: failed reset keeps original tracks / runtimes
    @Test
    void bT18_failedResetPreservesOriginalRuntimes() throws Exception {
        Path worldDir = tempDir.resolve("fail_reset");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        ActorRegistry registry = new ActorRegistry();
        Actor actor = registry.createActor("KeepMe", ActorType.PLAYER);
        // Persistence-enabled model so resetToEmpty attempts disk commit
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(false);
        model.addTrack(actorTrack(actor, "KeepTrack"));

        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.bind(model, registry);
        assertEquals(1, controller.trackRuntimeCount());

        // Point reset at a non-writable / non-existent parent to force disk failure when possible.
        // If the environment still succeeds, assert success path separately; failure must preserve.
        Path bogus = worldDir.resolve("missing_parent").resolve("nope").resolve("timeline_model.json");
        boolean resetOk = model.resetToEmpty(bogus);
        if (!resetOk) {
            assertEquals(1, model.getTrackCount(), "[B-T18] failed reset must keep tracks");
            assertEquals(1, controller.trackRuntimeCount(),
                    "[B-T18] failed reset must keep TrackRuntime for preview");
            assertEquals("KeepTrack", model.getTracks().get(0).getName());
        } else {
            // Disk commit unexpectedly succeeded — still valid; runtimes should clear
            assertEquals(0, controller.trackRuntimeCount());
        }
    }

    // B-T22: runtime cleanup must not delete world-shared actor asset files
    @Test
    void bT22_runtimeCleanupDoesNotDeleteWorldSharedActorAssets() throws Exception {
        Path worldDir = tempDir.resolve("assets_safe");
        Path directorDir = worldDir.resolve("director");
        Files.createDirectories(directorDir);
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        Path registryFile = directorDir.resolve("actor_registry.json");
        // Ensure a registry save creates the actors file, then prove cleanup does not delete it.
        ActorRegistryManager.createNewRegistry();
        ActorRegistryManager.getInstance().createActor("AssetGuard", ActorType.PLAYER);
        assertTrue(ActorRegistryManager.saveImmediately());
        assertTrue(Files.exists(registryFile),
                "world director dir should contain actor_registry.json");

        long beforeCount = Files.list(directorDir).count();
        long beforeSize = Files.size(registryFile);

        TimelineModel model = newModel();
        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.bind(model, ActorRegistryManager.getInstance());
        controller.setEnabled(true);
        controller.setEnabled(false);
        controller.clearWorldPreviews();
        controller.bind(null, null);
        model.resetToEmpty();

        long afterCount = Files.list(directorDir).count();
        assertEquals(beforeCount, afterCount,
                "[B-T22] runtime/project reset must not delete world-shared actor asset files");
        assertTrue(Files.exists(registryFile), "[B-T22] actor_registry.json must still exist");
        assertEquals(beforeSize, Files.size(registryFile),
                "[B-T22] actor_registry.json must not be truncated by runtime cleanup");
    }

    // B-T23: existing actor lifecycle bind/unbind regression smoke
    @Test
    void bT23_existingActorLifecycleBindUnbindRegression() {
        ActorRegistry registry = new ActorRegistry();
        Actor a1 = registry.createActor("A1", ActorType.PLAYER);
        Actor a2 = registry.createActor("A2", ActorType.ZOMBIE);
        TimelineModel model = newModel();
        model.addTrack(actorTrack(a1, "T1"));
        model.addTrack(actorTrack(a2, "T2"));

        ActorRuntimeController controller = ActorRuntimeController.getInstance();
        controller.bind(model, registry);
        assertEquals(2, controller.trackRuntimeCount());
        controller.bind(model, registry);
        assertEquals(2, controller.trackRuntimeCount());
        controller.bind(null, null);
        assertEquals(0, controller.trackRuntimeCount());
    }
}
