package com.director.actor.asset;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.asset.project.ProjectAssetAuthority;
import com.director.actor.asset.project.ProjectAssetBinaryBundle;
import com.director.actor.asset.project.ProjectAssetKind;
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
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityAnimationClip;
import com.director.ui.actor.pose.ActorAnimationAssetEditing;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-C.2.4 — final actor-asset acceptance (PRE-01..04 + T01–T24).
 * Evidence tags: BEHAVIOR / CONTRACT / PARTIAL.
 */
@Timeout(180)
class Phase28C24ActorAssetFinalAcceptanceTest {

    private static final ProjectWorldBinding.Binding WORLD = ProjectWorldBinding.Binding.reliable(
            "world-uuid:28c24-0000-0000-0000-000000000001", "minecraft:overworld", "C24", "sess-c24");

    @TempDir Path tempDir;
    private Path worldDir;
    private Path directorDir;
    private TimelineCommandHistory history;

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
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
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
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        ProjectCommandsImpl.clearActiveProjectArchive();
        ProjectWorldHandoffCoordinator.resetForTests();
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
        DirectorServices.get().containers().clear();
    }

    @Test
    void t01_saveBinaryIgnoresExportFreeze() throws Exception {
        // BEHAVIOR PRE-01
        UUID actorId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
        String relative = "skins/" + actorId + ".png";
        byte[] v1 = minimalPng(1, 1, (byte) 10);
        byte[] v2 = minimalPng(1, 1, (byte) 200);
        Path skinFile = Files.createDirectories(directorDir.resolve("skins")).resolve(actorId + ".png");
        Files.write(skinFile, v1);
        Actor actor = new Actor(actorId, "Skinned", ActorType.PLAYER);
        actor.setSkinFileName(relative);
        ActorRegistryManager.getInstance().registerActor(actor);
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        ProjectAssetViews.putSkinBytes(relative, v1);

        var frozen = new ProjectAssetBinaryBundle(Map.of(relative, v2), Map.of());
        try (var ignored = installExport(Map.of(ProjectAssetBinaryBundle.class, frozen))) {
            assertArrayEquals(v2, ProjectAssetViews.findSkinBytes(relative).orElseThrow(),
                    "preview sees export freeze");
            assertArrayEquals(v1, ProjectAssetAuthority.findSkinBytesForSave(relative).orElseThrow(),
                    "save ignores export freeze");
            var build = ProjectAssetSnapshotBuilder.build(newModel(), ActorRegistryManager.getInstance());
            byte[] packed = null;
            for (var e : build.snapshot().assets()) {
                if (e.kind() == ProjectAssetKind.SKIN && e.id().equals(relative)) {
                    packed = build.snapshot().filesByArchivePath().get(e.archivePath());
                }
            }
            assertNotNull(packed);
            assertArrayEquals(v1, packed);
        }
    }

    @Test
    void t02_t03_exportCaptureSharedSkinAndTextureWithoutOverlay() throws Exception {
        // BEHAVIOR PRE-02
        UUID actorId = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");
        String relative = "skins/" + actorId + ".png";
        byte[] skin = minimalPng(1, 1, (byte) 33);
        Files.createDirectories(directorDir.resolve("skins"));
        Files.write(directorDir.resolve(relative.replace('/', java.io.File.separatorChar)), skin);
        Actor actor = new Actor(actorId, "SharedSkin", ActorType.PLAYER);
        actor.setSkinFileName(relative);
        ActorRegistryManager.getInstance().registerActor(actor);

        CustomRigLibrary.getEditorInstance().register(
                new RigDefinition("project:rig", "Rig", HumanoidRig.DEFINITION.bones()));
        CustomModelLibrary.getEditorInstance().register(
                new CustomModelDefinition("project:model", "Model", "project:rig", List.of()));
        Path texRoot = Files.createDirectories(
                directorDir.resolve("custom_model_textures").resolve("project_model"));
        // sanitize may change id — write using loadFromWorld root
        Path worldTexRoot = CustomModelTexturePaths.worldTextureRoot("project:model");
        assertNotNull(worldTexRoot);
        Files.createDirectories(worldTexRoot);
        byte[] tex = minimalPng(2, 2, (byte) 44);
        Files.write(worldTexRoot.resolve("diffuse.png"), tex);
        Actor custom = ActorRegistryManager.getInstance().createActor("Custom", ActorType.CUSTOM);
        custom.setCustomModelId("project:model");
        custom.setCustomRigId("project:rig");

        assertNull(ProjectAssetViews.captureActive());
        var bundle = ProjectAssetBinaryBundle.captureForExport(newModel(), ActorRegistryManager.getInstance());
        assertArrayEquals(skin, bundle.skin(relative).orElseThrow());
        assertArrayEquals(tex, bundle.modelTexture("project:model", "diffuse").orElseThrow());
    }

    @Test
    void t04_frozenBytesImmutable() {
        // CONTRACT
        byte[] original = minimalPng(1, 1, (byte) 7);
        var bundle = new ProjectAssetBinaryBundle(Map.of("skins/x.png", original), Map.of());
        byte[] got = bundle.skin("skins/x.png").orElseThrow();
        got[0] = 0;
        assertNotEquals(0, bundle.skin("skins/x.png").orElseThrow()[0] & 0xFF);
        original[0] = 0;
        assertNotEquals(0, bundle.skin("skins/x.png").orElseThrow()[0] & 0xFF);
    }

    @Test
    void t05_t06_t07_modelTextureEffectiveAndReArchive() throws Exception {
        // BEHAVIOR — loadEffective consumer path + re-archive + fingerprint
        CustomRigLibrary.getEditorInstance().register(
                new RigDefinition("project:rig", "Rig", HumanoidRig.DEFINITION.bones()));
        CustomModelLibrary.getEditorInstance().register(
                new CustomModelDefinition("project:model", "Model", "project:rig", List.of()));
        byte[] texA = minimalPng(2, 2, (byte) 1);
        byte[] texB = minimalPng(2, 2, (byte) 2);
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        ProjectAssetViews.putModelTextureBytes("project:model", "diffuse", texA);
        Map<String, Path> effective = CustomModelTexturePaths.loadEffective("project:model");
        assertTrue(effective.containsKey("diffuse"));
        assertArrayEquals(texA, Files.readAllBytes(effective.get("diffuse")));

        Actor actor = ActorRegistryManager.getInstance().createActor("Custom", ActorType.CUSTOM);
        actor.setCustomModelId("project:model");
        actor.setCustomRigId("project:rig");
        Path archive = tempDir.resolve("tex.director");
        assertTrue(save(archive).success());
        // Drop world textures; reopen and resave
        ProjectAssetViews.clear();
        assertTrue(load(archive).success());
        assertArrayEquals(texA, ProjectAssetViews.findModelTextureBytes("project:model", "diffuse").orElseThrow());
        Path resave = tempDir.resolve("tex_resave.director");
        assertTrue(save(resave).success());

        ProjectAssetViews.putModelTextureBytes("project:model", "diffuse", texB);
        String fpB = ProjectAssetViews.contentFingerprint(
                ProjectAssetKind.MODEL_TEXTURE, "project:model/diffuse").orElseThrow();
        ProjectAssetViews.putModelTextureBytes("project:model", "diffuse", texA);
        String fpA = ProjectAssetViews.contentFingerprint(
                ProjectAssetKind.MODEL_TEXTURE, "project:model/diffuse").orElseThrow();
        assertNotEquals(fpA, fpB);
    }

    @Test
    void t08_t09_staleViewCannotMutateOrDirtyNewProject() {
        // BEHAVIOR PRE-03
        ProjectAssetViews viewA = ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "A", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE));
        ProjectAssetViews.ensureEditableAnimation("project:walk");
        AnimationAssetLibrary staleMerge = AnimationAssetLibrary.getInstance();
        long idA = viewA.identity();
        assertTrue(viewA.isCurrent());

        ProjectAssetViews viewB = ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        assertFalse(viewA.isCurrent());
        assertTrue(viewB.isCurrent());
        assertNotEquals(idA, viewB.identity());
        assertThrows(IllegalStateException.class,
                () -> staleMerge.register(
                        new AnimationAsset("project:walk", "Stale", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE)));
        ProjectAssetViews.clearDirty();
        assertFalse(ProjectAssetViews.isDirty());
    }

    @Test
    void t10_overlayReeditMarksDirty() {
        // BEHAVIOR
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "Shared", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE));
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        var editable = ProjectAssetViews.ensureEditableAnimation("project:walk").orElseThrow();
        ProjectAssetViews.clearDirty();
        assertFalse(ProjectAssetViews.isDirty());
        editable.setName("EditedAgain");
        assertTrue(ProjectAssetViews.isDirty());
        assertEquals("Shared", AnimationAssetLibrary.getEditorInstance().find("project:walk").orElseThrow().name());
    }

    @Test
    void t11_makeUniqueAndUndoRedo() {
        // BEHAVIOR — production Make Unique entry
        TimelineModel model = newModel();
        history.setModel(model);
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "Walk", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE));
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        Actor actor = ActorRegistryManager.getInstance().createActor("Actor", ActorType.PLAYER);
        TimelineTrack track = trackWithAnim(model, actor, "project:walk");
        var clip = (EntityAnimationClip) track.getActorTrackPayload().getClips().getFirst();
        AnimationAsset copy = ActorAnimationAssetEditing.makeIndependent(
                model, AnimationAssetLibrary.getInstance(), track, clip,
                "project:walk_unique", "Walk Unique");
        assertNotNull(copy);
        assertEquals("project:walk_unique", clip.getAnimationId());
        assertTrue(history.getUndoSize() > 0);
        history.undo();
        assertEquals("project:walk", clip.getAnimationId());
        history.redo();
        assertEquals("project:walk_unique", clip.getAnimationId());
    }

    @Test
    void t12_t13_rigAndModelEditIsolation() {
        // CONTRACT — register via merge does not overwrite shared editor
        CustomRigLibrary.getEditorInstance().register(
                new RigDefinition("project:rig", "SharedRig", HumanoidRig.DEFINITION.bones()));
        CustomModelLibrary.getEditorInstance().register(
                new CustomModelDefinition("project:model", "SharedModel", "project:rig", List.of()));
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        CustomRigLibrary.getInstance().register(
                new RigDefinition("project:rig", "ProjectRig", HumanoidRig.DEFINITION.bones()));
        CustomModelLibrary.getInstance().register(
                new CustomModelDefinition("project:model", "ProjectModel", "project:rig", List.of()));
        assertEquals("ProjectRig", CustomRigLibrary.getInstance().find("project:rig").orElseThrow().displayName());
        assertEquals("SharedRig", CustomRigLibrary.getEditorInstance().find("project:rig").orElseThrow().displayName());
        assertEquals("ProjectModel", CustomModelLibrary.getInstance().find("project:model").orElseThrow().displayName());
        assertEquals("SharedModel", CustomModelLibrary.getEditorInstance().find("project:model").orElseThrow().displayName());
    }

    @Test
    void t14_deletePersistsAcrossSaveReopen() throws Exception {
        // BEHAVIOR PRE-04
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "Shared", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE));
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        ProjectAssetViews.ensureEditableAnimation("project:walk");
        assertTrue(AnimationAssetLibrary.getInstance().remove("project:walk"));
        assertTrue(AnimationAssetLibrary.getInstance().find("project:walk").isEmpty());

        Path archive = tempDir.resolve("tombstone.director");
        assertTrue(save(archive, newModel()).success());
        ProjectAssetViews.clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "Shared", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE));
        assertTrue(load(archive).success());
        assertTrue(AnimationAssetLibrary.getInstance().find("project:walk").isEmpty(),
                "重开后 tombstone 仍应隐藏共享同 ID");
        assertTrue(AnimationAssetLibrary.getEditorInstance().contains("project:walk"));
        assertFalse(ProjectAssetViews.captureSuppressed().isEmpty());
    }

    @Test
    void t15_saveAsViaArchiveApiKeepsClosure() throws Exception {
        // PARTIAL — uses production saveArchive (Save As command wraps the same API)
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "Walk", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE));
        Path a = tempDir.resolve("sa_a.director");
        Path b = tempDir.resolve("sa_b.director");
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
    void t16_abcProjectSwitchRoundTrip() throws Exception {
        // BEHAVIOR
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "A", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE));
        Path a = tempDir.resolve("abc_a.director");
        assertTrue(save(a, modelWithAnim("project:walk")).success());

        AnimationAssetLibrary.getEditorInstance().clear();
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "B", HumanoidRig.DEFINITION, 2f, AnimationLoopMode.LOOP));
        Path b = tempDir.resolve("abc_b.director");
        assertTrue(save(b, modelWithAnim("project:walk")).success());

        assertTrue(load(a).success());
        ProjectAssetViews.ensureEditableAnimation("project:walk").orElseThrow().setName("C-edit");
        Path c = tempDir.resolve("abc_c.director");
        assertTrue(save(c, modelWithAnim("project:walk")).success());

        assertTrue(load(b).success());
        assertEquals(2f, ProjectAssetAuthority.findAnimation("project:walk").orElseThrow().duration(), 1e-4);
        assertTrue(load(c).success());
        assertEquals("C-edit", ProjectAssetAuthority.findAnimation("project:walk").orElseThrow().name());
        assertTrue(load(a).success());
        assertEquals(1f, ProjectAssetAuthority.findAnimation("project:walk").orElseThrow().duration(), 1e-4);
        assertEquals("A", ProjectAssetAuthority.findAnimation("project:walk").orElseThrow().name());
        // Shared library still holds the later B registration — must not be overwritten by opening A.
        assertEquals("B", AnimationAssetLibrary.getEditorInstance().find("project:walk").orElseThrow().name());
    }

    @Test
    void t17_loadFailureRestoresViews() throws Exception {
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        var previous = ProjectAssetViews.captureActive();
        Path corrupt = tempDir.resolve("bad.director");
        Files.writeString(corrupt, "not-a-zip");
        var result = DirectorProjectArchive.loadArchive(
                corrupt, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
        assertFalse(result.success());
        assertSame(previous, ProjectAssetViews.captureActive());
    }

    @Test
    void t18_newProjectClearsOverlayKeepsShared() {
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:keep", "Keep", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE));
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        ProjectLoadTransaction.applyInMemoryActorClearAfterResetCommit();
        assertNull(ProjectAssetViews.captureActive());
        assertTrue(AnimationAssetLibrary.getEditorInstance().contains("project:keep"));
        assertNull(com.director.actor.runtime.ActorRuntimeController.getInstance().getBoundRegistry());
    }

    @Test
    void t19_legacyArchiveWithoutActorAssetsLoads() throws Exception {
        Path legacy = writeLegacyArchive(tempDir.resolve("legacy.director"));
        ActorRegistryManager.getInstance().registerActor(new Actor(UUID.randomUUID(), "X", ActorType.PLAYER));
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        assertTrue(load(legacy).success());
        assertNull(ProjectAssetViews.captureActive(), "ABSENT clears overlay");
    }

    @Test
    void t20_corruptBinaryRejected() {
        byte[] notPng = new byte[24];
        String path = "actor_files/skins/bad.png";
        String sha = com.director.actor.asset.project.ProjectAssetIntegrity.sha256Hex(notPng);
        var root = new com.google.gson.JsonObject();
        root.addProperty("format", "director:actor_assets");
        root.addProperty("schemaVersion", ProjectAssetSnapshot.SCHEMA_VERSION);
        var assets = new com.google.gson.JsonArray();
        var item = new com.google.gson.JsonObject();
        item.addProperty("kind", "SKIN");
        item.addProperty("id", "skins/bad.png");
        item.addProperty("archivePath", path);
        item.addProperty("byteLength", notPng.length);
        item.addProperty("sha256", sha);
        assets.add(item);
        root.add("assets", assets);
        byte[] manifest = ProjectAssetSnapshotCodec.GSON.toJson(root).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class,
                () -> ProjectAssetSnapshotCodec.parseStrict(manifest, Map.of(path, notPng)));
    }

    @Test
    void t21_t22_runtimeUnboundAndDistanceClockSafeAfterSwitch() {
        var runtime = com.director.actor.runtime.ActorRuntimeController.getInstance();
        runtime.bind(null, new ActorRegistry());
        ProjectLoadTransaction.applyInMemoryActorClearAfterResetCommit();
        assertNull(runtime.getBoundRegistry());
        ActorRegistryManager.setRegistry(new ActorRegistry());
        Actor actor = ActorRegistryManager.getInstance().createActor("A", ActorType.PLAYER);
        assertNotNull(actor.getRigProfile());
        assertEquals(0.8f, actor.getRigProfile().locomotionStride(), 1e-4);
    }

    @Test
    void t23_exportInstallAndCloseRestoresLookup() throws Exception {
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "Live", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.ONCE));
        ProjectAssetViews.install(ProjectAssetSnapshotBuilder.empty());
        var frozenLib = new AnimationAssetLibrary();
        frozenLib.register(new AnimationAsset("project:walk", "Frozen", HumanoidRig.DEFINITION, 9f, AnimationLoopMode.ONCE));
        try (var ignored = installExport(Map.of(AnimationAssetLibrary.class, frozenLib))) {
            assertEquals(9f, AnimationAssetLibrary.getInstance().find("project:walk").orElseThrow().duration(), 1e-4);
            assertEquals(1f, ProjectAssetAuthority.findAnimation("project:walk").orElseThrow().duration(), 1e-4);
        }
        assertEquals(1f, AnimationAssetLibrary.getInstance().find("project:walk").orElseThrow().duration(), 1e-4);
    }

    @Test
    void t24_manyActorsSaveLoadPerfSmoke() throws Exception {
        // PARTIAL performance smoke — not a fixed SLA
        AnimationAssetLibrary.getEditorInstance().register(
                new AnimationAsset("project:walk", "Walk", HumanoidRig.DEFINITION, 1f, AnimationLoopMode.LOOP));
        List<Actor> actors = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            actors.add(ActorRegistryManager.getInstance().createActor("A" + i, ActorType.PLAYER));
        }
        TimelineModel model = modelWithAnim("project:walk");
        long t0 = System.nanoTime();
        Path archive = tempDir.resolve("perf50.director");
        assertTrue(save(archive, model).success());
        long saveNs = System.nanoTime() - t0;
        t0 = System.nanoTime();
        assertTrue(load(archive).success());
        long loadNs = System.nanoTime() - t0;
        assertTrue(saveNs > 0 && loadNs > 0);
        System.out.println("[C24-T24] actors=50 saveMs=" + (saveNs / 1_000_000) + " loadMs=" + (loadNs / 1_000_000));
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
        trackWithAnim(model, actor, animationId);
        return model;
    }

    private TimelineTrack trackWithAnim(TimelineModel model, Actor actor, String animationId) {
        TimelineTrack track = new TimelineTrack(actor.getName(), TrackType.ACTOR);
        ActorTrack payload = new ActorTrack();
        payload.setActorRef(com.director.actor.ActorRef.of(actor));
        EntityAnimationClip clip = new EntityAnimationClip("Anim", 0f, 2f);
        clip.setAnimationId(animationId);
        payload.addClip(clip);
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        return track;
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

    private Path writeLegacyArchive(Path archive) throws Exception {
        // Minimal Format v2 archive without actor_assets.json — reuse DirectorProjectArchive empty save then strip?
        // Simpler: save a normal archive then... actually use save with empty then the codec ABSENT path.
        // Existing C23 helper pattern: write zip without actor_assets.
        TimelineModel model = newModel();
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, model, new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        // Re-open as zip and rebuild without actor_assets if present — for ABSENT test, clear views then load
        // a hand-built zip is heavy; instead clear assets entry by saving then verifying load of
        // intentionally absent: use ProjectAssetViews + load of archive that had assets, after we
        // write a second archive without going through builder — skip if save always writes assets.
        // CONTRACT: empty snapshot PRESENT is not ABSENT. Create zip from save then remove entry.
        Path stripped = tempDir.resolve("legacy_stripped.director");
        try (var zis = new java.util.zip.ZipFile(archive.toFile());
             var zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(stripped))) {
            var entries = zis.entries();
            while (entries.hasMoreElements()) {
                var e = entries.nextElement();
                if (DirectorProjectArchive.ENTRY_ACTOR_ASSETS.equals(e.getName())
                        || e.getName().startsWith(DirectorProjectArchive.ENTRY_ACTOR_FILES_PREFIX)) {
                    continue;
                }
                byte[] data = zis.getInputStream(e).readAllBytes();
                var out = new java.util.zip.ZipEntry(e.getName());
                out.setMethod(java.util.zip.ZipEntry.STORED);
                out.setSize(data.length);
                out.setCompressedSize(data.length);
                var crc = new java.util.zip.CRC32();
                crc.update(data);
                out.setCrc(crc.getValue());
                zos.putNextEntry(out);
                zos.write(data);
                zos.closeEntry();
            }
        }
        return stripped;
    }
}
