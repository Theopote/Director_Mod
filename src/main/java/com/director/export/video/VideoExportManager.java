package com.director.export.video;

import com.director.i18n.DirectorI18n;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.playback.TimelinePlaybackSampler;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 视频导出任务管理器。
 *
 * <p>在后台线程启动 {@link VideoExportTask}，协调取消/完成/失败回调与并发互斥。
 * 实际逐帧渲染与编码由 {@link VideoRenderPipeline}、{@link FFmpegVideoEncoder} /
 * {@link PngSequenceEncoder} 完成。</p>
 */
public final class VideoExportManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(VideoExportManager.class);

    public interface ProgressListener {
        /**
         * @param progress01 0.0 ~ 1.0
         * @param message 当前状态描述
         */
        void onProgress(float progress01, String message);

        /**
         * @param success 是否成功
         * @param errorMessage 错误信息（成功时为 null）
         */
        void onCompleted(boolean success, String errorMessage);

        default void onCanceled(String message) { onCompleted(false, message); }
    }

    private static final VideoExportManager INSTANCE = new VideoExportManager();

    public static VideoExportManager getInstance() {
        return INSTANCE;
    }

    private final AtomicBoolean exporting = new AtomicBoolean(false);
    private final AtomicBoolean cancelRequested = new AtomicBoolean(false);
    private volatile Thread workerThread;
    private FFmpegVideoEncoder activeEncoder;

    private record Outcome(boolean success, boolean canceled, String error) {}

    private VideoExportManager() {}

    private boolean editingNoticeSent;
    private volatile float exportProgress;
    private volatile String exportMessage = "";

    public boolean blockEditingDuringExport() {
        if (!isExporting()) return false;
        synchronized (this) {
            if (editingNoticeSent) return true;
            editingNoticeSent = true;
        }
        var client = net.minecraft.client.MinecraftClient.getInstance();
        if (client != null) client.execute(() -> {
            if (client.player != null) client.player.sendMessage(net.minecraft.text.Text.literal(
                    DirectorI18n.translate("gui.director.video_export.editing_paused")), true);
        });
        return true;
    }

    public boolean isExporting() {
        return exporting.get();
    }

    /**
     * True while frames are capturing <em>or</em> the F1 hud lock is still held through restore.
     * Prefer this over {@link #isExporting()} for first-person hand / vanilla HUD suppression.
     */
    public boolean shouldSuppressVanillaHud() {
        return isExporting() || ExportVanillaHudLock.isHeld();
    }

    public float getExportProgress() {
        return exportProgress;
    }

    public String getExportMessage() {
        return exportMessage == null ? "" : exportMessage;
    }

    /** Rejects a gizmo gesture that started during export and tells the player immediately. */
    public boolean rejectDragDuringExport() {
        if (!isExporting()) return false;
        try {
            var client = net.minecraft.client.MinecraftClient.getInstance();
            if (client != null && client.player != null) {
                client.execute(() -> {
                    if (client.player != null) client.player.sendMessage(net.minecraft.text.Text.literal(
                            DirectorI18n.translate("gui.director.video_export.drag_disabled")), true);
                });
            }
        } catch (Throwable ignored) {
            // The drag is still rejected when the client cannot show the action-bar line.
        }
        return true;
    }

    private ProgressListener observe(ProgressListener downstream) {
        return new ProgressListener() {
            @Override public void onProgress(float progress01, String message) {
                exportProgress = progress01;
                exportMessage = message == null ? "" : message;
                downstream.onProgress(progress01, message);
            }

            @Override public void onCompleted(boolean success, String errorMessage) {
                if (success) exportProgress = 1f;
                if (errorMessage != null && !errorMessage.isBlank()) exportMessage = errorMessage;
                downstream.onCompleted(success, errorMessage);
            }

            @Override public void onCanceled(String message) {
                if (message != null) exportMessage = message;
                downstream.onCanceled(message);
            }
        };
    }

    public synchronized void requestCancel() {
        if (!exporting.get()) return;
        cancelRequested.set(true);
        if (activeEncoder != null) activeEncoder.requestAbort();
    }

    synchronized void registerEncoder(FFmpegVideoEncoder encoder) {
        activeEncoder = encoder;
        if (encoder != null && cancelRequested.get()) encoder.requestAbort();
    }

    public boolean isCancelRequested() {
        return cancelRequested.get();
    }

    void checkCanceled() {
        if (cancelRequested.get()) {
            throw new CancellationException("导出任务被用户取消。");
        }
    }

    static boolean hasActiveEditorInteraction() {
        if (com.director.client.gizmo.GizmoManager.get().isDraggingHandle()
                || com.director.ui.actor.gizmo.ActorGizmoController.getInstance().isDragging()
                || com.director.ui.actor.pose.ActorBoneGizmoController.getInstance().isDragging()) return true;
        var client = net.minecraft.client.MinecraftClient.getInstance();
        if (client != null && client.currentScreen instanceof com.director.ui.DirectorScreen screen) {
            var ui = screen.getUIManager();
            var panel = ui == null ? null : ui.getPanelRegistry().getPanel(com.director.ui.panels.TimelinePanel.class);
            return panel != null && panel.isInteractionActive();
        }
        return false;
    }

    public synchronized void start(VideoExportSettings settings, ProgressListener listener) {
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(listener, "listener");
        final ProgressListener observed = observe(listener);

        if (exporting.get()) {
            LOGGER.warn("[VideoExport] 已有导出任务在运行，忽略 start()");
            // 重要：不要“静默忽略”，否则 UI 看起来像“点了没反应”
            observed.onCompleted(false, DirectorI18n.translate("gui.director.video_export.progress.busy"));
            return;
        }
        if (com.director.persistence.ProjectWorldHandoffCoordinator.isPlaybackOrExportBlocked()) {
            String msg = com.director.persistence.ProjectWorldHandoffCoordinator.blockedOperationMessage("视频导出");
            LOGGER.warn("[VideoExport] 工程交接/降级保护期间阻止启动视频导出: {}", msg);
            observed.onCompleted(false, msg);
            return;
        }
        if (hasActiveEditorInteraction()) {
            observed.onCompleted(false, DirectorI18n.translate("gui.director.video_export.finish_drag"));
            return;
        }
        if (!settings.validate()) {
            observed.onCompleted(false, settings.validationError());
            return;
        }

        final VideoExportSettings snapshot = settings.copy();
        editingNoticeSent = false;
        exportProgress = 0f;
        exportMessage = DirectorI18n.translate("gui.director.video_export.progress.preparing");
        cancelRequested.set(false);
        exporting.set(true);
        // DIR-044-01: pin season backend for the entire export lifetime.
        com.director.season.SeasonBackend.holdForExport();
        // DIR-069-01/02: allocate an isolated chunk-streaming session for this export only.
        final long chunkStreamSessionId = ExportCameraChunkStreamer.getInstance().beginExportSession();
        // Phase 2.10-F.1 (F0-P1-04): isolate offline export particle budget on simulation-time 50ms windows.
        final long particleBudgetSessionId = com.director.core.animation.effect.BlockParticleBudget.beginExportSession();
        VideoRenderPipeline.getInstance().resetExportParticleState();

        workerThread = new Thread(() -> {
            var savedCameraState = new java.util.concurrent.atomic.AtomicReference<
                    com.director.timeline.playback.camera.TimelineCameraController.ExportState>();
            var frozenTimeline = new java.util.concurrent.atomic.AtomicReference<ExportTimelineSnapshot>();
            var savedPlaybackState = new java.util.concurrent.atomic.AtomicReference<VideoExportPlaybackState>();
            var outcome = new java.util.concurrent.atomic.AtomicReference<>(new Outcome(false, false, DirectorI18n.translate("gui.director.video_export.progress.incomplete")));
            try {
                var client = net.minecraft.client.MinecraftClient.getInstance();
                if (client == null) throw new IllegalStateException(DirectorI18n.translate("gui.director.video_export.progress.client_unavailable"));
                float timelineDuration = client.submit(() -> {
                    checkCanceled();
                    if (hasActiveEditorInteraction()) throw new IllegalStateException(
                            DirectorI18n.translate("gui.director.video_export.finish_drag"));
                    if (client.world == null) throw new IllegalStateException(DirectorI18n.translate("gui.director.video_export.world_unavailable"));
                    TimelineModel model = TimelinePlaybackSampler.resolveModel();
                    if (model == null) model = PlaybackOrchestrator.get().getBoundModel();
                    if (model == null) throw new IllegalStateException("Timeline is unavailable");
                    // Identity only — full relative-entry preflight runs once below (DIR-033-01).
                    if (snapshot.cameraMode == VideoExportSettings.CAMERA_TRACK)
                        VideoRenderPipeline.requireCameraTrack(model, snapshot);
                    float duration = model.getDuration() > 0f ? model.getDuration() : 10f;
                    // Before freeze / suspend / audio / encoder: fail without leaving export side effects.
                    VideoRenderPipeline.runCameraEntryPreflight(model, snapshot, duration);
                    var frozen = new ExportTimelineSnapshot(model);
                    snapshot.exportIdentity = frozen.identity();
                    ActorEffectExportDiagnostics.requireSupported(frozen.model(),snapshot);
                    savedPlaybackState.set(VideoExportPlaybackState.capture(model));
                    savedCameraState.set(com.director.timeline.playback.camera.TimelineCameraController.getInstance()
                            .saveStateForExport());
                    VideoExportPlaybackState playback = savedPlaybackState.get();
                    if (playback != null) playback.suspend();
                    frozenTimeline.set(frozen);
                    frozen.install();
                    model = frozen.model();
                    // F1-equivalent: hide first-person hands for every captured world frame.
                    ExportVanillaHudLock.acquire();
                    PlaybackOrchestrator.get().onExportStarted();
                    if (snapshot.format == VideoExportSettings.FORMAT_PNG_STILL
                            || snapshot.rangeMode == VideoExportSettings.RANGE_CUSTOM || model == null) {
                        return 10f;
                    }
                    return duration;
                }).get(10, java.util.concurrent.TimeUnit.SECONDS);
                LOGGER.info("[VideoExport] 开始导出任务：{}x{} @{}fps, format={}, output={}",
                        snapshot.width, snapshot.height, snapshot.fps, snapshot.format, snapshot.outputPath);
                new VideoExportTask(snapshot, new ProgressListener() {
                    @Override public void onProgress(float progress, String message) {
                        observed.onProgress(progress, message);
                    }
                    @Override public void onCompleted(boolean success, String error) {
                        outcome.set(new Outcome(success, false, error));
                    }
                    @Override public void onCanceled(String message) {
                        outcome.set(new Outcome(false, true, message));
                    }
                }, this, timelineDuration).run();
            } catch (Exception e) {
                LOGGER.error("[VideoExport] 导出任务异常", e);
                outcome.set(new Outcome(false, isCancelRequested(), isCancelRequested() ? DirectorI18n.translate("gui.director.video_export.progress.canceled") : DirectorI18n.translate("gui.director.video_export.progress.failed", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage())));
            } finally {
                Runnable restore = () -> {
                    // Capture flag clears early so UI/editing semantics resume; season exportHold
                    // stays until restore finishes (DIR-045-04).
                    synchronized (VideoExportManager.this) {
                        exporting.set(false);
                        activeEncoder = null;
                        Exception restoreFailure = null;
                        try {
                            try {
                                VideoRenderPipeline.getInstance().releaseRenderTargets();
                            } catch (RuntimeException cleanup) {
                                restoreFailure = cleanup;
                                LOGGER.warn("[VideoExport] 离屏渲染目标清理失败", cleanup);
                            }
                            try {
                                var frozen = frozenTimeline.get();
                                if (frozen != null) frozen.close();
                            } catch (Exception e) {
                                if (restoreFailure == null) restoreFailure = e;
                                LOGGER.error("[VideoExport] 恢复原工程绑定失败", e);
                            }
                            try {
                                com.director.timeline.playback.camera.TimelineCameraController.getInstance()
                                        .restoreStateAfterExport(savedCameraState.get());
                            } catch (Exception e) {
                                if (restoreFailure == null) restoreFailure = e;
                                LOGGER.error("[VideoExport] 恢复相机状态失败", e);
                            }
                            try {
                                VideoExportPlaybackState playback = savedPlaybackState.get();
                                if (playback != null) playback.restore();
                            } catch (Exception e) {
                                if (restoreFailure == null) restoreFailure = e;
                                LOGGER.error("[VideoExport] 恢复播放态失败", e);
                            }
                            try {
                                PlaybackOrchestrator.get().onExportFinished();
                            } catch (Exception e) {
                                if (restoreFailure == null) restoreFailure = e;
                                LOGGER.error("[VideoExport] 重置导出播放协调器失败", e);
                            }
                            try {
                                com.director.client.RenderOverrideSnapshots.resyncAfterVideoExport();
                            } catch (Exception e) {
                                if (restoreFailure == null) restoreFailure = e;
                                LOGGER.error("[VideoExport] 重同步渲染覆盖失败", e);
                            }
                            if (restoreFailure != null) {
                                outcome.set(new Outcome(false, false, DirectorI18n.translate("gui.director.video_export.progress.restore_failed", restoreFailure.getMessage() == null ? restoreFailure.getClass().getSimpleName() : restoreFailure.getMessage())));
                            }
                        } finally {
                            ExportCameraChunkStreamer.getInstance().release(chunkStreamSessionId);
                            com.director.core.animation.effect.BlockParticleBudget.endExportSession(particleBudgetSessionId);
                        VideoRenderPipeline.getInstance().resetExportParticleState();
                            ExportVanillaHudLock.release();
                            com.director.season.SeasonBackend.releaseExportHold();
                        }
                    }
                    Outcome result = outcome.get();
                    if (result.canceled()) observed.onCanceled(result.error());
                    else observed.onCompleted(result.success(), result.error());
                };
                var client = net.minecraft.client.MinecraftClient.getInstance();
                if (client != null) {
                    try {
                        client.execute(restore);
                    } catch (Exception e) {
                        var frozen = frozenTimeline.get();
                        // Binding restoration requires the client thread, which is unavailable here.
                        if (frozen != null) frozen.releaseResources();
                        LOGGER.error("[VideoExport] 无法提交客户端收尾任务", e);
                        outcome.set(new Outcome(false, false, DirectorI18n.translate("gui.director.video_export.progress.restore_failed", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage())));
                        exporting.set(false);
                        activeEncoder = null;
                        ExportCameraChunkStreamer.getInstance().release(chunkStreamSessionId);
                        com.director.core.animation.effect.BlockParticleBudget.endExportSession(particleBudgetSessionId);
                        VideoRenderPipeline.getInstance().resetExportParticleState();
                        ExportVanillaHudLock.release();
                        com.director.season.SeasonBackend.releaseExportHold();
                        Outcome result = outcome.get();
                        if (result.canceled()) observed.onCanceled(result.error());
                        else observed.onCompleted(result.success(), result.error());
                    }
                } else {
                    var frozen = frozenTimeline.get();
                    // No client remains to restore controller bindings.
                    if (frozen != null) frozen.releaseResources();
                    exporting.set(false);
                    activeEncoder = null;
                    ExportCameraChunkStreamer.getInstance().release(chunkStreamSessionId);
                    com.director.core.animation.effect.BlockParticleBudget.endExportSession(particleBudgetSessionId);
                        VideoRenderPipeline.getInstance().resetExportParticleState();
                    ExportVanillaHudLock.release();
                    com.director.season.SeasonBackend.releaseExportHold();
                    Outcome result = outcome.get();
                    if (result.canceled()) observed.onCanceled(result.error());
                    else observed.onCompleted(result.success(), result.error());
                }
            }
        }, "Director-VideoExport");
        workerThread.setDaemon(true);
        workerThread.start();
    }
}


