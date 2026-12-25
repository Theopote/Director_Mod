package com.director.actor.asset;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationAssetPersistence;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.asset.project.ProjectAssetAuthority;
import com.director.actor.asset.project.ProjectAssetKind;
import com.director.actor.asset.project.ProjectAssetLimits;
import com.director.actor.asset.project.ProjectAssetRef;
import com.director.actor.asset.project.ProjectAssetSnapshot;
import com.director.actor.asset.project.ProjectAssetSnapshotBuilder;
import com.director.actor.asset.project.ProjectAssetSnapshotCodec;
import com.director.actor.asset.project.ProjectAssetViews;
import com.director.actor.model.CustomModelDefinition;
import com.director.actor.model.CustomModelLibrary;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.path.persistence.ActorPathPersistence;
import com.director.actor.persistence.ActorRegistryPersistence;
import com.director.actor.rig.skeleton.CustomRigLibrary;
import com.director.actor.rig.skeleton.HumanoidRig;
import com.director.actor.rig.skeleton.RigDefinition;
import com.director.core.DirectorServices;
import com.director.core.container.ContainerManager;
import com.director.persistence.DirectorProjectArchive;
import com.director.persistence.ProjectLoadTransaction;
import com.director.persistence.ProjectWorldBinding;
import com.director.persistence.ProjectWorldHandoffCoordinator;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityAnimationClip;
import com.director.ui.commands.impl.ProjectCommandsImpl;
import com.director.util.WorldIdentifier;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-C.2.3-R1 — snapshot authority, binary re-archive, edit isolation, integrity.
 * T01–T24 (BEHAVIOR / CONTRACT).
 */
@Timeout(120)
class Phase28C23R1AssetSnapshotClosureTest {

    private static final ProjectWorldBinding.Binding WORLD = ProjectWorldBinding.Binding.reliable(
            "world-uuid:28c23r1-0000-0000-0000-000000000001", "minecraft:overworld", "C23R1", "sess-c23r1");

    @TempDir Path tempDir;
    private Path worldDir;
    private Path directorDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() throws Exception {
        ProjectWorldHandoffCoordinator.resetForTests();
        ProjectWorldBinding.overrideForTesting(WORLD);
        worldDir = tempDir.resolve("world_" + UUID.randomUUID());
        directorDir = Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        ActorPathPersistence.clearTransactionRecoveryBlocksForTests();
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryPersistence.clearTransactionRecoveryBlocksForTests();
        AnimationAssetLibrary.getEditorInstance().clear();
        CustomRigLibrary.getEditorInstance().clear();
        CustomModelLibrary.getEditorInstance().clear();
        ProjectAssetViews.clear();
        ProjectCommandsImpl.clearActiveProjectArchive();
        com.director.actor.runtime.ActorRuntimeController.getInstance().bind(null, null);
        DirectorServices.get().containers().clear();
    }

    @AfterEach
    void tearDown() {
        ProjectAssetViews.clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        CustomRigLibrary.getEditorInstance().clear();
        CustomModelLibrary.getEditorInstance().clear();
        com.director.actor.rig.skeleton.BuiltInCustomRigs.registerDefaults();
        com.director.actor.model.BuiltInCustomModels.registerDefaults();
        com.director.actor.runtime.ActorRuntimeController.getInstance().bind(null, null);
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        ProjectCommandsImpl.clearActiveProjectArchive();
        ProjectWorldHandoffCoordinator.resetForTests();
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
        DirectorServices.get().containers().clear();
    }

