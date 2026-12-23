package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.client.DirectorClient;
import com.director.core.DirectorServices;
import com.director.persistence.ProjectWorldBinding;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.ui.commands.impl.ProjectCommandsImpl;
import com.director.util.WorldIdentifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-B-R1 — export ownership, bound-registry authority, world-sync failure isolation
 * (BR-T01 — BR-T10).
 *
 * <p>Coverage honesty: ownership tests exercise the production session flags used by
 * {@code ExportTimelineSnapshot} / {@code DirectorScreen}, not Minecraft {@code currentScreen}
 * or full video encode. ClientWorld preview visuals remain MANUAL_REQUIRED.
 */
class Phase28BR1ActorOwnershipTest {

    private static final ProjectWorldBinding.Binding WORLD = ProjectWorldBinding.Binding.reliable(
            "world-uuid:28br1000-0000-0000-0000-000000000001", "minecraft:overworld", "R1", "sess-r1");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectCommandsImpl.clearActiveProjectArchive();
        ProjectWorldBinding.overrideForTesting(WORLD);
        resetRuntimeOwnership();
    }

    @AfterEach
    void tearDown() {
        resetRuntimeOwnership();
        ActorRegistryManager.setRegistry(null);
        ProjectCommandsImpl.clearActiveProjectArchive();
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
    }

    private static void resetRuntimeOwnership() {
        ActorRuntimeController c = ActorRuntimeController.getInstance();
        c.setExportSessionActive(false, false);
        c.setEditorSessionActive(false);
        c.bind(null, null);
        c.setEnabled(false);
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

    // BR-T01: old export end must not disable a runtime already rebound to a new model
    @Test
    void brT01_oldExportEndDoesNotDisableNewRuntimeBinding() {
        ActorRegistry regA = new ActorRegistry();
        Actor a = regA.createActor("A", ActorType.PLAYER);
        TimelineModel modelA = newModel();
        modelA.addTrack(actorTrack(a, "TA"));

        ActorRegistry regB = new ActorRegistry();
        Actor b = regB.createActor("B", ActorType.PLAYER);
        TimelineModel modelB = newModel();
        modelB.addTrack(actorTrack(b, "TB"));

        ActorRuntimeController runtime = ActorRuntimeController.getInstance();
        runtime.bind(modelA, regA);
        runtime.setEditorSessionActive(true);
        runtime.setExportSessionActive(true, true);
        assertTrue(runtime.isEnabled());
        assertTrue(runtime.isExportSessionActive());

        // New project/session takes over the binding (simulates current != frozen && != original)
        runtime.setEditorSessionActive(true);
        runtime.bind(modelB, regB);
        assertSame(modelB, runtime.boundTimelineSource());
        assertSame(regB, runtime.getBoundRegistry());

        // Old export close path: clear export flag WITHOUT disabling foreign runtime
        runtime.setExportSessionActive(false, false);
        assertFalse(runtime.isExportSessionActive());
        assertTrue(runtime.isEnabled(),
                "[BR-T01] new session runtime must stay enabled after old export releases");
        assertSame(regB, runtime.getBoundRegistry(),
                "[BR-T01] old export must not overwrite new bind");
    }

    // BR-T02: temporary UI / screen changes are not the ownership signal
    @Test
    void brT02_editorOwnershipIndependentOfCurrentScreen() {
        ActorRuntimeController runtime = ActorRuntimeController.getInstance();
        runtime.setEditorSessionActive(true);
        assertTrue(runtime.isEditorSessionActive());
        assertTrue(runtime.isEnabled());

        // Production path no longer inspects MinecraftClient.currentScreen for disable.
        // Session stays active even if a hypothetical overlay replaced the screen.
        assertTrue(runtime.isEnabled(),
                "[BR-T02] editor session flag keeps runtime enabled without currentScreen checks");

        runtime.setExportSessionActive(true, true);
        runtime.setEditorSessionActive(false);
        assertTrue(runtime.isEnabled(),
                "[BR-T02] export retain keeps runtime after editor session ends");
        assertFalse(runtime.isEditorSessionActive());
    }

    // BR-T03: export complete / cancel / failure ownership restore (session flags)
    @Test
    void brT03_exportCompleteCancelFailOwnershipRestore() {
        ActorRuntimeController runtime = ActorRuntimeController.getInstance();

        // Complete while editor still open
        runtime.setEditorSessionActive(true);
        runtime.setExportSessionActive(true, true);
        runtime.setExportSessionActive(false, true);
        assertTrue(runtime.isEnabled(), "[BR-T03] complete + editor open → keep enabled");

        // Cancel / fail after editor already closed
        runtime.setEditorSessionActive(false);
        runtime.setExportSessionActive(true, true);
        assertTrue(runtime.isEnabled());
        runtime.setExportSessionActive(false, true);
        assertFalse(runtime.isEnabled(),
                "[BR-T03] export end + no editor owner → disable runtime");

        // Init-failure style: never gained export retain, editor closed
        runtime.setEditorSessionActive(false);
        runtime.setExportSessionActive(false, true);
        assertFalse(runtime.isEnabled());
    }

    // BR-T04: repeated export-session end is idempotent
    @Test
    void brT04_repeatedExportCloseIsIdempotent() {
        ActorRuntimeController runtime = ActorRuntimeController.getInstance();
        runtime.setEditorSessionActive(true);
        runtime.setExportSessionActive(true, true);
        runtime.setExportSessionActive(false, true);
        runtime.setExportSessionActive(false, true);
        runtime.setExportSessionActive(false, false);
        assertTrue(runtime.isEnabled(), "[BR-T04] idempotent export end with editor open");
        assertFalse(runtime.isExportSessionActive());

        runtime.setEditorSessionActive(false);
        runtime.setExportSessionActive(false, true);
        assertFalse(runtime.isEnabled());
        runtime.setExportSessionActive(false, true);
        assertFalse(runtime.isEnabled(), "[BR-T04] repeated idle end stays disabled");
    }

    // BR-T05: bound registry missing actor must not fall back to global same UUID
    @Test
    void brT05_boundRegistryMissingActorDoesNotFallbackToGlobal() {
        UUID id = UUID.randomUUID();
        ActorRegistry global = new ActorRegistry();
        Actor globalActor = new Actor(id, "Global", ActorType.PLAYER);
        globalActor.getRigProfile().getStyle().tempo = 1.3f;
        global.registerActor(globalActor);
        ActorRegistryManager.setRegistry(global);

        ActorRegistry bound = new ActorRegistry(); // empty — missing id
        ActorTrack track = new ActorTrack("T");
        track.setActorRef(new ActorRef(id));

        ActorRuntimeController.getInstance().bind(newModel(), bound);
        assertEquals(0, ActorEventSources.clockStyle(track, bound),
                "[BR-T05] explicit bind mode → missing yields default 0");
        assertEquals(0, ActorEventSources.clockStyle(track),
                "[BR-T05] controller-bound clockStyle(track) must not read global UUID");
        assertNull(ActorEventSources.resolveActorForSampling(track),
                "[BR-T05] resolveActorForSampling must not return global Actor");
        assertNotEquals(0, ActorEventSources.clockStyle(globalActor));
    }

    // BR-T06: same UUID different style — bound registry sampling isolation
    @Test
    void brT06_sameUuidDifferentStyleBoundIsolation() {
        UUID id = UUID.randomUUID();
        ActorRegistry regA = new ActorRegistry();
        Actor actorA = new Actor(id, "A", ActorType.PLAYER);
        actorA.getRigProfile().getStyle().tempo = 1.2f;
        actorA.getRigProfile().getStyle().motionScale = 1.4f;
        regA.registerActor(actorA);

        ActorRegistry regB = new ActorRegistry();
        Actor actorB = new Actor(id, "B", ActorType.PLAYER);
        actorB.getRigProfile().getStyle().tempo = 0.7f;
        actorB.getRigProfile().getStyle().motionScale = 0.6f;
        regB.registerActor(actorB);

        ActorRegistryManager.setRegistry(regA);
        ActorTrack track = new ActorTrack("Iso");
        track.setActorRef(new ActorRef(id));

        ActorRuntimeController runtime = ActorRuntimeController.getInstance();
        runtime.bind(newModel(), regB);

        assertEquals(ActorEventSources.clockStyle(actorB), ActorEventSources.clockStyle(track),
                "[BR-T06] bound B style must win over global A");
        assertEquals(actorB, ActorEventSources.resolveActorForSampling(track));
        assertNotEquals(ActorEventSources.clockStyle(actorA), ActorEventSources.clockStyle(track));

        int stampA = ActorRuntimeController.appearanceStamp(actorA);
        int stampB = ActorRuntimeController.appearanceStamp(actorB);
        assertNotEquals(stampA, stampB);
    }

    // BR-T07: cache key + resolveActorForSampling share the same Actor authority
    @Test
    void brT07_cacheKeyAndSamplingActorSourceConsistent() {
        UUID id = UUID.randomUUID();
        ActorRegistry bound = new ActorRegistry();
        Actor boundActor = new Actor(id, "Bound", ActorType.PLAYER);
        boundActor.getRigProfile().getStyle().tempo = 1.15f;
        bound.registerActor(boundActor);

        ActorRegistry global = new ActorRegistry();
        Actor globalActor = new Actor(id, "Global", ActorType.PLAYER);
        globalActor.getRigProfile().getStyle().tempo = 0.9f;
        global.registerActor(globalActor);
        ActorRegistryManager.setRegistry(global);

        ActorTrack track = new ActorTrack("Cache");
        track.setActorRef(new ActorRef(id));
        ActorRuntimeController.getInstance().bind(newModel(), bound);

        int cacheStyle = ActorEventSources.clockStyle(track, bound);
        int samplingStyle = ActorEventSources.clockStyle(ActorEventSources.resolveActorForSampling(track));
        assertEquals(cacheStyle, samplingStyle,
                "[BR-T07] cache clockStyle and sampling Actor must agree");
        assertEquals(ActorEventSources.clockStyle(boundActor), cacheStyle);

        ActorTrackSampleCache cache = new ActorTrackSampleCache(track, new EntityClipSampler(track), bound);
        assertDoesNotThrow(() -> cache.sampleClips(2.0f, 0L, false));
        // Second sample at same time must remain valid under same bind (cache hit path)
        assertDoesNotThrow(() -> cache.sampleClips(2.0f, 0L, false));
    }

    // BR-T08: world sync failure isolates old registry (invoke private helper via reflection)
    @Test
    void brT08_worldSyncFailureIsolatesOldActorRuntime() throws Exception {
        Path worldDir = tempDir.resolve("fail_iso");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        ActorRegistry oldReg = new ActorRegistry();
        Actor oldActor = oldReg.createActor("OldWorld", ActorType.PLAYER);
        TimelineModel oldModel = newModel();
        oldModel.addTrack(actorTrack(oldActor, "Old"));

        ActorRuntimeController runtime = ActorRuntimeController.getInstance();
        runtime.bind(oldModel, oldReg);
        assertSame(oldReg, runtime.getBoundRegistry());

        // Simulate post-failure isolation: new empty registry exists, rebind or unbind
        ActorRegistryManager.setRegistry(new ActorRegistry());
        Method isolate = DirectorClient.class.getDeclaredMethod("isolateActorRuntimeAfterSyncFailure");
        isolate.setAccessible(true);
        isolate.invoke(null);

        assertNotSame(oldReg, runtime.getBoundRegistry(),
                "[BR-T08] after sync failure isolation, controller must leave previous-world registry");
        // Either rebound to current singleton or unbound — never stuck on oldReg
        ActorRegistry after = runtime.getBoundRegistry();
        if (after != null) {
            assertSame(ActorRegistryManager.getInstance(), after);
        }
    }

    // BR-T09: successful retry rebinds correctly
    @Test
    void brT09_successfulRetryRebindsRegistry() throws Exception {
        Path worldDir = tempDir.resolve("retry_ok");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        ActorRegistryManager.createNewRegistry();
        ActorRegistry registry = ActorRegistryManager.getInstance();
        Actor hero = registry.createActor("RetryHero", ActorType.PLAYER);
        TimelineModel model = newModel();
        model.addTrack(actorTrack(hero, "RetryTrack"));

        ActorRuntimeController runtime = ActorRuntimeController.getInstance();
        runtime.bind(null, null);
        assertNull(runtime.getBoundRegistry());

        runtime.bind(model, ActorRegistryManager.getInstance());
        assertSame(ActorRegistryManager.getInstance(), runtime.getBoundRegistry(),
                "[BR-T09] successful rebind uses current ActorRegistryManager instance");
        assertEquals(1, runtime.trackRuntimeCount());
    }

    // BR-T10: smoke prior B01–B08 ownership/bind invariants still hold
    @Test
    void brT10_priorB01ToB08OwnershipInvariantsSmoke() {
        ActorRegistry registry = new ActorRegistry();
        Actor actor = registry.createActor("Smoke", ActorType.PLAYER);
        TimelineModel model = newModel();
        model.addTrack(actorTrack(actor, "S"));

        ActorRuntimeController runtime = ActorRuntimeController.getInstance();
        runtime.bind(model, registry);
        runtime.bind(model, registry);
        assertEquals(1, runtime.trackRuntimeCount(), "[BR-T10]/B-T08] repeat bind stable");

        runtime.setEditorSessionActive(true);
        assertTrue(runtime.isEnabled());
        runtime.setEditorSessionActive(false);
        assertFalse(runtime.isEnabled(), "[BR-T10]/B02] editor end without export disables");

        Actor other = new Actor(actor.getActorId(), "Other", ActorType.PLAYER);
        assertNotEquals(ActorRuntimeController.appearanceStamp(actor),
                ActorRuntimeController.appearanceStamp(other),
                "[BR-T10]/B08] distinct instances differ in appearanceStamp");
    }
}
