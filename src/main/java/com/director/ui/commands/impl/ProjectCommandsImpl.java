package com.director.ui.commands.impl;

import com.director.core.DirectorServices;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerStatusFeedback;
import com.director.export.video.VideoExportManager;
import com.director.persistence.DirectorProjectArchive;
import com.director.persistence.ProjectLoadTransaction;
import com.director.persistence.ProjectWorldBinding;
import com.director.persistence.ProjectWorldHandoffCoordinator;
import com.director.timeline.model.TimelineModel;
import com.director.ui.DirectorScreen;
import com.director.ui.commands.ProjectCommands;
import com.director.ui.dialogs.DialogManager;
import com.director.ui.panels.TimelinePanel;
import com.director.util.WorldIdentifier;
import net.minecraft.client.MinecraftClient;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

public final class ProjectCommandsImpl implements ProjectCommands {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectCommandsImpl.class);
    private static final AtomicBoolean FILE_DIALOG_OPEN = new AtomicBoolean(false);
    private static final AtomicLong INSTANCE_SESSION_SEQ = new AtomicLong(0);
    private static final AtomicLong CHAINED_OP_SEQ = new AtomicLong(0);
    /** 当前会话中已打开或另存为的 .director 工程包绑定（按世界/维度/会话严格隔离，防止跨世界误写）。 */
    private static volatile ActiveProjectArchive activeProjectArchive = null;

    /** 链式另存为后续操作类型（C-P03）。 */
    public enum ChainedOperationKind {
        NONE,
        OPEN_PROJECT,
        NEW_PROJECT
    }

    /**
     * 绑定的链式保存操作上下文（C-P02 / C-P03）：
     * 携带原始世界/维度/会话/工程代次/命令会话、受保护的目标路径以及一次性执行守卫。
     */
    static final class ChainedSaveOperation {
        final long operationId;
        final ChainedOperationKind kind;
        final DialogSessionSnapshot session;
        final Path protectedTargetPath;
        final Runnable action;
        final AtomicBoolean executed = new AtomicBoolean(false);

        ChainedSaveOperation(long operationId,
                             ChainedOperationKind kind,
                             DialogSessionSnapshot session,
                             Path protectedTargetPath,
                             Runnable action) {
            this.operationId = operationId;
            this.kind = kind != null ? kind : ChainedOperationKind.NONE;
            this.session = session;
            this.protectedTargetPath = protectedTargetPath != null
                    ? protectedTargetPath.toAbsolutePath().normalize()
                    : null;
            this.action = action;
        }

        boolean isStillActiveAndValid(TimelineModel model,
                                      ProjectWorldBinding.Binding currentBinding,
                                      long activeCommandSessionId,
                                      long currentActiveOpId) {
            return !executed.get()
                    && operationId == currentActiveOpId
                    && session != null
                    && session.isStillValid(model, currentBinding, activeCommandSessionId);
        }
    }

    /** C3-01: 工程持久化内容修订快照（与工作区自动保存独立；播放/拖动/缩放绝不递增）。 */
    public record ProjectEditStamp(
            long timelineEditRevision,
            long containerManagerRevision,
            long containerAutoSaveSeq,
            long projectAssetRevision) {
        public ProjectEditStamp(long timelineEditRevision, long containerManagerRevision, long containerAutoSaveSeq) {
            this(timelineEditRevision, containerManagerRevision, containerAutoSaveSeq, 0L);
        }

        public static ProjectEditStamp capture(TimelineModel model, ContainerManager containers) {
            long tRev = model != null ? model.getEditRevision() : 0L;
            long cRev = containers != null ? containers.getMutationRevision() : 0L;
            long cSeq = com.director.core.container.persistence.ContainerPersistence.getAutoSaveRequestSeq();
            long aRev = com.director.actor.asset.project.ProjectAssetViews.revision();
            return new ProjectEditStamp(tRev, cRev, cSeq, aRev);
        }
    }

    /** 当前激活的 .director 工程包绑定信息（含独立的归档保存修订快照 C3-01）。 */
    public record ActiveProjectArchive(
            Path archivePath,
            String worldIdentity,
            String dimensionKey,
            String sessionToken,
            ProjectEditStamp savedArchiveStamp
    ) {
        public boolean matches(ProjectWorldBinding.Binding currentBinding) {
            return archivePath != null
                    && currentBinding != null
                    && currentBinding.reliable()
                    && Objects.equals(worldIdentity, currentBinding.worldIdentity())
                    && Objects.equals(dimensionKey, currentBinding.dimensionKey())
                    && Objects.equals(sessionToken, currentBinding.sessionToken());
        }

        public ActiveProjectArchive withSavedStamp(ProjectEditStamp stamp) {
            return new ActiveProjectArchive(archivePath, worldIdentity, dimensionKey, sessionToken, stamp);
        }
    }

    /** 清除当前绑定的 .director 工程包（在新建工程、断连、切档、切维度或加载独立 JSON 时调用）。 */
    public static void clearActiveProjectArchive() {
        activeProjectArchive = null;
    }

    /** Test-only: bind an archive path under the current world identity (C.2.1-R1). */
    public static void bindActiveProjectArchiveForTests(Path path) {
        ProjectWorldBinding.Binding binding = ProjectWorldBinding.captureCurrent();
        if (path == null || binding == null || !binding.reliable()) {
            activeProjectArchive = null;
            return;
        }
        bindActiveProjectArchive(path, binding, new ProjectEditStamp(0L, 0L, 0L));
    }

    /** C3-06: 跨维度切换时显式解绑旧维度 .director 工程包，防止跨维度误覆盖或返回原维度后静默恢复旧绑定。 */
    public static void onDimensionChanged() {
        clearActiveProjectArchive();
    }

    /** 解析当前在当前世界/维度/会话下仍然有效的绑定；若检测到可靠上下文不匹配（如跨维度/切档），主动清理过期绑定（C3-06）。 */
    private static ActiveProjectArchive resolveActiveArchive(ProjectWorldBinding.Binding currentBinding) {
        ActiveProjectArchive current = activeProjectArchive;
        if (current == null || currentBinding == null || !currentBinding.reliable()) {
            return null;
        }
        if (!current.matches(currentBinding)) {
            activeProjectArchive = null;
            return null;
        }
        return current;
    }

    /** 查询当前在当前世界/维度/会话下仍然有效的 .director 工程包路径。 */
    public static Path getActiveProjectArchivePath() {
        ActiveProjectArchive current = resolveActiveArchive(ProjectWorldBinding.captureCurrent());
        return current != null ? current.archivePath() : null;
    }

    /** C3-01 / C3-10: 供轻量级 UI（MenuBar）查询当前已绑定工程包是否存在未同步修改。 */
    public static boolean isCurrentProjectArchiveDirty(TimelineModel model) {
        ActiveProjectArchive current = resolveActiveArchive(ProjectWorldBinding.captureCurrent());
        if (current == null) {
            return false;
        }
        ContainerManager containers = DirectorServices.isInitialized() ? DirectorServices.get().containers() : null;
        ProjectEditStamp now = ProjectEditStamp.capture(model, containers);
        return !now.equals(current.savedArchiveStamp());
    }

    private static void bindActiveProjectArchive(Path path,
                                                 ProjectWorldBinding.Binding binding,
                                                 ProjectEditStamp savedStamp) {
        if (path == null || binding == null || !binding.reliable()) {
            activeProjectArchive = null;
            return;
        }
        activeProjectArchive = new ActiveProjectArchive(
                path.toAbsolutePath().normalize(),
                binding.worldIdentity(),
                binding.dimensionKey(),
                binding.sessionToken(),
                savedStamp);
    }

    private final long commandSessionId = INSTANCE_SESSION_SEQ.incrementAndGet();
    private final TimelineModel timelineModel;
    private final DialogManager dialogManager;
    private final Runnable exportVideoAction;
    private final TimelinePanel timelinePanel;

    /** Captured when the recovered-save dialog opens; stale if project identity changes. */
    private PendingRecoveredSave pendingRecoveredSave;
    /** C-P03: 最新确认框/链式操作代次，任何新操作都会自动使旧链式回调失效。 */
    private volatile long activeChainedOpId = 0L;
    /** 供生产调用链测试捕获链式另存为待处理上下文（不弹出原生系统文件框即可完成端到端驱动）。 */
    private volatile ChainedSaveOperation pendingChainedSaveForTests = null;
    private volatile boolean suppressNativeSaveDialogForTests = false;

    public ProjectCommandsImpl(TimelineModel timelineModel, DialogManager dialogManager, Runnable exportVideoAction) {
        this(timelineModel, dialogManager, exportVideoAction, null);
    }

    public ProjectCommandsImpl(TimelineModel timelineModel,
                               DialogManager dialogManager,
                               Runnable exportVideoAction,
                               TimelinePanel timelinePanel) {
        this.timelineModel = timelineModel;
        this.dialogManager = dialogManager;
        this.exportVideoAction = exportVideoAction;
        this.timelinePanel = timelinePanel;
        if (dialogManager != null) {
            dialogManager.setRecoveredSaveConfirmCallback(this::saveAfterRecoveredOverwriteConfirmed);
            dialogManager.setRecoveredSaveCancelCallback(this::cancelPendingRecoveredSave);
        }
    }

    /** 文件对话框启动时捕获的完整会话快照（ARC-08：防止切档/新建/关界面/重连后旧回调污染新工作区）。 */
    public record DialogSessionSnapshot(
            String worldIdentity,
            String dimensionKey,
            String sessionToken,
            long projectRevision,
            long commandSessionId,
            boolean screenWasDirector
    ) {
        public static DialogSessionSnapshot capture(TimelineModel model,
                                                    ProjectWorldBinding.Binding binding,
                                                    long commandSessionId) {
            boolean isDirectorScreen = false;
            try {
                MinecraftClient client = MinecraftClient.getInstance();
                isDirectorScreen = client != null && client.currentScreen instanceof DirectorScreen;
            } catch (Throwable ignored) {
            }
            return new DialogSessionSnapshot(
                    binding != null ? binding.worldIdentity() : null,
                    binding != null ? binding.dimensionKey() : null,
                    binding != null ? binding.sessionToken() : null,
                    model != null ? model.getProjectRevision() : -1L,
                    commandSessionId,
                    isDirectorScreen
            );
        }

        public boolean isStillValid(TimelineModel model,
                                    ProjectWorldBinding.Binding currentBinding,
                                    long activeCommandSessionId) {
            if (model == null || currentBinding == null || !currentBinding.reliable()) {
                return false;
            }
            if (activeCommandSessionId != commandSessionId) {
                return false;
            }
            if (model.getProjectRevision() != projectRevision) {
                return false;
            }
            if (!Objects.equals(worldIdentity, currentBinding.worldIdentity())
                    || !Objects.equals(dimensionKey, currentBinding.dimensionKey())
                    || !Objects.equals(sessionToken, currentBinding.sessionToken())) {
                return false;
            }
            if (screenWasDirector) {
                try {
                    MinecraftClient client = MinecraftClient.getInstance();
                    if (client == null || !(client.currentScreen instanceof DirectorScreen)) {
                        return false;
                    }
                } catch (Throwable ignored) {
                    return false;
                }
            }
            return true;
        }
    }

    @Override
    public void newProject() {
        if (ProjectWorldHandoffCoordinator.isProjectSwitchBlocked()) {
            ContainerStatusFeedback.show(ProjectWorldHandoffCoordinator.blockedOperationMessage("新建工程"));
            return;
        }
        cancelPendingRecoveredSave();
        if (dialogManager == null) {
            return;
        }
        ProjectWorldBinding.Binding currentBinding = ProjectWorldBinding.captureCurrent();
        ActiveProjectArchive boundArchive = resolveActiveArchive(currentBinding);
        boolean unarchived = hasUnsavedArchiveWorkspace(currentBinding);
        boolean workspaceDirty = isWorkspaceDirty();
        boolean archiveDirty = isArchiveDirty(currentBinding);
        boolean partialRecovery = timelineModel != null && timelineModel.isRecoveredPartialLoad();
        long opId = CHAINED_OP_SEQ.incrementAndGet();
        activeChainedOpId = opId;
        final Runnable originalResetAction = dialogManager.captureNewAnimationConfirmCallback();

        if (unarchived) {
            DialogSessionSnapshot capturedSession = DialogSessionSnapshot.capture(
                    timelineModel, currentBinding, commandSessionId);
            // C-P03: 在打开弹窗时即固定原始重置回调，不依赖后续 DialogManager 持有的任意回调
            ChainedSaveOperation chainedOp = new ChainedSaveOperation(
                    opId,
                    ChainedOperationKind.NEW_PROJECT,
                    capturedSession,
                    null,
                    () -> {
                        if (originalResetAction != null) {
                            originalResetAction.run();
                        }
                    });
            dialogManager.showNewAnimationConfirm(true, false, () -> {
                if (!chainedOp.isStillActiveAndValid(
                        timelineModel, ProjectWorldBinding.captureCurrent(), commandSessionId, activeChainedOpId)) {
                    LOGGER.warn("[Project] 忽略过期的新建工程链式另存为请求");
                    ContainerStatusFeedback.show("工作区状态已变化，已忽略过期操作");
                    return;
                }
                saveProjectAsWithContinuation(chainedOp);
            });
        } else if (boundArchive != null && (archiveDirty || workspaceDirty || partialRecovery)) {
            // C3-04: 已绑定 .director 工程包且存在未保存修改 -> 提供 保存并新建 / 不保存并新建 / 取消
            DialogSessionSnapshot capturedSession = DialogSessionSnapshot.capture(
                    timelineModel, currentBinding, commandSessionId);
            ChainedSaveOperation chainedOp = new ChainedSaveOperation(
                    opId,
                    ChainedOperationKind.NEW_PROJECT,
                    capturedSession,
                    null,
                    () -> {
                        if (originalResetAction != null) {
                            originalResetAction.run();
                        }
                    });
            dialogManager.showNewAnimationConfirm(false, true, () -> {
                if (!chainedOp.isStillActiveAndValid(
                        timelineModel, ProjectWorldBinding.captureCurrent(), commandSessionId, activeChainedOpId)) {
                    LOGGER.warn("[Project] 忽略过期的新建工程保存请求");
                    ContainerStatusFeedback.show("工作区状态已变化，已忽略过期操作");
                    return;
                }
                if (timelineModel != null && timelineModel.isRecoveredPartialLoad()) {
                    timelineModel.authorizeRecoveredOverwrite();
                }
                if (!saveWorkspaceBeforeSwitch()) {
                    ContainerStatusFeedback.show("保存当前修改失败（时间线、容器或工程包未能落盘），已取消新建工程");
                    return;
                }
                if (chainedOp.isStillActiveAndValid(
                        timelineModel, ProjectWorldBinding.captureCurrent(), commandSessionId, activeChainedOpId)
                        && chainedOp.executed.compareAndSet(false, true)) {
                    chainedOp.action.run();
                }
            });
        } else if (boundArchive == null && !workspaceDirty && !partialRecovery) {
            // C3-04: 默认空白工作区无需无意义保存提示，直接执行重置
            if (originalResetAction != null) {
                originalResetAction.run();
            }
        } else {
            dialogManager.showNewAnimationConfirm();
        }
    }

    /** C3-01: 捕获当前内存工程的持久化编辑修订快照。 */
    ProjectEditStamp captureCurrentEditStamp() {
        ContainerManager containers = DirectorServices.isInitialized() ? DirectorServices.get().containers() : null;
        return ProjectEditStamp.capture(timelineModel, containers);
    }

    /** C3-01: 已绑定 .director 工程包是否存在尚未同步到该归档文件的持久化修改（与工作区自动保存独立）。 */
    public boolean isArchiveDirty() {
        return isArchiveDirty(ProjectWorldBinding.captureCurrent());
    }

    boolean isArchiveDirty(ProjectWorldBinding.Binding currentBinding) {
        ActiveProjectArchive current = resolveActiveArchive(currentBinding);
        if (current == null) {
            return false;
        }
        return !captureCurrentEditStamp().equals(current.savedArchiveStamp());
    }

    /** C3-01: 当前世界工作区（timeline_model.json / containers.dat）是否存在待落盘修改。 */
    public boolean isWorkspaceDirty() {
        boolean timelineDirty = timelinePanel != null && timelinePanel.isDirty();
        boolean containerDirty = com.director.core.container.persistence.ContainerPersistence.isPendingAutoSave();
        return timelineDirty || containerDirty;
    }

    /** C3-07: O(1) 判断当前工作区是否存在任何偏离默认空白状态的持久化创作内容（不做全量序列化）。 */
    public static boolean hasMeaningfulProjectContent(TimelineModel model) {
        if (model == null) {
            return false;
        }
        if (model.getTrackCount() > 0
                || !model.getMarkers().isEmpty()
                || !model.getPointLights().isEmpty()
                || !model.getLightGroups().isEmpty()) {
            return true;
        }
        if (Math.abs(model.getDuration() - TimelineModel.DEFAULT_DURATION) > 1e-4f
                || Math.abs(model.getFrameRate() - com.director.config.DirectorConfig.getDefaultFrameRate()) > 1e-4f
                || model.getTimeUnit() != 0
                || model.hasInPoint()
                || model.hasOutPoint()
                || model.isLoopEnabled()
                || Math.abs(model.getPlaybackSpeed() - 1.0f) > 1e-4f) {
            return true;
        }
        if (DirectorServices.isInitialized()) {
            ContainerManager containers = DirectorServices.get().containers();
            if (containers != null && containers.getContainerCount() > 0) {
                return true;
            }
        }
        // C.2.2: actors / groups alone are meaningful project content (even without timeline clips).
        try {
            if (com.director.actor.ActorRegistryManager.hasActiveRegistry()) {
                var actors = com.director.actor.ActorRegistryManager.getInstance();
                if (actors.size() > 0 || actors.groupSize() > 0) {
                    return true;
                }
            }
        } catch (RuntimeException ignored) {
            // Registry may be unavailable in early bootstrap.
        }
        try {
            if (!com.director.actor.path.ActorPathLibraryManager.getInstance().isEmpty()) {
                return true;
            }
        } catch (RuntimeException ignored) {
            // Path library may be unavailable in early bootstrap.
        }
        return false;
    }

    /** 判断当前工作区是否存在尚未另存为 .director 工程文件的创作内容（C3-07）。 */
    boolean hasUnsavedArchiveWorkspace(ProjectWorldBinding.Binding currentBinding) {
        if (timelineModel == null || resolveActiveArchive(currentBinding) != null) {
            return false;
        }
        return hasMeaningfulProjectContent(timelineModel);
    }

    @Override
    public void reloadCurrentWorld() {
        requestReloadCurrentWorld();
    }

    /**
     * 受保护的当前世界重新加载入口（LC-F04，包级可见供行为回归测试直接驱动）。
     */
    boolean requestReloadCurrentWorld() {
        if (VideoExportManager.getInstance().isExporting()) {
            ContainerStatusFeedback.show("视频导出中，无法重新加载项目");
            return false;
        }
        if (ProjectLoadTransaction.isTransactionActive()) {
            ContainerStatusFeedback.show("工程切换事务正在进行中，无法重新加载项目");
            return false;
        }
        if (ProjectWorldHandoffCoordinator.isProjectSwitchBlocked()) {
            ContainerStatusFeedback.show(ProjectWorldHandoffCoordinator.blockedOperationMessage("重新加载项目"));
            return false;
        }
        if (timelineModel == null) {
            LOGGER.warn("[Project] TimelineModel 不可用，无法重新加载项目");
            return false;
        }
        ProjectWorldBinding.Binding currentBinding = ProjectWorldBinding.captureCurrent();
        if (!currentBinding.reliable()) {
            ContainerStatusFeedback.show("无法重新加载项目：" + currentBinding.unreliableReason());
            return false;
        }
        Path worldSavePath = WorldIdentifier.getWorldSavePath();
        Path worldDirectorDir = worldSavePath != null ? worldSavePath.resolve("director") : null;
        if (worldDirectorDir != null && ProjectLoadTransaction.hasUnresolvedTransaction(worldDirectorDir)) {
            ContainerStatusFeedback.show("存在未解决的工程事务恢复点，禁止直接重新加载");
            return false;
        }
        if (com.director.core.container.persistence.ContainerPersistence.hasFailedLoadForCurrentWorld()) {
            ContainerStatusFeedback.show("当前容器存档处于恢复保护锁定状态，无法直接重新加载");
            return false;
        }
        if (hasUnsafeReloadRuntimeState()) {
            ContainerStatusFeedback.show("当前存在播放中或未恢复的容器真实方块状态，请先停止并恢复后再重新加载");
            return false;
        }

        DialogSessionSnapshot capturedSession = DialogSessionSnapshot.capture(
                timelineModel, currentBinding, commandSessionId);

        boolean timelineDirty = timelinePanel != null && timelinePanel.isDirty();
        boolean containerDirty = com.director.core.container.persistence.ContainerPersistence.isPendingAutoSave();
        boolean archiveDirty = isArchiveDirty(currentBinding);
        boolean partialRecovery = timelineModel.isRecoveredPartialLoad();

        if ((timelineDirty || containerDirty || archiveDirty || partialRecovery) && dialogManager != null) {
            dialogManager.showOpenProjectConfirm(
                    currentBinding.displayName(),
                    "当前世界存档 (Reload)",
                    partialRecovery,
                    () -> {
                        // B-R1-04 / R-01: 确认回调入口即校验会话/工程代次，防止旧弹窗修改或覆盖已切换的新工程
                        if (!capturedSession.isStillValid(timelineModel, ProjectWorldBinding.captureCurrent(), commandSessionId)) {
                            LOGGER.warn("[Project] 忽略过期的重新加载保存确认回调（世界或工程代次已变化）");
                            ContainerStatusFeedback.show("工作区状态已变化，已忽略过期的重新加载操作");
                            return;
                        }
                        if (timelineModel.isRecoveredPartialLoad()) {
                            timelineModel.authorizeRecoveredOverwrite();
                        }
                        // R-01: saveWorkspaceBeforeSwitch() 内部按保存前修订号分域清除 dirty，不再执行无条件 clearDirty()
                        if (!saveWorkspaceBeforeSwitch()) {
                            ContainerStatusFeedback.show("保存当前修改失败（时间线、容器或工程包未能落盘），已取消重新加载");
                            return;
                        }
                        executeReloadCurrentWorld(capturedSession);
                    },
                    () -> {
                        if (!capturedSession.isStillValid(timelineModel, ProjectWorldBinding.captureCurrent(), commandSessionId)) {
                            LOGGER.warn("[Project] 忽略过期的重新加载放弃确认回调（世界或工程代次已变化）");
                            ContainerStatusFeedback.show("工作区状态已变化，已忽略过期的重新加载操作");
                            return;
                        }
                        executeReloadCurrentWorld(capturedSession);
                    },
                    () -> ContainerStatusFeedback.show("已取消重新加载项目")
            );
            return true;
        }

        return executeReloadCurrentWorld(capturedSession);
    }

    /** B-R1-04: 在 Phase 2.7.4.2-C 真实方块交接屏障就绪前，拒绝播放中或存在活动真实方块快照时的危险重载。 */
    private boolean hasUnsafeReloadRuntimeState() {
        if (timelineModel != null && timelineModel.isPlaying()) {
            return true;
        }
        if (DirectorServices.isInitialized()) {
            var visibility = DirectorServices.get().visibilityOrNull();
            var containers = DirectorServices.get().containers();
            if (visibility != null && containers != null) {
                for (var container : containers.getAllContainers()) {
                    if (container != null && !container.isGroup() && visibility.hasSnapshot(container)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean executeReloadCurrentWorld(DialogSessionSnapshot capturedSession) {
        if (VideoExportManager.getInstance().isExporting()) {
            ContainerStatusFeedback.show("视频导出中，已取消重新加载项目");
            return false;
        }
        if (ProjectLoadTransaction.isTransactionActive()) {
            ContainerStatusFeedback.show("工程切换事务正在进行中，已取消重新加载项目");
            return false;
        }
        ProjectWorldBinding.Binding currentBinding = ProjectWorldBinding.captureCurrent();
        if (capturedSession != null && !capturedSession.isStillValid(timelineModel, currentBinding, commandSessionId)) {
            LOGGER.warn("[Project] 重新加载确认后会话已过期，取消重新加载");
            ContainerStatusFeedback.show("工作区状态已变化，已取消重新加载");
            return false;
        }
        Path worldSavePath = WorldIdentifier.getWorldSavePath();
        Path worldDirectorDir = worldSavePath != null ? worldSavePath.resolve("director") : null;
        if (worldDirectorDir != null && ProjectLoadTransaction.hasUnresolvedTransaction(worldDirectorDir)) {
            ContainerStatusFeedback.show("存在未解决的工程事务恢复点，已取消重新加载");
            return false;
        }
        if (com.director.core.container.persistence.ContainerPersistence.hasFailedLoadForCurrentWorld()) {
            ContainerStatusFeedback.show("当前容器存档处于恢复保护锁定状态，已取消重新加载");
            return false;
        }
        if (hasUnsafeReloadRuntimeState()) {
            ContainerStatusFeedback.show("当前存在播放中或未恢复的容器真实方块状态，已取消重新加载");
            return false;
        }

        cancelPendingRecoveredSave();
        ContainerManager containerManager = DirectorServices.isInitialized() ? DirectorServices.get().containers() : null;
        Path timelineFile = worldDirectorDir != null ? worldDirectorDir.resolve("timeline_model.json") : null;
        boolean oldTimelineGuardBlocked = timelineFile != null
                && com.director.timeline.persistence.TimelineModelPersistence.isSaveGuardBlocked(timelineFile);
        com.director.timeline.persistence.TimelineModelPersistence.TimelineDTO oldTimelineDto =
                com.director.timeline.persistence.TimelineModelPersistence.toDTO(timelineModel, timelineModel.getViewportState());
        byte[] oldContainerBytes = null;
        try {
            if (containerManager != null && containerManager.getContainerCount() > 0) {
                oldContainerBytes = com.director.core.container.persistence.ContainerPersistence.exportToBytes(containerManager);
            }
        } catch (Exception backupErr) {
            ContainerStatusFeedback.show("重新加载失败：无法备份当前容器状态：" + backupErr.getMessage());
            LOGGER.error("[Project] 重新加载前备份容器状态失败: {}", backupErr.getMessage(), backupErr);
            return false;
        }

        boolean containersReplaced = false;
        try {
            timelineModel.setPlaying(false);
            timelineModel.setScrubbing(false);

            // Step 1: 先加载容器域；若容器加载失败，绝不继续激活新时间线（B-R1-04）
            if (containerManager != null) {
                com.director.core.container.persistence.ContainerPersistence.loadForCurrentWorld(containerManager);
                if (com.director.core.container.persistence.ContainerPersistence.hasFailedLoadForCurrentWorld()) {
                    restoreContainersRollbackBestEffort(oldContainerBytes, containerManager);
                    ContainerStatusFeedback.show("重新加载失败：容器存档损坏或无法读取，已保持双域一致");
                    LOGGER.error("[Project] 容器加载失败，已中止时间线重载以保持双域一致");
                    return false;
                }
                containersReplaced = true;
            }

            // Step 2: 再加载时间线域；若时间线加载失败（抛出异常或对损坏存档新触发 SAVE_GUARD），回滚双域（B-R1-04）
            timelineModel.reload();
            boolean timelineLoadFailed = timelineFile != null
                    && Files.isRegularFile(timelineFile)
                    && !oldTimelineGuardBlocked
                    && com.director.timeline.persistence.TimelineModelPersistence.isSaveGuardBlocked(timelineFile);
            if (timelineLoadFailed) {
                rollbackReloadDualDomains(containersReplaced, oldContainerBytes, containerManager, oldTimelineDto);
                ContainerStatusFeedback.show("重新加载失败：时间线存档损坏或无法读取，已回滚双域状态");
                LOGGER.error("[Project] 时间线加载失败（触发 SAVE_GUARD），已回滚容器与时间线保持双域一致");
                return false;
            }

            if (DirectorServices.isInitialized()) {
                try {
                    DirectorServices.get().containerTimeline().remapContainerReferences();
                } catch (Exception ignored) {
                }
            }
            try {
                com.director.timeline.playback.block.TimelineClipBlockController.getInstance().invalidateState();
            } catch (Throwable ignored) {
            }
            try {
                com.director.client.focus.WorldFocusService.getInstance().onProjectSwitched();
            } catch (Throwable ignored) {
            }
            if (timelinePanel != null) {
                timelinePanel.onProjectSwitchedCleanup();
            }
            // R-01: 重新加载当前世界工作区后，内存数据来自世界存档而非独立 .director 归档，解绑旧归档避免后续 Ctrl+S 静默覆盖
            clearActiveProjectArchive();
            ContainerStatusFeedback.show("已重新加载当前世界项目");
            LOGGER.info("[Project] 项目已重新加载（时间线 + 容器同步完成）");
            return true;
        } catch (Exception e) {
            rollbackReloadDualDomains(containersReplaced, oldContainerBytes, containerManager, oldTimelineDto);
            ContainerStatusFeedback.show("重新加载失败（已回滚原工作区）：" + e.getMessage());
            LOGGER.error("[Project] 重新加载项目失败，已回滚双域状态: {}", e.getMessage(), e);
            return false;
        }
    }

    private void rollbackReloadDualDomains(boolean containersReplaced,
                                           byte[] oldContainerBytes,
                                           ContainerManager containerManager,
                                           com.director.timeline.persistence.TimelineModelPersistence.TimelineDTO oldTimelineDto) {
        if (containersReplaced && containerManager != null) {
            restoreContainersRollbackBestEffort(oldContainerBytes, containerManager);
        }
        try {
            TimelineModel oldStaging = com.director.timeline.persistence.TimelineModelPersistence.decodeToStagingStrict(oldTimelineDto);
            timelineModel.commitRestoredState(oldStaging, timelineModel.getViewportState());
        } catch (Exception rollbackErr) {
            LOGGER.error("[Project] 回滚内存时间线失败: {}", rollbackErr.getMessage(), rollbackErr);
        }
    }

    private static void restoreContainersRollbackBestEffort(byte[] oldContainerBytes, ContainerManager containerManager) {
        if (containerManager == null) {
            return;
        }
        try {
            com.director.core.container.persistence.ContainerPersistence.importFromBytesOrClear(
                    oldContainerBytes, containerManager);
        } catch (Exception rollbackErr) {
            LOGGER.error("[Project] 回滚内存容器失败: {}", rollbackErr.getMessage(), rollbackErr);
        }
    }

    @Override
    public void openProject() {
        if (VideoExportManager.getInstance().isExporting()) {
            ContainerStatusFeedback.show("视频导出中，无法打开项目");
            return;
        }
        if (ProjectLoadTransaction.isTransactionActive()) {
            ContainerStatusFeedback.show("工程切换事务正在进行中，请稍候");
            return;
        }
        if (ProjectWorldHandoffCoordinator.isProjectSwitchBlocked()) {
            ContainerStatusFeedback.show(ProjectWorldHandoffCoordinator.blockedOperationMessage("打开项目"));
            return;
        }
        if (timelineModel == null) {
            LOGGER.warn("[Project] TimelineModel 不可用，无法打开项目");
            return;
        }
        ProjectWorldBinding.Binding initialBinding = ProjectWorldBinding.captureCurrent();
        if (!initialBinding.reliable()) {
            ContainerStatusFeedback.show("无法打开工程包：" + initialBinding.unreliableReason());
            return;
        }
        if (!FILE_DIALOG_OPEN.compareAndSet(false, true)) {
            return;
        }

        DialogSessionSnapshot capturedSession = DialogSessionSnapshot.capture(
                timelineModel, initialBinding, commandSessionId);
        String defaultDir = resolveDefaultProjectDir(false);

        Thread picker = new Thread(() -> {
            String chosen = null;
            Throwable pickerError = null;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer filters = stack.mallocPointer(2);
                filters.put(stack.UTF8("*.director"));
                filters.put(stack.UTF8("*.json"));
                filters.flip();
                chosen = TinyFileDialogs.tinyfd_openFileDialog(
                        "打开项目 (Open Project)",
                        defaultDir,
                        filters,
                        "Director Project (*.director, *.json)",
                        false);
            } catch (Throwable t) {
                pickerError = t;
            } finally {
                FILE_DIALOG_OPEN.set(false);
            }

            final String selectedPath = chosen;
            final Throwable error = pickerError;
            runOnClientThread(() -> handleOpenProjectSelection(selectedPath, error, capturedSession));
        }, "director-open-project-dialog");
        picker.setDaemon(true);
        picker.start();
    }

    /**
     * 生产路径回调处理（包级可见供异步回调过期、未保存确认等行为测试直接驱动）。
     */
    boolean handleOpenProjectSelection(String selectedPath, Throwable pickerError, DialogSessionSnapshot capturedSession) {
        if (pickerError != null) {
            LOGGER.warn("[Project] 打开文件选择框失败: {}", pickerError.getMessage());
            ContainerStatusFeedback.show("无法打开文件选择框：" + pickerError.getMessage());
            return false;
        }
        if (selectedPath == null || selectedPath.isBlank()) {
            return false;
        }
        if (VideoExportManager.getInstance().isExporting()) {
            ContainerStatusFeedback.show("视频导出中，已取消加载项目");
            return false;
        }
        ProjectWorldBinding.Binding currentBinding = ProjectWorldBinding.captureCurrent();
        if (capturedSession == null || !capturedSession.isStillValid(timelineModel, currentBinding, commandSessionId)) {
            LOGGER.warn("[Project] 忽略过期的打开项目对话框回调（世界、会话、工程代次或界面状态已变化）");
            ContainerStatusFeedback.show("已忽略过期的文件选择操作（工作区状态已变化）");
            return false;
        }

        Path source = Paths.get(selectedPath.trim());
        boolean timelineDirty = timelinePanel != null && timelinePanel.isDirty();
        boolean containerDirty = com.director.core.container.persistence.ContainerPersistence.isPendingAutoSave();
        boolean archiveDirty = isArchiveDirty(currentBinding);
        boolean dirty = timelineDirty || containerDirty || archiveDirty;
        boolean partialRecovery = timelineModel.isRecoveredPartialLoad();
        boolean needsSaveAsArchive = !partialRecovery && hasUnsavedArchiveWorkspace(currentBinding);

        if ((dirty || partialRecovery || needsSaveAsArchive) && dialogManager != null) {
            final long opId = CHAINED_OP_SEQ.incrementAndGet();
            activeChainedOpId = opId;
            final ChainedSaveOperation chainedOpenOp = new ChainedSaveOperation(
                    opId,
                    ChainedOperationKind.OPEN_PROJECT,
                    capturedSession,
                    source,
                    () -> executeProjectSwitch(source, capturedSession));

            dialogManager.showOpenProjectConfirm(
                    currentBinding.displayName(),
                    source.getFileName() != null ? source.getFileName().toString() : source.toString(),
                    partialRecovery,
                    needsSaveAsArchive,
                    () -> {
                        if (!chainedOpenOp.isStillActiveAndValid(
                                timelineModel, ProjectWorldBinding.captureCurrent(), commandSessionId, activeChainedOpId)) {
                            LOGGER.warn("[Project] 忽略过期的打开项目确认回调（已被新操作替换或工作区已变化）");
                            ContainerStatusFeedback.show("工作区状态已变化，已忽略过期操作");
                            return;
                        }
                        if (needsSaveAsArchive) {
                            // C-P02 / C-P03：将目标工程路径 source 作为受保护路径传入链式另存为
                            saveProjectAsWithContinuation(chainedOpenOp);
                            return;
                        }
                        // 保存并继续：同时保存时间线、容器与当前绑定的 .director；任一失败必须中止工程切换（ARC-R1-07）
                        if (timelineModel.isRecoveredPartialLoad()) {
                            timelineModel.authorizeRecoveredOverwrite();
                        }
                        if (!saveWorkspaceBeforeSwitch()) {
                            ContainerStatusFeedback.show("保存当前修改失败（时间线、容器或工程包未能落盘），已取消打开新工程");
                            return;
                        }
                        if (chainedOpenOp.isStillActiveAndValid(
                                timelineModel, ProjectWorldBinding.captureCurrent(), commandSessionId, activeChainedOpId)
                                && chainedOpenOp.executed.compareAndSet(false, true)) {
                            chainedOpenOp.action.run();
                        }
                    },
                    () -> {
                        if (!chainedOpenOp.isStillActiveAndValid(
                                timelineModel, ProjectWorldBinding.captureCurrent(), commandSessionId, activeChainedOpId)) {
                            LOGGER.warn("[Project] 忽略过期的不保存切换确认回调");
                            return;
                        }
                        if (chainedOpenOp.executed.compareAndSet(false, true)) {
                            chainedOpenOp.action.run();
                        }
                    },
                    () -> {
                        // 取消：使该次确认操作失效，且零副作用
                        if (activeChainedOpId == opId) {
                            activeChainedOpId = CHAINED_OP_SEQ.incrementAndGet();
                        }
                        ContainerStatusFeedback.show("已取消打开项目");
                    }
            );
            return true;
        }

        return executeProjectSwitch(source, capturedSession);
    }

    /** 保存当前工作区的必要持久化域（时间线 + 容器 + 当前绑定的 .director 工程包）；任一失败返回 false（ARC-R1-07 / C3-02）。 */
    private boolean saveWorkspaceBeforeSwitch() {
        ProjectEditStamp beforeSave = captureCurrentEditStamp();
        boolean timelineOk = timelineModel.save();
        if (timelineOk && timelinePanel != null) {
            timelinePanel.clearDirtyIfRevisionMatches(beforeSave.timelineEditRevision());
        }
        boolean containerOk = true;
        if (com.director.core.container.persistence.ContainerPersistence.isPendingAutoSave()) {
            ContainerManager containers = DirectorServices.isInitialized() ? DirectorServices.get().containers() : null;
            if (containers != null && !com.director.core.container.persistence.ContainerPersistence.saveForCurrentWorld(containers)) {
                containerOk = false;
            }
        }
        boolean archiveOk = syncActiveProjectArchiveIfBound(ProjectWorldBinding.captureCurrent(), beforeSave);
        return timelineOk && containerOk && archiveOk;
    }

    private boolean executeProjectSwitch(Path source, DialogSessionSnapshot capturedSession) {
        if (VideoExportManager.getInstance().isExporting()) {
            ContainerStatusFeedback.show("视频导出中，已取消加载项目");
            return false;
        }
        ProjectWorldBinding.Binding currentBinding = ProjectWorldBinding.captureCurrent();
        if (capturedSession != null && !capturedSession.isStillValid(timelineModel, currentBinding, commandSessionId)) {
            LOGGER.warn("[Project] 确认后会话已过期，取消工程切换");
            ContainerStatusFeedback.show("工作区状态已变化，已取消工程切换");
            return false;
        }

        cancelPendingRecoveredSave();
        ContainerManager containerManager = DirectorServices.get().containers();
        Path worldSavePath = WorldIdentifier.getWorldSavePath();
        Path worldDirectorDir = worldSavePath != null ? worldSavePath.resolve("director") : null;

        Runnable workspaceCleanup = () -> {
            try {
                DirectorServices.get().containerTimeline().remapContainerReferences();
            } catch (Exception ignored) {
            }
            if (timelinePanel != null) {
                timelinePanel.onProjectSwitchedCleanup();
            }
        };

        var result = DirectorProjectArchive.loadArchive(
                source,
                timelineModel,
                timelineModel.getViewportState(),
                containerManager,
                currentBinding,
                worldDirectorDir,
                workspaceCleanup,
                DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);

        if (!result.success()) {
            ContainerStatusFeedback.show("打开项目失败：" + result.errorMessage());
            return false;
        }

        if (result.standaloneJson()) {
            // 独立 JSON 导入不绑定 .director 工程包，并清除旧绑定防止后续 Ctrl+S 覆盖不相关的工程包
            clearActiveProjectArchive();
            ContainerStatusFeedback.show("已导入独立时间线：" + source.getFileName()
                    + "（" + result.trackCount() + " 轨道；仅导入时间线，当前世界容器保持不变）");
        } else {
            bindActiveProjectArchive(source, currentBinding, captureCurrentEditStamp());
            ContainerStatusFeedback.show("已加载世界关联工程快照：" + source.getFileName()
                    + "（" + result.trackCount() + " 轨道 / " + result.containerCount() + " 容器）");
        }
        return true;
    }

    @Override
    public void saveProject() {
        if (timelineModel == null) {
            LOGGER.warn("[Project] TimelineModel 不可用，无法保存项目");
            return;
        }
        if (timelineModel.isRecoveredPartialLoad()) {
            pendingRecoveredSave = PendingRecoveredSave.capture(timelineModel);
            LOGGER.warn("[Project] Partial recovery active; requesting overwrite confirmation before save");
            dialogManager.showRecoveredSaveConfirm();
            return;
        }
        // 方式 A：若尚未绑定 .director 工程文件，首次 Ctrl+S 直接弹出「另存为」选择文件夹与文件名
        ProjectWorldBinding.Binding currentBinding = ProjectWorldBinding.captureCurrent();
        if (shouldPromptSaveAsOnCtrlS(currentBinding)) {
            saveProjectAsWithContinuation(null);
            return;
        }
        performSave();
    }

    /** 方式 A 判定：客户端运行中、世界可信且尚未绑定 .director 工程文件时，首次 Ctrl+S 引导另存为。 */
    boolean shouldPromptSaveAsOnCtrlS(ProjectWorldBinding.Binding currentBinding) {
        if (resolveActiveArchivePath(currentBinding) != null) {
            return false;
        }
        if (currentBinding == null || !currentBinding.reliable()) {
            return false;
        }
        try {
            return MinecraftClient.getInstance() != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void saveAfterRecoveredOverwriteConfirmed() {
        PendingRecoveredSave pending = pendingRecoveredSave;
        pendingRecoveredSave = null;
        if (pending == null || timelineModel == null) {
            LOGGER.warn("[Project] Ignoring recovered-save confirm without a pending request");
            return;
        }
        if (!pending.matches(timelineModel)) {
            LOGGER.warn("[Project] Ignoring stale recovered-save confirm (project identity changed)");
            return;
        }
        if (!timelineModel.isRecoveredPartialLoad()) {
            LOGGER.warn("[Project] Ignoring recovered-save confirm; project is no longer in recovery");
            return;
        }
        timelineModel.authorizeRecoveredOverwrite();
        performSave();
    }

    private void cancelPendingRecoveredSave() {
        if (pendingRecoveredSave != null) {
            LOGGER.info("[Project] Recovered-save confirmation cancelled or invalidated");
        }
        pendingRecoveredSave = null;
    }

    /** Package-visible for production-path tests. */
    PendingRecoveredSave pendingRecoveredSaveForTests() {
        return pendingRecoveredSave;
    }

    void confirmRecoveredSaveForTests() {
        saveAfterRecoveredOverwriteConfirmed();
    }

    void cancelRecoveredSaveForTests() {
        cancelPendingRecoveredSave();
    }

    long commandSessionIdForTests() {
        return commandSessionId;
    }

    boolean performSave() {
        ProjectEditStamp beforeSave = captureCurrentEditStamp();
        boolean timelineOk = timelineModel.save();
        if (timelineOk && timelinePanel != null) {
            timelinePanel.clearDirtyIfRevisionMatches(beforeSave.timelineEditRevision());
        }
        boolean containerOk = true;
        if (com.director.core.container.persistence.ContainerPersistence.isPendingAutoSave()
                && DirectorServices.isInitialized()) {
            containerOk = com.director.core.container.persistence.ContainerPersistence.saveForCurrentWorld(
                    DirectorServices.get().containers());
        }
        ProjectWorldBinding.Binding currentBinding = ProjectWorldBinding.captureCurrent();
        Path activeArchivePath = resolveActiveArchivePath(currentBinding);
        boolean archiveOk = true;
        if (activeArchivePath != null) {
            if (timelineModel.isRecoveredPartialLoad()) {
                archiveOk = false;
            } else {
                archiveOk = syncActiveProjectArchiveIfBound(currentBinding, beforeSave);
            }
        }
        boolean workspaceOk = timelineOk && containerOk;
        if (workspaceOk && archiveOk) {
            if (activeArchivePath != null) {
                ContainerStatusFeedback.show("项目已保存（已同步更新 " + activeArchivePath.getFileName() + "）");
                LOGGER.info("[Project] 项目已保存并同步更新工程包: {}", activeArchivePath);
            } else {
                ContainerStatusFeedback.show("项目已保存");
                LOGGER.info("[Project] 项目已保存");
            }
            return true;
        }
        if (activeArchivePath != null && archiveOk && !workspaceOk) {
            String failedDomain = (!timelineOk && !containerOk) ? "时间线与容器"
                    : (!timelineOk ? "时间线" : "容器");
            ContainerStatusFeedback.show("工程包已更新（" + activeArchivePath.getFileName()
                    + "），但世界工作区" + failedDomain + "保存失败，请重试");
        } else if (activeArchivePath != null && !archiveOk && workspaceOk) {
            ContainerStatusFeedback.show("世界工作区已保存，但 .director 工程包（"
                    + activeArchivePath.getFileName() + "）保存失败，请重试");
        } else {
            ContainerStatusFeedback.show("项目保存失败，请查看状态栏提示");
        }
        LOGGER.warn("[Project] 项目保存未全部成功 (timelineOk={}, containerOk={}, archiveOk={})",
                timelineOk, containerOk, archiveOk);
        return false;
    }

    private Path resolveActiveArchivePath(ProjectWorldBinding.Binding currentBinding) {
        ActiveProjectArchive current = resolveActiveArchive(currentBinding);
        return current != null ? current.archivePath() : null;
    }

    private boolean syncActiveProjectArchiveIfBound(ProjectWorldBinding.Binding currentBinding,
                                                    ProjectEditStamp stampBeforeSave) {
        ActiveProjectArchive active = resolveActiveArchive(currentBinding);
        if (active == null) {
            return true;
        }
        Path activePath = active.archivePath();
        if (VideoExportManager.getInstance().isExporting() || ProjectLoadTransaction.isTransactionActive()) {
            LOGGER.warn("[Project] 导出或工程事务进行中，暂缓同步更新 .director 工程包: {}", activePath);
            return false;
        }
        ContainerManager containers = DirectorServices.isInitialized() ? DirectorServices.get().containers() : null;
        var res = DirectorProjectArchive.saveArchive(
                activePath,
                timelineModel,
                timelineModel.getViewportState(),
                containers,
                currentBinding,
                DirectorProjectArchive.ArchiveLimits.DEFAULT);
        if (!res.success()) {
            LOGGER.error("[Project] 同步更新 .director 工程包失败 ({}): {}", activePath, res.errorMessage());
            ContainerStatusFeedback.show("同步保存工程包失败：" + res.errorMessage());
            return false;
        }
        // C3-01: 仅使用保存前捕获的修订快照更新已保存归档版本；若保存期间发生新编辑，归档自动保持 dirty
        activeProjectArchive = active.withSavedStamp(stampBeforeSave);
        com.director.actor.asset.project.ProjectAssetViews.clearDirty();
        return true;
    }

    @Override
    public void saveProjectAs() {
        saveProjectAsWithContinuation((ChainedSaveOperation) null);
    }

    private void saveProjectAsWithContinuation(ChainedSaveOperation chainedOp) {
        if (VideoExportManager.getInstance().isExporting()) {
            ContainerStatusFeedback.show("视频导出中，无法另存为项目");
            return;
        }
        if (ProjectLoadTransaction.isTransactionActive()) {
            ContainerStatusFeedback.show("工程切换事务正在进行中，无法另存为");
            return;
        }
        if (timelineModel == null) {
            LOGGER.warn("[Project] TimelineModel 不可用，无法另存为项目");
            return;
        }
        ProjectWorldBinding.Binding initialBinding = ProjectWorldBinding.captureCurrent();
        if (!initialBinding.reliable()) {
            ContainerStatusFeedback.show("无法导出工程快照：" + initialBinding.unreliableReason());
            return;
        }
        if (chainedOp != null && !chainedOp.isStillActiveAndValid(
                timelineModel, initialBinding, commandSessionId, activeChainedOpId)) {
            LOGGER.warn("[Project] 链式另存为启动前会话已失效，已取消");
            ContainerStatusFeedback.show("工作区状态已变化，已取消另存为");
            return;
        }
        if (suppressNativeSaveDialogForTests) {
            pendingChainedSaveForTests = chainedOp;
            return;
        }
        if (!FILE_DIALOG_OPEN.compareAndSet(false, true)) {
            return;
        }

        DialogSessionSnapshot capturedSession = chainedOp != null
                ? chainedOp.session
                : DialogSessionSnapshot.capture(timelineModel, initialBinding, commandSessionId);
        String defaultPath = resolveDefaultProjectDir(true);

        Thread picker = new Thread(() -> {
            String chosen = null;
            Throwable pickerError = null;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer filters = stack.mallocPointer(1);
                filters.put(stack.UTF8("*.director"));
                filters.flip();
                chosen = TinyFileDialogs.tinyfd_saveFileDialog(
                        "项目另存为 (Save Project As)",
                        defaultPath,
                        filters,
                        "Director Project (*.director)");
            } catch (Throwable t) {
                pickerError = t;
            } finally {
                FILE_DIALOG_OPEN.set(false);
            }

            final String selectedPath = chosen;
            final Throwable error = pickerError;
            runOnClientThread(() -> handleSaveProjectAsSelection(
                    selectedPath, error, capturedSession, chainedOp));
        }, "director-save-project-as-dialog");
        picker.setDaemon(true);
        picker.start();
    }

    boolean handleSaveProjectAsSelection(String selectedPath, Throwable pickerError, DialogSessionSnapshot capturedSession) {
        return handleSaveProjectAsSelection(selectedPath, pickerError, capturedSession, (ChainedSaveOperation) null);
    }

    boolean handleSaveProjectAsSelection(String selectedPath,
                                         Throwable pickerError,
                                         DialogSessionSnapshot capturedSession,
                                         Runnable onSaveSuccessContinuation) {
        if (onSaveSuccessContinuation == null) {
            return handleSaveProjectAsSelection(selectedPath, pickerError, capturedSession, (ChainedSaveOperation) null);
        }
        long opId = CHAINED_OP_SEQ.incrementAndGet();
        activeChainedOpId = opId;
        ChainedSaveOperation op = new ChainedSaveOperation(
                opId, ChainedOperationKind.NONE, capturedSession, null, onSaveSuccessContinuation);
        return handleSaveProjectAsSelection(selectedPath, pickerError, capturedSession, op);
    }

    boolean handleSaveProjectAsSelection(String selectedPath,
                                         Throwable pickerError,
                                         DialogSessionSnapshot capturedSession,
                                         ChainedSaveOperation chainedOp) {
        if (pickerError != null) {
            LOGGER.warn("[Project] 打开保存对话框失败: {}", pickerError.getMessage());
            ContainerStatusFeedback.show("无法打开保存对话框：" + pickerError.getMessage());
            return false;
        }
        if (selectedPath == null || selectedPath.isBlank()) {
            return false;
        }
        if (VideoExportManager.getInstance().isExporting()) {
            ContainerStatusFeedback.show("视频导出中，已取消另存为");
            return false;
        }
        if (ProjectLoadTransaction.isTransactionActive()) {
            ContainerStatusFeedback.show("工程切换事务正在进行中，已取消另存为");
            return false;
        }
        ProjectWorldBinding.Binding currentBinding = ProjectWorldBinding.captureCurrent();
        DialogSessionSnapshot effectiveSession = chainedOp != null ? chainedOp.session : capturedSession;
        if (effectiveSession == null || !effectiveSession.isStillValid(timelineModel, currentBinding, commandSessionId)) {
            LOGGER.warn("[Project] 忽略过期的另存为对话框回调（世界、会话、工程代次或界面状态已变化）");
            ContainerStatusFeedback.show("已忽略过期的另存为操作（工作区状态已变化）");
            return false;
        }
        if (chainedOp != null && !chainedOp.isStillActiveAndValid(
                timelineModel, currentBinding, commandSessionId, activeChainedOpId)) {
            LOGGER.warn("[Project] 忽略已过期或已执行的链式保存回调（opId={}）", chainedOp.operationId);
            ContainerStatusFeedback.show("已忽略过期的链式保存操作（工作区状态已变化）");
            return false;
        }

        Path target;
        try {
            target = Paths.get(selectedPath.trim());
        } catch (Exception invalidPath) {
            LOGGER.warn("[Project] 保存路径非法: {}", selectedPath);
            ContainerStatusFeedback.show("保存路径无效：" + invalidPath.getMessage());
            return false;
        }

        // C-P02 (P0): 实际写入前严格校验目标路径别名（完全相同/相对绝对/规范化/自动补扩展名/大小写/符号链接/硬链接）
        if (chainedOp != null && chainedOp.protectedTargetPath != null
                && conflictsWithProtectedTarget(target, chainedOp.protectedTargetPath)) {
            LOGGER.warn("[Project] 拒绝链式另存为覆盖即将打开的目标工程: candidate={}, protectedTarget={}",
                    target, chainedOp.protectedTargetPath);
            ContainerStatusFeedback.show("不能将当前工程另存为即将打开的目标工程文件，请选择其他保存路径");
            return false;
        }

        ProjectEditStamp beforeSave = captureCurrentEditStamp();
        var result = DirectorProjectArchive.saveArchive(
                target,
                timelineModel,
                timelineModel.getViewportState(),
                DirectorServices.get().containers(),
                currentBinding,
                DirectorProjectArchive.ArchiveLimits.DEFAULT);
        if (!result.success()) {
            // Case A: Archive 保存失败（保留原绑定与 dirty 状态）
            ContainerStatusFeedback.show("另存为失败：" + result.errorMessage());
            return false;
        }

        // 工程包已合法落盘：保留生成的文件并更新绑定与归档修订快照（保存期间若有新编辑则自动保持 dirty）
        bindActiveProjectArchive(result.savedPath(), currentBinding, beforeSave);

        // C-P01 (P1): 严格检查时间线与容器双域世界工作区同步结果
        boolean timelineOk = timelineModel.save();
        if (timelineOk && timelinePanel != null) {
            timelinePanel.clearDirtyIfRevisionMatches(beforeSave.timelineEditRevision());
        }
        boolean containerOk = true;
        if (com.director.core.container.persistence.ContainerPersistence.isPendingAutoSave()
                && DirectorServices.isInitialized()) {
            containerOk = com.director.core.container.persistence.ContainerPersistence.saveForCurrentWorld(
                    DirectorServices.get().containers());
        }
        if (!timelineOk || !containerOk) {
            // Case B / C: 工程包成功，但世界工作区至少一域同步失败 -> 不清失败域 dirty，不执行破坏性 continuation
            String failedDomain = (!timelineOk && !containerOk) ? "时间线与容器"
                    : (!timelineOk ? "时间线" : "容器");
            LOGGER.warn("[Project] 工程包已导出（{}），但世界工作区{}同步失败（timelineOk={}, containerOk={}），已中止后续操作",
                    result.savedPath(), failedDomain, timelineOk, containerOk);
            ContainerStatusFeedback.show("工程包已导出（" + result.savedPath().getFileName()
                    + "），但世界工作区" + failedDomain + "同步失败，已中止后续操作");
            return false;
        }

        // Case D: Archive + Timeline + Container 全部成功
        ContainerStatusFeedback.show("已保存工程文件：" + result.savedPath().getFileName()
                + "（" + result.trackCount() + " 轨道 / " + result.containerCount()
                + " 容器；后续 Ctrl+S 将自动同步更新）");

        if (chainedOp != null) {
            // C-P03: 执行 continuation 前再次完整校验会话与一次性执行标记
            ProjectWorldBinding.Binding postSaveBinding = ProjectWorldBinding.captureCurrent();
            if (!chainedOp.isStillActiveAndValid(timelineModel, postSaveBinding, commandSessionId, activeChainedOpId)) {
                LOGGER.warn("[Project] 工程包已保存，但会话在执行后续操作前已失效（opId={}），已安全中止后续操作",
                        chainedOp.operationId);
                ContainerStatusFeedback.show("工程文件已保存，但工作区状态已变化，已中止后续操作");
                return false;
            }
            if (!chainedOp.executed.compareAndSet(false, true)) {
                LOGGER.warn("[Project] 拦截重复触发的链式保存回调（opId={}）", chainedOp.operationId);
                return false;
            }
            if (chainedOp.action != null) {
                chainedOp.action.run();
            }
        }
        return true;
    }

    /** C-P02: 规范化并自动补齐 .director 后缀（与 DirectorProjectArchive.ensureExtension 保持一致）。 */
    static Path normalizeArchiveTargetPath(Path rawPath) {
        Path abs = rawPath.toAbsolutePath().normalize();
        String name = abs.getFileName() != null ? abs.getFileName().toString() : "";
        if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(DirectorProjectArchive.EXTENSION)) {
            return abs.resolveSibling(name + DirectorProjectArchive.EXTENSION);
        }
        return abs;
    }

    /**
     * C-P02: 判断候选另存为路径是否与即将打开的受保护目标工程冲突。
     * 覆盖完全相同、相对/绝对、规范化、自动补扩展名、Windows 大小写不敏感、符号链接及硬链接别名；
     * 无法可靠判定时 fail-closed 返回 {@code true}。
     */
    static boolean conflictsWithProtectedTarget(Path candidateRaw, Path protectedTargetRaw) {
        if (protectedTargetRaw == null) {
            return false;
        }
        if (candidateRaw == null) {
            return true;
        }
        try {
            Path candidate = normalizeArchiveTargetPath(candidateRaw);
            Path protectedTarget = normalizeArchiveTargetPath(protectedTargetRaw);
            if (candidate.equals(protectedTarget)) {
                return true;
            }
            boolean isWindows = System.getProperty("os.name", "")
                    .toLowerCase(java.util.Locale.ROOT).contains("win");
            if (isWindows && candidate.toString().equalsIgnoreCase(protectedTarget.toString())) {
                return true;
            }

            boolean candidateExists = Files.exists(candidate);
            boolean protectedExists = Files.exists(protectedTarget);
            if (candidateExists && protectedExists) {
                if (Files.isSameFile(candidate, protectedTarget)) {
                    return true;
                }
            }

            Path resolvedCandidate = resolveCanonicalWithExistingParent(candidate);
            Path resolvedProtected = resolveCanonicalWithExistingParent(protectedTarget);
            if (resolvedCandidate.equals(resolvedProtected)) {
                return true;
            }
            if (isWindows && resolvedCandidate.toString().equalsIgnoreCase(resolvedProtected.toString())) {
                return true;
            }
            return false;
        } catch (Exception unreadable) {
            LOGGER.warn("[Project] 无法可靠判定另存为路径与目标工程是否冲突，按安全策略拒绝: {}", unreadable.getMessage());
            return true;
        }
    }

    private static Path resolveCanonicalWithExistingParent(Path normalizedPath) throws java.io.IOException {
        if (Files.exists(normalizedPath)) {
            return normalizedPath.toRealPath();
        }
        Path parent = normalizedPath.getParent();
        Path fileName = normalizedPath.getFileName();
        if (parent != null && Files.exists(parent) && fileName != null) {
            return parent.toRealPath().resolve(fileName);
        }
        return normalizedPath;
    }

    void setSuppressNativeSaveDialogForTests(boolean suppress) {
        this.suppressNativeSaveDialogForTests = suppress;
        if (!suppress) {
            this.pendingChainedSaveForTests = null;
        }
    }

    ChainedSaveOperation pendingChainedSaveForTests() {
        return pendingChainedSaveForTests;
    }

    void clearPendingChainedSaveForTests() {
        pendingChainedSaveForTests = null;
    }

    private static void runOnClientThread(Runnable action) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client != null) {
            client.execute(action);
        } else {
            action.run();
        }
    }

    private static String resolveDefaultProjectDir(boolean includeFileName) {
        try {
            Path baseDir;
            Path worldSave = WorldIdentifier.getWorldSavePath();
            if (worldSave != null) {
                baseDir = worldSave.resolve("director").resolve("projects");
            } else {
                baseDir = Paths.get("director_projects").toAbsolutePath().normalize();
            }
            if (!Files.exists(baseDir)) {
                Files.createDirectories(baseDir);
            }
            if (includeFileName) {
                String worldId = WorldIdentifier.getCurrentWorldId();
                String safeName = (worldId == null || worldId.isBlank() || "default".equals(worldId))
                        ? "director_project"
                        : worldId.replaceAll("[^a-zA-Z0-9._-]", "_");
                return baseDir.resolve(safeName + DirectorProjectArchive.EXTENSION).toAbsolutePath().toString();
            }
            return baseDir.toAbsolutePath().toString() + java.io.File.separator;
        } catch (Exception ignored) {
            return includeFileName ? "director_project" + DirectorProjectArchive.EXTENSION : "";
        }
    }

    @Override
    public void exportVideo() {
        exportVideoAction.run();
    }

    @Override
    public void exitApplication() {
        try {
            cancelPendingRecoveredSave();
            // Closing must not implicitly confirm a recovered overwrite.
            if (timelineModel != null && timelineModel.isRecoveredPartialLoad()) {
                LOGGER.warn("[Project] Exit with unrecovered partial load; skipping overwrite save");
            } else if (timelineModel != null && !timelineModel.save()) {
                LOGGER.warn("[Project] 退出前保存项目失败");
            } else if (timelineModel != null) {
                LOGGER.info("[Project] 退出前已保存项目");
            }

            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.currentScreen instanceof DirectorScreen screen) {
                screen.close();
                LOGGER.info("[Project] 已请求关闭 Director 窗口");
            } else if (client != null) {
                client.execute(() -> client.setScreen(null));
            }
        } catch (Exception e) {
            LOGGER.error("[Project] 退出应用失败: {}", e.getMessage(), e);
        }
    }

    record PendingRecoveredSave(long projectRevision, Path recoveredFile) {
        static PendingRecoveredSave capture(TimelineModel model) {
            Path file = model.getRecoveredTimelineFile();
            return new PendingRecoveredSave(
                    model.getProjectRevision(),
                    file == null ? null : file.toAbsolutePath().normalize());
        }

        boolean matches(TimelineModel model) {
            if (model == null || model.getProjectRevision() != projectRevision) {
                return false;
            }
            Path current = model.getRecoveredTimelineFile();
            Path normalized = current == null ? null : current.toAbsolutePath().normalize();
            return Objects.equals(recoveredFile, normalized);
        }
    }
}
