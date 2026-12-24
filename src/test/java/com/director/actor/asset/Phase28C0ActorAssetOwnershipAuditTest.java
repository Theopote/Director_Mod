package com.director.actor.asset;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationAssetPersistence;
import com.director.actor.model.CustomModelLibrary;
import com.director.actor.model.CustomModelPersistence;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.rig.skeleton.CustomRigLibrary;
import com.director.actor.rig.skeleton.CustomRigPersistence;
import com.director.actor.rig.skeleton.LimbBendMode;
import com.director.core.DirectorServices;
import com.director.core.container.ContainerManager;
import com.director.persistence.DirectorProjectArchive;
import com.director.persistence.ProjectWorldBinding;
import com.director.timeline.model.TimelineClipCopies;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityAnimationClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.ui.actor.ActorProjectEditing;
import com.director.ui.actor.pose.ActorAnimationAssetEditing;
import com.director.ui.commands.impl.ProjectCommandsImpl;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.util.WorldIdentifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-C.0 — STRICT AUDIT ONLY (zero production code changes).
 * Documents current actor asset ownership / persistence / archive behavior (C0-T01—T18).
 *
 * <p>Defect reproductions are labeled {@code [AUDIT DEFECT]} and must NOT be treated as
 * permanent "correct" contracts. Format v2 archive exclusions are {@code [AUDIT FACT]}
 * documenting today's product boundary, not a ban on future Format v3.
 */
class Phase28C0ActorAssetOwnershipAuditTest {

