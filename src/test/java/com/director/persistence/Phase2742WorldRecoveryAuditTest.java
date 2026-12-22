package com.director.persistence;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTrack;
import com.director.util.WorldIdentifier;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.2-A (AUDIT ONLY): 世界恢复边界与事务后置恢复审计测试（LC-T17 ~ LC-T21, LC-T26）。
 * 注：无头测试不含真实 Minecraft ServerWorld，真实方块读写行为在审计报告中明确标记为 MANUAL_REQUIRED。
 */
class Phase2742WorldRecoveryAuditTest {

    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-3333-3333-3333-000000000001", "minecraft:overworld", "WorldA", "sess-rec-a1");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectWorldBinding.overrideForTesting(WORLD_A);
    }

    @AfterEach
    void tearDown() {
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

    // ==================== LC-T17 & LC-T18: 同 UUID 与空间坐标重叠容器切换 ====================

    @Test
    void lcT17_lcT18_sameUuidAndOverlappingCoordinatesArchiveSwitchMemoryState() {
        UUID sharedId = UUID.randomUUID();
        BlockPos sharedPos = new BlockPos(10, 64, 10);

        // Project A: container with sharedId at (10,64,10)
        ContainerManager cmA = new ContainerManager();
        cmA.clear();
        Container cA = new Container(sharedId, "BuildA", ContainerType.GENERAL);
        cA.addBlocks(List.of(sharedPos, new BlockPos(11, 64, 10)));
        cmA.addContainer(cA);
        TimelineModel mA = newOfflineModel();
        mA.setDuration(20f);
        Path arcA = tempDir.resolve("overlapA.director");
        assertTrue(DirectorProjectArchive.saveArchive(arcA, mA, mA.getViewportState(), cmA).success());

        // Project B: container with SAME UUID & overlapping BlockPos (10,64,10)
        ContainerManager cmB = new ContainerManager();
        cmB.clear();
        Container cB = new Container(sharedId, "BuildB", ContainerType.GENERAL);
        cB.addBlocks(List.of(sharedPos, new BlockPos(12, 64, 10)));
        cmB.addContainer(cB);
        TimelineModel mB = newOfflineModel();
        mB.setDuration(30f);
        Path arcB = tempDir.resolve("overlapB.director");
        assertTrue(DirectorProjectArchive.saveArchive(arcB, mB, mB.getViewportState(), cmB).success());

        TimelineModel live = newOfflineModel();
        ContainerManager liveCm = new ContainerManager();
        assertTrue(DirectorProjectArchive.loadArchive(arcA, live, live.getViewportState(), liveCm).success());
        assertEquals("BuildA", liveCm.getContainer(sharedId).getName());

        assertTrue(DirectorProjectArchive.loadArchive(arcB, live, live.getViewportState(), liveCm).success());
        assertEquals("BuildB", liveCm.getContainer(sharedId).getName());
        assertTrue(liveCm.getContainer(sharedId).getBlocksView().contains(sharedPos));
        // Real ServerWorld async race between old BuildA showContainer and new BuildB animation -> CONFIRMED via source audit (LC-F01), visual check MANUAL_REQUIRED
    }

    // ==================== LC-T20 & LC-T21: 恢复调用幂等性与手动隐藏区分 ====================

    @Test
    void lcT20_lcT21_restoreSubmissionIdempotentAndManualHideDistinguished() {
        Container manualHidden = new Container("ManualHidden", ContainerType.GENERAL);
        manualHidden.setState(com.director.core.container.ContainerState.HIDDEN, false);
        manualHidden.addBlocks(List.of(new BlockPos(5, 64, 5)));

        // Repeated calls in headless mode are idempotent and return NONE (no visibility service attached)
        var r1 = ProjectLoadTransaction.restoreContainersToOriginalWorldState(List.of(manualHidden), false);
        var r2 = ProjectLoadTransaction.restoreContainersToOriginalWorldState(List.of(manualHidden), false);
        assertEquals(ProjectLoadTransaction.WorldRestoreStatus.NONE, r1.status());
        assertEquals(ProjectLoadTransaction.WorldRestoreStatus.NONE, r2.status());
        assertTrue(manualHidden.isHidden(), "Manual hidden state on Container model must remain preserved");
    }

    // ==================== LC-F08 [DEFECT REPRODUCTION]: ProjectLoadTransaction 未使用类型感知序列化 ====================

    @Test
    void lcF08_projectLoadTransactionDiskCommitUsesUnoptimizedGson_reproducesLcF08() throws Exception {
        Path directorDir = tempDir.resolve("tx_json_size").resolve("director");
        Files.createDirectories(directorDir);

        TimelineModel src = newOfflineModel();
        AudioTrack audio = new AudioTrack("Audio 1");
        for (int i = 0; i < 100; i++) {
            audio.addEvent(new AudioEvent("Ev" + i, "minecraft:block.stone.place", i * 0.1f));
        }
        src.addTrack(audio);
        Path arc = tempDir.resolve("compact_arc.director");
        assertTrue(DirectorProjectArchive.saveArchive(arc, src, src.getViewportState(), new ContainerManager()).success());

        TimelineModel live = newOfflineModel();
        var load = DirectorProjectArchive.loadArchive(arc, live, live.getViewportState(), new ContainerManager(),
                WORLD_A, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(load.success());

        // [REGRESSION LC-F08 FIXED]: ProjectLoadTransaction.java:336 now uses TimelineModelPersistence.toCompactJson(...),
        // eliminating rainStrength/dofEnabled bloat on disk commit!
        String committedJson = Files.readString(directorDir.resolve("timeline_model.json"));
        assertFalse(committedJson.contains("\"rainStrength\""),
                "[LC-F08] ProjectLoadTransaction disk commit must not write unrelated rainStrength fields for AudioEvent");
        assertFalse(committedJson.contains("\"dofEnabled\""),
                "[LC-F08] ProjectLoadTransaction disk commit must not write unrelated dofEnabled fields for AudioEvent");
    }
}
