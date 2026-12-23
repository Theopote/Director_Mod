package com.director.persistence;

import com.director.client.WorldPlaySession;
import com.director.core.container.ContainerStatusFeedback;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 工程真实世界交接协调器（Phase 2.7.4.2-C.1）。
 *
 * <p>在不新增独立全局生命周期框架的前提下，复用既有 {@link ProjectWorldBinding}、
 * {@link WorldPlaySession} 与 {@link ProjectLoadTransaction} 不可逆提交边界，提供最小
 * 工程交接屏障状态机，确保旧工程真实世界方块恢复完成前，新工程或并发命令不会修改真实世界。</p>
 *
 * <p>状态流转：
 * {@code ACTIVE -> HANDOFF_RESERVED -> QUIESCING -> HANDOFF_DRAINING -> ACTIVE}，
 * 任一 {@code COMMITTED} 之前的失败通过 {@link #abortBeforeCommit(long, String)} 安全释放屏障；
 * {@code COMMITTED} 之后的世界恢复失败进入受保护终止态 {@link State#WORLD_RESTORE_DEGRADED}，
 * 不自动解锁不安全世界写入，也不回滚已提交工程文件，同时保留失败原因与未完成恢复数据供 C.2 承接。</p>
 */
public final class ProjectWorldHandoffCoordinator {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectWorldHandoffCoordinator.class);
    private static final Object LOCK = new Object();
    private static final AtomicLong HANDOFF_ID_GEN = new AtomicLong(0L);
    private static final AtomicLong COMPLETED_HANDOFF_GEN = new AtomicLong(0L);

    /** 工程交接与持久化恢复最小状态机（C.1 + C.2）。 */
    public enum State {
        ACTIVE,
        HANDOFF_RESERVED,
        QUIESCING,
        HANDOFF_DRAINING,
        RECOVERY_PENDING,
        WORLD_RESTORE_DEGRADED
    }

    /** 可查询的不可变交接诊断快照。 */
    public record HandoffStatusSnapshot(
            State state,
            long handoffId,
            String worldIdentity,
            String dimensionKey,
            String sessionToken,
            long worldSessionGen,
            long sourceProjectRevision,
            long targetProjectRevision,
            boolean fileTransactionCommitted,
            int totalContainers,
            int totalBlocks,
            int completedBlocks,
            int remainingBlocks,
            int waitingForChunksBlocks,
            int permanentFailures,
            long elapsedMs,
            String failureReason,
            boolean hasRemainingRestoreData,
            String restoreBatchId,
            boolean awaitingChunkPersistence,
            int retryCount,
            int conflictSkippedBlocks
    ) {
        public boolean isWaitingForChunks() {
            return waitingForChunksBlocks > 0;
        }
    }

    private static volatile State currentState = State.ACTIVE;
    private static volatile long currentHandoffId = 0L;

    private static String worldIdentity;
    private static String dimensionKey;
    private static String sessionToken;
    private static long worldSessionGen;
    private static long sourceProjectRevision;
    private static long targetProjectRevision;
    private static boolean fileTransactionCommitted;
    private static long startedAtNanos;
    private static int totalContainers;
    private static int totalBlocks;
    private static int completedBlocks;
    private static int remainingBlocks;
    private static int waitingForChunksBlocks;
    private static int permanentFailures;
    private static String failureReason;
    private static Object remainingRestoreData;
    private static Path activeJournalDir;
    private static String activeRestoreBatchId;
    private static boolean awaitingChunkPersistence;
    private static int retryCount;
    private static int conflictSkippedBlocks;
    private static String lastConflictSummary;

    private ProjectWorldHandoffCoordinator() {}

    /** 上次完成交接时记录的用户修改冲突摘要（若无冲突则为 null）。 */
    public static String lastConflictSummary() {
        synchronized (LOCK) {
            return lastConflictSummary;
        }
    }

    /** 已完成工程交接的全局单调代次（供 C2-G3 校验旧延迟回调是否跨工程）。 */
    public static long completedHandoffGeneration() {
        return COMPLETED_HANDOFF_GEN.get();
    }

    public static State currentState() {
        return currentState;
    }

    public static long currentHandoffId() {
        return currentHandoffId;
    }

    /** 是否处于交接屏障或降级保护状态（非 ACTIVE）。 */
    public static boolean isHandoffActive() {
        return currentState != State.ACTIVE;
    }

    /** 是否应阻止所有非交接批次的 Director 真实世界写入操作。 */
    public static boolean isWorldMutationBlocked() {
        return currentState != State.ACTIVE;
    }

    /** 是否应阻止新的工程切换/新建/重载操作。 */
    public static boolean isProjectSwitchBlocked() {
        return currentState != State.ACTIVE;
    }

    /** 是否应阻止时间线播放世界驱动或启动新视频导出。 */
    public static boolean isPlaybackOrExportBlocked() {
        return currentState != State.ACTIVE;
    }

    public static boolean isDegraded() {
        return currentState == State.WORLD_RESTORE_DEGRADED;
    }

    /**
     * 预建立交接屏障（必须在模型替换与容器清空之前调用）。
     *
     * @return 成功返回正数 {@code handoffId}；若当前已在交接或处于 {@code WORLD_RESTORE_DEGRADED} 则返回 {@code -1L}
     */
    public static long reserveHandoff(ProjectWorldBinding.Binding binding, long sourceRev, String reason) {
        synchronized (LOCK) {
            if (currentState != State.ACTIVE) {
                LOGGER.warn("[WorldHandoff] 拒绝预留交接屏障（当前状态={}，handoffId={}，原因={}）",
                        currentState, currentHandoffId, reason);
                return -1L;
            }
            long id = HANDOFF_ID_GEN.incrementAndGet();
            currentHandoffId = id;
            currentState = State.HANDOFF_RESERVED;
            worldIdentity = binding != null ? binding.worldIdentity() : null;
            dimensionKey = binding != null ? binding.dimensionKey() : null;
            sessionToken = binding != null ? binding.sessionToken() : ProjectWorldBinding.currentSessionToken();
            worldSessionGen = WorldPlaySession.currentGeneration();
            sourceProjectRevision = sourceRev;
            targetProjectRevision = -1L;
            fileTransactionCommitted = false;
            startedAtNanos = System.nanoTime();
            totalContainers = 0;
            totalBlocks = 0;
            completedBlocks = 0;
            remainingBlocks = 0;
            waitingForChunksBlocks = 0;
            permanentFailures = 0;
            failureReason = null;
            remainingRestoreData = null;
            LOGGER.info("[WorldHandoff] 预建立交接屏障: handoffId={}, world={}, dim={}, sessionGen={}, reason={}",
                    id, worldIdentity, dimensionKey, worldSessionGen, reason);
            return id;
        }
    }

    /** 进入 QUIESCING：通知服务端停止旧任务并捕获不可变恢复批次。 */
    public static boolean markQuiescing(long handoffId) {
        synchronized (LOCK) {
            if (handoffId <= 0 || currentHandoffId != handoffId) {
                return false;
            }
            if (currentState != State.HANDOFF_RESERVED && currentState != State.QUIESCING) {
                return false;
            }
            currentState = State.QUIESCING;
            return true;
        }
    }

    /** 标记文件事务已越过不可逆 COMMITTED 边界。 */
    public static boolean markFileTransactionCommitted(long handoffId, long targetRev) {
        synchronized (LOCK) {
            if (handoffId <= 0 || currentHandoffId != handoffId) {
                return false;
            }
            fileTransactionCommitted = true;
            targetProjectRevision = targetRev;
            return true;
        }
    }

    /** 进入 HANDOFF_DRAINING：独立恢复批次开始在服务端按预算分帧恢复。 */
    public static boolean beginDraining(long handoffId, int containers, int blocks) {
        synchronized (LOCK) {
            if (handoffId <= 0 || currentHandoffId != handoffId) {
                return false;
            }
            if (currentState != State.HANDOFF_RESERVED
                    && currentState != State.QUIESCING
                    && currentState != State.HANDOFF_DRAINING
                    && currentState != State.RECOVERY_PENDING) {
                return false;
            }
            currentState = State.HANDOFF_DRAINING;
            totalContainers = Math.max(0, containers);
            totalBlocks = Math.max(0, blocks);
            completedBlocks = 0;
            remainingBlocks = Math.max(0, blocks);
            waitingForChunksBlocks = 0;
            permanentFailures = 0;
            awaitingChunkPersistence = false;
            conflictSkippedBlocks = 0;
            LOGGER.info("[WorldHandoff] 进入分批恢复阶段: handoffId={}, containers={}, blocks={}",
                    handoffId, totalContainers, totalBlocks);
            return true;
        }
    }

    /** 绑定当前交接对应的持久化恢复日志目录与批次 ID（C.2-B）。 */
    public static void attachJournal(long handoffId, Path worldDirectorDir, String restoreBatchId) {
        synchronized (LOCK) {
            if (handoffId <= 0 || currentHandoffId != handoffId) {
                return;
            }
            activeJournalDir = worldDirectorDir != null ? worldDirectorDir.toAbsolutePath().normalize() : null;
            activeRestoreBatchId = restoreBatchId;
        }
    }

    public static Path activeJournalDir() {
        synchronized (LOCK) {
            return activeJournalDir;
        }
    }

    public static String activeRestoreBatchId() {
        synchronized (LOCK) {
            return activeRestoreBatchId;
        }
    }

    /** 标记方块已全部写入内存，正在等待 Minecraft 区块持久化确认（期间绝不删除唯一恢复日志，不解除门禁）。 */
    public static void markAwaitingChunkPersistence(long handoffId, int conflictSkipped) {
        synchronized (LOCK) {
            if (handoffId <= 0 || currentHandoffId != handoffId) {
                return;
            }
            awaitingChunkPersistence = true;
            conflictSkippedBlocks = Math.max(0, conflictSkipped);
        }
    }

    /** 更新 HANDOFF_DRAINING 进度与等待区块状态。 */
    public static void updateDrainProgress(
            long handoffId,
            int completed,
            int remaining,
            int waitingForChunks,
            int failures) {
        synchronized (LOCK) {
            if (handoffId <= 0 || currentHandoffId != handoffId || currentState != State.HANDOFF_DRAINING) {
                return;
            }
            completedBlocks = Math.max(0, completed);
            remainingBlocks = Math.max(0, remaining);
            waitingForChunksBlocks = Math.max(0, waitingForChunks);
            permanentFailures = Math.max(0, failures);
        }
    }

    /** 恢复全部完成且已确认区块持久化（或无持久化日志）：清理日志、解除交接屏障、正式激活新工程。 */
    public static boolean completeHandoff(long handoffId) {
        return completeHandoff(handoffId, true);
    }

    /**
     * 完成交接。{@code deleteJournal=true} 表示已确认区块持久化，安全删除对应 batchId 的磁盘恢复记录；
     * {@code deleteJournal=false} 表示保守保留磁盘恢复记录。
     */
    public static boolean completeHandoff(long handoffId, boolean deleteJournal) {
        return completeHandoff(handoffId, deleteJournal, 0, null);
    }

    public static boolean completeHandoff(long handoffId, boolean deleteJournal, int conflictCount, String conflictSummary) {
        int restoredBlocks;
        int restoredContainers;
        Path journalDirToClean;
        String batchIdToClean;
        synchronized (LOCK) {
            if (handoffId <= 0 || currentHandoffId != handoffId) {
                return false;
            }
            if (currentState == State.WORLD_RESTORE_DEGRADED || currentState == State.ACTIVE) {
                return false;
            }
            restoredBlocks = totalBlocks;
            restoredContainers = totalContainers;
            journalDirToClean = activeJournalDir;
            batchIdToClean = activeRestoreBatchId;
            lastConflictSummary = conflictCount > 0 ? conflictSummary : null;
            COMPLETED_HANDOFF_GEN.incrementAndGet();
            clearToActiveLocked();
        }
        boolean journalDeleted = false;
        if (deleteJournal && journalDirToClean != null) {
            journalDeleted = WorldRestoreJournal.deleteIfMatches(journalDirToClean, batchIdToClean);
            if (!journalDeleted) {
                LOGGER.warn("[WorldHandoff] 恢复完成但清理磁盘恢复日志未成功 (dir={}, batchId={})",
                        journalDirToClean, batchIdToClean);
                ContainerStatusFeedback.show("旧工程方块已恢复，但清理恢复日志文件失败（下次启动将幂等检查）");
            }
        }
        LOGGER.info("[WorldHandoff] 工程交接恢复完成，解除屏障激活新工程: handoffId={}, containers={}, blocks={}, conflicts={}, journalDeleted={}",
                handoffId, restoredContainers, restoredBlocks, conflictCount, journalDeleted);
        if (conflictCount > 0) {
            ContainerStatusFeedback.show("旧工程恢复完成，但有 " + conflictCount + " 个方块存在用户修改已保留未覆盖");
        } else if (restoredContainers > 0) {
            ContainerStatusFeedback.show("旧工程世界方块恢复完成，新工程已激活");
        }
        return true;
    }

    /**
     * 重新进入世界时检测到未完成的持久化恢复记录，立即锁定写入门禁进入 RECOVERY_PENDING（C.2-E）。
     */
    public static long enterRecoveryPendingFromJournal(
            Path worldDirectorDir,
            WorldRestoreJournal.JournalRecord record,
            ProjectWorldBinding.Binding currentBinding) {
        synchronized (LOCK) {
            if (record == null) return -1L;
            long id = HANDOFF_ID_GEN.incrementAndGet();
            currentHandoffId = id;
            currentState = State.RECOVERY_PENDING;
            worldIdentity = currentBinding != null ? currentBinding.worldIdentity() : record.worldIdentity();
            dimensionKey = currentBinding != null ? currentBinding.dimensionKey() : record.dimensionKey();
            sessionToken = currentBinding != null ? currentBinding.sessionToken() : ProjectWorldBinding.currentSessionToken();
            worldSessionGen = WorldPlaySession.currentGeneration();
            sourceProjectRevision = 0L;
            targetProjectRevision = -1L;
            fileTransactionCommitted = true;
            startedAtNanos = System.nanoTime();
            totalContainers = record.containers().size();
            totalBlocks = record.totalBlocks();
            completedBlocks = record.completedBlocks();
            remainingBlocks = Math.max(0, record.totalBlocks() - record.completedBlocks());
            waitingForChunksBlocks = 0;
            permanentFailures = 0;
            failureReason = record.failureReason();
            remainingRestoreData = record.toRestoreDescriptors();
            activeJournalDir = worldDirectorDir != null ? worldDirectorDir.toAbsolutePath().normalize() : null;
            activeRestoreBatchId = record.restoreBatchId();
            awaitingChunkPersistence = (record.state() == WorldRestoreJournal.JournalState.AWAITING_CHUNK_PERSISTENCE);
            retryCount = record.retryCount();
            conflictSkippedBlocks = 0;
            LOGGER.info("[WorldHandoff] 检测到世界未完成恢复记录，进入 RECOVERY_PENDING: handoffId={}, batchId={}, blocks={}",
                    id, activeRestoreBatchId, totalBlocks);
            return id;
        }
    }

    /** 重新进入世界时检测到损坏的恢复记录：绝不删除，直接进入受保护 WORLD_RESTORE_DEGRADED。 */
    public static long enterCorruptedJournalDegraded(Path worldDirectorDir, String reason) {
        String msg;
        long id;
        synchronized (LOCK) {
            id = HANDOFF_ID_GEN.incrementAndGet();
            currentHandoffId = id;
            fileTransactionCommitted = true;
            startedAtNanos = System.nanoTime();
            activeJournalDir = worldDirectorDir != null ? worldDirectorDir.toAbsolutePath().normalize() : null;
            activeRestoreBatchId = null;
            msg = safeReason(reason);
            transitionToDegradedLocked(msg, null);
        }
        LOGGER.error("[WorldHandoff] 检测到损坏的世界恢复记录，锁定写入保护 (handoffId={}): {}", id, msg);
        ContainerStatusFeedback.show("检测到损坏的世界恢复记录，已锁定 Director 写入保护：" + msg);
        return id;
    }

    /**
     * 安全重试处于 {@code WORLD_RESTORE_DEGRADED} 或 {@code RECOVERY_PENDING} 的恢复任务（C.2-C / C.2-H）。
     */
    @SuppressWarnings("unchecked")
    public static boolean retryPendingOrDegradedRestore() {
        Path journalDir;
        String batchId;
        Object rawRemaining;
        int nextRetry;
        long newHandoffId;
        String token;
        synchronized (LOCK) {
            if (currentState != State.WORLD_RESTORE_DEGRADED && currentState != State.RECOVERY_PENDING) {
                return false;
            }
            journalDir = activeJournalDir;
            batchId = activeRestoreBatchId;
            rawRemaining = remainingRestoreData;
            nextRetry = retryCount + 1;
        }

        // 优先从磁盘恢复记录读取完整待恢复数据，其次使用内存保留的描述符
        java.util.List<com.director.core.container.visibility.ContainerVisibilityService.HandoffContainerDescriptor> descriptors = null;
        WorldRestoreJournal.JournalRecord loadedRecord = null;
        if (journalDir != null) {
            var outcome = WorldRestoreJournal.load(journalDir);
            if (outcome.status() == WorldRestoreJournal.LoadStatus.CORRUPTED) {
                ContainerStatusFeedback.show("恢复记录已损坏，无法自动重试：" + outcome.errorMessage());
                return false;
            }
            if (outcome.status() == WorldRestoreJournal.LoadStatus.LOADED) {
                loadedRecord = outcome.record();
                descriptors = loadedRecord.toRestoreDescriptors();
                batchId = loadedRecord.restoreBatchId();
            }
        }
        if ((descriptors == null || descriptors.isEmpty()) && rawRemaining instanceof java.util.List<?> list) {
            var casted = new java.util.ArrayList<com.director.core.container.visibility.ContainerVisibilityService.HandoffContainerDescriptor>();
            for (Object item : list) {
                if (item instanceof com.director.core.container.visibility.ContainerVisibilityService.HandoffContainerDescriptor d) {
                    casted.add(d);
                }
            }
            if (!casted.isEmpty()) {
                descriptors = casted;
            }
        }
        if (descriptors == null || descriptors.isEmpty()) {
            ContainerStatusFeedback.show("缺少可重试的恢复数据，已保持写入保护");
            return false;
        }

        var visibility = com.director.core.DirectorServices.isInitialized()
                ? com.director.core.DirectorServices.get().visibilityOrNull()
                : null;
        if (visibility == null) {
            ContainerStatusFeedback.show("服务端可见性服务未就绪，无法重试恢复");
            return false;
        }

        ProjectWorldBinding.Binding binding = ProjectWorldBinding.captureCurrent();
        token = binding != null ? binding.sessionToken() : ProjectWorldBinding.currentSessionToken();
        synchronized (LOCK) {
            newHandoffId = HANDOFF_ID_GEN.incrementAndGet();
            currentHandoffId = newHandoffId;
            currentState = State.HANDOFF_RESERVED;
            worldIdentity = binding != null ? binding.worldIdentity() : worldIdentity;
            dimensionKey = binding != null ? binding.dimensionKey() : dimensionKey;
            sessionToken = token;
            worldSessionGen = WorldPlaySession.currentGeneration();
            fileTransactionCommitted = true;
            startedAtNanos = System.nanoTime();
            failureReason = null;
            retryCount = nextRetry;
            awaitingChunkPersistence = false;
            remainingRestoreData = descriptors;
            activeJournalDir = journalDir;
            activeRestoreBatchId = batchId;
        }

        if (journalDir != null && loadedRecord != null) {
            try {
                WorldRestoreJournal.save(journalDir, loadedRecord.withState(
                        WorldRestoreJournal.JournalState.DRAINING, loadedRecord.completedBlocks(), nextRetry, null));
            } catch (Exception e) {
                LOGGER.warn("[WorldHandoff] 更新重试计数到恢复日志失败（继续执行恢复）: {}", e.getMessage());
            }
        }

        var sub = visibility.submitHandoffRestoreBatch(newHandoffId, token, descriptors, true);
        return sub.status() != ProjectLoadTransaction.WorldRestoreStatus.FAILED;
    }

    /**
     * 仅允许在 {@code COMMITTED} 之前中止并释放屏障（恢复原工程 A）。
     * 若文件事务已越过 {@code COMMITTED}，则绝不退回普通 {@code ACTIVE}，而是转入受保护的 {@code WORLD_RESTORE_DEGRADED}。
     */
    public static boolean abortBeforeCommit(long handoffId, String reason) {
        synchronized (LOCK) {
            if (handoffId <= 0 || currentHandoffId != handoffId) {
                return false;
            }
            if (fileTransactionCommitted) {
                LOGGER.error("[WorldHandoff] 事务已 COMMITTED，拒绝通过 abortBeforeCommit 释放屏障，转入 WORLD_RESTORE_DEGRADED: {}",
                        reason);
                transitionToDegradedLocked("提交后恢复异常：" + safeReason(reason), remainingRestoreData);
                return false;
            }
            clearToActiveLocked();
            LOGGER.info("[WorldHandoff] 提交前中止交接并释放屏障，保留原工程: handoffId={}, reason={}",
                    handoffId, safeReason(reason));
            return true;
        }
    }

    /**
     * 恢复失败时进入受保护的 {@link State#WORLD_RESTORE_DEGRADED} 终止态：
     * 绝不自动解除世界写入保护，绝不回滚已提交工程文件，保留失败原因与未完成恢复数据。
     */
    public static boolean markDegraded(long handoffId, String reason, Object uncompletedRestoreData) {
        String msg;
        Path journalDir;
        String batchId;
        int retries;
        synchronized (LOCK) {
            if (handoffId <= 0 || currentHandoffId != handoffId) {
                return false;
            }
            msg = safeReason(reason);
            transitionToDegradedLocked(msg, uncompletedRestoreData);
            journalDir = activeJournalDir;
            batchId = activeRestoreBatchId;
            retries = retryCount;
        }
        // C.2-B: 若存在磁盘恢复记录，将其状态同步标记为 DEGRADED 并保留完整数据，绝不删除
        if (journalDir != null && batchId != null) {
            try {
                var loaded = WorldRestoreJournal.load(journalDir);
                if (loaded.status() == WorldRestoreJournal.LoadStatus.LOADED
                        && batchId.equals(loaded.record().restoreBatchId())) {
                    WorldRestoreJournal.save(journalDir, loaded.record().withState(
                            WorldRestoreJournal.JournalState.DEGRADED, completedBlocks, retries, msg));
                }
            } catch (Exception e) {
                LOGGER.warn("[WorldHandoff] 持久化 DEGRADED 状态到恢复日志失败: {}", e.getMessage());
            }
        }
        LOGGER.error("[WorldHandoff] 进入受保护降级态 WORLD_RESTORE_DEGRADED (handoffId={}): {}", handoffId, msg);
        ContainerStatusFeedback.show("旧工程世界方块恢复未完成，已锁定新工程世界写入保护：" + msg);
        return true;
    }

    /** 校验某个交接任务是否仍然属于当前有效世界会话与交接 ID。 */
    public static boolean isHandoffOwnerValid(long handoffId, long expectedWorldSessionGen, String expectedSessionToken) {
        synchronized (LOCK) {
            if (handoffId <= 0 || currentHandoffId != handoffId) {
                return false;
            }
            if (currentState == State.ACTIVE || currentState == State.WORLD_RESTORE_DEGRADED) {
                return false;
            }
            if (WorldPlaySession.currentGeneration() != expectedWorldSessionGen) {
                return false;
            }
            if (expectedSessionToken != null && !Objects.equals(expectedSessionToken, sessionToken)) {
                return false;
            }
            return true;
        }
    }

    /** 断连/离开当前世界存档时清理当前世界内存态交接屏障。 */
    public static void resetOnWorldDisconnect() {
        synchronized (LOCK) {
            if (currentState != State.ACTIVE) {
                LOGGER.info("[WorldHandoff] 世界断连，清理当前会话交接状态: prevState={}, handoffId={}",
                        currentState, currentHandoffId);
            }
            clearToActiveLocked();
        }
    }

    /** 供测试清理静态状态。 */
    public static void resetForTests() {
        synchronized (LOCK) {
            lastConflictSummary = null;
            clearToActiveLocked();
        }
    }

    /** 获取未完成恢复数据（供 C.2 恢复重试/接管契约使用）。 */
    public static Object getRemainingRestoreData() {
        synchronized (LOCK) {
            return remainingRestoreData;
        }
    }

    public static HandoffStatusSnapshot currentStatusSnapshot() {
        synchronized (LOCK) {
            long elapsedMs = currentState == State.ACTIVE || startedAtNanos == 0L
                    ? 0L
                    : Math.max(0L, (System.nanoTime() - startedAtNanos) / 1_000_000L);
            return new HandoffStatusSnapshot(
                    currentState,
                    currentHandoffId,
                    worldIdentity,
                    dimensionKey,
                    sessionToken,
                    worldSessionGen,
                    sourceProjectRevision,
                    targetProjectRevision,
                    fileTransactionCommitted,
                    totalContainers,
                    totalBlocks,
                    completedBlocks,
                    remainingBlocks,
                    waitingForChunksBlocks,
                    permanentFailures,
                    elapsedMs,
                    failureReason,
                    remainingRestoreData != null,
                    activeRestoreBatchId,
                    awaitingChunkPersistence,
                    retryCount,
                    conflictSkippedBlocks);
        }
    }

    /** 面向用户的门禁拒绝提示文案。 */
    public static String blockedOperationMessage(String operationLabel) {
        HandoffStatusSnapshot snap = currentStatusSnapshot();
        String op = (operationLabel == null || operationLabel.isBlank()) ? "该操作" : operationLabel;
        return switch (snap.state()) {
            case ACTIVE -> "";
            case WORLD_RESTORE_DEGRADED -> op + "已阻止：旧工程世界方块恢复失败，当前处于降级保护状态（"
                    + safeReason(snap.failureReason()) + "），请点击状态栏重试恢复";
            case RECOVERY_PENDING -> op + "已阻止：当前世界存在未完成的旧工程方块恢复任务，正在等待恢复完成";
            case HANDOFF_DRAINING -> snap.awaitingChunkPersistence()
                    ? op + "已暂停：正在等待 Minecraft 区块持久化确认"
                    : (snap.isWaitingForChunks()
                            ? op + "已暂停：正在等待区块加载以恢复旧工程方块（剩余 " + snap.remainingBlocks() + "，等待区块 " + snap.waitingForChunksBlocks() + "）"
                            : op + "已暂停：正在恢复旧工程世界方块（剩余 " + snap.remainingBlocks() + "/" + snap.totalBlocks() + "）");
            case HANDOFF_RESERVED, QUIESCING -> op + "已暂停：正在准备工程交接并停止旧工程世界任务";
        };
    }

    private static void transitionToDegradedLocked(String msg, Object uncompletedRestoreData) {
        currentState = State.WORLD_RESTORE_DEGRADED;
        failureReason = msg;
        awaitingChunkPersistence = false;
        if (uncompletedRestoreData != null) {
            remainingRestoreData = uncompletedRestoreData;
        }
    }

    private static void clearToActiveLocked() {
        currentState = State.ACTIVE;
        currentHandoffId = 0L;
        worldIdentity = null;
        dimensionKey = null;
        sessionToken = null;
        worldSessionGen = 0L;
        sourceProjectRevision = 0L;
        targetProjectRevision = -1L;
        fileTransactionCommitted = false;
        startedAtNanos = 0L;
        totalContainers = 0;
        totalBlocks = 0;
        completedBlocks = 0;
        remainingBlocks = 0;
        waitingForChunksBlocks = 0;
        permanentFailures = 0;
        failureReason = null;
        remainingRestoreData = null;
        activeJournalDir = null;
        activeRestoreBatchId = null;
        awaitingChunkPersistence = false;
        retryCount = 0;
        conflictSkippedBlocks = 0;
    }

    private static String safeReason(String reason) {
        return (reason == null || reason.isBlank()) ? "未知恢复异常" : reason;
    }
}
