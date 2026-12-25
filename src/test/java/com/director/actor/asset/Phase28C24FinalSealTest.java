package com.director.actor.asset;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.asset.project.ProjectAssetAccessException;
import com.director.actor.asset.project.ProjectAssetAuthority;
import com.director.actor.asset.project.ProjectAssetBinaryBundle;
import com.director.actor.asset.project.ProjectAssetDiagnosis;
import com.director.actor.asset.project.ProjectAssetKind;
import com.director.actor.asset.project.ProjectAssetLimits;
import com.director.actor.asset.project.ProjectAssetRef;
import com.director.actor.asset.project.ProjectAssetSnapshot;
import com.director.actor.asset.project.ProjectAssetSnapshotBuilder;
import com.director.actor.asset.project.ProjectAssetSnapshotCodec;
import com.director.actor.asset.project.ProjectAssetViews;
import com.director.actor.model.CustomModelDefinition;
import com.director.actor.model.CustomModelLibrary;
import com.director.actor.model.texture.CustomModelTexturePaths;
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
import com.director.timeline.model.TimelineViewportState;
import com.director.ui.commands.impl.ProjectCommandsImpl;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.util.WorldIdentifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Phase 2.8-C.2.4-Final seal — F01–F05 / T01–T12.
 * Evidence: BEHAVIOR unless marked PARTIAL / MANUAL_REQUIRED.
 */
@Timeout(180)
class Phase28C24FinalSealTest {

