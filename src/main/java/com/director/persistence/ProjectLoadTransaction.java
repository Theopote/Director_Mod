package com.director.persistence;

import com.director.core.container.ContainerManager;
import com.director.core.container.persistence.ContainerPersistence;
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
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 工程加载协调事务（ARC-03 / ARC-06 / ARC-NEW-01 / ARC-NEW-03）。
 *
 * <p>严格执行五阶段状态机：{@code PREPARE -> VALIDATE -> BACKUP -> COMMIT -> FINALIZE}，
 * 任一阶段失败进入 {@code ROLLBACK}，并在磁盘写入期间记录轻量事务日志
 * {@code <world>/director/.tx/pending_switch.json} 以支持进程异常退出后的重启恢复。</p>
 */
public final class ProjectLoadTransaction {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectLoadTransaction.class);
    private static final Gson GSON = new GsonBuilder().create();
    private static final AtomicBoolean TRANSACTION_ACTIVE = new AtomicBoolean(false);

    public static final String TX_DIR_NAME = ".tx";
    public static final String TX_JOURNAL_NAME = "pending_switch.json";
    public static final String TX_TIMELINE_BAK = "timeline_model.json.tx-bak";
    public static final String TX_CONTAINERS_BAK = "containers.dat.tx-bak";

    private ProjectLoadTransaction() {}

    /** 事务是否正在执行中（用于拦截并发工程切换、播放或导出进入半提交态）。 */
    public static boolean isTransactionActive() {
        return TRANSACTION_ACTIVE.get();
    }

    /** 故障注入钩子（默认无操作，仅供持久化事务回归测试使用）。 */
    public interface CommitHooks {
        CommitHooks NOOP = new CommitHooks() {};
        default void beforeContainerCommit() throws IOException {}
        default void beforeTimelineCommit() throws IOException {}
        default void beforeTimelineDiskWrite(Path target) throws IOException {}
        default void beforeContainerDiskWrite(Path target) throws IOException {}
        default void beforeRollbackDiskRestore() throws IOException {}
    }

    /** 持久化事务日志（用于识别提交过程中游戏异常退出导致的未完成跨文件切换）。 */
    public static final class TransactionJournal {
        public String status; // "IN_PROGRESS"
        public String startedAt;
        public String sourceArchive;
        public boolean timelineExisted;
        public boolean containersExisted;
        public boolean replaceContainers;
    }

    /**
     * 启动/世界加载时检查是否存在未完成的工程切换事务；若存在则从事务备份恢复原磁盘文件。
     * 若恢复失败，保留备份文件并锁定 {@code SAVE_GUARD} 防止覆盖。
     *
     * @return {@code true} 若检测到并处理了未完成事务；{@code false} 若无未完成事务
     */
    public static boolean recoverIncompleteTransaction(Path worldDirectorDir) {
        if (worldDirectorDir == null) {
            return false;
        }
        Path dir = worldDirectorDir.toAbsolutePath().normalize();
        Path txDir = dir.resolve(TX_DIR_NAME);
        Path journalFile = txDir.resolve(TX_JOURNAL_NAME);
        if (!Files.isRegularFile(journalFile)) {
            return false;
        }

        Path timelineFile = dir.resolve("timeline_model.json");
        Path containersFile = dir.resolve("containers.dat");
        Path timelineBak = txDir.resolve(TX_TIMELINE_BAK);
        Path containersBak = txDir.resolve(TX_CONTAINERS_BAK);

        LOGGER.warn("[ProjectLoadTransaction] 检测到未完成的工程切换事务日志，开始恢复原工作区: {}", journalFile);
        try {
            String raw = Files.readString(journalFile, StandardCharsets.UTF_8);
            TransactionJournal journal = GSON.fromJson(raw, TransactionJournal.class);
            if (journal == null) {
                throw new IOException("事务日志为空或已损坏");
            }
            restoreDiskFilesFromBackup(journal, timelineFile, containersFile, timelineBak, containersBak);
            cleanupTxFiles(journalFile, timelineBak, containersBak, txDir);
            LOGGER.info("[ProjectLoadTransaction] 已从未完成事务中恢复原工作区磁盘状态: {}", dir);
            return true;
        } catch (Exception e) {
            LOGGER.error("[ProjectLoadTransaction] 未完成事务恢复失败，已保留备份并锁定主存档写入: {}", e.getMessage(), e);
            TimelineModelPersistence.setSaveGuardBlocked(timelineFile, true);
            PersistenceSaveStatus.reportFailure(
                    PersistenceSaveStatus.Domain.TIMELINE,
                    PersistenceSaveStatus.SOURCE_TIMELINE,
                    "Incomplete project switch recovery failed; backups preserved and writes locked: " + e.getMessage(),
                    timelineFile);
            return true;
        }
    }

    /**
     * 执行已通过 PREPARE & VALIDATE 的工程加载事务。
     *
     * @param prepared             预校验通过的工程数据（零实时副作用）
     * @param liveModel            当前实时时间线模型
     * @param viewportState        当前视口状态
     * @param containerManager     当前容器管理器（可为 null）
     * @param worldDirectorDir     当前世界 {@code saves/<world>/director} 目录（可为 null，如离线测试）
     * @param onWorkspaceSwitched  事务提交并落盘成功后的单一工作区清理回调（可为 null）
     * @param hooks                可选故障注入钩子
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
        if (!TRANSACTION_ACTIVE.compareAndSet(false, true)) {
            return DirectorProjectArchive.LoadResult.fail("已有工程切换事务正在进行，请稍后重试");
        }

        CommitHooks activeHooks = hooks != null ? hooks : CommitHooks.NOOP;
        Path dir = worldDirectorDir != null ? worldDirectorDir.toAbsolutePath().normalize() : null;
        Path timelineFile = dir != null ? dir.resolve("timeline_model.json") : null;
        Path containersFile = dir != null ? dir.resolve("containers.dat") : null;
        Path txDir = dir != null ? dir.resolve(TX_DIR_NAME) : null;
        Path journalFile = txDir != null ? txDir.resolve(TX_JOURNAL_NAME) : null;
        Path timelineBak = txDir != null ? txDir.resolve(TX_TIMELINE_BAK) : null;
        Path containersBak = txDir != null ? txDir.resolve(TX_CONTAINERS_BAK) : null;

        // ==================== STAGE 3: BACKUP (恢复点) ====================
        TimelineModelPersistence.TimelineDTO oldTimelineDto;
        boolean oldRecoveredPartial = liveModel.isRecoveredPartialLoad();
        Path oldRecoveredFile = liveModel.getRecoveredTimelineFile();
        boolean oldRecoveredAuthorized = liveModel.isRecoveredOverwriteAuthorized();
        boolean oldSaveGuardBlocked = timelineFile != null && TimelineModelPersistence.isSaveGuardBlocked(timelineFile);
        boolean oldSuppressWrites = liveModel.isSuppressPersistenceWrites();
        byte[] oldContainerBytes = null;
        TransactionJournal journal = null;

        try {
            oldTimelineDto = TimelineModelPersistence.toDTO(liveModel, viewportState);
            if (prepared.replaceContainers() && containerManager != null && containerManager.getContainerCount() > 0) {
                oldContainerBytes = ContainerPersistence.exportToBytes(containerManager);
            }
            if (dir != null) {
                Files.createDirectories(txDir);
                journal = new TransactionJournal();
                journal.status = "IN_PROGRESS";
                journal.startedAt = Instant.now().toString();
                journal.sourceArchive = prepared.sourcePath().toString();
                journal.timelineExisted = Files.isRegularFile(timelineFile);
                journal.containersExisted = Files.isRegularFile(containersFile);
                journal.replaceContainers = prepared.replaceContainers();

                if (journal.timelineExisted) {
                    byte[] rawTimeline = Files.readAllBytes(timelineFile);
                    AtomicFileWriter.write(timelineBak, tmp -> Files.write(tmp, rawTimeline));
                }
                if (journal.replaceContainers && journal.containersExisted) {
                    byte[] rawContainers = Files.readAllBytes(containersFile);
                    AtomicFileWriter.write(containersBak, tmp -> Files.write(tmp, rawContainers));
                }
                AtomicFileWriter.writeString(journalFile, GSON.toJson(journal));
            }
        } catch (Exception backupError) {
            TRANSACTION_ACTIVE.set(false);
            LOGGER.error("[ProjectLoadTransaction] 创建恢复点失败，已中止切换: {}", backupError.getMessage(), backupError);
            return DirectorProjectArchive.LoadResult.fail("无法创建旧工程恢复点，已保留当前工程：" + backupError.getMessage());
        }

        // ==================== STAGE 4: COMMIT (协调提交) ====================
        boolean containersMutated = false;
        boolean timelineMutated = false;
        boolean diskMutated = false;
        int loadedContainers = 0;

        TimelineAudioLoadHook audioHook = liveModel.getAudioLoadHook();
        boolean prevAudioSuppress = audioHook.isSuppressAutoCreate();

        try {
            liveModel.setSuppressPersistenceWrites(true);
            audioHook.setSuppressAutoCreate(true);

            // 4.1 先停止旧项目的时间线方块写入任务，并将旧项目被动画隐藏/拆建到一半的容器方块恢复为 Minecraft 原始状态
            if (containerManager != null) {
                restoreContainersToOriginalWorldState(containerManager);
            }

            // 4.2 内存容器提交（完整 .director 始终整体替换，空容器工程也清空旧容器）
            if (prepared.replaceContainers() && containerManager != null) {
                activeHooks.beforeContainerCommit();
                containersMutated = true;
                loadedContainers = ContainerPersistence.importFromBytesOrClear(prepared.containerBytes(), containerManager);
            }

            // 4.2 内存时间线提交（使用已验证的暂存模型一次性替换 + 刷新音频链接）
            activeHooks.beforeTimelineCommit();
            timelineMutated = true;
            liveModel.commitRestoredState(prepared.stagingModel(), viewportState);
            liveModel.clearRecoveryContext();
            audioHook.setTimelineModel(liveModel);

            // 4.3 磁盘协调提交（时间线 + 容器域）
            if (dir != null) {
                diskMutated = true;
                activeHooks.beforeTimelineDiskWrite(timelineFile);
                String compactJson = GSON.toJson(TimelineModelPersistence.toDTO(liveModel, viewportState));
                WorldJsonFile.write(timelineFile, compactJson);

                if (prepared.replaceContainers() && containerManager != null) {
                    activeHooks.beforeContainerDiskWrite(containersFile);
                    // 即使容器数为 0，也持久化空容器文件，确保重启后旧容器不会复活（ARC-02）
                    ContainerPersistence.saveToFile(containerManager, containersFile);
                }
            }

            // ==================== STAGE 5: FINALIZE ====================
            if (dir != null) {
                TimelineModelPersistence.clearSaveGuard(timelineFile);
                PersistenceSaveStatus.reportSuccess(
                        PersistenceSaveStatus.Domain.TIMELINE,
                        PersistenceSaveStatus.SOURCE_TIMELINE);
                if (prepared.replaceContainers()) {
                    PersistenceSaveStatus.reportSuccess(
                            PersistenceSaveStatus.Domain.CONTAINER,
                            PersistenceSaveStatus.SOURCE_CONTAINER);
                }
                cleanupTxFiles(journalFile, timelineBak, containersBak, txDir);
            }

            // 仅在全部事务提交成功后发布唯一一次全局切换通知与工作区清理
            com.director.client.focus.WorldFocusService.getInstance().onProjectSwitched();
            if (onWorkspaceSwitched != null) {
                try {
                    onWorkspaceSwitched.run();
                } catch (RuntimeException cleanupError) {
                    LOGGER.warn("[ProjectLoadTransaction] 工程切换后工作区状态清理异常: {}", cleanupError.getMessage());
                }
            }

            LOGGER.info("[ProjectLoadTransaction] 工程切换事务完成: {} (tracks={}, containers={}, standaloneJson={})",
                    prepared.sourcePath(), liveModel.getTrackCount(), loadedContainers, prepared.standaloneJson());
            return DirectorProjectArchive.LoadResult.ok(
                    prepared.sourcePath(),
                    liveModel.getTrackCount(),
                    loadedContainers,
                    prepared.standaloneJson(),
                    prepared.sourceWorldId());

        } catch (Throwable commitError) {
            LOGGER.error("[ProjectLoadTransaction] 工程提交失败，开始回滚至恢复点: {}", commitError.getMessage(), commitError);
            boolean rollbackOk = performRollback(
                    containersMutated, timelineMutated, diskMutated,
                    prepared.replaceContainers(),
                    oldContainerBytes, oldTimelineDto,
                    oldRecoveredPartial, oldRecoveredFile, oldRecoveredAuthorized, oldSaveGuardBlocked,
                    liveModel, viewportState, containerManager,
                    journal, timelineFile, containersFile, timelineBak, containersBak, journalFile, txDir,
                    activeHooks);
            if (!rollbackOk) {
                // 回滚自身失败：保留备份与事务日志，锁定危险写入
                if (timelineFile != null) {
                    TimelineModelPersistence.setSaveGuardBlocked(timelineFile, true);
                    PersistenceSaveStatus.reportFailure(
                            PersistenceSaveStatus.Domain.TIMELINE,
                            PersistenceSaveStatus.SOURCE_TIMELINE,
                            "Project load rollback failed; backups preserved and writes locked",
                            timelineFile);
                }
                return DirectorProjectArchive.LoadResult.fail(
                        "工程加载失败且回滚不完整，已保留恢复备份并锁定自动写入：" + safeMessage(commitError));
            }
            return DirectorProjectArchive.LoadResult.fail(
                    "工程加载失败（已完整回滚至原工作区）：" + safeMessage(commitError));
        } finally {
            liveModel.setSuppressPersistenceWrites(oldSuppressWrites);
            audioHook.setSuppressAutoCreate(prevAudioSuppress);
            TRANSACTION_ACTIVE.set(false);
        }
    }

    private static boolean performRollback(
            boolean containersMutated,
            boolean timelineMutated,
            boolean diskMutated,
            boolean replaceContainers,
            byte[] oldContainerBytes,
            TimelineModelPersistence.TimelineDTO oldTimelineDto,
            boolean oldRecoveredPartial,
            Path oldRecoveredFile,
            boolean oldRecoveredAuthorized,
            boolean oldSaveGuardBlocked,
            TimelineModel liveModel,
            TimelineViewportState viewportState,
            ContainerManager containerManager,
            TransactionJournal journal,
            Path timelineFile,
            Path containersFile,
            Path timelineBak,
            Path containersBak,
            Path journalFile,
            Path txDir,
            CommitHooks hooks) {
        boolean ok = true;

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
                try {
                    liveModel.getAudioLoadHook().setTimelineModel(liveModel);
                } catch (Throwable hookErr) {
                    LOGGER.warn("[ProjectLoadTransaction] 回滚期间重绑音频 hook 异常: {}", hookErr.getMessage());
                }
            } catch (Throwable t) {
                ok = false;
                LOGGER.error("[ProjectLoadTransaction] 回滚内存时间线失败: {}", t.getMessage(), t);
            }
        }

        if (timelineFile != null) {
            TimelineModelPersistence.setSaveGuardBlocked(timelineFile, oldSaveGuardBlocked);
        }

        if (diskMutated && journal != null) {
            try {
                hooks.beforeRollbackDiskRestore();
                restoreDiskFilesFromBackup(journal, timelineFile, containersFile, timelineBak, containersBak);
            } catch (Throwable t) {
                ok = false;
                LOGGER.error("[ProjectLoadTransaction] 回滚磁盘主存档失败: {}", t.getMessage(), t);
            }
        }

        if (ok && journalFile != null) {
            cleanupTxFiles(journalFile, timelineBak, containersBak, txDir);
        }
        return ok;
    }

    private static void restoreDiskFilesFromBackup(
            TransactionJournal journal,
            Path timelineFile,
            Path containersFile,
            Path timelineBak,
            Path containersBak) throws IOException {
        if (journal.timelineExisted) {
            if (!Files.isRegularFile(timelineBak)) {
                throw new IOException("缺少时间线事务备份文件: " + timelineBak);
            }
            byte[] backupBytes = Files.readAllBytes(timelineBak);
            AtomicFileWriter.write(timelineFile, tmp -> Files.write(tmp, backupBytes));
        } else {
            Files.deleteIfExists(timelineFile);
        }

        if (journal.replaceContainers) {
            if (journal.containersExisted) {
                if (!Files.isRegularFile(containersBak)) {
                    throw new IOException("缺少容器事务备份文件: " + containersBak);
                }
                byte[] backupBytes = Files.readAllBytes(containersBak);
                AtomicFileWriter.write(containersFile, tmp -> Files.write(tmp, backupBytes));
            } else {
                Files.deleteIfExists(containersFile);
            }
        }
    }

    private static void cleanupTxFiles(Path journalFile, Path timelineBak, Path containersBak, Path txDir) {
        try {
            if (journalFile != null) Files.deleteIfExists(journalFile);
            if (timelineBak != null) Files.deleteIfExists(timelineBak);
            if (containersBak != null) Files.deleteIfExists(containersBak);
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

    /**
     * 将当前项目中所有受时间线/可见性控制的容器方块恢复为 Minecraft 世界中的原始状态。
     *
     * <p>用于：打开其他项目（提交阶段）、新建项目、关闭 Director 界面，
     * 防止上一个项目建造一半或拆除一半的容器方块残留在 Minecraft 世界中影响下一个项目。</p>
     *
     * <p>仅调用既有的公开可见性与视觉覆盖生命周期接口，不修改冻结的渲染/交接内部逻辑；
     * 无服务端/无头测试环境下安全幂等返回。</p>
     */
    public static int restoreContainersToOriginalWorldState(ContainerManager containerManager) {
        int restoredCount = 0;
        var visibility = com.director.core.DirectorServices.isInitialized()
                ? com.director.core.DirectorServices.get().visibilityOrNull()
                : null;
        if (visibility != null) {
            try {
                visibility.cancelTimelineWorkOnClose();
            } catch (Exception e) {
                LOGGER.warn("[ProjectLoadTransaction] 取消旧项目时间线方块可见性任务失败: {}", e.getMessage());
            }
        }

        com.director.core.container.visibility.BlockVisualStateManager visualManager = null;
        try {
            visualManager = com.director.core.container.visibility.BlockVisualStateManager.getInstance();
        } catch (Throwable ignored) {
        }

        if (containerManager != null) {
            for (var container : containerManager.getAllContainers()) {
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
                if (visibility != null && (container.isHidden() || visibility.hasSnapshot(container))) {
                    try {
                        visibility.showContainer(container);
                        restoredCount++;
                    } catch (Exception e) {
                        LOGGER.warn("[ProjectLoadTransaction] 恢复容器 '{}' 原始方块失败: {}", container.getName(), e.getMessage());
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
        if (restoredCount > 0) {
            LOGGER.info("[ProjectLoadTransaction] 已提交 {} 个容器的 Minecraft 世界原始方块恢复任务", restoredCount);
        }
        return restoredCount;
    }

    private static String safeMessage(Throwable t) {
        if (t == null) return "未知错误";
        return t.getMessage() != null && !t.getMessage().isBlank() ? t.getMessage() : t.getClass().getSimpleName();
    }
}
