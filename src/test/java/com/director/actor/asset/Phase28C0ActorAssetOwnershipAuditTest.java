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

    // C0-T02 [INTEGRATION]: Save A → mutate → Save B → reopen A does NOT restore mutated shared assets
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
        Path archiveB = tempDir.resolve("B.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archiveB, modelB, modelB.getViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        ActorRegistryManager.createNewRegistry();
        Actor after = ActorRegistryManager.getInstance().getActor(actor.getActorId()).orElseThrow();
        assertEquals(Actor.PlayerModel.WIDE, after.getPlayerModel(),
                "[C0-T02][AUDIT DEFECT ACT-A-01B] Reopening A.director cannot restore Slim — "
                        + "Format v2 does not embed actor_registry; world library keeps post-A mutation");
        assertEquals("SharedLookMutated", after.getName());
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
            assertFalse(entries.contains("actor_registry.json"),
                    "[C0-T03][AUDIT FACT] Format v2 excludes actor_registry.json");
            assertFalse(entries.contains("animation_assets.json"),
                    "[C0-T03][AUDIT FACT] Format v2 excludes animation_assets.json");
            assertFalse(entries.contains("actor_paths.json"),
                    "[C0-T03][AUDIT FACT] Format v2 excludes actor_paths.json");
            assertFalse(entries.contains("custom_rigs.json"),
                    "[C0-T03][AUDIT FACT] Format v2 excludes custom_rigs.json");
            assertFalse(entries.contains("custom_models.json"),
                    "[C0-T03][AUDIT FACT] Format v2 excludes custom_models.json");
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

    // C0-T06 [INTEGRATION]: animation asset library persistence API is world-scoped
    @Test
    void c0T06_animationAssetPersistRoundTrip() {
        AnimationAssetLibrary lib = AnimationAssetLibrary.getEditorInstance();
        long rev0 = lib.revision();
        // Empty clear may no-op revision when already empty — record current contract.
        lib.clear();
        long revAfterClear = lib.revision();
        boolean saved = AnimationAssetPersistence.saveToWorld(lib);
        Path file = WorldIdentifier.getWorldSavePath().resolve("director").resolve("animation_assets.json");
        System.out.printf("[C0-T06 OBSERVE] rev0=%d revAfterClear=%d saveToWorld=%s fileExists=%s%n",
                rev0, revAfterClear, saved, Files.exists(file));
        assertTrue(saved, "[C0-T06] empty library saveToWorld must succeed");
        // Shared world library: editor instance revision is independent of Format v2 archive dirty.
        assertTrue(revAfterClear >= rev0);
    }

    // C0-T07 / C0-T08 [UNIT]: embedded animation copy UUID sharing [AUDIT DEFECT ACT-A-08]
    @Test
    void c0T07_c0T08_embeddedBoneAnimationCopySharesNestedClipIdentity() {
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", 0f, 8f);
        spawn.setPosition(0, 64, 0);
        String assetId = "project:embed_c0_" + UUID.randomUUID();
        spawn.setBoneAnimationId(assetId);
        EntityAnimationClip bone = spawn.getBoneAnimation();
        assertNotNull(bone, "[C0-T07] setBoneAnimationId must create nested EntityAnimationClip");
        UUID originalBoneId = bone.getId();

        EntitySpawnClip copied = (EntitySpawnClip) TimelineClipCopies.copyEntityClip(spawn);
        assertEquals(assetId, copied.getBoneAnimationId(),
                "[C0-T08] asset id reference is shared by design today");
        EntityAnimationClip copiedBone = copied.getBoneAnimation();
        assertNotNull(copiedBone);
        assertEquals(originalBoneId, copiedBone.getId(),
                "[C0-T07][AUDIT DEFECT ACT-A-08] TimelineClipCopies.assignCopyIds does not "
                        + "reassign nested spawnBoneAnimation UUID — copy shares identity");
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

    // C0-T10 [UNIT]: CUSTOM type switch blocked by type-only accepts [AUDIT DEFECT ACT-A-12]
    @Test
    void c0T10_canChangeTypeToCustomBlockedByTypeOnlyAccepts() {
        assertFalse(ActorRigCompatibility.accepts(ActorType.CUSTOM, "director:humanoid"),
                "[C0-T10][AUDIT DEFECT ACT-A-12] accepts(CUSTOM, rigId) is always false");
        Actor actor = new Actor("TypeFlip", ActorType.CUSTOM);
        actor.setCustomRigId("director:humanoid");
        // Instance-aware overload can succeed when a matching rig is resolved;
        // canChangeType() still uses type-only accepts(type, asset.rigId()).
        assertFalse(ActorRigCompatibility.accepts(ActorType.CUSTOM, "any"),
                "[C0-T10] type-only CUSTOM gate blocks canChangeType path");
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
                "[C0-T13] clone against wrong registry must fail");
    }

    // C0-T15 [UNIT]: resetToEmpty clears animation library RAM but not actor registry [AUDIT DEFECT ACT-A-13]
    @Test
    void c0T15_resetToEmptyLeavesActorRegistryIntact() {
        ActorRegistry registry = ActorRegistryManager.getInstance();
        Actor actor = registry.createActor("KeepOnReset", ActorType.PLAYER);
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.addTrack(actorTrack(actor, "T"));

        assertTrue(model.resetToEmpty());
        assertEquals(0, model.getTrackCount());
        assertTrue(registry.getActor(actor.getActorId()).isPresent(),
                "[C0-T15][AUDIT DEFECT ACT-A-13] resetToEmpty does not clear ActorRegistry "
                        + "(A=clear project instance ≠ C=clear world shared libraries)");
        assertTrue(AnimationAssetLibrary.getEditorInstance().all().isEmpty(),
                "[C0-T15][AUDIT FACT] resetInMemoryToDefaults calls AnimationAssetLibrary.getEditorInstance().clear()");
    }

    // C0-T16 [UNIT]: actor-only workspace is not "meaningful" [AUDIT DEFECT ACT-A-17]
    @Test
    void c0T16_actorOnlyWorkspaceNotMeaningfulByCurrentGuard() {
        TimelineModel model = newModel();
        ActorRegistryManager.getInstance().createActor("OnlyActor", ActorType.PLAYER);
        assertFalse(ProjectCommandsImpl.hasMeaningfulProjectContent(model),
                "[C0-T16][AUDIT DEFECT ACT-A-17] actors/paths/assets alone do not count as meaningful content");
        model.addTrack(new TimelineTrack("Cam", TrackType.CAMERA));
        assertTrue(ProjectCommandsImpl.hasMeaningfulProjectContent(model));
    }

    // C0-T18 [UNIT MODEL-LAYER]: tiny capacity observation (not client FPS)
    @Test
    void c0T18_modelLayerCapacityObservation_actorsAndPaths() {
        ActorRegistry registry = new ActorRegistry();
        long t0 = System.nanoTime();
        for (int i = 0; i < 100; i++) {
            registry.createActor("Bench" + i, ActorType.PLAYER);
        }
        long createNs = System.nanoTime() - t0;
        assertEquals(100, registry.size());
        System.out.printf("[C0-T18 MODEL-LAYER] create 100 actors: %.3f ms (NOT client FPS)%n",
                createNs / 1_000_000.0);

        EntitySpawnClip spawn = new EntitySpawnClip("S", 0, 1);
        assertEquals(0f, spawn.getYawDeg(), 1e-5f, "[C0-T18][d186863b] default spawn yaw is 0");
        assertEquals(0f, spawn.getPitchDeg(), 1e-5f);
        assertEquals(0f, spawn.getRollDeg(), 1e-5f);
    }
}