    private static final ProjectWorldBinding.Binding WORLD = ProjectWorldBinding.Binding.reliable(
            "world-uuid:28c24f-0000-0000-0000-000000000001", "minecraft:overworld", "C24F", "sess-c24f");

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
        ActorPathLibraryManager.replaceAllInMemory(java.util.List.of());
        ActorPathPersistence.clearTransactionRecoveryBlocksForTests();
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryPersistence.clearTransactionRecoveryBlocksForTests();
        AnimationAssetLibrary.getEditorInstance().clear();
        CustomRigLibrary.getEditorInstance().clear();
        CustomModelLibrary.getEditorInstance().clear();
        ProjectAssetViews.clear();
        ProjectCommandsImpl.clearActiveProjectArchive();
        com.director.actor.runtime.ActorRuntimeController.getInstance().bind(null, null);
        TimelineCommandBridge.bind(new TimelineCommandHistory());
        DirectorServices.get().containers().clear();
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        ProjectAssetViews.clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        CustomRigLibrary.getEditorInstance().clear();
        CustomModelLibrary.getEditorInstance().clear();
        com.director.actor.rig.skeleton.BuiltInCustomRigs.registerDefaults();
        com.director.actor.model.BuiltInCustomModels.registerDefaults();
        com.director.actor.runtime.ActorRuntimeController.getInstance().bind(null, null);
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorPathLibraryManager.replaceAllInMemory(java.util.List.of());
        ProjectCommandsImpl.clearActiveProjectArchive();
        ProjectWorldHandoffCoordinator.resetForTests();
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
        DirectorServices.get().containers().clear();
    }

    @Test
    void t01_sharedSkinPathSecurityRefusesArchive() {
        // BEHAVIOR F01 — illegal relative path classified as SECURITY, save refuses
        var ex = assertThrows(ProjectAssetAccessException.class,
                () -> ProjectAssetAuthority.findSkinBytesForSave("../escape.png"));
        assertEquals(ProjectAssetAccessException.Kind.SECURITY, ex.kind());

        UUID actorId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
        Actor actor = new Actor(actorId, "BadSkin", ActorType.PLAYER);
        actor.setSkinFileName("../escape.png");
        ActorRegistryManager.getInstance().registerActor(actor);
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        ProjectAssetViews.markEdited();
        assertTrue(ProjectAssetViews.isDirty());

        Path archive = tempDir.resolve("sec_skin.director");
        var result = save(archive);
        assertFalse(result.success(), "安全违规必须拒绝归档: " + result.errorMessage());
        assertTrue(ProjectAssetViews.isDirty(), "保存失败不得清除 Dirty");
        assertFalse(Files.exists(archive), "失败不得写出工程包");
    }

    @Test
    void t02_sharedModelTexturePathSecurityRefusesArchive() throws Exception {
        // BEHAVIOR F01 — symlink escape on shared texture refuses save
        CustomRigLibrary.getEditorInstance().register(
                new RigDefinition("project:rig", "Rig", HumanoidRig.DEFINITION.bones()));
        CustomModelLibrary.getEditorInstance().register(
                new CustomModelDefinition("project:model", "Model", "project:rig", java.util.List.of()));
        Path worldTexRoot = CustomModelTexturePaths.worldTextureRoot("project:model");
        assertNotNull(worldTexRoot);
        Files.createDirectories(worldTexRoot);
        Path outside = tempDir.resolve("outside_tex.png");
        Files.write(outside, minimalPng(2, 2, (byte) 9));
        Path link = worldTexRoot.resolve("diffuse.png");
        boolean linked = trySymlink(link, outside);
        assumeTrue(linked, "MANUAL_REQUIRED: 当前环境无法创建符号链接，跳过纹理 symlink 安全用例");

        Actor custom = ActorRegistryManager.getInstance().createActor("Custom", ActorType.CUSTOM);
        custom.setCustomModelId("project:model");
        custom.setCustomRigId("project:rig");

        var access = assertThrows(ProjectAssetAccessException.class,
                () -> ProjectAssetAuthority.findModelTextureBytesForSave("project:model", "diffuse"));
        assertEquals(ProjectAssetAccessException.Kind.SECURITY, access.kind());

        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        ProjectAssetViews.markEdited();
        Path archive = tempDir.resolve("sec_tex.director");
        assertFalse(save(archive).success());
        assertTrue(ProjectAssetViews.isDirty());
    }

    @Test
    void t03_sharedBinaryBudgetRefusesArchive() throws Exception {
        // BEHAVIOR F01 — oversized shared skin → BUDGET → refuse archive
        UUID actorId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
        String relative = "skins/" + actorId + ".png";
        Path skinFile = Files.createDirectories(directorDir.resolve("skins")).resolve(actorId + ".png");
        byte[] oversized = new byte[ProjectAssetLimits.MAX_BINARY_FILE_BYTES + 1];
        Files.write(skinFile, oversized);
        Actor actor = new Actor(actorId, "Huge", ActorType.PLAYER);
        actor.setSkinFileName(relative);
        ActorRegistryManager.getInstance().registerActor(actor);

        var access = assertThrows(ProjectAssetAccessException.class,
                () -> ProjectAssetAuthority.findSkinBytesForSave(relative));
        assertEquals(ProjectAssetAccessException.Kind.BUDGET, access.kind());

        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        ProjectAssetViews.markEdited();
        Path archive = tempDir.resolve("budget.director");
        assertFalse(save(archive).success());
        assertTrue(ProjectAssetViews.isDirty());
        assertFalse(Files.exists(archive));
    }

    @Test
    void t04_saveFailureKeepsPriorArchiveAndDirty() throws Exception {
        // BEHAVIOR F01 — prior good archive untouched; Dirty retained
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "Walk", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE));
        Path archive = tempDir.resolve("keep.director");
        assertTrue(save(archive, modelWithAnim("project:walk")).success());
        byte[] before = Files.readAllBytes(archive);
        long beforeSize = before.length;

        UUID actorId = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");
        Actor actor = new Actor(actorId, "Bad", ActorType.PLAYER);
        actor.setSkinFileName("../nope.png");
        ActorRegistryManager.getInstance().registerActor(actor);
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        ProjectAssetViews.markEdited();
        assertTrue(ProjectAssetViews.isDirty());

        assertFalse(save(archive).success());
        assertArrayEquals(before, Files.readAllBytes(archive));
        assertEquals(beforeSize, Files.size(archive));
        assertTrue(ProjectAssetViews.isDirty());
    }

    @Test
    void t05_staleAnimationAddIfAbsentRejected() {
        // BEHAVIOR F02
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        AnimationAssetLibrary stale = AnimationAssetLibrary.getInstance();
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        assertThrows(IllegalStateException.class, () -> stale.addIfAbsent(
                new AnimationAsset("project:a", "A", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE)));
    }

    @Test
    void t06_staleRigAddIfAbsentAndClearRejected() {
        // BEHAVIOR F02
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        CustomRigLibrary stale = CustomRigLibrary.getInstance();
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        assertThrows(IllegalStateException.class, () -> stale.addIfAbsent(
                new RigDefinition("project:rig", "R", HumanoidRig.DEFINITION.bones())));
        assertThrows(IllegalStateException.class, stale::clear);
    }

    @Test
    void t07_staleModelAddIfAbsentAndClearRejected() {
        // BEHAVIOR F02
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        CustomModelLibrary stale = CustomModelLibrary.getInstance();
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        assertThrows(IllegalStateException.class, () -> stale.addIfAbsent(
                new CustomModelDefinition("project:model", "M", "project:rig", java.util.List.of())));
        assertThrows(IllegalStateException.class, stale::clear);
    }

    @Test
    void t08_addIfAbsentInstallsDirtyListener() {
        // BEHAVIOR F02
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        AnimationAsset asset = new AnimationAsset(
                "project:new", "New", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE);
        assertTrue(AnimationAssetLibrary.getInstance().addIfAbsent(asset));
        ProjectAssetViews.clearDirty();
        assertFalse(ProjectAssetViews.isDirty());
        asset.setName("Renamed");
        assertTrue(ProjectAssetViews.isDirty(), "addIfAbsent 后编辑必须标记 Dirty");
    }

    @Test
    void t09_removedOrReplacedAnimationNoLongerDirties() {
        // BEHAVIOR F02
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        AnimationAsset first = new AnimationAsset(
                "project:walk", "First", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE);
        assertTrue(AnimationAssetLibrary.getInstance().addIfAbsent(first));
        AnimationAsset replacement = new AnimationAsset(
                "project:walk", "Second", HumanoidRig.DEFINITION, 2f, AnimationLoopMode.ONCE);
        AnimationAssetLibrary.getInstance().register(replacement);
        ProjectAssetViews.clearDirty();
        first.setName("StaleEdit");
        assertFalse(ProjectAssetViews.isDirty(), "被替换的旧对象不得再污染 Dirty");

        ProjectAssetViews.clearDirty();
        assertTrue(AnimationAssetLibrary.getInstance().remove("project:walk"));
        ProjectAssetViews.clearDirty();
        replacement.setName("AfterRemove");
        assertFalse(ProjectAssetViews.isDirty(), "已删除对象不得再污染 Dirty");
    }

    @Test
    void t10_textureCacheCorruptSameLengthRewritten() throws Exception {
        // BEHAVIOR F03
        CustomRigLibrary.getEditorInstance().register(
                new RigDefinition("project:rig", "Rig", HumanoidRig.DEFINITION.bones()));
        CustomModelLibrary.getEditorInstance().register(
                new CustomModelDefinition("project:model", "Model", "project:rig", java.util.List.of()));
        byte[] good = minimalPng(2, 2, (byte) 11);
        byte[] bad = minimalPng(2, 2, (byte) 99);
        assertEquals(good.length, bad.length);
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        ProjectAssetViews.putModelTextureBytes("project:model", "diffuse", good);

        Map<String, Path> first = CustomModelTexturePaths.loadEffective("project:model");
        Path cacheFile = first.get("diffuse");
        assertNotNull(cacheFile);
        Files.write(cacheFile, bad);
        assertArrayEquals(bad, Files.readAllBytes(cacheFile));

        Map<String, Path> second = CustomModelTexturePaths.loadEffective("project:model");
        assertArrayEquals(good, Files.readAllBytes(second.get("diffuse")),
                "同长度损坏缓存应被内容校验后重写");
    }

    @Test
    void t11_exportFreezeMissingStaysMissingWhenSharedAppears() throws Exception {
        // BEHAVIOR F04
        UUID actorId = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd");
        String relative = "skins/" + actorId + ".png";
        Actor actor = new Actor(actorId, "MissingSkin", ActorType.PLAYER);
        actor.setSkinFileName(relative);
        ActorRegistryManager.getInstance().registerActor(actor);

        var freeze = ProjectAssetBinaryBundle.captureForExport(newModel(), ActorRegistryManager.getInstance());
        assertTrue(freeze.skin(relative).isEmpty(), "导出开始时皮肤应缺失");

        try (var ignored = installExport(Map.of(ProjectAssetBinaryBundle.class, freeze))) {
            assertTrue(ProjectAssetViews.findSkinBytes(relative).isEmpty());
            Files.createDirectories(directorDir.resolve("skins"));
            Files.write(directorDir.resolve(relative.replace('/', java.io.File.separatorChar)),
                    minimalPng(1, 1, (byte) 55));
            assertTrue(ProjectAssetViews.findSkinBytes(relative).isEmpty(),
                    "导出期间新增共享文件不得改变冻结缺失结果");
            assertTrue(freeze.modelTextures().keySet().stream().noneMatch(k -> k.isBlank()));
        }
        // After export close, shared disk resolve resumes via save authority.
        assertArrayEquals(
                Files.readAllBytes(directorDir.resolve(relative.replace('/', java.io.File.separatorChar))),
                ProjectAssetAuthority.findSkinBytesForSave(relative).orElseThrow());
    }

    @Test
    void t24_perfCompare10_50_100() throws Exception {
        // PARTIAL — smoke timings only; no SLA. Assets: 1 shared animation.
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "Walk", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.LOOP));
        for (int n : new int[] {10, 50, 100}) {
            ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
            for (int i = 0; i < n; i++) {
                ActorRegistryManager.getInstance().createActor("A" + i, ActorType.PLAYER);
            }
            TimelineModel model = modelWithAnim("project:walk");
            Path archive = tempDir.resolve("perf_" + n + ".director");
            long t0 = System.nanoTime();
            assertTrue(save(archive, model).success());
            long saveMs = (System.nanoTime() - t0) / 1_000_000L;
            long size = Files.size(archive);
            t0 = System.nanoTime();
            assertTrue(load(archive).success());
            long loadMs = (System.nanoTime() - t0) / 1_000_000L;
            System.out.println("[C24F-PERF] actors=" + n
                    + " archiveBytes=" + size
                    + " saveMs=" + saveMs
                    + " loadMs=" + loadMs
                    + " assetEntries=" + (ProjectAssetViews.captureActive() == null
                    ? 0
                    : ProjectAssetViews.captureActive().snapshot().assets().size()));
        }
    }

    @Test
    void t12_suppressedValidationAndRoundTrip() throws Exception {
        // BEHAVIOR F05
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "Shared", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE));
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        ProjectAssetViews.ensureEditableAnimation("project:walk");
        assertTrue(AnimationAssetLibrary.getInstance().remove("project:walk"));

        Path archive = tempDir.resolve("suppressed.director");
        assertTrue(save(archive, newModel()).success());
        ProjectAssetViews.clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "Shared", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE));
        assertTrue(load(archive).success());
        assertTrue(AnimationAssetLibrary.getInstance().find("project:walk").isEmpty());

        assertThrows(IllegalArgumentException.class,
                () -> ProjectAssetSnapshotCodec.parseStrict(
                        suppressedManifest(ProjectAssetKind.ANIMATION_ASSET, "  "), Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> ProjectAssetSnapshotCodec.parseStrict(
                        suppressedManifest(ProjectAssetKind.SKIN, "skins/x.png"), Map.of()));

        AnimationAsset sample = new AnimationAsset(
                "project:walk", "W", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE);
        var payload = com.director.actor.animation.asset.AnimationAssetPersistence.toJsonObject(sample);
        byte[] pb = ProjectAssetSnapshotCodec.GSON.toJson(payload)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var root = new com.google.gson.JsonObject();
        root.addProperty("format", "director:actor_assets");
        root.addProperty("schemaVersion", ProjectAssetSnapshot.SCHEMA_VERSION);
        var assets = new com.google.gson.JsonArray();
        var anim = new com.google.gson.JsonObject();
        anim.addProperty("kind", "ANIMATION_ASSET");
        anim.addProperty("id", "project:walk");
        anim.addProperty("byteLength", pb.length);
        anim.addProperty("sha256", com.director.actor.asset.project.ProjectAssetIntegrity.sha256Hex(pb));
        anim.add("payload", payload);
        assets.add(anim);
        root.add("assets", assets);
        var suppressed = new com.google.gson.JsonArray();
        var s = new com.google.gson.JsonObject();
        s.addProperty("kind", "ANIMATION_ASSET");
        s.addProperty("id", "project:walk");
        suppressed.add(s);
        root.add("suppressed", suppressed);
        assertThrows(IllegalArgumentException.class,
                () -> ProjectAssetSnapshotCodec.parseStrict(
                        ProjectAssetSnapshotCodec.GSON.toJson(root)
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        Map.of()));

        root.add("assets", new com.google.gson.JsonArray());
        suppressed.add(s.deepCopy());
        assertThrows(IllegalArgumentException.class,
                () -> ProjectAssetSnapshotCodec.parseStrict(
                        ProjectAssetSnapshotCodec.GSON.toJson(root)
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        Map.of()));
        assertNotNull(ProjectAssetDiagnosis.security(
                new ProjectAssetRef(ProjectAssetKind.SKIN, "skins/x.png"), "x"));
    }

    private static byte[] suppressedManifest(ProjectAssetKind kind, String id) {
        var root = new com.google.gson.JsonObject();
        root.addProperty("format", "director:actor_assets");
        root.addProperty("schemaVersion", ProjectAssetSnapshot.SCHEMA_VERSION);
        root.add("assets", new com.google.gson.JsonArray());
        var suppressed = new com.google.gson.JsonArray();
        var s = new com.google.gson.JsonObject();
        s.addProperty("kind", kind.name());
        s.addProperty("id", id);
        suppressed.add(s);
        root.add("suppressed", suppressed);
        return ProjectAssetSnapshotCodec.GSON.toJson(root).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static boolean trySymlink(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
            return true;
        } catch (Exception e) {
            try {
                Files.createLink(link, target); // hard link is not symlink — still may escape checks differently
            } catch (Exception ignored) {
                // fall through
            }
            return false;
        }
    }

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
        var track = new com.director.timeline.model.TimelineTrack(actor.getName(),
                com.director.timeline.model.TrackType.ACTOR);
        var payload = new com.director.timeline.model.entity.ActorTrack();
        payload.setActorRef(com.director.actor.ActorRef.of(actor));
        var clip = new com.director.timeline.model.entity.EntityAnimationClip("Anim", 0f, 2f);
        clip.setAnimationId(animationId);
        payload.addClip(clip);
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        return model;
    }

    private static byte[] minimalPng(int w, int h, byte gray) {
        try {
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            int rgb = ((gray & 0xFF) << 16) | ((gray & 0xFF) << 8) | (gray & 0xFF);
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) img.setRGB(x, y, rgb);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
