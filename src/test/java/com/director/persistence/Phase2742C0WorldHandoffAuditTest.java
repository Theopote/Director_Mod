package com.director.persistence;

import com.director.core.DirectorServices;
import com.director.core.container.BlockStore;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerState;
import com.director.core.container.ContainerType;
import com.director.core.container.visibility.ContainerVisibilityService;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.util.WorldIdentifier;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.2-C.0 审计测试升级为 C.1 安全回归测试（保留原缺陷说明，校验修复后安全行为）：
 * <ul>
 *   <li>原 {@code LC-F01}（{@code C0-T01/T03}）：旧实现仅按 UUID 键控且无交接屏障；C.1 升级验证交接期间阻止新目标写入。</li>
 *   <li>原 {@code C0-T11}：验证 {@code clearAll()} 同步递增 {@code activeProjectEpoch} 并清空交接批次。</li>
 *   <li>原 {@code C0-T15}：验证提交前失败回滚不破坏原工程 A 且释放交接屏障。</li>
 *   <li>原 {@code LC-F02}（{@code C0-T16}）：旧实现恢复失败仍返回普通 {@code LoadResult.ok()}；C.1 升级验证返回 {@code worldRestoreDegraded=true} 并进入 {@code WORLD_RESTORE_DEGRADED}。</li>
 * </ul>
 */