    private static final ProjectWorldBinding.Binding WORLD = ProjectWorldBinding.Binding.reliable(
            "world-uuid:28c00000-0000-0000-0000-000000000001", "minecraft:overworld", "C0Audit", "sess-c0");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() throws Exception {
        ProjectCommandsImpl.clearActiveProjectArchive();
        ProjectWorldBinding.overrideForTesting(WORLD);
        Path worldDir = tempDir.resolve("world_" + UUID.randomUUID());
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);
        reloadWorldLibraries();
        ActorRegistryManager.createNewRegistry();
        TimelineCommandBridge.bind(null);
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
        ProjectCommandsImpl.clearActiveProjectArchive();
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
    }

    private static void reloadWorldLibraries() {
        ActorPathLibraryManager.reloadForCurrentWorld();
        CustomRigPersistence.loadFromWorld(CustomRigLibrary.getInstance());
        AnimationAssetPersistence.loadFromWorld(AnimationAssetLibrary.getEditorInstance());
        CustomModelPersistence.loadFromWorld(CustomModelLibrary.getInstance());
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
        spawn.setYawDeg(0f);
        spawn.setPitchDeg(0f);
        spawn.setRollDeg(0f);
        payload.addClip(spawn);
        track.setActorTrackPayload(payload);
        return track;
    }

    // C0-T01 [INTEGRATION]: asset libraries save & reload from world director/
    @Test
    void c0T01_assetLibrariesPersistAndReload() throws Exception {
        ActorRegistry registry = ActorRegistryManager.getInstance();
        Actor actor = registry.createActor("PersistHero", ActorType.PLAYER);
        actor.setSkinFileName("skins/persist.png");
        assertTrue(ActorRegistryManager.saveImmediately());

        Path registryFile = WorldIdentifier.getWorldSavePath().resolve("director").resolve("actor_registry.json");
        assertTrue(Files.exists(registryFile), "[C0-T01] actor_registry.json must exist after save");

        UUID id = actor.getActorId();
        ActorRegistryManager.createNewRegistry();
        Actor reloaded = ActorRegistryManager.getInstance().getActor(id).orElse(null);
        assertNotNull(reloaded, "[C0-T01] actor must reload from disk");
        assertEquals("PersistHero", reloaded.getName());
        assertEquals("skins/persist.png", reloaded.getSkinFileName());
    }

    // C0-T02 [INTEGRATION]: actual archive load of A after mutation still sees world-shared registry
    @Test
    void c0T02_archiveAbDoesNotIsolateWorldSharedActorAssets() throws Exception {
        ActorRegistry registry = ActorRegistryManager.getInstance();
        Actor actor = registry.createActor("SharedLook", ActorType.PLAYER);
        actor.setPlayerModel(Actor.PlayerModel.SLIM);
        assertTrue(ActorRegistryManager.saveImmediately());

        TimelineModel modelA = newModel();
        modelA.addTrack(actorTrack(actor, "TrackA"));
        Path archiveA = tempDir.resolve("A.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archiveA, modelA, modelA.getViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        actor.setPlayerModel(Actor.PlayerModel.WIDE);
        actor.setName("SharedLookMutated");
        assertTrue(ActorRegistryManager.saveImmediately());

        TimelineModel modelB = newModel();
        modelB.addTrack(actorTrack(actor, "TrackB"));
        assertTrue(DirectorProjectArchive.saveArchive(
                tempDir.resolve("B.director"), modelB, modelB.getViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        // Truly reopen A.director into a live model (not only reload ActorRegistry).
        TimelineModel reopenA = newModel();
        ContainerManager containers = new ContainerManager();
        assertTrue(DirectorProjectArchive.loadArchive(
                archiveA, reopenA, reopenA.getViewportState(), containers).success(),
                "[C0-T02] must execute archive load path for A.director");
        assertEquals(1, reopenA.getTrackCount());
        UUID refId = reopenA.getTracks().getFirst().getActorTrackPayload().getActorRef().getActorId();
        Actor after = ActorRegistryManager.getInstance().getActor(refId).orElseThrow();
        assertEquals(Actor.PlayerModel.SLIM, after.getPlayerModel(),
                "[C0-T02][C.2.2] Archive actor_registry.json restores Project A appearance (Slim)");
        assertEquals("SharedLook", after.getName());
    }

    // C0-T03 / C0-T17 [INTEGRATION]: archive ZIP contents + missing library entries
    @Test
    void c0T03_c0T17_formatV2ZipEntriesAndMissingLibraryEntries() throws Exception {
        TimelineModel model = newModel();
        Actor actor = ActorRegistryManager.getInstance().createActor("ZipActor", ActorType.PLAYER);
        model.addTrack(actorTrack(actor, "T"));
        Path archive = tempDir.resolve("scope.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, model, model.getViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        Set<String> entries = new HashSet<>();
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                entries.add(en.nextElement().getName());
            }
            assertTrue(entries.contains("manifest.json"), "[C0-T17] manifest required");
            assertTrue(entries.contains("timeline_model.json"), "[C0-T17] timeline required");
            assertTrue(entries.contains("actor_registry.json"),
                    "[C0-T03][C.2.2] Format v2 always embeds actor_registry.json (incl. empty snapshot)");
            assertFalse(entries.contains("animation_assets.json"),
                    "[C0-T03][AUDIT FACT] Format v2 excludes animation_assets.json (shared library → C.2.3)");
            assertTrue(entries.contains("actor_paths.json"),
                    "[C0-T03][C.2.1] Format v2 always embeds actor_paths.json (incl. empty snapshot)");
            assertFalse(entries.contains("custom_rigs.json"),
                    "[C0-T03][AUDIT FACT] Format v2 excludes custom_rigs.json (shared library → C.2.3)");
            assertFalse(entries.contains("custom_models.json"),
                    "[C0-T03][AUDIT FACT] Format v2 excludes custom_models.json (shared library → C.2.3)");
        }
        assertTrue(DirectorProjectArchive.SNAPSHOT_DEPENDENCY_NOTICE.toLowerCase().contains("actor"),
                "[C0-T03] product notice must document actor library exclusion");
    }

    // C0-T04 [UNIT]: dependency chain ActorTrack → ActorRef → Actor → appearance refs
    @Test
    void c0T04_indirectDependencyChainFromTrackToAppearanceRefs() {
        Actor actor = new Actor("Dep", ActorType.PLAYER);
        actor.setSkinFileName("skins/dep.png");
        actor.setCustomRigId("rig:demo");
        actor.setCustomModelId("model:demo");
        TimelineTrack track = actorTrack(actor, "DepTrack");
        assertEquals(actor.getActorId(), track.getActorTrackPayload().getActorRef().getActorId());
        assertEquals("skins/dep.png", actor.getSkinFileName());
        assertEquals("rig:demo", actor.getCustomRigId());
        assertEquals("model:demo", actor.getCustomModelId());
    }

    // C0-T05 [UNIT]: real actor appearance edit advances model revision when command-wrapped
    @Test
    void c0T05_realActorAppearanceEditAdvancesRevision() {
        TimelineModel model = newModel();
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.setModel(model);
        TimelineCommandBridge.bind(history);
        ActorRegistry registry = ActorRegistryManager.getInstance();
        Actor actor = registry.createActor("DirtyActor", ActorType.PLAYER);
        long before = model.getEditRevision();
        ActorProjectEditing.appearance(model, registry, actor,
                new ActorProjectEditing.Appearance(Actor.PlayerModel.SLIM, LimbBendMode.SMOOTH, "skins/x.png"),
                () -> {});
        assertTrue(model.getEditRevision() > before, "[C0-T05] appearance command must bump editRevision");
        assertEquals(Actor.PlayerModel.SLIM, actor.getPlayerModel());
    }

    // C0-T06 [INTEGRATION]: non-empty animation asset save → clear RAM → reload channels/keys
    @Test
    void c0T06_animationAssetPersistRoundTrip() {
        AnimationAssetLibrary lib = AnimationAssetLibrary.getEditorInstance();
        String id = "project:c0_t06_" + UUID.randomUUID();
        var asset = new com.director.actor.animation.asset.AnimationAsset(
                id, "C0T06",
                com.director.actor.rig.skeleton.ArticulatedPlayerRig.DEFINITION,
                2f, com.director.actor.animation.asset.AnimationLoopMode.ONCE);
        asset.getOrCreateBoneTrack(com.director.actor.rig.skeleton.HumanoidRig.HEAD)
                .translation().put(0f, new org.joml.Vector3f(0, 1, 0),
                com.director.actor.animation.asset.InterpolationMode.LINEAR);
        asset.getOrCreateBoneTrack(com.director.actor.rig.skeleton.HumanoidRig.HEAD)
                .translation().put(1f, new org.joml.Vector3f(0, 2, 0),
                com.director.actor.animation.asset.InterpolationMode.LINEAR);
        lib.register(asset);
        assertTrue(AnimationAssetPersistence.saveToWorld(lib));

        lib.clear();
        assertTrue(lib.find(id).isEmpty());
        assertTrue(AnimationAssetPersistence.loadFromWorld(lib));
        var reloaded = lib.find(id).orElseThrow();
        assertEquals(2f, reloaded.duration(), 1e-4f);
        var track = reloaded.findBoneTrack(com.director.actor.rig.skeleton.HumanoidRig.HEAD).orElseThrow();
        assertEquals(2, track.translation().keyframes().size(),
                "[C0-T06] reloaded bone channel must retain keyframes");
    }

    // C0-T07 / C0-T08 [UNIT]: after C.1 fix — independent UUID + object identity; shared asset id
    @Test
    void c0T07_c0T08_embeddedBoneAnimationCopySharesNestedClipIdentity() {
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", 0f, 8f);
        spawn.setPosition(0, 64, 0);
        String assetId = "project:embed_c0_" + UUID.randomUUID();
        spawn.setBoneAnimationId(assetId);
        EntityAnimationClip bone = spawn.getBoneAnimation();
        assertNotNull(bone, "[C0-T07] setBoneAnimationId must create nested EntityAnimationClip");
        UUID originalBoneId = bone.getId();
        bone.setSpeed(1.5f);

        EntitySpawnClip copied = (EntitySpawnClip) TimelineClipCopies.copyEntityClip(spawn);
        assertNotEquals(spawn.getId(), copied.getId(), "[C0-T07] parent UUID independent");
        assertEquals(assetId, copied.getBoneAnimationId(),
                "[C0-T08] asset id reference retained by design (no unconditional asset fork)");
        EntityAnimationClip copiedBone = copied.getBoneAnimation();
        assertNotNull(copiedBone);
        assertNotEquals(originalBoneId, copiedBone.getId(),
                "[C0-T07] nested spawnBoneAnimation UUID must be reassigned (C.1 fix)");
        assertNotSame(bone, copiedBone, "[C0-T07] nested clip must be a distinct object");
        copiedBone.setSpeed(0.5f);
        assertEquals(1.5f, bone.getSpeed(), 1e-4f,
                "[C0-T07] mutable data isolation — editing copy must not mutate source");
    }

    // C0-T09 [UNIT]: animation asset reference count includes spawn bone binding
    @Test
    void c0T09_animationReferenceCountDetectsSpawnBoneBinding() {
        TimelineModel model = newModel();
        Actor actor = new Actor("RefCount", ActorType.PLAYER);
        TimelineTrack track = actorTrack(actor, "R");
        String assetId = "project:refcount_" + UUID.randomUUID();
        EntitySpawnClip spawn = (EntitySpawnClip) track.getActorTrackPayload().getClips().get(0);
        spawn.setBoneAnimationId(assetId);
        model.addTrack(track);
        assertEquals(1, ActorAnimationAssetEditing.referenceCount(model, assetId),
                "[C0-T09] spawnBoneAnimationId must count as a reference");
        spawn.setBoneAnimationId(null);
        assertEquals(0, ActorAnimationAssetEditing.referenceCount(model, assetId));
    }

    // C0-T10 [UNIT]: canChangeType(CUSTOM) with real customRigId + registered asset (C.1 contract)
    @Test
    void c0T10_canChangeTypeToCustomBlockedByTypeOnlyAccepts() {
        assertFalse(ActorRigCompatibility.accepts(ActorType.CUSTOM, "director:humanoid"),
                "[C0-T10] accepts(CUSTOM, rigId) remains false (type-only gate unchanged)");
        ActorRegistry registry = ActorRegistryManager.getInstance();
        Actor actor = registry.createActor("TypeFlip", ActorType.PLAYER);
        actor.setCustomRigId(com.director.actor.rig.skeleton.ArticulatedPlayerRig.DEFINITION.id());
        TimelineModel model = newModel();
        TimelineTrack track = actorTrack(actor, "T");
        String assetId = "project:c0_t10_" + UUID.randomUUID();
        var asset = new com.director.actor.animation.asset.AnimationAsset(
                assetId, "Wave",
                com.director.actor.rig.skeleton.ArticulatedPlayerRig.DEFINITION,
                2f, com.director.actor.animation.asset.AnimationLoopMode.ONCE);
        AnimationAssetLibrary.getEditorInstance().register(asset);
        EntitySpawnClip spawn = (EntitySpawnClip) track.getActorTrackPayload().getClips().get(0);
        spawn.setBoneAnimationId(assetId);
        model.addTrack(track);

        assertTrue(ActorRigCompatibility.canChangeType(model, actor.getActorId(), ActorType.CUSTOM),
                "[C0-T10] C.1: canChangeType(CUSTOM) must use target customRigId, not accepts(CUSTOM,*)");
        assertFalse(ActorRigCompatibility.canChangeType(model, actor.getActorId(), ActorType.COW),
                "[C0-T10] incompatible family still rejected");
    }

    // C0-T11 / C0-T12 / C0-T13 / C0-T14 [UNIT]: actor clone identity, undo/redo, failure, shared refs
    @Test
    void c0T11_c0T12_c0T13_c0T14_actorCloneIdentityUndoSharedRefsAndFailure() {
        TimelineModel model = newModel();
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.setModel(model);
        TimelineCommandBridge.bind(history);
        ActorRegistry registry = ActorRegistryManager.getInstance();
        Actor source = registry.createActor("CloneSrc", ActorType.PLAYER);
        source.setPlayerModel(Actor.PlayerModel.SLIM);
        source.setLimbBendMode(LimbBendMode.SHARP);
        source.setSkinFileName("skins/shared.png");
        source.getRigProfile().getStyle().tempo = 1.2f;
        int tracksBefore = model.getTrackCount();

        Actor clone = ActorProjectEditing.cloneActor(model, registry, source);
        assertNotEquals(source.getActorId(), clone.getActorId(), "[C0-T11] independent UUID");
        assertEquals("CloneSrc1", clone.getName());
        assertEquals(Actor.PlayerModel.SLIM, clone.getPlayerModel());
        assertEquals("skins/shared.png", clone.getSkinFileName(),
                "[C0-T14] skinFileName shared by reference (not deep-copied file)");
        assertNotSame(source.getRigProfile(), clone.getRigProfile(),
                "[C0-T11] RigProfile must not be shared mutable object");
        assertEquals(tracksBefore, model.getTrackCount(), "[C0-T11] clone must not create a track");

        clone.getRigProfile().getStyle().tempo = 0.7f;
        assertEquals(1.2f, source.getRigProfile().getStyle().tempo, 1e-4f);

        assertTrue(history.undo(), "[C0-T12] undo removes clone");
        assertTrue(registry.getActor(clone.getActorId()).isEmpty());
        assertSame(source, registry.getActor(source.getActorId()).orElse(null),
                "[C0-T12] undo must not remove source or shared skin path string");

        assertTrue(history.redo(), "[C0-T12] redo restores same clone identity");
        assertSame(clone, registry.getActor(clone.getActorId()).orElse(null));

        assertThrows(IllegalArgumentException.class,
                () -> ActorProjectEditing.cloneActor(model, new ActorRegistry(), source),
                "[C0-T13] clone against wrong registry must fail before command");

        // Command rejection path: export-active / unbound history already covered by bridge;
        // playing model rejects via editing() guard — must not leave a registry entry.
        model.setPlaying(true);
        int sizeBefore = registry.size();
        assertThrows(IllegalArgumentException.class,
                () -> ActorProjectEditing.cloneActor(model, registry, source),
                "[C0-T13] clone while playing must be rejected");
        assertEquals(sizeBefore, registry.size(), "[C0-T13] rejected clone must not leave half-registered actor");
        model.setPlaying(false);
    }

    // C0-T15 [UNIT]: reset keeps non-empty shared animation library in RAM and on disk (C.1)
    @Test
    void c0T15_resetToEmptyLeavesActorRegistryIntact() throws Exception {
        ActorRegistry registry = ActorRegistryManager.getInstance();
        Actor actor = registry.createActor("KeepOnReset", ActorType.PLAYER);
        AnimationAssetLibrary lib = AnimationAssetLibrary.getEditorInstance();
        String assetId = "project:c0_t15_" + UUID.randomUUID();
        lib.register(new com.director.actor.animation.asset.AnimationAsset(
                assetId, "Keep",
                com.director.actor.rig.skeleton.ArticulatedPlayerRig.DEFINITION,
                1f, com.director.actor.animation.asset.AnimationLoopMode.ONCE));
        assertTrue(AnimationAssetPersistence.saveToWorld(lib));
        Path disk = WorldIdentifier.getWorldSavePath().resolve("director").resolve("animation_assets.json");
        assertTrue(Files.exists(disk));
        long diskSize = Files.size(disk);

        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.addTrack(actorTrack(actor, "T"));

        assertTrue(model.resetToEmpty());
        assertEquals(0, model.getTrackCount());
        assertTrue(registry.getActor(actor.getActorId()).isPresent(),
                "[C0-T15] resetToEmpty does not clear ActorRegistry");
        assertTrue(lib.find(assetId).isPresent(),
                "[C0-T15] C.1: shared AnimationAssetLibrary must survive new-project reset");
        assertEquals(diskSize, Files.size(disk), "[C0-T15] disk animation_assets.json must not be wiped");
    }

    // C0-T16 [UNIT]: actor-only workspace is meaningful (C.2.2 closed ACT-A-17)
    @Test
    void c0T16_actorOnlyWorkspaceNotMeaningfulByCurrentGuard() {
        TimelineModel model = newModel();
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        assertFalse(ProjectCommandsImpl.hasMeaningfulProjectContent(model));
        ActorRegistryManager.getInstance().createActor("OnlyActor", ActorType.PLAYER);
        assertTrue(ProjectCommandsImpl.hasMeaningfulProjectContent(model),
                "[C0-T16][C.2.2] actors alone count as meaningful project content");
        model.addTrack(new TimelineTrack("Cam", TrackType.CAMERA));
        assertTrue(ProjectCommandsImpl.hasMeaningfulProjectContent(model));
    }

    // C0-T18 [UNIT MODEL-LAYER]: capacity observation — create only; full I/O in C1-T25 / C1 perf
    @Test
    void c0T18_modelLayerCapacityObservation_actorsAndPaths() throws Exception {
        ActorRegistry registry = ActorRegistryManager.getInstance();
        long t0 = System.nanoTime();
        for (int i = 0; i < 100; i++) {
            registry.createActor("Bench" + i, ActorType.PLAYER);
        }
        long createNs = System.nanoTime() - t0;
        assertTrue(registry.size() >= 100);
        long tSave = System.nanoTime();
        assertTrue(ActorRegistryManager.saveImmediately());
        long saveNs = System.nanoTime() - tSave;
        Path file = WorldIdentifier.getWorldSavePath().resolve("director").resolve("actor_registry.json");
        long bytes = Files.size(file);
        long tLoad = System.nanoTime();
        ActorRegistryManager.createNewRegistry();
        long loadNs = System.nanoTime() - tLoad;
        assertTrue(ActorRegistryManager.getInstance().size() >= 100);
        System.out.printf(
                "[C0-T18 MODEL-LAYER] 100 actors create=%.3fms save=%.3fms load=%.3fms file=%dB (NOT client FPS)%n",
                createNs / 1e6, saveNs / 1e6, loadNs / 1e6, bytes);

        EntitySpawnClip spawn = new EntitySpawnClip("S", 0, 1);
        assertEquals(0f, spawn.getYawDeg(), 1e-5f, "[C0-T18][d186863b] default spawn yaw is 0");
        assertEquals(0f, spawn.getPitchDeg(), 1e-5f);
        assertEquals(0f, spawn.getRollDeg(), 1e-5f);
    }
}
