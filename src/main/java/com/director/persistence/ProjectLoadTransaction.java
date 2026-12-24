package com.director.persistence;

import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerStatusFeedback;
import com.director.core.container.persistence.ContainerPersistence;
import com.director.core.container.visibility.ContainerVisibilityService;
import com.director.export.video.VideoExportManager;
import com.director.timeline.audio.TimelineAudioLoadHook;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 工程加载协调事务（Phase 2.7.4.1-A-R1 & R2 加固版）。
 *
 * <p>严格执行五阶段状态机：{@code PREPARE -> VALIDATE -> BACKUP -> COMMIT (不可逆边界) -> FINALIZE}，
 * 任一提交前/提交中异常进入 {@code ROLLBACK}；一旦双文件磁盘写入完成并落盘 {@code COMMITTED} 标记，
 * 后续清理或 UI 通知异常绝不再触发回滚。</p>
 */
public final class ProjectLoadTransaction {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectLoadTransaction.class);
    private static final Gson GSON = new GsonBuilder().create();
    private static final AtomicBoolean TRANSACTION_ACTIVE = new AtomicBoolean(false);
    private static final ThreadLocal<String> ACTIVE_RESET_BATCH_ID = new ThreadLocal<>();
    /** Test-only: when TRUE, {@link #writeResetCommitProof} returns false without writing. */
    private static final ThreadLocal<Boolean> FORCE_RESET_PROOF_FAILURE = new ThreadLocal<>();
    /** Test-only: when TRUE, {@link #clearResetCommitProof} throws after durable commit (cleanup fault). */
    private static final ThreadLocal<Boolean> FORCE_CLEAR_PROOF_FAILURE = new ThreadLocal<>();
    /** Test-only: force actor-registry memory restore failure inside unified rollback. */
    private static final ThreadLocal<Boolean> FORCE_ACTOR_REGISTRY_MEMORY_ROLLBACK_FAILURE = new ThreadLocal<>();
    /** Test-only: force actor-registry disk restore failure inside unified rollback. */
    private static final ThreadLocal<Boolean> FORCE_ACTOR_REGISTRY_DISK_ROLLBACK_FAILURE = new ThreadLocal<>();

    public static final String TX_DIR_NAME = ".tx";
    public static final String TX_JOURNAL_NAME = "pending_switch.json";
    public static final String TX_TIMELINE_BAK = "timeline_model.json.tx-bak";
    public static final String TX_CONTAINERS_BAK = "containers.dat.tx-bak";
    public static final String TX_ACTOR_PATHS_BAK = "actor_paths.json.tx-bak";
    public static final String TX_ACTOR_REGISTRY_BAK = "actor_registry.json.tx-bak";
    /** Current journal schema (includes actor-path + actor-registry domains). */
    public static final int JOURNAL_SCHEMA_VERSION = 3;
    /** Legacy journals written before actor-path domain backup (C.2.1 compat). */
    public static final int JOURNAL_SCHEMA_VERSION_V1 = 1;
    /** Journals with path domain but without actor-registry domain (C.2.1). */
    public static final int JOURNAL_SCHEMA_VERSION_V2 = 2;
    public static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    public static final String STATUS_COMMITTED = "COMMITTED";
    private static final int MAX_JOURNAL_BYTES = 64 * 1024; // 64 KiB

    private ProjectLoadTransaction() {}

    /** 未完成事务恢复结果（ARC-R1-04）。 */
    public enum RecoveryOutcome {
        NO_PENDING,
        RECOVERED,
        RECOVERY_FAILED
    }

    /** 真实世界方块恢复任务提交状态（ARC-R1-02：明确区分异步提交与同步完成）。 */
    public enum WorldRestoreStatus {
        NONE,
        SUBMITTED,
        FAILED
    }

    public record WorldRestoreSubmission(WorldRestoreStatus status, int submittedContainers) {}

    /** 事务是否正在执行中（拦截并发工程切换、播放或导出进入半提交态）。 */
    public static boolean isTransactionActive() {
        return TRANSACTION_ACTIVE.get();
    }

    /** 故障注入钩子（默认无操作，仅供持久化事务回归测试使用）。 */
    public interface CommitHooks {
        CommitHooks NOOP = new CommitHooks() {};
        default void beforeHandoffDescriptorCapture() throws IOException {}
        default void beforeContainerCommit() throws IOException {}
        default void beforeTimelineCommit() throws IOException {}
        default void beforeTimelineDiskWrite(Path target) throws IOException {}
        default void beforeContainerDiskWrite(Path target) throws IOException {}
        default void beforeActorPathsDiskWrite(Path target) throws IOException {}
        default void beforeActorRegistryDiskWrite(Path target) throws IOException {}
        default void beforeCommitMarkerWrite(Path journalFile) throws IOException {}
        default void beforePostCommitCleanup(Path journalFile) throws IOException {}
        default void beforeWorldRestoreHandoffSubmit() throws IOException {}
        default void beforeRollbackDiskRestore() throws IOException {}
    }

    /**
     * 严格持久化事务日志（ARC-R1-03）：
     * 全部布尔/数值字段使用包装类型，禁止依赖 Java primitive 默认值把缺失字段误解释为 false。
     */
    public static final class TransactionJournal {
        public Integer schemaVersion;
        public String status;
        public String startedAt;
        public String sourceArchive;
        public Boolean timelineExisted;
        public Boolean containersExisted;
        public Boolean replaceContainers;
        public Long timelineBackupLength;
        public String timelineBackupSha256;
        public Long containersBackupLength;
        public String containersBackupSha256;
        /** C.2.1: whether world actor_paths.json existed before switch/reset. */
        public Boolean actorPathsExisted;
        public Boolean replaceActorPaths;
        public Long actorPathsBackupLength;
        public String actorPathsBackupSha256;
        /** C.2.2: whether world actor_registry.json existed before switch/reset. */
        public Boolean actorRegistryExisted;
        public Boolean replaceActorRegistry;
        public Long actorRegistryBackupLength;
        public String actorRegistryBackupSha256;
        /** C.2-B: 与本次工程切换绑定的真实世界恢复批次 ID（用于覆盖 COMMITTED 与恢复日志晋升间的崩溃窗口）。 */
        public String restoreBatchId;
    }

    /** C.2-E: 启动/重进世界时恢复日志检查结果。 */
    public enum WorldJournalRecoveryOutcome {
        NONE,
        RESUMED,
        DEGRADED,
        CORRUPTED,
        DISCARDED_UNCOMMITTED,
        WORLD_MISMATCH
    }

    /** 检查指定世界是否存在尚未解决（非 COMMITTED）的事务日志（ARC-R1-05）。 */
    public static boolean hasUnresolvedTransaction(Path worldDirectorDir) {
        if (worldDirectorDir == null) {
            return false;
        }
        Path dir = worldDirectorDir.toAbsolutePath().normalize();
        Path journalFile = dir.resolve(TX_DIR_NAME).resolve(TX_JOURNAL_NAME);
        if (!Files.exists(journalFile)) {
            return false;
        }
        try {
            TransactionJournal journal = readAndValidateJournalFormat(journalFile);
            if (STATUS_COMMITTED.equals(journal.status)) {
                return false;
            }
        } catch (Exception ignored) {
            // 损坏或不可读日志视为未解决，禁止覆盖！
        }
        return true;
    }

    /**
     * 启动/世界加载时检查并处理未完成事务（ARC-R1-03 / ARC-R1-04 / R1-06）。
     * <ul>
     *   <li>无日志 → {@link RecoveryOutcome#NO_PENDING}</li>
     *   <li>{@code COMMITTED} 遗留日志 → 仅清理残留事务文件，绝不回滚已提交工程 → {@link RecoveryOutcome#NO_PENDING}</li>
     *   <li>{@code IN_PROGRESS} 日志 → 先严格校验所有必要字段与全部备份文件长度/SHA-256，全部通过后才恢复双域主文件 → {@link RecoveryOutcome#RECOVERED}</li>
     *   <li>损坏/缺字段/未知版本/备份损坏 → 绝不删除或修改主文件，保留备份并锁定时间线+容器双域写入 → {@link RecoveryOutcome#RECOVERY_FAILED}</li>
     * </ul>
     */
    public static RecoveryOutcome recoverIncompleteTransaction(Path worldDirectorDir) {
        if (worldDirectorDir == null) {
            return RecoveryOutcome.NO_PENDING;
        }
        Path dir = worldDirectorDir.toAbsolutePath().normalize();
        Path txDir = dir.resolve(TX_DIR_NAME);
        Path journalFile = txDir.resolve(TX_JOURNAL_NAME);
        if (!Files.exists(journalFile)) {
            return RecoveryOutcome.NO_PENDING;
        }

        Path timelineFile = dir.resolve("timeline_model.json");
        Path containersFile = dir.resolve("containers.dat");
        Path actorPathsFile = dir.resolve("actor_paths.json");
        Path actorRegistryFile = dir.resolve("actor_registry.json");
        Path timelineBak = txDir.resolve(TX_TIMELINE_BAK);
        Path containersBak = txDir.resolve(TX_CONTAINERS_BAK);
        Path actorPathsBak = txDir.resolve(TX_ACTOR_PATHS_BAK);
        Path actorRegistryBak = txDir.resolve(TX_ACTOR_REGISTRY_BAK);

        LOGGER.warn("[ProjectLoadTransaction] 检测到工程切换事务日志: {}", journalFile);
        try {
            TransactionJournal journal = readAndValidateJournalFormat(journalFile);
            if (STATUS_COMMITTED.equals(journal.status)) {
                // R1-B4: 清理已提交事务日志前，必须先检查并晋升关联的 PREPARED 世界恢复日志，绝不提前丢失提交证明！
                if (journal.restoreBatchId != null && !journal.restoreBatchId.isBlank()) {
                    WorldRestoreJournal.LoadOutcome restoreOutcome = WorldRestoreJournal.load(dir);
                    if (restoreOutcome.status() == WorldRestoreJournal.LoadStatus.LOADED
                            && restoreOutcome.record().state() == WorldRestoreJournal.JournalState.PREPARED
                            && journal.restoreBatchId.equals(restoreOutcome.record().restoreBatchId())) {
                        try {
                            WorldRestoreJournal.save(dir, restoreOutcome.record().withState(
                                    WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE, 0, 0, null));
                            LOGGER.info("[ProjectLoadTransaction] 已在清理 COMMITTED 事务日志前晋升关联恢复日志: batchId={}",
                                    journal.restoreBatchId);
                        } catch (Exception promoteErr) {
                            LOGGER.error("[ProjectLoadTransaction] 晋升关联恢复日志失败，保留 pending_switch.json 作为提交证明: {}",
                                    promoteErr.getMessage());
                            return RecoveryOutcome.NO_PENDING;
                        }
                    }
                }
                LOGGER.info("[ProjectLoadTransaction] 检测到已提交事务的遗留清理日志，仅清理临时文件（不回滚已提交工程）");
                cleanupTxFilesBestEffort(journalFile, timelineBak, containersBak, actorPathsBak, actorRegistryBak, txDir);
                return RecoveryOutcome.NO_PENDING;
            }

            // C.2.1-R1 / F04 / C.2.2: v1 IN_PROGRESS — only auto-restore when path+registry domains provably untouched.
            if (journal.schemaVersion != null && journal.schemaVersion == JOURNAL_SCHEMA_VERSION_V1) {
                boolean pathBakExists = Files.isRegularFile(actorPathsBak);
                boolean pathFileExists = Files.isRegularFile(actorPathsFile);
                boolean registryBakExists = Files.isRegularFile(actorRegistryBak);
                boolean registryFileExists = Files.isRegularFile(actorRegistryFile);
                if (pathBakExists || pathFileExists || registryBakExists || registryFileExists) {
                    String msg = "检测到 Schema v1 未完成工程事务且无法证明演员路径/注册表域安全（存在 actor_paths/actor_registry 主文件或备份），"
                            + "已保留全部主文件与备份并锁定写入（" + txDir + "）。请勿覆盖 pending_switch.json。";
                    LOGGER.error("[ProjectLoadTransaction] {}", msg);
                    lockAllDomainsForWorld(timelineFile, containersFile, actorPathsFile, actorRegistryFile, msg);
                    return RecoveryOutcome.RECOVERY_FAILED;
                }
                LOGGER.warn("[ProjectLoadTransaction] Schema v1 未完成事务且无路径/注册表主文件/备份，按原双域契约恢复时间线与容器: {}", dir);
                // Fall through to timeline/containers restore with path/registry replace treated as absent.
            }

            // IN_PROGRESS: 修改任何主文件前先完成全部备份预校验（各域全过才写主文件）
            byte[] verifiedTimelineBackup = null;
            if (Boolean.TRUE.equals(journal.timelineExisted)) {
                verifiedTimelineBackup = readAndVerifyBackup(
                        timelineBak, journal.timelineBackupLength, journal.timelineBackupSha256, "时间线");
            }
            byte[] verifiedContainersBackup = null;
            if (Boolean.TRUE.equals(journal.replaceContainers) && Boolean.TRUE.equals(journal.containersExisted)) {
                verifiedContainersBackup = readAndVerifyBackup(
                        containersBak, journal.containersBackupLength, journal.containersBackupSha256, "容器");
            }
            byte[] verifiedActorPathsBackup = null;
            if (Boolean.TRUE.equals(journal.replaceActorPaths) && Boolean.TRUE.equals(journal.actorPathsExisted)) {
                verifiedActorPathsBackup = readAndVerifyBackup(
                        actorPathsBak, journal.actorPathsBackupLength, journal.actorPathsBackupSha256, "演员路径");
            }
            byte[] verifiedActorRegistryBackup = null;
            if (Boolean.TRUE.equals(journal.replaceActorRegistry) && Boolean.TRUE.equals(journal.actorRegistryExisted)) {
                verifiedActorRegistryBackup = readAndVerifyBackup(
                        actorRegistryBak, journal.actorRegistryBackupLength, journal.actorRegistryBackupSha256, "演员注册表");
            }

            if (Boolean.TRUE.equals(journal.timelineExisted)) {
                final byte[] bytes = verifiedTimelineBackup;
                AtomicFileWriter.write(timelineFile, tmp -> Files.write(tmp, bytes));
            } else {
                Files.deleteIfExists(timelineFile);
            }
            if (Boolean.TRUE.equals(journal.replaceContainers)) {
                if (Boolean.TRUE.equals(journal.containersExisted)) {
                    final byte[] bytes = verifiedContainersBackup;
                    AtomicFileWriter.write(containersFile, tmp -> Files.write(tmp, bytes));
                } else {
                    Files.deleteIfExists(containersFile);
                }
            }
            if (Boolean.TRUE.equals(journal.replaceActorPaths)) {
                if (Boolean.TRUE.equals(journal.actorPathsExisted)) {
                    final byte[] bytes = verifiedActorPathsBackup;
                    AtomicFileWriter.write(actorPathsFile, tmp -> Files.write(tmp, bytes));
                } else {
                    Files.deleteIfExists(actorPathsFile);
                }
            }
            if (Boolean.TRUE.equals(journal.replaceActorRegistry)) {
                if (Boolean.TRUE.equals(journal.actorRegistryExisted)) {
                    final byte[] bytes = verifiedActorRegistryBackup;
                    AtomicFileWriter.write(actorRegistryFile, tmp -> Files.write(tmp, bytes));
                } else {
                    Files.deleteIfExists(actorRegistryFile);
                }
            }

            TimelineModelPersistence.setSaveGuardBlocked(timelineFile, false);
            ContainerPersistence.setTransactionRecoveryBlocked(containersFile, false);
            com.director.actor.path.persistence.ActorPathPersistence.setTransactionRecoveryBlocked(actorPathsFile, false);
            com.director.actor.persistence.ActorRegistryPersistence.setTransactionRecoveryBlocked(actorRegistryFile, false);
            cleanupTxFilesBestEffort(journalFile, timelineBak, containersBak, actorPathsBak, actorRegistryBak, txDir);
            LOGGER.info("[ProjectLoadTransaction] 已从未完成事务中安全恢复多域主存档: {}", dir);
            return RecoveryOutcome.RECOVERED;
        } catch (Exception e) {
            LOGGER.error("[ProjectLoadTransaction] 未完成事务恢复失败，已保留原主存档与恢复备份并锁定多域写入: {}", e.getMessage(), e);
            lockAllDomainsForWorld(timelineFile, containersFile, actorPathsFile, actorRegistryFile,
                    "工程事务恢复失败，已保留备份(" + txDir + ")并锁定写入：" + safeMessage(e));
            return RecoveryOutcome.RECOVERY_FAILED;
        }
    }

    /**
     * 执行已通过 PREPARE & VALIDATE 的工程加载事务。
     */
    public static DirectorProjectArchive.LoadResult execute(
            DirectorProjectArchive.PreparedArchive prepared,
            TimelineModel liveModel,
            TimelineViewportState viewportState,
            ContainerManager containerManager,
            Path worldDirectorDir,
            Runnable onWorkspaceSwitched,
            CommitHooks hooks) {

        if (prepared == null || liveModel == null) {
            return DirectorProjectArchive.LoadResult.fail("事务参数无效：工程数据或实时模型为空");
        }
        if (VideoExportManager.getInstance().isExporting()) {
            return DirectorProjectArchive.LoadResult.fail("视频导出进行中，拒绝切换工程");
        }
        if (ProjectWorldHandoffCoordinator.isProjectSwitchBlocked()) {
            return DirectorProjectArchive.LoadResult.fail(
                    ProjectWorldHandoffCoordinator.blockedOperationMessage("切换工程"));
        }
        if (!TRANSACTION_ACTIVE.compareAndSet(false, true)) {
            return DirectorProjectArchive.LoadResult.fail("已有工程切换事务正在进行，请稍后重试");
        }
        // LC-F03: 等待任何已在执行中的容器自动保存写盘完成，确保 Stage 3 备份与 Stage 4 写入无 TOCTOU 并发
        ContainerPersistence.awaitActiveWriteCompletion();

        CommitHooks activeHooks = hooks != null ? hooks : CommitHooks.NOOP;
        Path dir = worldDirectorDir != null ? worldDirectorDir.toAbsolutePath().normalize() : null;
        Path timelineFile = dir != null ? dir.resolve("timeline_model.json") : null;
        Path containersFile = dir != null ? dir.resolve("containers.dat") : null;
        Path txDir = dir != null ? dir.resolve(TX_DIR_NAME) : null;
        Path journalFile = txDir != null ? txDir.resolve(TX_JOURNAL_NAME) : null;
        Path timelineBak = txDir != null ? txDir.resolve(TX_TIMELINE_BAK) : null;
        Path containersBak = txDir != null ? txDir.resolve(TX_CONTAINERS_BAK) : null;
        Path actorPathsBak = txDir != null ? txDir.resolve(TX_ACTOR_PATHS_BAK) : null;

        // ==================== STAGE 2.5: 未解决恢复点保护（ARC-R1-05） ====================
        if (dir != null && Files.exists(journalFile)) {
            try {
                TransactionJournal existing = readAndValidateJournalFormat(journalFile);
                if (STATUS_COMMITTED.equals(existing.status)) {
                    Path actorRegistryBakCleanup = txDir.resolve(TX_ACTOR_REGISTRY_BAK);
                    cleanupTxFilesBestEffort(journalFile, timelineBak, containersBak, actorPathsBak,
                            actorRegistryBakCleanup, txDir);
                } else {
                    TRANSACTION_ACTIVE.set(false);
                    return DirectorProjectArchive.LoadResult.fail(
                            "存在未完成的工程切换恢复点（" + txDir + "），禁止覆盖恢复备份；请先重启或修复后再切换工程");
                }
            } catch (Exception unreadable) {
                TRANSACTION_ACTIVE.set(false);
                return DirectorProjectArchive.LoadResult.fail(
                        "存在损坏或未解决的事务恢复日志（" + journalFile + "），已禁止覆盖以保护恢复备份");
            }
        }

        // ==================== STAGE 3: BACKUP (恢复点) ====================
        TimelineModelPersistence.TimelineDTO oldTimelineDto;
        boolean oldRecoveredPartial = liveModel.isRecoveredPartialLoad();
        Path oldRecoveredFile = liveModel.getRecoveredTimelineFile();
        boolean oldRecoveredAuthorized = liveModel.isRecoveredOverwriteAuthorized();
        boolean oldSaveGuardBlocked = timelineFile != null && TimelineModelPersistence.isSaveGuardBlocked(timelineFile);
        boolean oldContainerRecoveryBlocked = containersFile != null && ContainerPersistence.isTransactionRecoveryBlocked(containersFile);
        Path actorPathsFile = dir != null ? dir.resolve("actor_paths.json") : null;
        Path actorRegistryFile = dir != null ? dir.resolve("actor_registry.json") : null;
        Path actorRegistryBak = txDir != null ? txDir.resolve(TX_ACTOR_REGISTRY_BAK) : null;
        boolean oldActorPathsRecoveryBlocked = actorPathsFile != null
                && com.director.actor.path.persistence.ActorPathPersistence.isTransactionRecoveryBlocked(actorPathsFile);
        boolean oldActorRegistryRecoveryBlocked = actorRegistryFile != null
                && com.director.actor.persistence.ActorRegistryPersistence.isTransactionRecoveryBlocked(actorRegistryFile);
        boolean oldSuppressWrites = liveModel.isSuppressPersistenceWrites();
        byte[] oldContainerBytes = null;
        List<Container> oldContainersSnapshot = containerManager != null
                ? new ArrayList<>(containerManager.getAllContainers())
                : List.of();
        List<com.director.actor.path.ActorPathDefinition> oldActorPathsSnapshot =
                com.director.actor.path.ActorPathLibraryManager.snapshotDefinitions();
        // Live instance for identity-preserving pre-commit rollback (C.2.2-R1).
        com.director.actor.ActorRegistry oldActorRegistryLive =
                com.director.actor.ActorRegistryManager.captureLiveRegistryForTransaction();
        // C.2.3: project asset overlay is memory-only (no new disk transaction domain).
        com.director.actor.asset.project.ProjectAssetViews oldActorAssetViews =
                com.director.actor.asset.project.ProjectAssetViews.captureActive();
        boolean replaceActorPaths = !prepared.standaloneJson()
                && prepared.actorPathSnapshotKind() != DirectorProjectArchive.ActorPathSnapshotKind.NOT_APPLICABLE;
        boolean replaceActorRegistry = !prepared.standaloneJson()
                && prepared.actorRegistrySnapshotKind() != DirectorProjectArchive.ActorRegistrySnapshotKind.NOT_APPLICABLE;
        boolean replaceActorAssets = !prepared.standaloneJson()
                && prepared.actorAssetSnapshotKind() != DirectorProjectArchive.ActorAssetSnapshotKind.NOT_APPLICABLE;
        boolean actorAssetsMutated = false;
        TransactionJournal journal = null;
        byte[] backupTimelineRaw = null;
        byte[] backupContainersRaw = null;
        byte[] backupActorPathsRaw = null;
        byte[] backupActorRegistryRaw = null;

        try {
            oldTimelineDto = TimelineModelPersistence.toDTO(liveModel, viewportState);
            if (prepared.replaceContainers() && containerManager != null && containerManager.getContainerCount() > 0) {
                oldContainerBytes = ContainerPersistence.exportToBytes(containerManager);
            }
            if (dir != null) {
                Files.createDirectories(txDir);
                journal = new TransactionJournal();
                journal.schemaVersion = JOURNAL_SCHEMA_VERSION;
                journal.status = STATUS_IN_PROGRESS;
                journal.startedAt = Instant.now().toString();
                journal.sourceArchive = prepared.sourcePath().toString();
                journal.timelineExisted = Files.isRegularFile(timelineFile);
                journal.containersExisted = Files.isRegularFile(containersFile);
                journal.replaceContainers = prepared.replaceContainers();
                journal.replaceActorPaths = replaceActorPaths;
                journal.actorPathsExisted = replaceActorPaths && Files.isRegularFile(actorPathsFile);
                journal.replaceActorRegistry = replaceActorRegistry;
                journal.actorRegistryExisted = replaceActorRegistry && Files.isRegularFile(actorRegistryFile);

                if (Boolean.TRUE.equals(journal.timelineExisted)) {
                    backupTimelineRaw = Files.readAllBytes(timelineFile);
                    final byte[] rawTimeline = backupTimelineRaw;
                    AtomicFileWriter.write(timelineBak, tmp -> Files.write(tmp, rawTimeline));
                    journal.timelineBackupLength = (long) rawTimeline.length;
                    journal.timelineBackupSha256 = sha256Hex(rawTimeline);
                }
                if (Boolean.TRUE.equals(journal.replaceContainers) && Boolean.TRUE.equals(journal.containersExisted)) {
                    backupContainersRaw = Files.readAllBytes(containersFile);
                    final byte[] rawContainers = backupContainersRaw;
                    AtomicFileWriter.write(containersBak, tmp -> Files.write(tmp, rawContainers));
                    journal.containersBackupLength = (long) rawContainers.length;
                    journal.containersBackupSha256 = sha256Hex(rawContainers);
                }
                if (Boolean.TRUE.equals(journal.replaceActorPaths) && Boolean.TRUE.equals(journal.actorPathsExisted)) {
                    backupActorPathsRaw = Files.readAllBytes(actorPathsFile);
                    final byte[] rawPaths = backupActorPathsRaw;
                    AtomicFileWriter.write(actorPathsBak, tmp -> Files.write(tmp, rawPaths));
                    journal.actorPathsBackupLength = (long) rawPaths.length;
                    journal.actorPathsBackupSha256 = sha256Hex(rawPaths);
                }
                if (Boolean.TRUE.equals(journal.replaceActorRegistry) && Boolean.TRUE.equals(journal.actorRegistryExisted)) {
                    backupActorRegistryRaw = Files.readAllBytes(actorRegistryFile);
                    final byte[] rawRegistry = backupActorRegistryRaw;
                    AtomicFileWriter.write(actorRegistryBak, tmp -> Files.write(tmp, rawRegistry));
                    journal.actorRegistryBackupLength = (long) rawRegistry.length;
                    journal.actorRegistryBackupSha256 = sha256Hex(rawRegistry);
                }
                AtomicFileWriter.writeString(journalFile, GSON.toJson(journal));
            }
        } catch (Exception backupError) {
            TRANSACTION_ACTIVE.set(false);
            LOGGER.error("[ProjectLoadTransaction] 创建恢复点失败，已中止切换: {}", backupError.getMessage(), backupError);
            return DirectorProjectArchive.LoadResult.fail("无法创建旧工程恢复点，已保留当前工程：" + backupError.getMessage());
        }

        // ==================== STAGE 3.5: HANDOFF_RESERVED（模型替换前预建立交接屏障 + 持久化 PREPARED 恢复日志 C.2-B） ====================
        ProjectWorldBinding.Binding currentWorldBinding = ProjectWorldBinding.captureCurrent();
        String handoffSessionToken = ProjectWorldBinding.currentSessionToken();
        long handoffId = ProjectWorldHandoffCoordinator.reserveHandoff(
                currentWorldBinding,
                liveModel.getProjectRevision(),
                "project_switch:" + prepared.sourcePath().getFileName());
        if (handoffId < 0) {
            cleanupTxFilesBestEffort(journalFile, timelineBak, containersBak, actorPathsBak, txDir);
            TRANSACTION_ACTIVE.set(false);
            return DirectorProjectArchive.LoadResult.fail(
                    ProjectWorldHandoffCoordinator.blockedOperationMessage("切换工程"));
        }
        boolean prevPlaying = liveModel.isPlaying();
        List<ContainerVisibilityService.HandoffContainerDescriptor> handoffDescriptors;
        String restoreBatchId = null;
        WorldRestoreJournal.JournalRecord preparedRestoreJournal = null;
        try {
            if (prevPlaying) {
                liveModel.setPlaying(false);
            }
            activeHooks.beforeHandoffDescriptorCapture();
            handoffDescriptors = ContainerVisibilityService.captureRestoreDescriptors(
                    oldContainersSnapshot, prepared.replaceContainers());
            // C.2-B: 在旧工程模型被替换前，将需要真实世界恢复的快照持久化为 PREPARED 恢复日志；写入失败则阻止不安全切换（C2-T26）
            if (dir != null && hasAnyRestorableBlocks(handoffDescriptors, prepared.replaceContainers())) {
                restoreBatchId = java.util.UUID.randomUUID().toString();
                preparedRestoreJournal = WorldRestoreJournal.fromDescriptors(
                        restoreBatchId,
                        handoffId,
                        currentWorldBinding,
                        "active_workspace",
                        prepared.sourcePath().toString(),
                        WorldRestoreJournal.JournalState.PREPARED,
                        handoffDescriptors);
                if (!preparedRestoreJournal.containers().isEmpty()) {
                    WorldRestoreJournal.save(dir, preparedRestoreJournal);
                    ProjectWorldHandoffCoordinator.attachJournal(handoffId, dir, restoreBatchId);
                    if (journal != null) {
                        journal.restoreBatchId = restoreBatchId;
                    }
                } else {
                    restoreBatchId = null;
                    preparedRestoreJournal = null;
                }
            }
        } catch (Throwable initError) {
            LOGGER.error("[ProjectLoadTransaction] 工程交接初始化或持久化恢复日志失败，已释放屏障并保留原工程: {}",
                    initError.getMessage(), initError);
            if (dir != null && restoreBatchId != null) {
                WorldRestoreJournal.deleteIfMatches(dir, restoreBatchId);
            }
            if (prevPlaying) {
                try {
                    liveModel.setPlaying(true);
                } catch (Throwable ignored) {
                }
            }
            ProjectWorldHandoffCoordinator.abortBeforeCommit(handoffId, safeMessage(initError));
            cleanupTxFilesBestEffort(journalFile, timelineBak, containersBak, actorPathsBak, txDir);
            TRANSACTION_ACTIVE.set(false);
            return DirectorProjectArchive.LoadResult.fail(
                    "无法建立或持久化世界恢复记录（已保留原工作区）：" + safeMessage(initError));
        }

        // ==================== STAGE 4: COMMIT (协调提交，绝不提前改世界方块) ====================
        boolean containersMutated = false;
        boolean timelineMutated = false;
        boolean actorPathsMutated = false;
        boolean actorRegistryMutated = false;
        boolean diskMutated = false;
        boolean committed = false;
        boolean restoreJournalPromoted = (preparedRestoreJournal == null);
        int loadedContainers = 0;

        TimelineAudioLoadHook audioHook = liveModel.getAudioLoadHook();
        boolean prevAudioSuppress = audioHook.isSuppressAutoCreate();

        try {
            liveModel.setSuppressPersistenceWrites(true);
            audioHook.setSuppressAutoCreate(true);

            // 4.1 内存容器提交（完整 .director 始终整体替换，空容器工程也清空旧容器）
            if (prepared.replaceContainers() && containerManager != null) {
                activeHooks.beforeContainerCommit();
                containersMutated = true;
                loadedContainers = ContainerPersistence.importFromBytesOrClear(prepared.containerBytes(), containerManager);
            }

            // 4.2 内存时间线提交（一次性替换 + 刷新音频链接）
            activeHooks.beforeTimelineCommit();
            timelineMutated = true;
            liveModel.commitRestoredState(prepared.stagingModel(), viewportState);
            liveModel.clearRecoveryContext();
            audioHook.setTimelineModel(liveModel);

            // 4.2.5 内存演员路径库提交（完整 .director 工程按工程隔离替换，防止上一项目路径残留）
            if (replaceActorPaths) {
                actorPathsMutated = true;
                com.director.actor.path.ActorPathLibraryManager.replaceAllInMemory(prepared.actorPaths());
            }

            // 4.2.6 内存演员注册表提交（C.2.2 工程级演员实例）
            if (replaceActorRegistry) {
                actorRegistryMutated = true;
                com.director.actor.ActorRegistryManager.replaceAllInMemory(
                        prepared.actorRegistry() != null ? prepared.actorRegistry() : new com.director.actor.ActorRegistry());
            }

            // 4.2.7 工程素材视图（C.2.3）— 仅内存，不写共享库、无新磁盘事务域
            if (replaceActorAssets) {
                actorAssetsMutated = true;
                if (prepared.actorAssetSnapshotKind() == DirectorProjectArchive.ActorAssetSnapshotKind.PRESENT) {
                    com.director.actor.asset.project.ProjectAssetViews.install(
                            prepared.actorAssets() != null
                                    ? prepared.actorAssets()
                                    : com.director.actor.asset.project.ProjectAssetSnapshotBuilder.empty());
                } else {
                    // ABSENT legacy: drop any previous project overlay; resolve via shared library only.
                    com.director.actor.asset.project.ProjectAssetViews.clear();
                }
                com.director.actor.asset.project.ProjectAssetViews.clearDirty();
            }

            // 4.3 磁盘协调提交（时间线 + 容器域 + 演员路径库 + 演员注册表）
            if (dir != null) {
                diskMutated = true;
                activeHooks.beforeTimelineDiskWrite(timelineFile);
                String compactJson = TimelineModelPersistence.toCompactJson(
                        TimelineModelPersistence.toDTO(liveModel, viewportState));
                WorldJsonFile.write(timelineFile, compactJson);

                if (prepared.replaceContainers() && containerManager != null) {
                    activeHooks.beforeContainerDiskWrite(containersFile);
                    ContainerPersistence.saveToFile(containerManager, containersFile);
                }

                if (replaceActorPaths && actorPathsFile != null) {
                    activeHooks.beforeActorPathsDiskWrite(actorPathsFile);
                    com.director.actor.path.ActorPathLibraryManager.discardDeferredSaves();
                    com.director.actor.path.persistence.ActorPathPersistence.writeSnapshotForTransaction(
                            actorPathsFile,
                            com.director.actor.path.persistence.ActorPathPersistence.snapshot(
                                    com.director.actor.path.ActorPathLibraryManager.getInstance()),
                            false);
                }

                if (replaceActorRegistry && actorRegistryFile != null) {
                    activeHooks.beforeActorRegistryDiskWrite(actorRegistryFile);
                    com.director.actor.ActorRegistryManager.discardDeferredSaves();
                    com.director.actor.persistence.ActorRegistryPersistence.writeSnapshotForTransaction(
                            actorRegistryFile,
                            com.director.actor.persistence.ActorRegistryPersistence.snapshot(
                                    com.director.actor.ActorRegistryManager.getInstance()),
                            false);
                }

                // 不可逆提交边界：各域均落盘成功后，写入 COMMITTED 状态标记
                journal.status = STATUS_COMMITTED;
                activeHooks.beforeCommitMarkerWrite(journalFile);
                AtomicFileWriter.writeString(journalFile, GSON.toJson(journal));
            }

            // 已越过不可逆提交边界！此后绝不再进入回滚路径
            committed = true;
            ProjectWorldHandoffCoordinator.markFileTransactionCommitted(handoffId, liveModel.getProjectRevision());
            // C.2-B / R1-B2: 将已持久化的 PREPARED 恢复日志晋升为 COMMITTED_PENDING_RESTORE；若晋升失败则绝不删除 pending_switch.json！
            if (dir != null && preparedRestoreJournal != null) {
                try {
                    WorldRestoreJournal.save(dir, preparedRestoreJournal.withState(
                            WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE, 0, 0, null));
                    restoreJournalPromoted = true;
                } catch (Exception promoteErr) {
                    restoreJournalPromoted = false;
                    LOGGER.warn("[ProjectLoadTransaction] 晋升恢复日志至 COMMITTED_PENDING_RESTORE 失败，将保留 pending_switch.json 作为持久化提交证明: {}",
                            promoteErr.getMessage());
                }
            }
        } catch (Throwable commitError) {
            LOGGER.error("[ProjectLoadTransaction] 工程提交失败，开始回滚至恢复点: {}", commitError.getMessage(), commitError);
            if (dir != null && restoreBatchId != null) {
                WorldRestoreJournal.deleteIfMatches(dir, restoreBatchId);
            }
            boolean rollbackOk = performRollback(
                    containersMutated, timelineMutated, actorPathsMutated, actorRegistryMutated,
                    actorAssetsMutated, diskMutated,
                    prepared.replaceContainers(), replaceActorPaths, replaceActorRegistry, replaceActorAssets,
                    oldContainerBytes, oldTimelineDto, oldActorPathsSnapshot, oldActorRegistryLive,
                    oldActorAssetViews,
                    oldRecoveredPartial, oldRecoveredFile, oldRecoveredAuthorized,
                    oldSaveGuardBlocked, oldContainerRecoveryBlocked, oldActorPathsRecoveryBlocked,
                    oldActorRegistryRecoveryBlocked,
                    liveModel, viewportState, containerManager,
                    journal, backupTimelineRaw, backupContainersRaw, backupActorPathsRaw, backupActorRegistryRaw,
                    timelineFile, containersFile, actorPathsFile, actorRegistryFile,
                    timelineBak, containersBak, actorPathsBak, actorRegistryBak, journalFile, txDir,
                    activeHooks);
            ProjectWorldHandoffCoordinator.abortBeforeCommit(handoffId, safeMessage(commitError));
            if (!rollbackOk) {
                if (timelineFile != null || containersFile != null || actorPathsFile != null || actorRegistryFile != null) {
                    lockAllDomainsForWorld(timelineFile, containersFile, actorPathsFile, actorRegistryFile,
                            "Project load rollback failed; backups preserved and writes locked");
                }
                liveModel.setSuppressPersistenceWrites(oldSuppressWrites);
                audioHook.setSuppressAutoCreate(prevAudioSuppress);
                TRANSACTION_ACTIVE.set(false);
                return DirectorProjectArchive.LoadResult.fail(
                        "工程加载失败且回滚不完整，已保留恢复备份并锁定自动写入：" + safeMessage(commitError));
            }
            liveModel.setSuppressPersistenceWrites(oldSuppressWrites);
            audioHook.setSuppressAutoCreate(prevAudioSuppress);
            TRANSACTION_ACTIVE.set(false);
            return DirectorProjectArchive.LoadResult.fail(
                    "工程加载失败（已完整回滚至原工作区）：" + safeMessage(commitError));
        } finally {
            if (!committed) {
                ProjectWorldHandoffCoordinator.abortBeforeCommit(handoffId, "工程加载事务未完成提交");
                liveModel.setSuppressPersistenceWrites(oldSuppressWrites);
                audioHook.setSuppressAutoCreate(prevAudioSuppress);
                TRANSACTION_ACTIVE.set(false);
            }
        }

        // ==================== STAGE 5: FINALIZE（已越过不可逆提交边界，绝不回滚） ====================
        try {
            if (dir != null) {
                TimelineModelPersistence.clearSaveGuard(timelineFile);
                ContainerPersistence.setTransactionRecoveryBlocked(containersFile, false);
                com.director.actor.path.persistence.ActorPathPersistence.setTransactionRecoveryBlocked(actorPathsFile, false);
                com.director.actor.persistence.ActorRegistryPersistence.setTransactionRecoveryBlocked(actorRegistryFile, false);
                PersistenceSaveStatus.reportSuccess(
                        PersistenceSaveStatus.Domain.TIMELINE,
                        PersistenceSaveStatus.SOURCE_TIMELINE);
                if (prepared.replaceContainers()) {
                    PersistenceSaveStatus.reportSuccess(
                            PersistenceSaveStatus.Domain.CONTAINER,
                            PersistenceSaveStatus.SOURCE_CONTAINER);
                }
                if (replaceActorPaths) {
                    PersistenceSaveStatus.reportSuccess(
                            PersistenceSaveStatus.Domain.ACTOR,
                            PersistenceSaveStatus.SOURCE_ACTOR_PATHS);
                }
                if (replaceActorRegistry) {
                    PersistenceSaveStatus.reportSuccess(
                            PersistenceSaveStatus.Domain.ACTOR,
                            PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY);
                }
                if (restoreJournalPromoted) {
                    try {
                        activeHooks.beforePostCommitCleanup(journalFile);
                        cleanupTxFilesBestEffort(journalFile, timelineBak, containersBak, actorPathsBak, actorRegistryBak, txDir);
                    } catch (Exception cleanupErr) {
                        // 清理失败不影响已提交的新工程；pending_switch.json 已标记为 COMMITTED，下次启动仅清理不回滚
                        LOGGER.warn("[ProjectLoadTransaction] 提交后清理事务临时文件失败（已标记 COMMITTED，下次启动将安全清理）: {}",
                                cleanupErr.getMessage());
                    }
                } else {
                    LOGGER.warn("[ProjectLoadTransaction] 恢复日志尚未完成晋升，保留 COMMITTED pending_switch.json 直到下次启动晋升成功");
                }
            }

            // 仅在提交成功后，通过隔离交接批次提交旧项目容器的 Minecraft 世界原始方块恢复（Phase 2.7.4.2-C.1 / C.1-R1）
            WorldRestoreSubmission restoreSubmission;
            try {
                activeHooks.beforeWorldRestoreHandoffSubmit();
                restoreSubmission = submitWorldRestoreHandoff(
                        handoffId,
                        handoffSessionToken,
                        handoffDescriptors,
                        oldContainersSnapshot,
                        prepared.replaceContainers());
            } catch (Throwable submitErr) {
                LOGGER.error("[ProjectLoadTransaction] COMMITTED 后提交旧工程世界恢复批次异常，转入 WORLD_RESTORE_DEGRADED: {}",
                        submitErr.getMessage(), submitErr);
                ProjectWorldHandoffCoordinator.markDegraded(
                        handoffId,
                        "提交旧工程恢复批次异常：" + safeMessage(submitErr),
                        handoffDescriptors);
                restoreSubmission = new WorldRestoreSubmission(WorldRestoreStatus.FAILED, 0);
            }
            if (!ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
                invalidateBlockControllerForReconvergence();
            }

            try {
                com.director.client.focus.WorldFocusService.getInstance().onProjectSwitched();
            } catch (RuntimeException focusErr) {
                LOGGER.warn("[ProjectLoadTransaction] 提交后定位会话通知异常（不影响已提交工程）: {}", focusErr.getMessage());
            }
            try {
                com.director.ui.actor.path.ActorPathController.getInstance().resetForProjectSwitch();
            } catch (Throwable pathResetErr) {
                LOGGER.warn("[ProjectLoadTransaction] 提交后清理演员路径编辑器状态异常（不影响已提交工程）: {}", pathResetErr.getMessage());
            }
            try {
                com.director.actor.preview.ActorPreviewManager.getInstance().clear();
            } catch (Throwable previewErr) {
                LOGGER.warn("[ProjectLoadTransaction] 提交后清理演员预览实体异常（不影响已提交工程）: {}", previewErr.getMessage());
            }
            try {
                com.director.actor.skin.ActorSkinTextureManager.clearAll();
            } catch (Throwable skinErr) {
                LOGGER.warn("[ProjectLoadTransaction] 提交后清理皮肤纹理缓存异常（不影响已提交工程）: {}",
                        skinErr.getMessage());
            }
            // PRE-02: cancel in-flight placement holding a stale registry, then rebind runtime.
            try {
                com.director.ui.actor.placement.ActorPlacementController.getInstance().cancelPlacement();
            } catch (Throwable placementErr) {
                LOGGER.warn("[ProjectLoadTransaction] 提交后取消演员放置异常（不影响已提交工程）: {}",
                        placementErr.getMessage());
            }
            try {
                com.director.actor.runtime.ActorRuntimeController.getInstance()
                        .bind(liveModel, com.director.actor.ActorRegistryManager.getInstance());
            } catch (Throwable bindErr) {
                LOGGER.warn("[ProjectLoadTransaction] 提交后重新绑定演员运行时异常（不影响已提交工程）: {}",
                        bindErr.getMessage());
            }
            if (onWorkspaceSwitched != null) {
                try {
                    onWorkspaceSwitched.run();
                } catch (RuntimeException cleanupError) {
                    LOGGER.warn("[ProjectLoadTransaction] 提交后工作区清理回调异常（不影响已提交工程）: {}", cleanupError.getMessage());
                }
            }

            if (restoreSubmission.status() == WorldRestoreStatus.FAILED
                    || ProjectWorldHandoffCoordinator.isDegraded()) {
                String degradedReason = ProjectWorldHandoffCoordinator.currentStatusSnapshot().failureReason();
                LOGGER.warn("[ProjectLoadTransaction] 工程已提交，但旧工程世界方块恢复失败进入 WORLD_RESTORE_DEGRADED: {} (reason={})",
                        prepared.sourcePath(), degradedReason);
                return DirectorProjectArchive.LoadResult.okDegraded(
                        prepared.sourcePath(),
                        liveModel.getTrackCount(),
                        loadedContainers,
                        prepared.standaloneJson(),
                        prepared.sourceWorldId(),
                        degradedReason);
            }
            if (restoreSubmission.status() == WorldRestoreStatus.SUBMITTED) {
                LOGGER.info("[ProjectLoadTransaction] 工程切换事务完成: {} (tracks={}, containers={}, worldRestoreSubmitted={})",
                        prepared.sourcePath(), liveModel.getTrackCount(), loadedContainers, restoreSubmission.submittedContainers());
            } else {
                LOGGER.info("[ProjectLoadTransaction] 工程切换事务完成: {} (tracks={}, containers={}, standaloneJson={})",
                        prepared.sourcePath(), liveModel.getTrackCount(), loadedContainers, prepared.standaloneJson());
            }
            return DirectorProjectArchive.LoadResult.ok(
                    prepared.sourcePath(),
                    liveModel.getTrackCount(),
                    loadedContainers,
                    prepared.standaloneJson(),
                    prepared.sourceWorldId());
        } finally {
            liveModel.setSuppressPersistenceWrites(oldSuppressWrites);
            audioHook.setSuppressAutoCreate(prevAudioSuppress);
            TRANSACTION_ACTIVE.set(false);
        }
    }

    private static boolean performRollback(
            boolean containersMutated,
            boolean timelineMutated,
            boolean actorPathsMutated,
            boolean actorRegistryMutated,
            boolean actorAssetsMutated,
            boolean diskMutated,
            boolean replaceContainers,
            boolean replaceActorPaths,
            boolean replaceActorRegistry,
            boolean replaceActorAssets,
            byte[] oldContainerBytes,
            TimelineModelPersistence.TimelineDTO oldTimelineDto,
            List<com.director.actor.path.ActorPathDefinition> oldActorPathsSnapshot,
            com.director.actor.ActorRegistry oldActorRegistryLive,
            com.director.actor.asset.project.ProjectAssetViews oldActorAssetViews,
            boolean oldRecoveredPartial,
            Path oldRecoveredFile,
            boolean oldRecoveredAuthorized,
            boolean oldSaveGuardBlocked,
            boolean oldContainerRecoveryBlocked,
            boolean oldActorPathsRecoveryBlocked,
            boolean oldActorRegistryRecoveryBlocked,
            TimelineModel liveModel,
            TimelineViewportState viewportState,
            ContainerManager containerManager,
            TransactionJournal journal,
            byte[] backupTimelineRaw,
            byte[] backupContainersRaw,
            byte[] backupActorPathsRaw,
            byte[] backupActorRegistryRaw,
            Path timelineFile,
            Path containersFile,
            Path actorPathsFile,
            Path actorRegistryFile,
            Path timelineBak,
            Path containersBak,
            Path actorPathsBak,
            Path actorRegistryBak,
            Path journalFile,
            Path txDir,
            CommitHooks hooks) {
        boolean ok = true;

        if (actorAssetsMutated && replaceActorAssets) {
            try {
                com.director.actor.asset.project.ProjectAssetViews.restore(oldActorAssetViews);
            } catch (Throwable t) {
                ok = false;
                LOGGER.error("[ProjectLoadTransaction] 回滚工程素材视图失败: {}", t.getMessage(), t);
            }
        }

        if (actorRegistryMutated && replaceActorRegistry) {
            try {
                if (Boolean.TRUE.equals(FORCE_ACTOR_REGISTRY_MEMORY_ROLLBACK_FAILURE.get())) {
                    throw new IllegalStateException("测试注入：演员注册表内存回滚失败");
                }
                // Identity only — re-arm deferred save after recovery locks are restored (PRE-01).
                com.director.actor.ActorRegistryManager.restoreLiveRegistrySession(oldActorRegistryLive);
            } catch (Throwable t) {
                ok = false;
                LOGGER.error("[ProjectLoadTransaction] 回滚内存演员注册表失败: {}", t.getMessage(), t);
            }
        }

        if (actorPathsMutated && replaceActorPaths) {
            try {
                com.director.actor.path.ActorPathLibraryManager.replaceAllInMemory(oldActorPathsSnapshot);
            } catch (Throwable t) {
                ok = false;
                LOGGER.error("[ProjectLoadTransaction] 回滚内存演员路径库失败: {}", t.getMessage(), t);
            }
        }

        if (containersMutated && replaceContainers && containerManager != null) {
            try {
                ContainerPersistence.importFromBytesOrClear(oldContainerBytes, containerManager);
            } catch (Throwable t) {
                ok = false;
                LOGGER.error("[ProjectLoadTransaction] 回滚内存容器失败: {}", t.getMessage(), t);
            }
        }

        if (timelineMutated) {
            try {
                TimelineModel oldStaging = TimelineModelPersistence.decodeToStagingStrict(oldTimelineDto);
                liveModel.commitRestoredState(oldStaging, viewportState);
                if (oldRecoveredPartial) {
                    liveModel.markRecoveredPartialLoad(oldRecoveredFile);
                    if (oldRecoveredAuthorized) {
                        liveModel.authorizeRecoveredOverwrite();
                    }
                } else {
                    liveModel.clearRecoveryContext();
                }
                liveModel.getAudioLoadHook().setTimelineModel(liveModel);
            } catch (Throwable t) {
                ok = false;
                LOGGER.error("[ProjectLoadTransaction] 回滚内存时间线或音频运行时失败: {}", t.getMessage(), t);
            }
        }

        invalidateBlockControllerForReconvergence();

        // Restore prior write-protection state BEFORE re-arming deferred registry saves.
        if (timelineFile != null) {
            TimelineModelPersistence.setSaveGuardBlocked(timelineFile, oldSaveGuardBlocked);
        }
        if (containersFile != null) {
            ContainerPersistence.setTransactionRecoveryBlocked(containersFile, oldContainerRecoveryBlocked);
        }
        if (actorPathsFile != null) {
            com.director.actor.path.persistence.ActorPathPersistence.setTransactionRecoveryBlocked(
                    actorPathsFile, oldActorPathsRecoveryBlocked);
        }
        if (actorRegistryFile != null) {
            com.director.actor.persistence.ActorRegistryPersistence.setTransactionRecoveryBlocked(
                    actorRegistryFile, oldActorRegistryRecoveryBlocked);
        }
        if (actorRegistryMutated && replaceActorRegistry && ok) {
            // Only when locks restored to writable: re-arm from live authority (never bypass protection).
            com.director.actor.ActorRegistryManager.rearmDeferredSaveFromLive();
        }

        if (diskMutated && journal != null) {
            try {
                hooks.beforeRollbackDiskRestore();
                if (Boolean.TRUE.equals(journal.timelineExisted)) {
                    byte[] bytes = backupTimelineRaw != null
                            ? backupTimelineRaw
                            : readAndVerifyBackup(timelineBak, journal.timelineBackupLength, journal.timelineBackupSha256, "时间线");
                    AtomicFileWriter.write(timelineFile, tmp -> Files.write(tmp, bytes));
                } else {
                    Files.deleteIfExists(timelineFile);
                }
                if (Boolean.TRUE.equals(journal.replaceContainers)) {
                    if (Boolean.TRUE.equals(journal.containersExisted)) {
                        byte[] bytes = backupContainersRaw != null
                                ? backupContainersRaw
                                : readAndVerifyBackup(containersBak, journal.containersBackupLength, journal.containersBackupSha256, "容器");
                        AtomicFileWriter.write(containersFile, tmp -> Files.write(tmp, bytes));
                    } else {
                        Files.deleteIfExists(containersFile);
                    }
                }
                if (Boolean.TRUE.equals(journal.replaceActorPaths) && actorPathsFile != null) {
                    if (Boolean.TRUE.equals(journal.actorPathsExisted)) {
                        byte[] bytes = backupActorPathsRaw != null
                                ? backupActorPathsRaw
                                : readAndVerifyBackup(actorPathsBak, journal.actorPathsBackupLength, journal.actorPathsBackupSha256, "演员路径");
                        AtomicFileWriter.write(actorPathsFile, tmp -> Files.write(tmp, bytes));
                    } else {
                        Files.deleteIfExists(actorPathsFile);
                    }
                }
                if (Boolean.TRUE.equals(journal.replaceActorRegistry) && actorRegistryFile != null) {
                    if (Boolean.TRUE.equals(FORCE_ACTOR_REGISTRY_DISK_ROLLBACK_FAILURE.get())) {
                        throw new IOException("测试注入：演员注册表磁盘回滚失败");
                    }
                    if (Boolean.TRUE.equals(journal.actorRegistryExisted)) {
                        byte[] bytes = backupActorRegistryRaw != null
                                ? backupActorRegistryRaw
                                : readAndVerifyBackup(actorRegistryBak, journal.actorRegistryBackupLength,
                                journal.actorRegistryBackupSha256, "演员注册表");
                        AtomicFileWriter.write(actorRegistryFile, tmp -> Files.write(tmp, bytes));
                    } else {
                        Files.deleteIfExists(actorRegistryFile);
                    }
                }
            } catch (Throwable t) {
                ok = false;
                LOGGER.error("[ProjectLoadTransaction] 回滚磁盘主存档失败: {}", t.getMessage(), t);
            }
        }

        // Only clear journal/baks after all four domains restored successfully.
        if (ok && journalFile != null) {
            cleanupTxFilesBestEffort(journalFile, timelineBak, containersBak, actorPathsBak, actorRegistryBak, txDir);
        }
        return ok;
    }

    private static TransactionJournal readAndValidateJournalFormat(Path journalFile) throws IOException {
        if (!Files.isRegularFile(journalFile)) {
            throw new IOException("事务日志不是常规文件: " + journalFile);
        }
        long size = Files.size(journalFile);
        if (size <= 0 || size > MAX_JOURNAL_BYTES) {
            throw new IOException("事务日志文件大小非法（" + size + " 字节）");
        }
        String raw = Files.readString(journalFile, StandardCharsets.UTF_8);
        TransactionJournal journal = GSON.fromJson(raw, TransactionJournal.class);
        if (journal == null) {
            throw new IOException("事务日志解析为空");
        }
        if (journal.schemaVersion == null
                || (journal.schemaVersion != JOURNAL_SCHEMA_VERSION
                && journal.schemaVersion != JOURNAL_SCHEMA_VERSION_V2
                && journal.schemaVersion != JOURNAL_SCHEMA_VERSION_V1)) {
            throw new IOException("不支持或缺失的事务日志 Schema 版本: " + journal.schemaVersion);
        }
        if (!STATUS_IN_PROGRESS.equals(journal.status) && !STATUS_COMMITTED.equals(journal.status)) {
            throw new IOException("未知或缺失的事务日志状态: " + journal.status);
        }
        if (journal.timelineExisted == null || journal.containersExisted == null || journal.replaceContainers == null) {
            throw new IOException("事务日志缺少必要布尔字段（timelineExisted/containersExisted/replaceContainers）");
        }
        if (journal.schemaVersion == JOURNAL_SCHEMA_VERSION_V2 || journal.schemaVersion == JOURNAL_SCHEMA_VERSION) {
            if (journal.actorPathsExisted == null || journal.replaceActorPaths == null) {
                throw new IOException("事务日志 Schema v" + journal.schemaVersion
                        + " 缺少 actorPathsExisted/replaceActorPaths");
            }
            validateActorDomainFields(
                    "路径",
                    journal.replaceActorPaths,
                    journal.actorPathsExisted,
                    journal.actorPathsBackupLength,
                    journal.actorPathsBackupSha256,
                    journal.status);
        }
        if (journal.schemaVersion == JOURNAL_SCHEMA_VERSION) {
            // C.2.2-R1: v3 must explicitly declare actor-registry domain; missing fields = corrupt log.
            if (journal.actorRegistryExisted == null || journal.replaceActorRegistry == null) {
                throw new IOException("事务日志 Schema v3 缺少 actorRegistryExisted/replaceActorRegistry");
            }
            validateActorDomainFields(
                    "注册表",
                    journal.replaceActorRegistry,
                    journal.actorRegistryExisted,
                    journal.actorRegistryBackupLength,
                    journal.actorRegistryBackupSha256,
                    journal.status);
        }
        return journal;
    }

    private static void validateActorDomainFields(
            String label,
            Boolean replace,
            Boolean existed,
            Long bakLength,
            String bakSha,
            String status) throws IOException {
        if (Boolean.FALSE.equals(replace) && Boolean.TRUE.equals(existed)) {
            throw new IOException("事务日志非法：replace" + label + "=false 但 existed=true");
        }
        if (Boolean.FALSE.equals(replace) && (bakLength != null || bakSha != null)) {
            throw new IOException("事务日志非法：未参与" + label + "替换却含备份元数据");
        }
        if (!STATUS_IN_PROGRESS.equals(status)) {
            return;
        }
        if (Boolean.TRUE.equals(replace) && Boolean.TRUE.equals(existed)) {
            if (bakLength == null || bakLength < 0 || bakSha == null || bakSha.isBlank()) {
                throw new IOException("事务日志声明" + label + "备份存在但缺少合法长度或 SHA-256");
            }
            if (!bakSha.matches("(?i)[0-9a-f]{64}")) {
                throw new IOException("事务日志" + label + "备份 SHA-256 格式非法");
            }
        }
        if (Boolean.FALSE.equals(existed) && (bakLength != null || bakSha != null)) {
            throw new IOException("事务日志" + label + "存在性与备份元数据组合非法");
        }
    }

    private static byte[] readAndVerifyBackup(Path backupFile, Long expectedLength, String expectedSha256, String label)
            throws IOException {
        if (expectedLength == null || expectedLength < 0 || expectedSha256 == null || expectedSha256.isBlank()) {
            throw new IOException("事务日志缺少" + label + "备份的长度或校验摘要");
        }
        if (!Files.isRegularFile(backupFile)) {
            throw new IOException("缺少" + label + "事务备份文件: " + backupFile);
        }
        byte[] bytes = Files.readAllBytes(backupFile);
        if (bytes.length != expectedLength) {
            throw new IOException(label + "事务备份长度不匹配（预期 " + expectedLength + "，实际 " + bytes.length + "）");
        }
        String actualSha = sha256Hex(bytes);
        if (!expectedSha256.equalsIgnoreCase(actualSha)) {
            throw new IOException(label + "事务备份 SHA-256 校验失败，文件可能已损坏");
        }
        return bytes;
    }

    private static void lockBothDomainsForWorld(Path timelineFile, Path containersFile, String message) {
        lockAllDomainsForWorld(timelineFile, containersFile, null, null, message);
    }

    private static void lockAllDomainsForWorld(
            Path timelineFile, Path containersFile, Path actorPathsFile, String message) {
        lockAllDomainsForWorld(timelineFile, containersFile, actorPathsFile, null, message);
    }

    private static void lockAllDomainsForWorld(
            Path timelineFile, Path containersFile, Path actorPathsFile, Path actorRegistryFile, String message) {
        if (timelineFile != null) {
            TimelineModelPersistence.setSaveGuardBlocked(timelineFile, true);
            PersistenceSaveStatus.reportFailure(
                    PersistenceSaveStatus.Domain.TIMELINE,
                    PersistenceSaveStatus.SOURCE_TIMELINE,
                    message,
                    timelineFile);
        }
        if (containersFile != null) {
            ContainerPersistence.setTransactionRecoveryBlocked(containersFile, true);
            PersistenceSaveStatus.reportFailure(
                    PersistenceSaveStatus.Domain.CONTAINER,
                    PersistenceSaveStatus.SOURCE_CONTAINER,
                    message,
                    containersFile);
        }
        if (actorPathsFile != null) {
            com.director.actor.path.persistence.ActorPathPersistence.setTransactionRecoveryBlocked(actorPathsFile, true);
            PersistenceSaveStatus.reportFailure(
                    PersistenceSaveStatus.Domain.ACTOR,
                    PersistenceSaveStatus.SOURCE_ACTOR_PATHS,
                    message,
                    actorPathsFile);
        }
        if (actorRegistryFile != null) {
            com.director.actor.persistence.ActorRegistryPersistence.setTransactionRecoveryBlocked(actorRegistryFile, true);
            PersistenceSaveStatus.reportFailure(
                    PersistenceSaveStatus.Domain.ACTOR,
                    PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY,
                    message,
                    actorRegistryFile);
        }
        ContainerStatusFeedback.show(message);
    }

    private static void cleanupTxFilesBestEffort(
            Path journalFile, Path timelineBak, Path containersBak, Path actorPathsBak, Path txDir) {
        cleanupTxFilesBestEffort(journalFile, timelineBak, containersBak, actorPathsBak, null, txDir);
    }

    private static void cleanupTxFilesBestEffort(
            Path journalFile, Path timelineBak, Path containersBak, Path actorPathsBak,
            Path actorRegistryBak, Path txDir) {
        try {
            if (journalFile != null) Files.deleteIfExists(journalFile);
            if (timelineBak != null) Files.deleteIfExists(timelineBak);
            if (containersBak != null) Files.deleteIfExists(containersBak);
            if (actorPathsBak != null) Files.deleteIfExists(actorPathsBak);
            if (actorRegistryBak != null) Files.deleteIfExists(actorRegistryBak);
            if (txDir != null && Files.isDirectory(txDir)) {
                try (var stream = Files.list(txDir)) {
                    if (stream.findAny().isEmpty()) {
                        Files.deleteIfExists(txDir);
                    }
                }
            }
        } catch (IOException e) {
            LOGGER.debug("[ProjectLoadTransaction] 清理事务临时文件时忽略异常: {}", e.getMessage());
        }
    }

    private static boolean hasAnyRestorableBlocks(
            List<ContainerVisibilityService.HandoffContainerDescriptor> descriptors,
            boolean includeManuallyHidden) {
        if (descriptors == null || descriptors.isEmpty()) return false;
        var visibility = com.director.core.DirectorServices.isInitialized()
                ? com.director.core.DirectorServices.get().visibilityOrNull()
                : null;
        for (var desc : descriptors) {
            if (desc == null || desc.persistentBlockStoreCopy() == null || desc.persistentBlockStoreCopy().isEmpty()) {
                continue;
            }
            boolean hasSnap = visibility != null && visibility.isHidden(desc.containerId());
            if (includeManuallyHidden ? (desc.hidden() || hasSnap) : (hasSnap && !desc.hidden())) {
                return true;
            }
        }
        return false;
    }

    /**
     * F01: 为新建工程（{@code TimelinePanel.resetWorkspace}）在清空磁盘前建立与工程切换等价的
     * {@code IN_PROGRESS} 备份事务（含原 {@code timeline_model.json} SHA-256 备份与 {@code restoreBatchId}）。
     * 若清空后、COMMITTED 写入前进程崩溃，重启时 {@link #recoverIncompleteTransaction(Path)} 可完整回滚原工程 A。
     */
    public static boolean beginResetTransaction(Path worldDirectorDir, String restoreBatchId) {
        if (worldDirectorDir == null || restoreBatchId == null || restoreBatchId.isBlank()) {
            return false;
        }
        Path dir = worldDirectorDir.toAbsolutePath().normalize();
        if (hasUnresolvedTransaction(dir)) {
            LOGGER.warn("[ProjectLoadTransaction] 存在未解决事务，拒绝新建工程覆盖 pending_switch.json: {}", dir);
            return false;
        }
        try {
            Path txDir = dir.resolve(TX_DIR_NAME);
            Files.createDirectories(txDir);
            Path timelineFile = dir.resolve("timeline_model.json");
            Path actorPathsFile = dir.resolve("actor_paths.json");
            Path actorRegistryFile = dir.resolve("actor_registry.json");
            Path timelineBak = txDir.resolve(TX_TIMELINE_BAK);
            Path actorPathsBak = txDir.resolve(TX_ACTOR_PATHS_BAK);
            Path actorRegistryBak = txDir.resolve(TX_ACTOR_REGISTRY_BAK);
            Path journalFile = txDir.resolve(TX_JOURNAL_NAME);

            TransactionJournal j = new TransactionJournal();
            j.schemaVersion = JOURNAL_SCHEMA_VERSION;
            j.status = STATUS_IN_PROGRESS;
            j.startedAt = Instant.now().toString();
            j.sourceArchive = "new_project_reset";
            j.timelineExisted = Files.isRegularFile(timelineFile);
            j.containersExisted = false;
            j.replaceContainers = false;
            j.replaceActorPaths = true;
            j.actorPathsExisted = Files.isRegularFile(actorPathsFile);
            j.replaceActorRegistry = true;
            j.actorRegistryExisted = Files.isRegularFile(actorRegistryFile);
            j.restoreBatchId = restoreBatchId;
            if (Boolean.TRUE.equals(j.timelineExisted)) {
                byte[] raw = Files.readAllBytes(timelineFile);
                AtomicFileWriter.write(timelineBak, tmp -> Files.write(tmp, raw));
                j.timelineBackupLength = (long) raw.length;
                j.timelineBackupSha256 = sha256Hex(raw);
            }
            if (Boolean.TRUE.equals(j.actorPathsExisted)) {
                byte[] raw = Files.readAllBytes(actorPathsFile);
                AtomicFileWriter.write(actorPathsBak, tmp -> Files.write(tmp, raw));
                j.actorPathsBackupLength = (long) raw.length;
                j.actorPathsBackupSha256 = sha256Hex(raw);
            }
            if (Boolean.TRUE.equals(j.actorRegistryExisted)) {
                byte[] raw = Files.readAllBytes(actorRegistryFile);
                AtomicFileWriter.write(actorRegistryBak, tmp -> Files.write(tmp, raw));
                j.actorRegistryBackupLength = (long) raw.length;
                j.actorRegistryBackupSha256 = sha256Hex(raw);
            }
            AtomicFileWriter.writeString(journalFile, GSON.toJson(j));
            ACTIVE_RESET_BATCH_ID.set(restoreBatchId);
            return true;
        } catch (Exception e) {
            LOGGER.warn("[ProjectLoadTransaction] 建立新建工程 IN_PROGRESS 恢复事务失败: {}", e.getMessage());
            return false;
        }
    }

    /**
     * C.2.1-R1: After timeline reset disk commit and before COMMITTED proof — write durable empty
     * path snapshot only. Memory path library stays intact until irreversible commit succeeds.
     */
    public static boolean commitEmptyActorPathsForReset(Path worldDirectorDir) {
        if (worldDirectorDir == null) return false;
        Path actorPathsFile = worldDirectorDir.toAbsolutePath().normalize().resolve("actor_paths.json");
        try {
            com.director.actor.path.ActorPathLibraryManager.discardDeferredSaves();
            String empty = com.director.actor.path.persistence.ActorPathPersistence.snapshot(
                    new com.director.actor.path.ActorPathLibrary());
            com.director.actor.path.persistence.ActorPathPersistence.writeSnapshotForTransaction(
                    actorPathsFile, empty, false);
            return true;
        } catch (Exception e) {
            LOGGER.warn("[ProjectLoadTransaction] 新建工程路径域提交失败: {}", e.getMessage());
            return false;
        }
    }

    /**
     * C.2.2: Disk-only empty actor registry before COMMITTED proof. Memory stays until irreversible commit.
     */
    public static boolean commitEmptyActorRegistryForReset(Path worldDirectorDir) {
        if (worldDirectorDir == null) return false;
        Path actorRegistryFile = worldDirectorDir.toAbsolutePath().normalize().resolve("actor_registry.json");
        try {
            // Disk-only before durable proof: do NOT discard deferred saves — pre-commit failure
            // must keep a persistence opportunity for the still-live memory session (C.2.2-R1).
            com.director.actor.persistence.ActorRegistryPersistence.writeSnapshotForTransaction(
                    actorRegistryFile,
                    com.director.actor.persistence.ActorRegistryPersistence.emptySnapshot(),
                    false);
            return true;
        } catch (Exception e) {
            LOGGER.warn("[ProjectLoadTransaction] 新建工程演员注册表域提交失败: {}", e.getMessage());
            return false;
        }
    }

    /**
     * Apply irreversible in-memory path clear after COMMITTED proof is durable.
     */
    public static void applyInMemoryPathClearAfterResetCommit() {
        com.director.actor.path.ActorPathLibraryManager.discardDeferredSaves();
        com.director.actor.path.ActorPathLibraryManager.clearInMemoryForProjectReset();
    }

    /** Apply irreversible in-memory actor registry clear after durable new-project proof. */
    public static void applyInMemoryActorClearAfterResetCommit() {
        com.director.actor.ActorRegistryManager.clearInMemoryForProjectReset();
        // C.2.3: clear project asset overlay; keep shared libraries intact.
        com.director.actor.asset.project.ProjectAssetViews.clear();
        try {
            com.director.ui.actor.placement.ActorPlacementController.getInstance().cancelPlacement();
        } catch (Throwable ignored) {
            // Placement controller may be unavailable in headless tests.
        }
        try {
            com.director.actor.preview.ActorPreviewManager.getInstance().clear();
        } catch (Throwable ignored) {
            // Preview may be unavailable in headless tests.
        }
        try {
            // New project: no live timeline yet — fully unbind so a later registry instance
            // swap cannot leave resolveActorForSampling on a detached empty registry (PRE-02).
            com.director.actor.runtime.ActorRuntimeController.getInstance().bind(null, null);
        } catch (Throwable ignored) {
            // Runtime may be unavailable in headless tests.
        }
    }

    /**
     * C.2.1: In-process abort after timeline/path disk mutation but before COMMITTED —
     * restore all domains covered by the reset journal from durable backups.
     */
    public static RecoveryOutcome rollbackIncompleteResetInProcess(Path worldDirectorDir) {
        return recoverIncompleteTransaction(worldDirectorDir);
    }

    /** F01: 供 TimelineModelPersistence.resetProjectFile 区分“本线程新建工程自建的恢复事务”与外部未解决事务。 */
    public static boolean hasUnresolvedTransactionExcludingOwnReset(Path worldDirectorDir) {
        if (!hasUnresolvedTransaction(worldDirectorDir)) {
            return false;
        }
        String ownBatchId = ACTIVE_RESET_BATCH_ID.get();
        if (ownBatchId == null || ownBatchId.isBlank()) {
            return true;
        }
        try {
            Path journalFile = worldDirectorDir.toAbsolutePath().normalize().resolve(TX_DIR_NAME).resolve(TX_JOURNAL_NAME);
            TransactionJournal existing = readAndValidateJournalFormat(journalFile);
            return !ownBatchId.equals(existing.restoreBatchId);
        } catch (Exception e) {
            return true;
        }
    }

    /**
     * R1-C / F01: 为新建工程（{@code TimelinePanel.resetWorkspace}）写入持久化 COMMITTED 提交证明，
     * 仅在无其他未解决事务（或与当前 {@code restoreBatchId} 匹配）时覆盖，绝不破坏其他未解决事务。
     */
    /** Test seam for C.2.1-R1 COMMITTED proof failure injection. */
    public static void forceResetCommitProofFailureForTests(Boolean fail) {
        if (fail == null) FORCE_RESET_PROOF_FAILURE.remove();
        else FORCE_RESET_PROOF_FAILURE.set(fail);
    }

    /** Test seam for C.2.1-Final: cleanup after durable commit must not revoke commit. */
    public static void forceClearResetCommitProofFailureForTests(Boolean fail) {
        if (fail == null) FORCE_CLEAR_PROOF_FAILURE.remove();
        else FORCE_CLEAR_PROOF_FAILURE.set(fail);
    }

    /** Test seam for C.2.2-R1: actor-registry memory restore failure in unified rollback. */
    public static void forceActorRegistryMemoryRollbackFailureForTests(Boolean fail) {
        if (fail == null) FORCE_ACTOR_REGISTRY_MEMORY_ROLLBACK_FAILURE.remove();
        else FORCE_ACTOR_REGISTRY_MEMORY_ROLLBACK_FAILURE.set(fail);
    }

    /** Test seam for C.2.2-R1: actor-registry disk restore failure in unified rollback. */
    public static void forceActorRegistryDiskRollbackFailureForTests(Boolean fail) {
        if (fail == null) FORCE_ACTOR_REGISTRY_DISK_ROLLBACK_FAILURE.remove();
        else FORCE_ACTOR_REGISTRY_DISK_ROLLBACK_FAILURE.set(fail);
    }

    public static boolean writeResetCommitProof(Path worldDirectorDir, String restoreBatchId) {
        if (worldDirectorDir == null || restoreBatchId == null || restoreBatchId.isBlank()) {
            return false;
        }
        if (Boolean.TRUE.equals(FORCE_RESET_PROOF_FAILURE.get())) {
            LOGGER.warn("[ProjectLoadTransaction] 测试注入：拒绝写入新建工程 COMMITTED 提交证明");
            return false;
        }
        try {
            Path dir = worldDirectorDir.toAbsolutePath().normalize();
            Path txDir = dir.resolve(TX_DIR_NAME);
            Path journalFile = txDir.resolve(TX_JOURNAL_NAME);
            if (Files.exists(journalFile)) {
                try {
                    TransactionJournal existing = readAndValidateJournalFormat(journalFile);
                    if (!STATUS_COMMITTED.equals(existing.status)
                            && !restoreBatchId.equals(existing.restoreBatchId)) {
                        LOGGER.warn("[ProjectLoadTransaction] 拒绝覆盖其他未解决事务的 pending_switch.json");
                        return false;
                    }
                } catch (Exception unreadable) {
                    LOGGER.warn("[ProjectLoadTransaction] 拒绝覆盖损坏的 pending_switch.json");
                    return false;
                }
            }
            Files.createDirectories(txDir);
            TransactionJournal j = new TransactionJournal();
            j.schemaVersion = JOURNAL_SCHEMA_VERSION;
            j.status = STATUS_COMMITTED;
            j.startedAt = Instant.now().toString();
            j.sourceArchive = "new_project_reset";
            j.timelineExisted = false;
            j.containersExisted = false;
            j.replaceContainers = true;
            j.replaceActorPaths = true;
            j.actorPathsExisted = false;
            j.replaceActorRegistry = true;
            j.actorRegistryExisted = false;
            j.restoreBatchId = restoreBatchId;
            AtomicFileWriter.writeString(journalFile, GSON.toJson(j));
            ACTIVE_RESET_BATCH_ID.remove();
            return true;
        } catch (Exception e) {
            ACTIVE_RESET_BATCH_ID.remove();
            LOGGER.warn("[ProjectLoadTransaction] 写入新建工程 COMMITTED 提交证明失败: {}", e.getMessage());
            return false;
        }
    }

    /** C3-09: 确保新建工程流程在所有返回/异常路径上释放 ThreadLocal 批次标识。 */
    public static void clearActiveResetBatchThreadLocal() {
        ACTIVE_RESET_BATCH_ID.remove();
    }

    /** 仅供回归测试检查 ThreadLocal 是否已释放。 */
    public static String activeResetBatchIdForTests() {
        return ACTIVE_RESET_BATCH_ID.get();
    }

    /** F01: 新建工程提交证明清理（校验 restoreBatchId 匹配，绝不误删其他批次的事务日志）。 */
    public static boolean clearResetCommitProof(Path worldDirectorDir, String expectedRestoreBatchId) {
        if (Boolean.TRUE.equals(FORCE_CLEAR_PROOF_FAILURE.get())) {
            ACTIVE_RESET_BATCH_ID.remove();
            throw new IllegalStateException("测试注入：新建工程提交后清理 pending_switch 失败");
        }
        ACTIVE_RESET_BATCH_ID.remove();
        if (worldDirectorDir == null) return false;
        Path dir = worldDirectorDir.toAbsolutePath().normalize();
        Path txDir = dir.resolve(TX_DIR_NAME);
        Path journalFile = txDir.resolve(TX_JOURNAL_NAME);
        if (!Files.exists(journalFile)) {
            cleanupTxFilesBestEffort(null, txDir.resolve(TX_TIMELINE_BAK), null,
                    txDir.resolve(TX_ACTOR_PATHS_BAK), txDir.resolve(TX_ACTOR_REGISTRY_BAK), txDir);
            return true;
        }
        if (expectedRestoreBatchId == null || expectedRestoreBatchId.isBlank()) {
            LOGGER.warn("[ProjectLoadTransaction] 拒绝无 expectedRestoreBatchId 的 pending_switch.json 清理请求");
            return false;
        }
        try {
            TransactionJournal existing = readAndValidateJournalFormat(journalFile);
            if (!expectedRestoreBatchId.equals(existing.restoreBatchId)) {
                LOGGER.warn("[ProjectLoadTransaction] 跳过清理 pending_switch.json：batchId 不匹配 (actual={}, expected={})",
                        existing.restoreBatchId, expectedRestoreBatchId);
                return false;
            }
        } catch (Exception e) {
            LOGGER.warn("[ProjectLoadTransaction] 拒绝清理损坏的 pending_switch.json");
            return false;
        }
        cleanupTxFilesBestEffort(journalFile, txDir.resolve(TX_TIMELINE_BAK), null,
                txDir.resolve(TX_ACTOR_PATHS_BAK), txDir.resolve(TX_ACTOR_REGISTRY_BAK), txDir);
        return !Files.exists(journalFile);
    }

    /**
     * C.2-E: 世界启动/重新进入时检查并协调当前世界的持久化真实世界恢复记录。
     *
     * <p>严格按世界目录隔离：不读取/不修改其他存档记录；若为未提交的 {@code PREPARED} 记录且事务未提交，
     * 安全清理不破坏原工程 A；若已提交（含崩溃于 COMMITTED 与晋升之间），自动进入保护态并恢复。</p>
     */
    public static WorldJournalRecoveryOutcome recoverWorldRestoreJournalOnWorldStart(
            Path worldDirectorDir,
            ProjectWorldBinding.Binding currentBinding) {
        if (worldDirectorDir == null) {
            return WorldJournalRecoveryOutcome.NONE;
        }
        Path dir = worldDirectorDir.toAbsolutePath().normalize();
        // 先检查是否存在已 COMMITTED 的 pending_switch.json，以覆盖 COMMITTED 与恢复日志晋升间的崩溃窗口
        String committedBatchId = null;
        Path journalFile = dir.resolve(TX_DIR_NAME).resolve(TX_JOURNAL_NAME);
        if (Files.isRegularFile(journalFile)) {
            try {
                TransactionJournal txJournal = readAndValidateJournalFormat(journalFile);
                if (STATUS_COMMITTED.equals(txJournal.status)) {
                    committedBatchId = txJournal.restoreBatchId;
                }
            } catch (Exception ignored) {
            }
        }

        WorldRestoreJournal.LoadOutcome outcome = WorldRestoreJournal.load(dir);
        if (outcome.status() == WorldRestoreJournal.LoadStatus.NONE) {
            return WorldJournalRecoveryOutcome.NONE;
        }
        if (outcome.status() == WorldRestoreJournal.LoadStatus.CORRUPTED) {
            ProjectWorldHandoffCoordinator.enterCorruptedJournalDegraded(dir, outcome.errorMessage());
            return WorldJournalRecoveryOutcome.CORRUPTED;
        }

        WorldRestoreJournal.JournalRecord record = outcome.record();
        // 世界身份严格隔离：绝不把其他存档的恢复记录执行到当前世界
        if (record.worldIdentity() != null && !record.worldIdentity().isBlank()
                && currentBinding != null && currentBinding.reliable()
                && !record.worldIdentity().equals(currentBinding.worldIdentity())) {
            LOGGER.warn("[ProjectLoadTransaction] 跳过跨世界恢复记录: journalWorld={}, currentWorld={}",
                    record.worldIdentity(), currentBinding.worldIdentity());
            return WorldJournalRecoveryOutcome.WORLD_MISMATCH;
        }

        if (record.state() == WorldRestoreJournal.JournalState.PREPARED) {
            if (committedBatchId != null && committedBatchId.equals(record.restoreBatchId())) {
                // 崩溃于 COMMITTED 之后、晋升之前：安全晋升为 COMMITTED_PENDING_RESTORE
                record = record.withState(WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE, 0, 0, null);
                try {
                    WorldRestoreJournal.save(dir, record);
                } catch (Exception e) {
                    LOGGER.warn("[ProjectLoadTransaction] 崩溃恢复晋升恢复日志失败（仍继续执行恢复）: {}", e.getMessage());
                }
            } else {
                // 工程切换尚未 COMMITTED：安全清理未提交的 PREPARED 记录，绝不误覆盖仍有效的工程 A
                WorldRestoreJournal.deleteIfMatches(dir, record.restoreBatchId());
                LOGGER.info("[ProjectLoadTransaction] 清理未提交的 PREPARED 世界恢复记录: batchId={}", record.restoreBatchId());
                return WorldJournalRecoveryOutcome.DISCARDED_UNCOMMITTED;
            }
        }

        long handoffId = ProjectWorldHandoffCoordinator.enterRecoveryPendingFromJournal(dir, record, currentBinding);
        if (record.state() == WorldRestoreJournal.JournalState.DEGRADED) {
            ProjectWorldHandoffCoordinator.markDegraded(
                    handoffId,
                    record.failureReason() != null ? record.failureReason() : "上次世界方块恢复失败，等待重试",
                    record.toRestoreDescriptors());
            return WorldJournalRecoveryOutcome.DEGRADED;
        }

        // 若服务端可见性服务已就绪，自动按分帧预算继续恢复
        var visibility = com.director.core.DirectorServices.isInitialized()
                ? com.director.core.DirectorServices.get().visibilityOrNull()
                : null;
        if (visibility != null && visibility.hasServerOrTestBackend()) {
            boolean submitted = ProjectWorldHandoffCoordinator.retryPendingOrDegradedRestore();
            return submitted ? WorldJournalRecoveryOutcome.RESUMED : WorldJournalRecoveryOutcome.DEGRADED;
        }
        return WorldJournalRecoveryOutcome.RESUMED;
    }

    /**
     * Phase 2.7.4.2-C.1: 通过已建立的工程交接屏障提交隔离恢复批次（供工程切换与新建工程共用）。
     */
    public static WorldRestoreSubmission submitWorldRestoreHandoff(
            long handoffId,
            String sessionToken,
            List<ContainerVisibilityService.HandoffContainerDescriptor> descriptors,
            Collection<Container> oldContainersForVisualCleanup,
            boolean includeManuallyHidden) {
        clearVisualOverridesBestEffort(oldContainersForVisualCleanup);

        var visibility = com.director.core.DirectorServices.isInitialized()
                ? com.director.core.DirectorServices.get().visibilityOrNull()
                : null;
        if (visibility == null) {
            ProjectWorldHandoffCoordinator.completeHandoff(handoffId);
            return new WorldRestoreSubmission(WorldRestoreStatus.NONE, 0);
        }
        return visibility.submitHandoffRestoreBatch(
                handoffId, sessionToken, descriptors, includeManuallyHidden);
    }

    private static void clearVisualOverridesBestEffort(Collection<Container> containers) {
        com.director.core.container.visibility.BlockVisualStateManager visualManager = null;
        try {
            visualManager = com.director.core.container.visibility.BlockVisualStateManager.getInstance();
        } catch (Throwable ignored) {
        }
        if (visualManager == null) {
            return;
        }
        if (containers != null) {
            for (Container container : containers) {
                if (container == null || container.isGroup()) continue;
                try {
                    visualManager.clearOverridesFor(container);
                } catch (Exception e) {
                    LOGGER.debug("[ProjectLoadTransaction] 清理容器视觉覆盖失败 {}: {}", container.getName(), e.getMessage());
                }
            }
        }
        try {
            visualManager.finishFrame();
        } catch (Exception ignored) {
        }
    }

    /**
     * 兼容重载：默认按整体替换语义恢复全部容器（含隐藏容器）。
     */
    public static int restoreContainersToOriginalWorldState(ContainerManager containerManager) {
        if (containerManager == null) {
            return 0;
        }
        return restoreContainersToOriginalWorldState(containerManager.getAllContainers(), true).submittedContainers();
    }

    /**
     * 将受时间线/可见性控制的容器方块异步提交恢复为 Minecraft 世界原始状态（ARC-R1-01 / ARC-R1-02）。
     *
     * @param containers            需要检查恢复的容器快照列表
     * @param includeManuallyHidden {@code true} 表示容器即将被移出工作区（切换工程/清空容器新建），
     *                              手动隐藏与时间线隐藏的容器均恢复原始方块；
     *                              {@code false} 表示保留用户手动隐藏状态，仅恢复时间线临时快照（关闭界面/独立 JSON 导入）。
     * @return 显式提交状态（{@code NONE / SUBMITTED / FAILED}），明确不将异步入队等同于服务端已完成
     */
    public static WorldRestoreSubmission restoreContainersToOriginalWorldState(
            Collection<Container> containers,
            boolean includeManuallyHidden) {
        int submittedCount = 0;
        boolean anyFailed = false;

        var visibility = com.director.core.DirectorServices.isInitialized()
                ? com.director.core.DirectorServices.get().visibilityOrNull()
                : null;
        if (visibility != null) {
            try {
                visibility.cancelTimelineWorkOnClose();
            } catch (Exception e) {
                anyFailed = true;
                LOGGER.warn("[ProjectLoadTransaction] 取消旧项目时间线方块可见性任务失败: {}", e.getMessage());
            }
        }

        com.director.core.container.visibility.BlockVisualStateManager visualManager = null;
        try {
            visualManager = com.director.core.container.visibility.BlockVisualStateManager.getInstance();
        } catch (Throwable ignored) {
        }

        if (containers != null) {
            for (Container container : containers) {
                if (container == null || container.isGroup()) {
                    continue;
                }
                if (visualManager != null) {
                    try {
                        visualManager.clearOverridesFor(container);
                    } catch (Exception e) {
                        LOGGER.debug("[ProjectLoadTransaction] 清理容器视觉覆盖失败 {}: {}", container.getName(), e.getMessage());
                    }
                }
                if (visibility != null) {
                    boolean hasSnapshot = visibility.hasSnapshot(container);
                    boolean shouldRestore = includeManuallyHidden
                            ? (container.isHidden() || hasSnapshot)
                            : (hasSnapshot && !container.isHidden());
                    if (shouldRestore) {
                        if (!visibility.hasServerOrTestBackend()) {
                            anyFailed = true;
                            LOGGER.warn("[ProjectLoadTransaction] 服务端不可用，无法提交容器 '{}' 原始方块恢复任务",
                                    container.getName());
                        } else {
                            try {
                                visibility.showContainer(container);
                                submittedCount++;
                            } catch (Exception e) {
                                anyFailed = true;
                                LOGGER.warn("[ProjectLoadTransaction] 提交容器 '{}' 原始方块恢复任务失败: {}",
                                        container.getName(), e.getMessage());
                            }
                        }
                    }
                }
            }
        }

        if (visualManager != null) {
            try {
                visualManager.finishFrame();
            } catch (Exception ignored) {
            }
        }

        if (anyFailed) {
            return new WorldRestoreSubmission(WorldRestoreStatus.FAILED, submittedCount);
        }
        if (submittedCount > 0) {
            LOGGER.info("[ProjectLoadTransaction] 已提交 {} 个容器的 Minecraft 世界原始方块异步恢复任务", submittedCount);
            return new WorldRestoreSubmission(WorldRestoreStatus.SUBMITTED, submittedCount);
        }
        return new WorldRestoreSubmission(WorldRestoreStatus.NONE, 0);
    }

    private static void invalidateBlockControllerForReconvergence() {
        try {
            com.director.timeline.playback.block.TimelineClipBlockController.getInstance().invalidateState();
        } catch (Throwable ignored) {
        }
    }

    private static String sha256Hex(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 required", impossible);
        }
    }

    private static String safeMessage(Throwable t) {
        if (t == null) return "未知错误";
        return t.getMessage() != null && !t.getMessage().isBlank() ? t.getMessage() : t.getClass().getSimpleName();
    }
}