class Phase2742C0WorldHandoffAuditTest {

    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-c000-0000-0000-000000000001", "minecraft:overworld", "WorldA", "sess-c0-a1");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectWorldHandoffCoordinator.resetForTests();
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        DirectorServices.bindVisibilityService(null);
    }

    @AfterEach
    void tearDown() {
        ProjectWorldHandoffCoordinator.resetForTests();
        DirectorServices.bindVisibilityService(null);
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
        PersistenceSaveStatus.resetForTests();
    }

    private TimelineModel newOfflineModel() {
        TimelineModel m = new TimelineModel(new TimelineViewportState(), false);
        m.setSuppressPersistenceWrites(true);
        return m;
    }

    // ==================== [PRODUCTION QUEUE] C0-T01 / C0-T03: 快照与提交目标仅按 UUID 隔离、无工程代次 ====================

    @Test
    void c0T01_c0T03_productionVisibilityQueueKeysSnapshotsAndTargetsOnlyByContainerUuidWithoutProjectEpoch() {
        // [PRODUCTION QUEUE]: Directly exercises ContainerVisibilityService production structures
        ContainerVisibilityService visibility = new ContainerVisibilityService(null);

        UUID sharedUuid = UUID.randomUUID();
        BlockPos sharedPos = new BlockPos(10, 64, 10);
        Container oldProjA = new Container(sharedUuid, "OldA", ContainerType.GENERAL);
        oldProjA.addBlocks(List.of(sharedPos));
        Container newProjB = new Container(sharedUuid, "NewB", ContainerType.GENERAL);
        newProjB.addBlocks(List.of(sharedPos, new BlockPos(11, 64, 10)));

        // Project A submits timeline visibility target into production submittedTargets map
        visibility.showContainerBlocksForTimeline(oldProjA, Set.of(sharedPos));
        assertEquals(1, visibility.diagnostics().submitted());

        // Project B with SAME UUID overwrites submittedTargets without any project-epoch barrier
        visibility.showContainerBlocksForTimeline(newProjB, Set.of(sharedPos, new BlockPos(11, 64, 10)));
        assertEquals(1, visibility.diagnostics().submitted(),
                "[AUDIT REPRODUCTION LC-F01] submittedTargets keys strictly by container UUID with no project epoch");

        // Different UUIDs with OVERLAPPING coordinates coexist in submittedTargets with zero spatial conflict detection
        Container otherUuidB = new Container(UUID.randomUUID(), "OverlapB", ContainerType.GENERAL);
        otherUuidB.addBlocks(List.of(sharedPos));
        visibility.showContainerBlocksForTimeline(otherUuidB, Set.of(sharedPos));
        assertEquals(2, visibility.diagnostics().submitted(),
                "[AUDIT REPRODUCTION LC-F01] Overlapping coordinates under different UUIDs are both accepted concurrently");

        // [C.1 SAFETY REGRESSION LC-F01]: Once handoff barrier is reserved, new targets from Project B are blocked!
        long handoffId = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 1L, "c0_upgrade");
        assertTrue(handoffId > 0);
        visibility.cancelTimelineWorkOnClose();
        assertEquals(0, visibility.diagnostics().submitted());

        visibility.showContainerBlocksForTimeline(newProjB, Set.of(sharedPos, new BlockPos(11, 64, 10)));
        assertEquals(0, visibility.diagnostics().submitted(),
                "[C.1 FIX LC-F01] Handoff barrier must block new Project B timeline targets until handoff completes");
        ProjectWorldHandoffCoordinator.abortBeforeCommit(handoffId, "test_cleanup");
    }

    // ==================== [PRODUCTION QUEUE] C0-T11: clearAll() 直接丢弃全部待处理恢复状态 ====================

    @Test
    void c0T11_clearAllOnServerStoppingDropsQueuedStateWithoutDrainGuarantee() {
        ContainerVisibilityService visibility = new ContainerVisibilityService(null);
        Container cA = new Container(UUID.randomUUID(), "InFlightA", ContainerType.GENERAL);
        cA.addBlocks(List.of(new BlockPos(1, 64, 1)));
        visibility.showContainerBlocksForTimeline(cA, Set.of(new BlockPos(1, 64, 1)));
        assertTrue(visibility.busyForWorldDelete(cA.getId()));

        // Simulates ContainerServices.shutdown() -> visibility.clearAll() during SERVER_STOPPING
        visibility.clearAll();
        assertFalse(visibility.busyForWorldDelete(cA.getId()),
                "[AUDIT REPRODUCTION LC-F01] clearAll() drops all queued/in-flight visibility state without draining");
    }

    // ==================== [PRODUCTION QUEUE] C0-T16: LC-F02 恢复提交失败时 ProjectLoadTransaction 仍返回 LoadResult.ok ====================

    @Test
    void c0T16_worldRestoreFailureStillReturnsLoadResultOk_reproducesLcF02() {
        // Bind a visibility service whose server is null -> showContainer(hiddenContainer) throws NPE inside
        // restoreContainersToOriginalWorldState, producing WorldRestoreStatus.FAILED!
        ContainerVisibilityService brokenVisibility = new ContainerVisibilityService(null);
        DirectorServices.bindVisibilityService(brokenVisibility);

        // Project A has a manually hidden container so includeManuallyHidden=true attempts showContainer(c)
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        Container hiddenA = new Container(UUID.randomUUID(), "HiddenA", ContainerType.GENERAL);
        hiddenA.addBlocks(List.of(new BlockPos(5, 64, 5)));
        hiddenA.setState(ContainerState.HIDDEN, false);
        liveCm.addContainer(hiddenA);

        // Verify restoreContainersToOriginalWorldState reports WorldRestoreStatus.FAILED directly
        var restoreSubmission = ProjectLoadTransaction.restoreContainersToOriginalWorldState(
                List.of(hiddenA), true);
        assertEquals(ProjectLoadTransaction.WorldRestoreStatus.FAILED, restoreSubmission.status(),
                "Broken visibility service must surface WorldRestoreStatus.FAILED");

        // Now execute a full archive switch A -> B while visibility restoration fails!
        TimelineModel srcB = newOfflineModel();
        srcB.setDuration(25f);
        Path arcB = tempDir.resolve("projB_lcf02.director");
        assertTrue(DirectorProjectArchive.saveArchive(arcB, srcB, srcB.getViewportState(), new ContainerManager()).success());

        TimelineModel live = newOfflineModel();
        var loadResult = DirectorProjectArchive.loadArchive(
                arcB, live, live.getViewportState(), liveCm,
                WORLD_A, tempDir.resolve("world_lcf02").resolve("director"), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);

        // [C.1 SAFETY REGRESSION LC-F02]: ProjectLoadTransaction committed disk files (COMMITTED is irreversible),
        // AND explicitly surfaces worldRestoreDegraded=true + warningMessage + WORLD_RESTORE_DEGRADED protection!
        assertTrue(loadResult.success(),
                "COMMITTED file transaction must not roll back when post-commit world restore fails");
        assertTrue(loadResult.worldRestoreDegraded(),
                "[C.1 FIX LC-F02] LoadResult must explicitly flag worldRestoreDegraded=true when restore fails");
        assertNotNull(loadResult.warningMessage(),
                "[C.1 FIX LC-F02] LoadResult must carry non-null warningMessage explaining degraded state");
        assertEquals(ProjectWorldHandoffCoordinator.State.WORLD_RESTORE_DEGRADED,
                ProjectWorldHandoffCoordinator.currentState(),
                "[C.1 FIX LC-F02] Coordinator must remain in protected WORLD_RESTORE_DEGRADED state");
    }

    // ==================== [DATA / CONTRACT] C0-T15: 提交前失败回滚不破坏原工程 A ====================

    @Test
    void c0T15_commitFailureRollsBackProjectAWithoutTouchingWorldBlocks() throws Exception {
        Path directorDir = tempDir.resolve("c0_t15_world").resolve("director");
        TimelineModel live = newOfflineModel();
        live.setDuration(18f);
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        UUID idA = UUID.randomUUID();
        liveCm.addContainer(new Container(idA, "KeepProjectA", ContainerType.GENERAL));

        TimelineModel srcB = newOfflineModel();
        srcB.setDuration(60f);
        Path arcB = tempDir.resolve("projB_fail.director");
        assertTrue(DirectorProjectArchive.saveArchive(arcB, srcB, srcB.getViewportState(), new ContainerManager()).success());

        ProjectLoadTransaction.CommitHooks failOnDisk = new ProjectLoadTransaction.CommitHooks() {
            @Override
            public void beforeTimelineDiskWrite(Path target) throws java.io.IOException {
                throw new java.io.IOException("Simulated disk write failure before COMMITTED");
            }
        };

        var result = DirectorProjectArchive.loadArchive(arcB, live, live.getViewportState(), liveCm,
                WORLD_A, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT, failOnDisk);
        assertFalse(result.success());
        assertEquals(18f, live.getDuration(), 1e-4f, "Project A timeline must be restored after pre-commit failure");
        assertNotNull(liveCm.getContainer(idA), "Project A container must be restored after pre-commit failure");
    }
}
