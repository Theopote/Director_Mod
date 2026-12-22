package com.director.ui.commands.impl;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.core.container.persistence.ContainerPersistence;
import com.director.persistence.PersistenceSaveStatus;
import com.director.persistence.ProjectLoadTransaction;
import com.director.persistence.ProjectWorldBinding;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.ui.dialogs.DialogManager;
import com.director.util.WorldIdentifier;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.2-B: {@link ProjectCommandsImpl#reloadCurrentWorld()} 保护链与文件对话框取消真实行为回归测试（B-T08 ~ B-T10, B-T21）。
 */
class ProjectCommandsReloadGuardTest {

    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-cccc-0000-0000-000000000001", "minecraft:overworld", "WorldA", "sess-reload-a1");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        PersistenceSaveStatus.resetForTests();
    }

    @AfterEach
    void tearDown() {
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
        PersistenceSaveStatus.resetForTests();
    }

    // ==================== B-T08: reloadCurrentWorld 拒绝不可信世界与未解决事务 ====================

    @Test
    void bT08_reloadCurrentWorldRejectsUnreliableWorldAndUnresolvedTransaction() throws Exception {
        Path worldDir = tempDir.resolve("bt08_world");
        Path directorDir = worldDir.resolve("director");
        Files.createDirectories(directorDir);
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(42f);
        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(model, dialogs, () -> {});

        // 1. Unreliable world binding rejected
        ProjectWorldBinding.overrideForTesting(
                ProjectWorldBinding.Binding.unreliable("Multiplayer", "sess-mp", "Multiplayer not supported"));
        assertFalse(cmds.requestReloadCurrentWorld(), "Reload must be rejected when world binding is unreliable");
        assertEquals(42f, model.getDuration(), 1e-4f);

        // 2. Unresolved .tx journal rejected
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        Path txDir = directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME);
        Files.createDirectories(txDir);
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), "{}", StandardCharsets.UTF_8);
        assertTrue(ProjectLoadTransaction.hasUnresolvedTransaction(directorDir));
        assertFalse(cmds.requestReloadCurrentWorld(), "Reload must be rejected when unresolved transaction exists");
        assertEquals(42f, model.getDuration(), 1e-4f);
    }

    // ==================== B-T09: 未保存修改触发确认、取消零副作用、保存失败中止重载 ====================

    @Test
    void bT09_reloadCurrentWorldUnsavedConfirmCancelAndSaveFailureAbort() throws Exception {
        Path worldDir = tempDir.resolve("bt09_world");
        Path directorDir = worldDir.resolve("director");
        Files.createDirectories(directorDir);
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        // Save baseline timeline (duration=25s) on disk
        TimelineModel diskSeed = new TimelineModel(new TimelineViewportState(), false);
        diskSeed.setDuration(25f);
        assertTrue(com.director.timeline.persistence.TimelineModelPersistence.saveToFile(
                diskSeed, diskSeed.getViewportState()));

        // Live model has unsaved container pending autosave + modified duration=88s (do not auto-flush to disk)
        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        live.setSuppressPersistenceWrites(true);
        live.setDuration(88f);
        ContainerManager cm = DirectorServices.get().containers();
        cm.clear();
        cm.addContainer(new Container("UnsavedContainer", ContainerType.GENERAL));
        assertTrue(ContainerPersistence.isPendingAutoSave());

        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});

        // Trigger reload -> opens confirmation dialog instead of silently overwriting
        assertTrue(cmds.requestReloadCurrentWorld());
        assertTrue(dialogs.isOpenProjectConfirmPending(), "Reload with unsaved container changes must prompt confirm");

        // Cancel -> zero side effects
        dialogs.cancelOpenProjectForTests();
        assertFalse(dialogs.isOpenProjectConfirmPending());
        assertEquals(88f, live.getDuration(), 1e-4f, "Cancel must leave timeline untouched");
        assertTrue(ContainerPersistence.isPendingAutoSave(), "Cancel must leave container dirty state untouched");

        // Now block container save by replacing containers.dat with a directory -> Save & Continue MUST abort reload!
        Path containersAsDir = directorDir.resolve("containers.dat");
        Files.deleteIfExists(containersAsDir);
        Files.createDirectories(containersAsDir);

        assertTrue(cmds.requestReloadCurrentWorld());
        assertTrue(dialogs.isOpenProjectConfirmPending());
        dialogs.confirmOpenProjectSaveForTests();
        assertEquals(88f, live.getDuration(), 1e-4f,
                "When Save & Continue fails on container domain, reload must abort and preserve workspace");
    }

    // ==================== B-T10: 干净重载同步恢复时间线与容器 ====================

    @Test
    void bT10_reloadCurrentWorldSyncsBothTimelineAndContainersFromDisk() throws Exception {
        Path worldDir = tempDir.resolve("bt10_world");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        // Persist baseline timeline (30s) and container ("DiskHouse")
        TimelineModel seedModel = new TimelineModel(new TimelineViewportState(), false);
        seedModel.setDuration(30f);
        assertTrue(com.director.timeline.persistence.TimelineModelPersistence.saveToFile(
                seedModel, seedModel.getViewportState()));

        UUID diskContainerId = UUID.randomUUID();
        ContainerManager cm = DirectorServices.get().containers();
        cm.clear();
        Container diskContainer = new Container(diskContainerId, "DiskHouse", ContainerType.GENERAL);
        diskContainer.addBlocks(List.of(new BlockPos(5, 64, 5)));
        cm.addContainer(diskContainer);
        assertTrue(ContainerPersistence.saveForCurrentWorld(cm));
        assertFalse(ContainerPersistence.isPendingAutoSave());

        // Mutate live timeline & container in memory without saving, then trigger clean reload
        seedModel.setSuppressPersistenceWrites(true);
        seedModel.setDuration(99f);
        cm.clear();
        ContainerPersistence.loadForCurrentWorld(cm); // clear pending flag after test mutation
        assertNotNull(cm.getContainer(diskContainerId));

        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(seedModel, dialogs, () -> {});
        assertTrue(cmds.requestReloadCurrentWorld());
        assertEquals(30f, seedModel.getDuration(), 1e-4f, "Reload must restore persisted timeline duration");
        assertNotNull(cm.getContainer(diskContainerId), "Reload must keep container domain synchronized with disk");
    }

    // ==================== B-T21: 文件选择取消真实回调路径零副作用（替代原代理用例 LC-T05） ====================

    @Test
    void bT21_openProjectSelectionCancelCallbackHasZeroSideEffects() {
        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        live.setSuppressPersistenceWrites(true);
        live.setDuration(37f);
        long revBefore = live.getProjectRevision();

        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});
        var snapshot = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A, cmds.commandSessionIdForTests());

        assertFalse(cmds.handleOpenProjectSelection(null, null, snapshot),
                "Null selection (user clicked Cancel) must return false");
        assertFalse(cmds.handleOpenProjectSelection("   ", null, snapshot),
                "Blank selection must return false");
        assertFalse(dialogs.isOpenProjectConfirmPending());
        assertEquals(37f, live.getDuration(), 1e-4f);
        assertEquals(revBefore, live.getProjectRevision());
    }

    // ==================== BR1-T08: 容器加载失败保持双域一致（绝不激活新时间线） ====================

    @Test
    void br1T08_containerLoadFailureKeepsDualDomainsConsistentAndDoesNotActivateNewTimeline() throws Exception {
        Path worldDir = tempDir.resolve("br1_t08_world");
        Path directorDir = worldDir.resolve("director");
        Files.createDirectories(directorDir);
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        // Disk has new timeline (44s) but CORRUPT containers.dat
        TimelineModel diskTimeline = new TimelineModel(new TimelineViewportState(), false);
        diskTimeline.setDuration(44f);
        assertTrue(com.director.timeline.persistence.TimelineModelPersistence.saveToFile(
                diskTimeline, diskTimeline.getViewportState()));
        Files.writeString(directorDir.resolve("containers.dat"), "corrupt-containers-bytes", StandardCharsets.UTF_8);

        // Live workspace has duration=15s and container "KeepOldContainer"
        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        live.setSuppressPersistenceWrites(true);
        live.setDuration(15f);
        UUID keepId = UUID.randomUUID();
        ContainerManager cm = DirectorServices.get().containers();
        cm.clear();
        cm.addContainer(new Container(keepId, "KeepOldContainer", ContainerType.GENERAL));
        // Clear pending flag so clean reload runs directly
        ContainerPersistence.saveToFile(cm, tempDir.resolve("dummy_clear.dat"));

        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});
        // Dismiss pending container dirty via explicit reload path:
        boolean started = cmds.requestReloadCurrentWorld();
        if (dialogs.isOpenProjectConfirmPending()) {
            dialogs.confirmOpenProjectDiscardForTests();
        } else {
            assertFalse(started);
        }

        // Neither timeline nor container may have been partially switched!
        assertEquals(15f, live.getDuration(), 1e-4f,
                "[BR1-T08] Container load failure must NOT activate disk timeline (44s)");
        assertNotNull(cm.getContainer(keepId),
                "[BR1-T08] Container load failure must preserve original live container");
    }

    // ==================== BR1-T09: 时间线加载失败回滚容器与时间线保持双域一致 ====================

    @Test
    void br1T09_timelineLoadFailureRollsBackContainersAndTimelineToKeepDualDomainsConsistent() throws Exception {
        Path worldDir = tempDir.resolve("br1_t09_world");
        Path directorDir = worldDir.resolve("director");
        Files.createDirectories(directorDir);
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        // Disk has valid containers ("DiskNewContainer") but CORRUPT timeline_model.json
        UUID diskId = UUID.randomUUID();
        ContainerManager diskSeed = new ContainerManager();
        diskSeed.clear();
        diskSeed.addContainer(new Container(diskId, "DiskNewContainer", ContainerType.GENERAL));
        ContainerPersistence.saveToFile(diskSeed, directorDir.resolve("containers.dat"));
        Files.writeString(directorDir.resolve("timeline_model.json"), "{not-valid-json", StandardCharsets.UTF_8);

        // Live workspace has duration=22s and container "LiveOldContainer"
        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        live.setSuppressPersistenceWrites(true);
        live.setDuration(22f);
        UUID liveId = UUID.randomUUID();
        ContainerManager cm = DirectorServices.get().containers();
        cm.clear();
        cm.addContainer(new Container(liveId, "LiveOldContainer", ContainerType.GENERAL));

        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});
        cmds.requestReloadCurrentWorld();
        if (dialogs.isOpenProjectConfirmPending()) {
            dialogs.confirmOpenProjectDiscardForTests();
        }

        // Timeline failed -> BOTH containers and timeline must roll back to LiveOldContainer + 22s!
        assertEquals(22f, live.getDuration(), 1e-4f,
                "[BR1-T09] Timeline load failure must preserve original timeline duration");
        assertNotNull(cm.getContainer(liveId),
                "[BR1-T09] Timeline load failure must roll back replaced containers to original live state");
        assertNull(cm.getContainer(diskId),
                "[BR1-T09] Disk container must NOT remain active after timeline reload failure");
    }

    // ==================== BR1-T10: 旧重载确认回调在切换工程后不得操作新工程 ====================

    @Test
    void br1T10_staleReloadConfirmCallbackCannotMutateNewlySwitchedProject() throws Exception {
        Path worldDir = tempDir.resolve("br1_t10_world");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        // Disk has baseline 20s
        TimelineModel diskSeed = new TimelineModel(new TimelineViewportState(), false);
        diskSeed.setDuration(20f);
        assertTrue(com.director.timeline.persistence.TimelineModelPersistence.saveToFile(
                diskSeed, diskSeed.getViewportState()));

        // Open reload confirm dialog while project has unsaved container edit
        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        live.setSuppressPersistenceWrites(true);
        live.setDuration(55f);
        ContainerManager cm = DirectorServices.get().containers();
        cm.clear();
        cm.addContainer(new Container("OldProjUnsaved", ContainerType.GENERAL));
        assertTrue(ContainerPersistence.isPendingAutoSave());

        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});
        assertTrue(cmds.requestReloadCurrentWorld());
        assertTrue(dialogs.isOpenProjectConfirmPending());

        // Before user clicks confirm, another project is loaded (bumps projectRevision + sets duration=77s)
        live.resetToEmpty(null);
        live.setDuration(77f);

        // Stale user click on "Save & Continue" MUST be rejected without reloading 20s or touching new project!
        dialogs.confirmOpenProjectSaveForTests();
        assertEquals(77f, live.getDuration(), 1e-4f,
                "[BR1-T10] Stale reload confirm callback must not overwrite or reload newly switched project");
    }
}
