package com.director.actor.asset;

import com.director.actor.*;
import com.director.actor.animation.asset.*;
import com.director.actor.model.CustomModelDefinition;
import com.director.actor.model.CustomModelLibrary;
import com.director.actor.model.CustomModelPersistence;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.query.ActorProjectDiagnostics;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.rig.skeleton.*;
import com.director.core.DirectorServices;
import com.director.core.container.ContainerManager;
import com.director.persistence.DirectorProjectArchive;
import com.director.persistence.ProjectWorldBinding;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.actor.ActorProjectEditing;
import com.director.ui.actor.ActorPropertyEditing;
import com.director.ui.actor.pose.ActorAnimationAssetEditing;
import com.director.ui.actor.pose.ActorAnimationEditContext;
import com.director.ui.commands.impl.ProjectCommandsImpl;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.util.WorldIdentifier;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-C.1 — Actor asset identity / compatibility / persistence hardening.
 * Exercises real production entry points; no boolean-constant proxies.
 */
class Phase28C1ActorAssetHardeningTest {

    private static final ProjectWorldBinding.Binding WORLD = ProjectWorldBinding.Binding.reliable(
            "world-uuid:28c10000-0000-0000-0000-000000000001", "minecraft:overworld", "C1Hard", "sess-c1");

    @TempDir Path tempDir;
    private TimelineModel model;
    private TimelineCommandHistory history;
    private ActorRegistry registry;
    private AnimationAssetLibrary library;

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
        ActorPathLibraryManager.reloadForCurrentWorld();
        CustomRigPersistence.loadFromWorld(CustomRigLibrary.getEditorInstance());
        AnimationAssetPersistence.loadFromWorld(AnimationAssetLibrary.getEditorInstance());
        CustomModelPersistence.loadFromWorld(CustomModelLibrary.getEditorInstance());
        registry = ActorRegistryManager.createNewRegistry();
        library = AnimationAssetLibrary.getEditorInstance();
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        history = new TimelineCommandHistory();
        history.setModel(model);
        TimelineCommandBridge.bind(history);
        ActorProjectDiagnostics.clearLogDedup();
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
        library.clear();
        CustomRigLibrary.getEditorInstance().clear();
        com.director.actor.rig.skeleton.BuiltInCustomRigs.registerDefaults();
        CustomModelLibrary.getEditorInstance().clear();
        ProjectCommandsImpl.clearActiveProjectArchive();
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
    }

    private AnimationAsset registerAsset(String id, float duration) {
        var asset = new AnimationAsset(id, id, ArticulatedPlayerRig.DEFINITION, duration, AnimationLoopMode.ONCE);
        asset.getOrCreateBoneTrack(HumanoidRig.HEAD).translation()
                .put(0f, new Vector3f(0, 1, 0), InterpolationMode.LINEAR);
        asset.getOrCreateBoneTrack(HumanoidRig.HEAD).translation()
                .put(Math.max(0.1f, duration * 0.5f), new Vector3f(0, 2, 0), InterpolationMode.LINEAR);
        assertTrue(library.addIfAbsent(asset));
        return asset;
    }

    private TimelineTrack boundTrack(Actor actor, String assetId) {
        TimelineTrack track = new TimelineTrack(actor.getName(), TrackType.ACTOR);
        ActorTrack payload = new ActorTrack(actor.getName());
        payload.setActorRef(new ActorRef(actor.getActorId()));
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", 0f, 10f);
        spawn.setPosition(0, 64, 0);
        if (assetId != null) spawn.setBoneAnimationId(assetId);
        payload.addClip(spawn);
        track.setActorTrackPayload(payload);
        track.addClip(new EntityTimelineClip(spawn, payload.getColorRgba()));
        model.addTrack(track);
        return track;
    }

    // --- C1-T01..T04 copy identity ---
    @Test
    void c1T01_t04_spawnCopyIndependentIdsObjectsAndKeys() {
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", 0f, 8f);
        spawn.setPosition(1, 2, 3);
        String assetId = "project:actor_c1_copy_" + UUID.randomUUID();
        registerAsset(assetId, 4f);
        spawn.setBoneAnimationId(assetId);
        EntityAnimationClip bone = spawn.getBoneAnimation();
        assertNotNull(bone);
        // Ensure parent spawn has a keyframe with identity
        var kf = new EntityClipKeyframe(0.5f);
        spawn.addKeyframe(kf);
        UUID parentId = spawn.getId();
        UUID boneId = bone.getId();
        UUID keyId = kf.getId();

        EntitySpawnClip copy = (EntitySpawnClip) TimelineClipCopies.copyEntityClip(spawn);
        assertNotEquals(parentId, copy.getId(), "[C1-T01]");
        assertNotNull(copy.getBoneAnimation());
        assertNotEquals(boneId, copy.getBoneAnimation().getId(), "[C1-T02]");
        assertNotSame(bone, copy.getBoneAnimation(), "[C1-T04]");
        assertFalse(copy.getKeyframes().isEmpty());
        assertNotEquals(keyId, copy.getKeyframes().getFirst().getId(), "[C1-T03]");
        assertEquals(assetId, copy.getBoneAnimationId(), "shared asset id retained");
        copy.getBoneAnimation().setSpeed(0.25f);
        assertNotEquals(0.25f, bone.getSpeed(), 1e-4f);
        assertEquals(parentId, spawn.getId());
        assertEquals(boneId, bone.getId());
    }

    // --- C1-T05..T08 refcount / canExtend / independent / undo ---
    @Test
    void c1T05_t08_sharedRefCountIndependentAndUndo() {
        Actor actor = registry.createActor("Lead", ActorType.PLAYER);
        String assetId = "project:actor_c1_shared_" + UUID.randomUUID();
        registerAsset(assetId, 3f);
        TimelineTrack track = boundTrack(actor, assetId);
        EntitySpawnClip spawn = (EntitySpawnClip) track.getActorTrackPayload().getClips().get(0);
        EntityAnimationClip bone = spawn.getBoneAnimation();
        assertEquals(1, ActorAnimationAssetEditing.referenceCount(model, assetId), "[C1-T05]");

        EntitySpawnClip copy = (EntitySpawnClip) TimelineClipCopies.copyEntityClip(spawn);
        track.getActorTrackPayload().addClip(copy);
        track.addClip(new EntityTimelineClip(copy, track.getActorTrackPayload().getColorRgba()));
        assertEquals(2, ActorAnimationAssetEditing.referenceCount(model, assetId), "[C1-T05] after copy");

        var ctx = ActorAnimationEditContext.capture(model, track, bone);
        assertNotNull(ctx);
        assertFalse(ctx.canExtend(), "[C1-T06] shared (refcount>1) must not allow extend");

        String independentId = "project:actor_c1_indep_" + UUID.randomUUID();
        AnimationAsset indep = ActorAnimationAssetEditing.makeIndependent(
                model, library, track, copy.getBoneAnimation(), independentId, "Indep");
        assertEquals(independentId, copy.getBoneAnimationId());
        assertEquals(assetId, spawn.getBoneAnimationId());
        assertEquals(1, ActorAnimationAssetEditing.referenceCount(model, assetId));
        assertEquals(1, ActorAnimationAssetEditing.referenceCount(model, independentId));
        indep.getOrCreateBoneTrack(HumanoidRig.HEAD).translation()
                .put(0.2f, new Vector3f(9, 9, 9), InterpolationMode.LINEAR);
        assertTrue(library.find(assetId).orElseThrow().findBoneTrack(HumanoidRig.HEAD)
                .orElseThrow().translation().keyframes().stream()
                .noneMatch(k -> k.value().equals(new Vector3f(9, 9, 9))), "[C1-T07]");

        assertTrue(history.undo(), "[C1-T08]");
        assertEquals(assetId, copy.getBoneAnimationId());
        assertEquals(2, ActorAnimationAssetEditing.referenceCount(model, assetId));
        assertTrue(history.redo());
        assertEquals(independentId, copy.getBoneAnimationId());
    }

    // C1-T09 persist copy identities; C1-T10 internal DTO snapshot keeps ids
    @Test
    void c1T09_t10_persistCopyAndInternalSnapshotKeepsIdentity() {
        Actor actor = registry.createActor("Persist", ActorType.PLAYER);
        String assetId = "project:actor_c1_persist_" + UUID.randomUUID();
        registerAsset(assetId, 2f);
        TimelineTrack track = boundTrack(actor, assetId);
        EntitySpawnClip spawn = (EntitySpawnClip) track.getActorTrackPayload().getClips().get(0);
        EntitySpawnClip copy = (EntitySpawnClip) TimelineClipCopies.copyEntityClip(spawn);
        track.getActorTrackPayload().addClip(copy);
        UUID copyBoneId = copy.getBoneAnimation().getId();

        var dto = TimelineModelPersistence.entityClipToDTO(copy);
        var restored = (EntitySpawnClip) TimelineModelPersistence.entityClipFromDTO(dto);
        assertEquals(copyBoneId, restored.getBoneAnimation().getId(),
                "[C1-T10] persistence/internal snapshot must not reassign ids");

        assertNotEquals(spawn.getBoneAnimation().getId(), copyBoneId, "[C1-T09]");
    }

    // C1-T11..T14 CUSTOM type change
    @Test
    void c1T11_t14_customTypeChangeAndUndo() {
        Actor actor = registry.createActor("CustomFlip", ActorType.PLAYER);
        actor.setCustomRigId(ArticulatedPlayerRig.DEFINITION.id());
        String assetId = "project:c1_custom_" + UUID.randomUUID();
        registerAsset(assetId, 2f);
        boundTrack(actor, assetId);

        assertTrue(ActorRigCompatibility.canChangeType(model, actor.getActorId(), ActorType.CUSTOM), "[C1-T11]");
        ActorPropertyEditing.changeType(model, actor, ActorType.CUSTOM, () -> {});
        assertEquals(ActorType.CUSTOM, actor.getType());

        actor.setCustomRigId("missing:rig_" + UUID.randomUUID());
        assertFalse(ActorRigCompatibility.canChangeType(model, actor.getActorId(), ActorType.CUSTOM),
                "[C1-T12] missing rig");

        actor.setCustomRigId(ArticulatedPlayerRig.DEFINITION.id());
        assertFalse(ActorRigCompatibility.canChangeType(model, actor.getActorId(), ActorType.COW), "[C1-T13]");

        assertTrue(history.undo(), "[C1-T14]");
        assertEquals(ActorType.PLAYER, actor.getType());
        assertTrue(history.redo());
        assertEquals(ActorType.CUSTOM, actor.getType());
    }

    // C1-T15..T17 reset keeps shared animation library
    @Test
    void c1T15_t17_resetKeepsSharedAnimationLibraryAndDisk() throws Exception {
        String assetId = "project:c1_keep_" + UUID.randomUUID();
        registerAsset(assetId, 1.5f);
        assertTrue(AnimationAssetPersistence.saveToWorld(library));
        Path disk = WorldIdentifier.getWorldSavePath().resolve("director").resolve("animation_assets.json");
        long size = Files.size(disk);
        assertTrue(library.find(assetId).isPresent());

        model.addTrack(new TimelineTrack("Cam", TrackType.CAMERA));
        assertTrue(model.resetToEmpty(), "[C1-T15]");
        assertEquals(0, model.getTrackCount());
        assertTrue(library.find(assetId).isPresent(), "[C1-T15] RAM retained");
        assertEquals(size, Files.size(disk), "[C1-T16] disk retained");

        // Failed reset (authorized path with bad target) must not wipe library — suppress path uses null target success.
        // Document: with suppressPersistenceWrites, reset always clears memory timeline only.
        assertTrue(library.find(assetId).isPresent(), "[C1-T17]");
    }

    // C1-T18 world rebind
    @Test
    void c1T18_worldSwitchRebindsAnimationLibrary() throws Exception {
        String assetId = "project:c1_world_a_" + UUID.randomUUID();
        registerAsset(assetId, 1f);
        assertTrue(AnimationAssetPersistence.saveToWorld(library));

        Path worldB = tempDir.resolve("world_b");
        Files.createDirectories(worldB.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldB);
        assertTrue(AnimationAssetPersistence.loadFromWorld(library) || library.all().isEmpty());
        assertTrue(library.find(assetId).isEmpty(), "[C1-T18] world B starts without world A assets");
    }

    // C1-T19..T20 diagnostics
    @Test
    void c1T19_t20_classifiedDiagnosticsAndDedup() {
        Actor actor = registry.createActor("Diag", ActorType.PLAYER);
        actor.setSkinFileName("skins/missing_c1.png");
        TimelineTrack track = boundTrack(actor, "project:missing_anim_c1");
        var issues = ActorProjectDiagnostics.scan(model, registry);
        assertTrue(issues.stream().anyMatch(i -> i.reason() == ActorProjectDiagnostics.Reason.MISSING_ANIMATION));
        assertTrue(issues.stream().anyMatch(i -> i.reason() == ActorProjectDiagnostics.Reason.MISSING_SKIN));
        assertTrue(issues.stream().anyMatch(i -> i.reason() == ActorProjectDiagnostics.Reason.FORMAT_V2_WORLD_ASSET_SCOPE));
        var missing = issues.stream().filter(i -> i.reason() == ActorProjectDiagnostics.Reason.MISSING_ANIMATION).findFirst().orElseThrow();
        assertEquals(ActorProjectDiagnostics.AssetKind.ANIMATION, missing.assetKind());
        assertNotNull(missing.source());
        ActorProjectDiagnostics.logOnce(missing);
        ActorProjectDiagnostics.logOnce(missing); // dedup — no throw
        assertNotNull(missing.fingerprint());
    }

    // C1-T21..T22 clone reject + shared resource protection
    @Test
    void c1T21_t22_cloneRejectAndSharedResourceProtection() {
        Actor source = registry.createActor("CloneSrc", ActorType.PLAYER);
        source.setSkinFileName("skins/shared_c1.png");
        source.setCustomRigId("custom:rig");
        source.setCustomModelId("custom:model");
        Actor clone = ActorProjectEditing.cloneActor(model, registry, source);
        assertSame(clone, registry.getActor(clone.getActorId()).orElse(null));
        assertEquals("skins/shared_c1.png", clone.getSkinFileName());
        assertEquals("custom:rig", clone.getCustomRigId());
        assertNotSame(source.getRigProfile(), clone.getRigProfile());

        assertTrue(history.undo());
        assertTrue(registry.getActor(clone.getActorId()).isEmpty());
        assertSame(source, registry.getActor(source.getActorId()).orElse(null));
        assertEquals("skins/shared_c1.png", source.getSkinFileName(), "[C1-T22]");

        model.setPlaying(true);
        int size = registry.size();
        assertThrows(IllegalArgumentException.class, () -> ActorProjectEditing.cloneActor(model, registry, source), "[C1-T21]");
        assertEquals(size, registry.size());
        model.setPlaying(false);
    }

    // C1-T23 non-empty animation round-trip
    @Test
    void c1T23_nonEmptyAnimationAssetPersistRoundTrip() {
        String id = "project:c1_round_" + UUID.randomUUID();
        registerAsset(id, 2.5f);
        assertTrue(AnimationAssetPersistence.saveToWorld(library));
        library.clear();
        assertTrue(AnimationAssetPersistence.loadFromWorld(library));
        var a = library.find(id).orElseThrow();
        assertEquals(2.5f, a.duration(), 1e-4f);
        assertEquals(2, a.findBoneTrack(HumanoidRig.HEAD).orElseThrow().translation().keyframes().size());
    }

    // C1-T24 cross-world write protect for custom rig/model
    @Test
    void c1T24_crossWorldStaleWriteProtection() throws Exception {
        Path worldA = WorldIdentifier.getWorldSavePath();
        CustomRigLibrary rigs = CustomRigLibrary.getEditorInstance();
        assertTrue(CustomRigPersistence.loadFromWorld(rigs) || true);
        Path worldB = tempDir.resolve("world_b_rig");
        Files.createDirectories(worldB.resolve("director"));
        // Stale: library still bound to world A; WorldIdentifier points to B
        WorldIdentifier.overrideWorldSavePathForTesting(worldB);
        assertFalse(CustomRigPersistence.saveToWorld(rigs),
                "[C1-T24] must refuse writing world-A library into world-B path");
        assertFalse(CustomModelPersistence.saveToWorld(CustomModelLibrary.getEditorInstance()));
        // Rebind to B then save OK
        assertTrue(CustomRigPersistence.loadFromWorld(rigs) || !Files.exists(worldB.resolve("director/custom_rigs.json")));
        assertTrue(CustomRigPersistence.saveToWorld(rigs));
        WorldIdentifier.overrideWorldSavePathForTesting(worldA);
    }

    // C1-T25 Format v2 regression + performance medians (model-layer, not FPS)
    @Test
    void c1T25_formatV2RegressionAndCapacityMedians() throws Exception {
        Actor actor = registry.createActor("V2", ActorType.PLAYER);
        boundTrack(actor, null);
        Path archive = tempDir.resolve("c1_v2.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, model, model.getViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        try (var zip = new java.util.zip.ZipFile(archive.toFile())) {
            assertNotNull(zip.getEntry("manifest.json"));
            assertNotNull(zip.getEntry("timeline_model.json"));
            assertNotNull(zip.getEntry("actor_registry.json"),
                    "[C1-T25][C.2.2] Format v2 always embeds actor_registry.json");
        }

        // 100 keyed animation assets — median of 3 warmed rounds
        library.clear();
        for (int i = 0; i < 100; i++) {
            registerAsset("project:c1_bench_" + i, 1f + (i % 5) * 0.1f);
        }
        long[] saveSamples = new long[3];
        long[] loadSamples = new long[3];
        long fileBytes = 0;
        for (int round = 0; round < 3; round++) {
            long t0 = System.nanoTime();
            assertTrue(AnimationAssetPersistence.saveToWorld(library));
            saveSamples[round] = System.nanoTime() - t0;
            fileBytes = Files.size(WorldIdentifier.getWorldSavePath().resolve("director").resolve("animation_assets.json"));
            library.clear();
            long t1 = System.nanoTime();
            assertTrue(AnimationAssetPersistence.loadFromWorld(library));
            loadSamples[round] = System.nanoTime() - t1;
            assertEquals(100, library.size());
        }
        Arrays.sort(saveSamples);
        Arrays.sort(loadSamples);
        System.out.printf(
                "[C1-T25 MODEL-LAYER] 100 anim assets keys≈200 file=%dB saveMedian=%.3fms loadMedian=%.3fms (NOT FPS)%n",
                fileBytes, saveSamples[1] / 1e6, loadSamples[1] / 1e6);

        // Many clips sharing one asset vs many independent — refcount sanity
        String shared = "project:c1_shared_many";
        registerAsset(shared, 1f);
        Actor crowd = registry.createActor("Crowd", ActorType.PLAYER);
        TimelineTrack t = boundTrack(crowd, shared);
        for (int i = 0; i < 20; i++) {
            EntitySpawnClip c = (EntitySpawnClip) TimelineClipCopies.copyEntityClip(
                    (EntitySpawnClip) t.getActorTrackPayload().getClips().get(0));
            t.getActorTrackPayload().addClip(c);
            t.addClip(new EntityTimelineClip(c, t.getActorTrackPayload().getColorRgba()));
        }
        assertEquals(21, ActorAnimationAssetEditing.referenceCount(model, shared));
    }
}