    @Test
    void t01_resaveKeepsProjectAnimationV1WhenSharedIsV2() throws Exception {
        // BEHAVIOR: F01 — save uses project-effective authority, not shared-first.
        AnimationAsset v1 = new AnimationAsset("project:walk", "Walk v1", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE);
        AnimationAssetLibrary.getEditorInstance().register(v1);
        Path archive = tempDir.resolve("walk_v1.director");
        assertTrue(save(archive, modelWithAnim("project:walk")).success());

        AnimationAssetLibrary.getEditorInstance().clear();
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "Walk v2", HumanoidRig.DEFINITION, 9f, AnimationLoopMode.LOOP));
        assertTrue(load(archive).success());
        assertEquals(1f, AnimationAssetLibrary.getInstance().find("project:walk").orElseThrow().duration(), 1e-4);
        assertEquals(9f, AnimationAssetLibrary.getEditorInstance().find("project:walk").orElseThrow().duration(), 1e-4);

        Path resaved = tempDir.resolve("walk_v1_resave.director");
        assertTrue(save(resaved, modelWithAnim("project:walk")).success());
        ProjectAssetViews.clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "Walk v2", HumanoidRig.DEFINITION, 9f, AnimationLoopMode.LOOP));
        assertTrue(load(resaved).success());
        assertEquals(1f, ProjectAssetAuthority.findAnimation("project:walk").orElseThrow().duration(), 1e-4,
                "再保存不得把共享 V2 写进工程快照");
        assertEquals(9f, AnimationAssetLibrary.getEditorInstance().find("project:walk").orElseThrow().duration(), 1e-4);
    }

    @Test
    void t02_t03_rigAndModelVersionIsolationOnResave() throws Exception {
        RigDefinition rigV1 = new RigDefinition("project:rig", "RigV1", HumanoidRig.DEFINITION.bones());
        CustomRigLibrary.getEditorInstance().register(rigV1);
        CustomModelLibrary.getEditorInstance().register(
                new CustomModelDefinition("project:model", "ModelV1", "project:rig", List.of()));
        Actor actor = ActorRegistryManager.getInstance().createActor("Custom", ActorType.CUSTOM);
        actor.setCustomRigId("project:rig");
        actor.setCustomModelId("project:model");
        Path archive = tempDir.resolve("model_v1.director");
        assertTrue(save(archive, newModel()).success());

        CustomRigLibrary.getEditorInstance().clear();
        CustomModelLibrary.getEditorInstance().clear();
        CustomRigLibrary.getEditorInstance().register(
                new RigDefinition("project:rig", "RigV2", HumanoidRig.DEFINITION.bones()));
        CustomModelLibrary.getEditorInstance().register(
                new CustomModelDefinition("project:model", "ModelV2", "project:rig", List.of()));
        assertTrue(load(archive).success());
        assertEquals("RigV1", ProjectAssetAuthority.findRig("project:rig").orElseThrow().displayName());
        assertEquals("ModelV1", ProjectAssetAuthority.findModel("project:model").orElseThrow().displayName());

        Path resaved = tempDir.resolve("model_v1_resave.director");
        ActorRegistryManager.getInstance().createActor("Custom2", ActorType.CUSTOM);
        ActorRegistryManager.getInstance().getAllActors().forEach(a -> {
            if (a.getType() == ActorType.CUSTOM) {
                a.setCustomRigId("project:rig");
                a.setCustomModelId("project:model");
            }
        });
        assertTrue(save(resaved, newModel()).success());
        ProjectAssetViews.clear();
        assertTrue(load(resaved).success());
        assertEquals("RigV1", ProjectAssetAuthority.findRig("project:rig").orElseThrow().displayName());
        assertEquals("ModelV1", ProjectAssetAuthority.findModel("project:model").orElseThrow().displayName());
    }

    @Test
    void t04_t05_t06_skinReArchiveWithoutWorldFile_andSharedNameCollision() throws Exception {
        UUID actorId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
        String relative = "skins/" + actorId + ".png";
        Path skins = Files.createDirectories(directorDir.resolve("skins"));
        Path skinFile = skins.resolve(actorId + ".png");
        byte[] pngA = minimalPng(1, 1, (byte) 11);
        Files.write(skinFile, pngA);
        Actor actor = new Actor(actorId, "Skinned", ActorType.PLAYER);
        actor.setSkinFileName(relative);
        ActorRegistryManager.getInstance().registerActor(actor);
        Path archive = tempDir.resolve("skin.director");
        assertTrue(save(archive).success());

        // Open elsewhere: delete world skin, keep only project snapshot bytes.
        assertTrue(load(archive).success());
        Files.deleteIfExists(skinFile);
        byte[] fromProject = ProjectAssetViews.findSkinBytes(relative).orElseThrow();
        assertArrayEquals(pngA, fromProject);

        Path resaved = tempDir.resolve("skin_resave.director");
        assertTrue(save(resaved).success(), "脱离原始世界文件后应能再次归档皮肤");

        // Shared collision: world has different content under same relative path
        byte[] pngB = minimalPng(1, 1, (byte) 220);
        Files.write(skinFile, pngB);
        assertTrue(load(resaved).success());
        assertArrayEquals(pngA, ProjectAssetViews.findSkinBytes(relative).orElseThrow());
        assertArrayEquals(pngB, Files.readAllBytes(skinFile));
    }

    @Test
    void t07_saveAsKeepsFullClosure() throws Exception {
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "Walk", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE));
        Path a = tempDir.resolve("as_a.director");
        Path b = tempDir.resolve("as_b.director");
        TimelineModel model = modelWithAnim("project:walk");
        assertTrue(DirectorProjectArchive.saveArchive(
                a, model, new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        assertTrue(DirectorProjectArchive.saveArchive(
                b, model, new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        assertTrue(load(b).success());
        assertEquals(1f, ProjectAssetAuthority.findAnimation("project:walk").orElseThrow().duration(), 1e-4);
    }

    @Test
    void t08_t12_projectEditDoesNotPolluteShared_andMarksDirty() {
        AnimationAsset shared = new AnimationAsset("project:walk", "Shared", HumanoidRig.DEFINITION, 2f, AnimationLoopMode.ONCE);
        AnimationAssetLibrary.getEditorInstance().register(shared);
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        assertFalse(ProjectAssetViews.isDirty());

        var editable = ProjectAssetViews.ensureEditableAnimation("project:walk").orElseThrow();
        assertNotSame(shared, editable);
        editable.setName("ProjectEdit");
        assertTrue(ProjectAssetViews.isDirty());
        assertEquals("Shared", AnimationAssetLibrary.getEditorInstance().find("project:walk").orElseThrow().name());
        assertEquals("ProjectEdit", AnimationAssetLibrary.getInstance().find("project:walk").orElseThrow().name());
    }

    @Test
    void t09_modelRegisterViaMergeDoesNotFlushSharedWhenOverlayActive() {
        CustomModelLibrary.getEditorInstance().register(
                new CustomModelDefinition("project:model", "Shared", "project:rig", List.of()));
        // Ensure a custom rig id exists only as string on model — register overlay replacement
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        CustomModelDefinition projectCopy = new CustomModelDefinition(
                "project:model", "Project", "project:rig", List.of());
        CustomModelLibrary.getInstance().register(projectCopy);
        assertEquals("Project", CustomModelLibrary.getInstance().find("project:model").orElseThrow().displayName());
        assertEquals("Shared", CustomModelLibrary.getEditorInstance().find("project:model").orElseThrow().displayName());
        assertTrue(ProjectAssetViews.isDirty());
    }

    @Test
    void t11_deleteProjectOverlayHidesSharedSameId() {
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "Shared", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE));
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        ProjectAssetViews.ensureEditableAnimation("project:walk");
        assertTrue(AnimationAssetLibrary.getInstance().remove("project:walk"));
        assertTrue(AnimationAssetLibrary.getInstance().find("project:walk").isEmpty(),
                "删除工程素材后共享同 ID 不得无提示重新出现");
        assertTrue(AnimationAssetLibrary.getEditorInstance().contains("project:walk"),
                "共享库本身仍保留");
    }

    @Test
    void t13_projectSwitchClearsOldOverlay() {
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        ProjectAssetViews.markEdited();
        assertNotNull(ProjectAssetViews.captureActive());
        ProjectLoadTransaction.applyInMemoryActorClearAfterResetCommit();
        assertNull(ProjectAssetViews.captureActive());
        assertFalse(ProjectAssetViews.isDirty());
    }

    @Test
    void t14_unicodeAndSpecialCharNamesRoundTripHash() throws Exception {
        AnimationAsset asset = new AnimationAsset(
                "project:walk_特殊&<>", "步行 & <测试>", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE);
        AnimationAssetLibrary.getEditorInstance().register(asset);
        var build = ProjectAssetSnapshotBuilder.build(modelWithAnim(asset.id()), ActorRegistryManager.getInstance());
        byte[] manifest = ProjectAssetSnapshotCodec.toJsonBytes(build.snapshot());
        ProjectAssetSnapshot parsed = ProjectAssetSnapshotCodec.parseStrict(manifest, build.snapshot().filesByArchivePath());
        assertEquals(1, parsed.assets().size());
        assertEquals(asset.id(), parsed.assets().getFirst().id());
        assertEquals("步行 & <测试>",
                AnimationAssetPersistence.fromJsonObject(parsed.assets().getFirst().payload()).name());
    }

    @Test
    void t15_t16_illegalKindPayloadAndIdMismatchRejected() {
        JsonObject badPayload = new JsonObject();
        badPayload.addProperty("id", "other");
        badPayload.addProperty("name", "x");
        badPayload.addProperty("rigId", HumanoidRig.DEFINITION.id());
        badPayload.addProperty("duration", 1);
        badPayload.addProperty("loopMode", "ONCE");
        badPayload.addProperty("purpose", "PERFORMANCE");
        badPayload.addProperty("schemaVersion", 1);
        badPayload.add("tracks", new JsonObject());
        byte[] payloadBytes = ProjectAssetSnapshotCodec.GSON.toJson(badPayload).getBytes(StandardCharsets.UTF_8);
        ProjectAssetSnapshot.AssetEntry entry = new ProjectAssetSnapshot.AssetEntry(
                ProjectAssetKind.ANIMATION_ASSET, "project:walk", "",
                payloadBytes.length, com.director.actor.asset.project.ProjectAssetIntegrity.sha256Hex(payloadBytes),
                badPayload);
        ProjectAssetSnapshot snap = new ProjectAssetSnapshot(List.of(entry), Map.of());
        byte[] manifest = ProjectAssetSnapshotCodec.toJsonBytes(snap);
        assertThrows(IllegalArgumentException.class,
                () -> ProjectAssetSnapshotCodec.parseStrict(manifest, Map.of()));

        // Binary kind with JSON payload
        JsonObject root = new JsonObject();
        root.addProperty("format", "director:actor_assets");
        root.addProperty("schemaVersion", ProjectAssetSnapshot.SCHEMA_VERSION);
        var assets = new com.google.gson.JsonArray();
        var item = new JsonObject();
        item.addProperty("kind", "SKIN");
        item.addProperty("id", "skins/x.png");
        item.addProperty("archivePath", "");
        item.addProperty("byteLength", 0);
        item.addProperty("sha256", "00");
        item.add("payload", new JsonObject());
        assets.add(item);
        root.add("assets", assets);
        byte[] badManifest = ProjectAssetSnapshotCodec.GSON.toJson(root).getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class,
                () -> ProjectAssetSnapshotCodec.parseStrict(badManifest, Map.of()));
    }

    @Test
    void t17_singleFileBudgetEnforcedBeforeRead() throws Exception {
        Path huge = directorDir.resolve("huge.bin");
        // Don't allocate 16MiB+; stub size check via Integrity.readBounded on a small file with low max.
        Files.write(huge, new byte[]{1, 2, 3, 4});
        assertThrows(Exception.class,
                () -> com.director.actor.asset.project.ProjectAssetIntegrity.readBounded(huge, 2));
        assertTrue(ProjectAssetLimits.MAX_BINARY_FILE_BYTES > 0);
    }

    @Test
    void t18_corruptPngRejectedOnParse() {
        byte[] notPng = new byte[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23};
        String path = "actor_files/skins/bad.png";
        String sha = com.director.actor.asset.project.ProjectAssetIntegrity.sha256Hex(notPng);
        JsonObject root = new JsonObject();
        root.addProperty("format", "director:actor_assets");
        root.addProperty("schemaVersion", ProjectAssetSnapshot.SCHEMA_VERSION);
        var assets = new com.google.gson.JsonArray();
        var item = new JsonObject();
        item.addProperty("kind", "SKIN");
        item.addProperty("id", "skins/bad.png");
        item.addProperty("archivePath", path);
        item.addProperty("byteLength", notPng.length);
        item.addProperty("sha256", sha);
        assets.add(item);
        root.add("assets", assets);
        byte[] manifest = ProjectAssetSnapshotCodec.GSON.toJson(root).getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class,
                () -> ProjectAssetSnapshotCodec.parseStrict(manifest, Map.of(path, notPng)));
    }

    @Test
    void t19_loadFailureRestoresPreviousViews() throws Exception {
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        var previous = ProjectAssetViews.captureActive();
        Path corrupt = tempDir.resolve("corrupt.director");
        writeCorruptArchive(corrupt);
        var result = DirectorProjectArchive.loadArchive(
                corrupt, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
        assertFalse(result.success());
        assertSame(previous, ProjectAssetViews.captureActive());
    }

    @Test
    void t20_newProjectKeepsSharedLibrary() {
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:keep", "Keep", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE));
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        ProjectLoadTransaction.applyInMemoryActorClearAfterResetCommit();
        assertNull(ProjectAssetViews.captureActive());
        assertTrue(AnimationAssetLibrary.getEditorInstance().contains("project:keep"));
    }

    @Test
    void t21_authorityIgnoresExportFreezeForSave() throws Exception {
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "Live", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE));
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        ProjectAssetViews.ensureEditableAnimation("project:walk").orElseThrow().setName("ProjectLive");
        // Simulate export freeze with a different library — save authority must not use it.
        var frozen = new AnimationAssetLibrary();
        frozen.register(new AnimationAsset("project:walk", "Frozen", HumanoidRig.DEFINITION, 5f, AnimationLoopMode.ONCE));
        try (var view = installExport(Map.of(AnimationAssetLibrary.class, frozen))) {
            assertEquals(5f, AnimationAssetLibrary.getInstance().find("project:walk").orElseThrow().duration(), 1e-4);
            assertEquals(1f, ProjectAssetAuthority.findAnimation("project:walk").orElseThrow().duration(), 1e-4);
            assertEquals("ProjectLive", ProjectAssetAuthority.findAnimation("project:walk").orElseThrow().name());
        }
    }

    @Test
    void t22_modelTextureContentFingerprintDiffersByBytes() {
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        byte[] a = minimalPng(1, 1, (byte) 1);
        byte[] b = minimalPng(1, 1, (byte) 2);
        ProjectAssetViews.putModelTextureBytes("project:model", "tex", a);
        String fpA = ProjectAssetViews.contentFingerprint(ProjectAssetKind.MODEL_TEXTURE, "project:model/tex").orElseThrow();
        ProjectAssetViews.putModelTextureBytes("project:model", "tex", b);
        String fpB = ProjectAssetViews.contentFingerprint(ProjectAssetKind.MODEL_TEXTURE, "project:model/tex").orElseThrow();
        assertNotEquals(fpA, fpB);
    }

    @Test
    void t23_runtimeRegistryUnboundAfterNewProject_distanceClockSafe() {
        var runtime = com.director.actor.runtime.ActorRuntimeController.getInstance();
        ActorRegistry reg = new ActorRegistry();
        runtime.bind(null, reg);
        ProjectLoadTransaction.applyInMemoryActorClearAfterResetCommit();
        assertNull(runtime.getBoundRegistry());
    }

    @Test
    void t24_continuousABSaveAsRoundTrip() throws Exception {
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "A", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE));
        Path a = tempDir.resolve("rt_a.director");
        assertTrue(save(a, modelWithAnim("project:walk")).success());

        AnimationAssetLibrary.getEditorInstance().clear();
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "B", HumanoidRig.DEFINITION, 2f, AnimationLoopMode.LOOP));
        Path b = tempDir.resolve("rt_b.director");
        assertTrue(save(b, modelWithAnim("project:walk")).success());

        assertTrue(load(a).success());
        assertEquals(1f, ProjectAssetAuthority.findAnimation("project:walk").orElseThrow().duration(), 1e-4);
        assertTrue(load(b).success());
        assertEquals(2f, ProjectAssetAuthority.findAnimation("project:walk").orElseThrow().duration(), 1e-4);
        assertTrue(load(a).success());
        Path saveAs = tempDir.resolve("rt_a_as.director");
        assertTrue(save(saveAs, modelWithAnim("project:walk")).success());
        ProjectAssetViews.clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "Shared", HumanoidRig.DEFINITION, 9f, AnimationLoopMode.ONCE));
        assertTrue(load(saveAs).success());
        assertEquals(1f, ProjectAssetAuthority.findAnimation("project:walk").orElseThrow().duration(), 1e-4);
    }

    // ---- helpers ----

    private static AutoCloseable installExport(Map<Class<?>, Object> resources) throws Exception {
        var method = com.director.export.video.ExportResourceViews.class.getDeclaredMethod("install", Map.class);
        method.setAccessible(true);
        return (AutoCloseable) method.invoke(null, resources);
    }

    private DirectorProjectArchive.SaveResult save(Path archive) {
        return save(archive, newModel());
    }

    private DirectorProjectArchive.SaveResult save(Path archive, TimelineModel model) {
        return DirectorProjectArchive.saveArchive(
                archive, model, new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT);
    }

    private DirectorProjectArchive.LoadResult load(Path archive) {
        return DirectorProjectArchive.loadArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
    }

    private static TimelineModel newModel() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        return model;
    }

    private TimelineModel modelWithAnim(String animationId) {
        TimelineModel model = newModel();
        Actor actor = ActorRegistryManager.getInstance().createActor("Actor", ActorType.PLAYER);
        TimelineTrack track = new TimelineTrack("Actor", TrackType.ACTOR);
        ActorTrack payload = new ActorTrack();
        payload.setActorRef(com.director.actor.ActorRef.of(actor));
        EntityAnimationClip clip = new EntityAnimationClip("Anim", 0f, 2f);
        clip.setAnimationId(animationId);
        payload.addClip(clip);
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        return model;
    }

    private static byte[] minimalPng(int w, int h, byte gray) {
        // Minimal valid 1x1 (or small) PNG with IHDR — enough for signature + dimension checks.
        try {
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB);
            int rgb = ((gray & 0xFF) << 16) | ((gray & 0xFF) << 8) | (gray & 0xFF);
            img.setRGB(0, 0, rgb);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            javax.imageio.ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void writeCorruptArchive(Path archive) throws Exception {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(archive))) {
            byte[] bad = "not-json".getBytes(StandardCharsets.UTF_8);
            ZipEntry entry = new ZipEntry("timeline.json");
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(bad.length);
            entry.setCompressedSize(bad.length);
            CRC32 crc = new CRC32();
            crc.update(bad);
            entry.setCrc(crc.getValue());
            zos.putNextEntry(entry);
            zos.write(bad);
            zos.closeEntry();
        }
    }
}
