package com.director.export.video;

import com.director.timeline.playback.TimelinePlaybackSampler;
import com.director.timeline.playback.TimelineSamplingContext;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraViewportProfile;
import com.director.timeline.playback.camera.TimelineCameraController;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.util.ScreenshotRecorder;

import net.minecraft.util.math.Vec3d;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * 视频导出抓帧管线：窗口画面或独立分辨率渲染目标。
 *
 * <p>流程：后台线程请求时间点 → 客户端线程驱动 {@link TimelinePlaybackSampler}
 * 与相机 → 当帧世界渲染完成后抓取原图 → 后台裁切缩放 →
 * 交给 {@link VideoEncoder}（MP4 或 PNG 序列）。</p>
 *
 * <p>可复用窗口画面，或在单次世界渲染期间临时使用输出尺寸的离屏目标。
 * HUD 前截图，在目标恢复成功后交给后台按相机画幅裁切缩放。</p>
 */
public final class VideoRenderPipeline {
    private static final Logger LOGGER = LoggerFactory.getLogger(VideoRenderPipeline.class);

    private static final VideoRenderPipeline INSTANCE = new VideoRenderPipeline();

    public static VideoRenderPipeline getInstance() {
        return INSTANCE;
    }

    private static final class CaptureRequest {
        final float timeSeconds;
        final VideoExportSettings settings;
        final CompletableFuture<CapturedVideoFrame> future = new CompletableFuture<>();
        CompletableFuture<Void> renderPass;
        final ExportSceneReadiness readiness = new ExportSceneReadiness();
        volatile String waitingKey = "gui.director.video_export.progress.wait_render";
        volatile int missingChunks;
        /** DIR-067-05: Render-thread readiness snapshots safe to read on worker timeout. */
        volatile boolean lastPointLightPending;
        volatile boolean lastSeasonPending;
        volatile int lastPendingSections = -1;
        ExportCameraChunkStreamer.ChunkCoord lastObservedCameraChunk;
        org.joml.Matrix4f projection;
        boolean sceneEvaluated, sceneWaiting;
        long waitStartNanos;
        float[] depth;
        final java.util.concurrent.atomic.AtomicReference<NativeImage> channelColor = new java.util.concurrent.atomic.AtomicReference<>();
        void releaseChannels() { var image=channelColor.getAndSet(null); if(image!=null)image.close(); }



        CaptureRequest(float timeSeconds, VideoExportSettings settings) {
            this.timeSeconds = timeSeconds;
            this.settings = settings;
            future.whenComplete((value,failure) -> { if(failure!=null)releaseChannels(); });
        }
    }

    private final FrameCaptureQueue<CaptureRequest> queue = new FrameCaptureQueue<>();

    private final OffscreenVideoRenderer offscreen = new OffscreenVideoRenderer();
    private CaptureRequest activeWorldRequest;
    private final ExportPlayerCamera playerCamera = new ExportPlayerCamera();
    private long lastExportParticleTick = Long.MIN_VALUE;
    private float lastExportEffectTime = Float.NaN;
    private volatile boolean steppingExportParticles = false;

    /** True only while {@link #stepExportParticles} is deterministically ticking {@code ParticleManager}. */
    public boolean isSteppingExportParticles() {
        return steppingExportParticles;
    }

    public boolean isRenderingExportFrame() {
        return activeWorldRequest != null;
    }

    /** Resets deterministic particle stepping state at export session start/end. */
    public void resetExportParticleState() {
        lastExportParticleTick = Long.MIN_VALUE;
        lastExportEffectTime = Float.NaN;
        steppingExportParticles = false;
        com.director.client.camera.IrisDepthOfFieldCompat.resetExportFallbackNotice();
        com.director.timeline.playback.weather.WeatherParticleController.getInstance().clear();
        if (com.director.core.DirectorServices.isInitialized()) {
            com.director.timeline.playback.block.TimelineClipBlockController.getInstance().resetExportEffectCursors();
        }
    }
    public void restorePlayerCamera(com.director.timeline.playback.camera.CameraSample sample) { playerCamera.restore(sample); }
    public com.director.timeline.playback.camera.CameraSample savedPlayerCamera() { return playerCamera.sample(); }

    /** Pin the actual native player view after Camera.update, including third-person offsets. */
    public com.director.timeline.playback.camera.CameraSample freezePlayerCamera(
            net.minecraft.util.math.Vec3d position, float yaw, float pitch, float fov) {
        if (activeWorldRequest == null || activeWorldRequest.settings.cameraMode != VideoExportSettings.CAMERA_PLAYER)
            return null;
        return playerCamera.capture(position, yaw, pitch, fov);
    }

    public Float frozenPlayerFov() {
        return activeWorldRequest != null && activeWorldRequest.settings.cameraMode == VideoExportSettings.CAMERA_PLAYER
                && playerCamera.sample() != null ? playerCamera.sample().fov() : null;
    }

    private VideoRenderPipeline() {
    }

    /** Wraps the complete world pass so render state is restored even when the vanilla pass throws. */
    public void renderWorld(RenderTickCounter ticks, Runnable worldRender) {
        CaptureRequest request = queue.peek();
        if (request == null || request.future.isDone()) {
            worldRender.run();
            return;
        }
        if (activeWorldRequest != null) throw new IllegalStateException("不支持嵌套的导出世界渲染");
        activeWorldRequest = request;
        CompletableFuture<Void> pass = new CompletableFuture<>();
        request.renderPass = pass;
        boolean[] world = {false, false}; // entered, completed
        Runnable render = () -> {
            world[0] = true;
            worldRender.run();
            world[1] = true;
        };
        try {
            if (request.settings.usesOffscreenRendering())
                offscreen.render(request.settings.renderWidth(), request.settings.renderHeight(),
                        request.settings.width / (float) request.settings.height, ticks, render);
            else render.run();
            pass.complete(null);
        } catch (RuntimeException failure) {
            pass.completeExceptionally(failure);
            request.future.completeExceptionally(new IllegalStateException("导出世界渲染失败：" + failure.getMessage(), failure));
            queue.remove(request);
            LOGGER.error("[VideoExport] 世界渲染失败，已恢复窗口渲染目标", failure);
            // Do not hide vanilla world-render failures: its internal matrix/profiler stacks may be incomplete.
            if (world[0] && !world[1]) throw failure;
            if (!world[0]) worldRender.run();
        } catch (Error failure) {
            pass.completeExceptionally(failure);
            request.future.completeExceptionally(failure);
            queue.remove(request);
            throw failure;
        } finally {
            activeWorldRequest = null;
        }
    }

    public void releaseRenderTargets() {
        playerCamera.clear();
        com.director.client.camera.IrisDepthOfFieldCompat.resetExportFallbackNotice();
        try {
            com.director.client.camera.CameraDepthOfField.close();
        } finally {
            offscreen.close();
        }
    }

    /**
     * 请求渲染并抓取某个时间点的一帧。
     *
     * <p>
     * 调用线程：后台导出线程。
     * </p>
     * <p>
     * 机制：世界渲染 HEAD 设置时间线/相机，TAIL 抓取同一帧，future 转移图像所有权。
     * </p>
     */
    public NativeImage renderFrame(float timeSeconds, VideoExportSettings settings)
            throws ExecutionException, InterruptedException {
        return renderFrame(timeSeconds, settings, message -> {});
    }

    public NativeImage renderFrame(float timeSeconds, VideoExportSettings settings, Consumer<String> onWaiting)
            throws ExecutionException, InterruptedException {
        try (RenderedExportFrame frame = renderChannels(timeSeconds,settings,onWaiting)) { return frame.takeColor(); }
    }

    public RenderedExportFrame renderChannels(float timeSeconds, VideoExportSettings settings, Consumer<String> onWaiting)
            throws ExecutionException, InterruptedException {
        Objects.requireNonNull(settings, "settings");

        CaptureRequest req = new CaptureRequest(timeSeconds, settings);
        queue.add(req);

        boolean delivered = false;
        int timeout = settings.waitForScene ? settings.sceneTimeoutSeconds : 10;
        try {
            try (CapturedVideoFrame frame = ExportCaptureWait.await(req.future, TimeUnit.SECONDS.toNanos(timeout),
                    VideoExportManager.getInstance()::checkCanceled,
                    () -> onWaiting.accept(com.director.i18n.DirectorI18n.translate(req.waitingKey, req.missingChunks)))) {
                delivered = true;
                VideoExportManager.getInstance().checkCanceled();
                return frame.takeFrame();
            }
        } catch (TimeoutException te) {
            // DIR-067-05: Worker thread reads only thread-safe volatile snapshots and never masks TimeoutException.
            try {
                LOGGER.warn("[VideoExport] Capture timeout after {}s @ t={}s: waitingKey={} missingChunks={} "
                                + "pendingSections={} pointLightPending={} seasonPending={} chunkStream=[{}] season=[{}]",
                        timeout, timeSeconds, req.waitingKey, req.missingChunks, req.lastPendingSections,
                        req.lastPointLightPending, req.lastSeasonPending,
                        ExportCameraChunkStreamer.getInstance().safeTimeoutDiagnostics(),
                        com.director.season.SeasonWorldEffects.safeTimeoutDiagnostics());
            } catch (Throwable ignored) {
                // Diagnostic failure must never hide the original capture timeout.
            }
            throw new ExecutionException(new IllegalStateException(com.director.i18n.DirectorI18n.translate(
                    "gui.director.video_export.error.capture_timeout", timeout,
                    com.director.i18n.DirectorI18n.translate(req.waitingKey, req.missingChunks)), te));
        } finally {
            queue.remove(req);
            if (!delivered) {
                // Covers completion racing with timeout, interruption or cancellation.
                req.future.thenAccept(CapturedVideoFrame::close);
                req.future.completeExceptionally(new java.util.concurrent.CancellationException());
            }
        }
    }

    /**
     * 旧实现的兼容入口：保留为 no-op（避免外部仍调用导致逻辑重复）。
     */
    public void processPendingCaptures() {
        // intentionally empty
    }

    /**
     * Hook：在 GameRenderer.renderWorld(HEAD) 调用。
     * 这里做“驱动时间线 + 应用摄像机”，让当帧世界渲染即为导出帧内容。
     */
    public void onRenderWorldHead(RenderTickCounter tickCounter) {
        CaptureRequest head = queue.beginPreparation();
        if (head == null || head != activeWorldRequest || head.future.isDone()) {
            return;
        }
        try {
            head.sceneEvaluated=false; head.projection=null;
            // One EXPORT scope for camera + world; both use TimelineModel effectiveTime (DIR-030-01/02).
            prepareExportFrame(head.timeSeconds, head.settings);
            queue.markPrepared(head);
        } catch (Exception e) {
            head.future.completeExceptionally(e);
        }
    }

    /**
     * Bind playhead → sample camera → sample world under EXPORT.
     * {@code requestedTime} may be clamped; camera and world both receive the effective clock.
     */
    void prepareExportFrame(float requestedTime, VideoExportSettings settings) {
        boolean sequence = settings != null && settings.format != VideoExportSettings.FORMAT_PNG_STILL;
        TimelineSamplingContext ctx = sequence ? TimelineSamplingContext.EXPORT_SEQUENCE : TimelineSamplingContext.EXPORT;
        try (var ignored = TimelineSamplingContext.open(ctx)) {
            float effectiveTime = TimelinePlaybackSampler.bindPlayheadOrThrow(requestedTime);
            com.director.core.animation.effect.BlockParticleBudget.setExportFrame(effectiveTime, false);
            if (sequence) {
                stepExportParticles(effectiveTime);
            }
            applyCamera(effectiveTime, settings);
            TimelinePlaybackSampler.driveWorldAtBoundPlayhead();
            if (sequence) {
                com.director.timeline.playback.weather.WeatherParticleController.getInstance().tick();
                flushExportParticles();
            }
        }
    }

    private void stepExportParticles(float effectiveTime) {
        if (!Float.isFinite(effectiveTime)) return;
        if (!Float.isNaN(lastExportEffectTime) && effectiveTime <= lastExportEffectTime + 1e-5f) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        long simTick = (long) Math.floor((double) effectiveTime * 20.0d);
        if (lastExportParticleTick != Long.MIN_VALUE && simTick > lastExportParticleTick
                && client != null && client.world != null && client.particleManager != null) {
            int deltaTicks = (int) Math.min(20L, simTick - lastExportParticleTick);
            steppingExportParticles = true;
            try {
                for (int i = 0; i < deltaTicks; i++) {
                    client.particleManager.tick();
                    com.director.core.animation.WholeContainerImpactRingPlayer.tickForExport(client);
                }
            } finally {
                steppingExportParticles = false;
            }
        }
        lastExportParticleTick = simTick;
        lastExportEffectTime = effectiveTime;
    }

    /** Promotes particles emitted during {@code driveWorldAtBoundPlayhead()} into the render map on this frame. */
    private void flushExportParticles() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client != null && client.particleManager instanceof ExportParticleControl control) {
            control.director$flushNewParticles();
        }
    }

    /**
     * Hook：在 GameRenderer.renderWorld(TAIL) 调用（此时 HUD 尚未绘制）。
     * 截取主 framebuffer 的世界画面，按相机画幅裁切缩放后输出。
     */
    public void onRenderWorldTail() {
        CaptureRequest head = queue.takePrepared();
        if (head == null) {
            return;
        }
        if (head.future.isDone()) {
            queue.remove(head);
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.world == null) {
            head.future.completeExceptionally(new IllegalStateException(com.director.i18n.DirectorI18n.translate(
                    "gui.director.video_export.world_unavailable")));
            queue.remove(head);
            return;
        }

        boolean waiting = false;
        try {
            waiting = advanced(head.settings) ? (!head.sceneEvaluated || head.sceneWaiting) : awaitScene(head, client);
            if (waiting || head.future.isDone()) return;
            captureMainFramebuffer(head);
        } catch (Exception e) {
            head.future.completeExceptionally(e);
        } finally {
            if (!waiting) queue.remove(head);
        }
    }

    private static boolean advanced(VideoExportSettings settings) { return settings.exportDepth || settings.transparentBackground; }
    /** True for the in-flight export world pass (hands must stay suppressed for this framebuffer). */
    public boolean isExportWorldPass() { return activeWorldRequest != null; }
    public boolean transparentPass() { return activeWorldRequest != null && activeWorldRequest.settings.transparentBackground; }
    public boolean auxiliaryPass() { return activeWorldRequest != null && advanced(activeWorldRequest.settings); }
    public void recordProjection(org.joml.Matrix4f projection) {
        if(activeWorldRequest!=null)activeWorldRequest.projection=new org.joml.Matrix4f(projection);
    }
    /** Called before DOF and before vanilla clears depth for hand/overlay rendering. */
    public void onGeometryRendered() {
        CaptureRequest req=activeWorldRequest;
        if(req==null || !advanced(req.settings) || req.future.isDone())return;
        try {
            var client=MinecraftClient.getInstance();
            req.sceneWaiting=awaitScene(req,client); req.sceneEvaluated=true;
            if(req.sceneWaiting)return;
            Framebuffer target=client.getFramebuffer();
            var profile=framing(req);
            if(req.settings.exportDepth) {
                if(req.projection==null)throw new IllegalStateException("深度导出的投影钩子未生效");
                req.depth=ExportGpuReadback.depth(target,req.projection,req.settings.width,req.settings.height,
                        profile==null?0:profile.getAspectRatio(),profile==null?CameraViewportProfile.PreviewScalePolicy.FIT:profile.getPreviewScalePolicy());
            }
            NativeImage image=ExportGpuReadback.color(target,req.settings.transparentBackground);
            req.channelColor.set(image);
            if(req.future.isDone())req.releaseChannels();
        } catch(Exception failure) { req.future.completeExceptionally(failure); queue.remove(req); }
    }
    private static CameraViewportProfile framing(CaptureRequest req) {
        if(req.settings.cameraMode!=VideoExportSettings.CAMERA_TRACK)return null;
        TimelineModel model=com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
        return requireCameraTrack(model,req.settings).getCameraViewportProfile();
    }

    /**
     * R4.5.1 export readiness barrier. Season settle advances one budgeted ice/snow batch per
     * call via {@link com.director.season.SeasonWorldEffects#awaitTerrain()}; capture stays
     * blocked until ice/snow pending work, dirty columns, actor↔ice sync, lights, chunks and
     * terrain meshes are stable for two consecutive passes ({@link ExportSceneReadiness}).
     */
    /**
     * DIR-067-02: Never interpret a missing client, world, renderer or camera as "scene ready".
     * Throws {@link IllegalStateException} so the capture request fails cleanly and triggers restore.
     */
    static void requireValidExportWorld(MinecraftClient client) {
        if (client == null || client.world == null || client.gameRenderer == null
                || client.gameRenderer.getCamera() == null || client.worldRenderer == null) {
            throw new IllegalStateException(com.director.i18n.DirectorI18n.translate(
                    "gui.director.video_export.world_unavailable"));
        }
    }

    private boolean awaitScene(CaptureRequest head, MinecraftClient client) {
        requireValidExportWorld(client);
        final net.minecraft.client.world.ClientWorld world = client.world;
        // Light changes (including switching off) are baked into terrain meshes.
        // Wait at the requested time until visible rebuilds/uploads settle.
        if (head.waitStartNanos == 0L) {
            head.waitStartNanos = System.nanoTime();
        }
        boolean pointLightPending = com.director.lighting.PointLightRuntime.awaitTerrain();
        // DIR-043-01/02: may throw when export actor refresh fails after ice membership changes.
        boolean seasonPending = com.director.season.SeasonWorldEffects.awaitTerrain();
        // DIR-062-08: Always gate export capture on active container section generation readiness
        // across normal, transparent, depth, and advanced export passes.
        int pendingSections = com.director.core.animation.WholeContainerRenderSections.getInstance()
                .pendingCount(world);
        head.lastPointLightPending = pointLightPending;
        head.lastSeasonPending = seasonPending;
        head.lastPendingSections = pendingSections;
        boolean terrainPending = pointLightPending || seasonPending || pendingSections > 0;
        ExportCameraChunkStreamer chunkStreamer = ExportCameraChunkStreamer.getInstance();
        Vec3d cameraPos = client.gameRenderer.getCamera().getPos();
        Vec3d position = head.settings.cameraMode == VideoExportSettings.CAMERA_PLAYER
                ? cameraPos
                : resolveChunkStreamingAnchor(
                        TimelineCameraController.getInstance().resolveExportTrackAt(head.timeSeconds),
                        head.timeSeconds,
                        cameraPos);
        ExportCameraChunkStreamer.ChunkCoord currentCamChunk = null;
        if (position != null && Double.isFinite(position.x) && Double.isFinite(position.z)) {
            currentCamChunk = new ExportCameraChunkStreamer.ChunkCoord(
                    net.minecraft.util.math.MathHelper.floor(position.x) >> 4,
                    net.minecraft.util.math.MathHelper.floor(position.z) >> 4);
            if (!currentCamChunk.equals(head.lastObservedCameraChunk)) {
                head.lastObservedCameraChunk = currentCamChunk;
                head.readiness.reset();
            }
        }
        // DIR-070-F01: Gate on full streaming convergence (REQUESTED/QUEUED/FAILED/stale-chunk).
        boolean chunkStreamPending = isCameraChunkStreamPending(chunkStreamer, currentCamChunk);
        // DIR-069-06: Bound readiness check radius by min(clientViewDistance, serverViewDistance)
        // when streaming so export never waits for chunks outside the server's delivery cylinder.
        int effectiveViewDistance = chunkStreamer.effectiveCheckViewDistance(client.options.getClampedViewDistance());
        int radius = ExportSceneReadiness.radius(effectiveViewDistance);

        if (head.settings.waitForScene) {
            boolean resourcesPending;
            try { resourcesPending = com.director.actor.model.texture.DirectorRuntimeResourcePack.awaitingReload(); }
            catch (IllegalStateException failure) {
                throw new IllegalStateException(com.director.i18n.DirectorI18n.translate(
                        "gui.director.video_export.error.resource_reload"), failure);
            }
            terrainPending |= resourcesPending || chunkStreamPending;
            int missing = position != null
                    ? ExportSceneReadiness.missingChunks(position.x, position.z, radius,
                            (x, z) -> world.getChunkManager().isChunkLoaded(x, z))
                    : 0;
            head.missingChunks = missing;
            head.waitingKey = (missing > 0 || chunkStreamPending) ? "gui.director.video_export.progress.wait_chunks"
                    : resourcesPending ? "gui.director.video_export.progress.wait_resources"
                    : terrainPending ? "gui.director.video_export.progress.wait_terrain"
                    : "gui.director.video_export.progress.wait_stable";
            boolean waiting = !head.readiness.ready(missing, terrainPending);
            if (!waiting && head.waitStartNanos > 0L) {
                com.director.core.animation.WholeContainerRenderSections.getInstance()
                        .recordExportSceneWaitMs((System.nanoTime() - head.waitStartNanos) / 1_000_000.0);
            }
            return waiting;
        } else {
            if (chunkStreamer.isActive()) {
                // DIR-069-05 / DIR-070-F01: Require both streamer convergence and ExportSceneReadiness
                // two-pass stability plus zero pending terrain/sections when streaming is active.
                int missing = position != null
                        ? ExportSceneReadiness.missingChunks(position.x, position.z, radius,
                                (x, z) -> world.getChunkManager().isChunkLoaded(x, z))
                        : 0;
                head.missingChunks = missing;
                head.waitingKey = (missing > 0 || chunkStreamPending) ? "gui.director.video_export.progress.wait_chunks"
                        : terrainPending ? "gui.director.video_export.progress.wait_terrain"
                        : "gui.director.video_export.progress.wait_stable";
                boolean waiting = !evaluateStreamingReadiness(
                        head.readiness, chunkStreamer, currentCamChunk, missing, terrainPending);
                if (!waiting && head.waitStartNanos > 0L) {
                    com.director.core.animation.WholeContainerRenderSections.getInstance()
                            .recordExportSceneWaitMs((System.nanoTime() - head.waitStartNanos) / 1_000_000.0);
                }
                return waiting;
            }
            if (terrainPending) {
                head.waitingKey = "gui.director.video_export.progress.wait_terrain";
                return true;
            }
        }
        if (head.waitStartNanos > 0L) {
            com.director.core.animation.WholeContainerRenderSections.getInstance()
                    .recordExportSceneWaitMs((System.nanoTime() - head.waitStartNanos) / 1_000_000.0);
        }
        return false;
    }

    /** Production readiness seam for DIR-070-F01: true when active chunk streaming is not yet converged. */
    static boolean isCameraChunkStreamPending(
            ExportCameraChunkStreamer streamer,
            ExportCameraChunkStreamer.ChunkCoord cameraChunk) {
        return streamer != null && streamer.isAwaitingCameraChunk(cameraChunk);
    }

    /** Production streaming readiness gate shared by awaitScene() and DIR-070-F01 regression tests. */
    static boolean evaluateStreamingReadiness(
            ExportSceneReadiness readiness,
            ExportCameraChunkStreamer streamer,
            ExportCameraChunkStreamer.ChunkCoord cameraChunk,
            int missingChunks,
            boolean terrainPending) {
        boolean streamingPending = terrainPending || isCameraChunkStreamPending(streamer, cameraChunk);
        return readiness.ready(missingChunks, streamingPending);
    }

    /**
     * Lightweight per-frame identity check only (DIR-033-01). Full relative-entry content preflight
     * runs once per export task via {@link #runCameraEntryPreflight}.
     */
    static TimelineTrack requireCameraTrack(TimelineModel model, VideoExportSettings settings) {
        if (model == null) throw new IllegalStateException("Timeline is unavailable");
        var tracks = getCameraTracks(model);
        int index = settings.cameraTrackIndex;
        if (index < 0 || index >= tracks.size())
            throw new IllegalStateException("Selected timeline camera track is unavailable");
        var track = tracks.get(index);
        if (settings.cameraTrackName != null && !settings.cameraTrackName.isBlank()
                && !settings.cameraTrackName.equals(track.getName()))
            throw new IllegalStateException("Selected timeline camera track changed");
        return track;
    }

    /**
     * Once-per-task camera content preflight (DIR-033-01/02/03). No-op for player-camera exports.
     * Must run before audio encode / frame capture; must not be called from {@link #prepareExportFrame}.
     */
    static void runCameraEntryPreflight(TimelineModel model, VideoExportSettings settings,
                                        float timelineDuration) {
        ExportCameraEntryPreflight.requireOrThrow(model, settings, timelineDuration);
    }

    private void applyCamera(float timeSeconds, VideoExportSettings settings) {
        if (settings.cameraMode == VideoExportSettings.CAMERA_PLAYER) {
            TimelineCameraController.getInstance().preparePlayerCameraForExport();
            return;
        }

        TimelineModel model = com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
        TimelineTrack track = requireCameraTrack(model, settings);

        TimelineCameraController cameraController = TimelineCameraController.getInstance();
        cameraController.init(model); // 确保已绑定（重复调用安全）
        cameraController.setActiveCameraTrack(track);
        // 导出模式必须“严格确定”：不能把采样写到 player 实体上让渲染用 tickDelta 插值，否则会出现逐帧抖动。
        // 这里让 CameraRuntime 进入 TIMELINE owner，由 CameraMixin 在 Camera.update(TAIL)
        // 直接覆盖相机位置/旋转/FOV。
        cameraController.applySampleForExport(timeSeconds);
        // Singleplayer: stream distant chunks around the moving timeline camera (or observed targetCenter
        // for OrthoPathClip with large pullback) without moving the player.
        var runtime = com.director.timeline.playback.camera.CameraRuntime.getInstance();
        if (runtime.isTimelineOwner() && runtime.getCurrentSample() != null) {
            Vec3d chunkAnchor = resolveChunkStreamingAnchor(
                    cameraController.resolveExportTrackAt(timeSeconds),
                    timeSeconds,
                    runtime.getCurrentSample().position());
            ExportCameraChunkStreamer.getInstance().updateForCamera(chunkAnchor);
        }
    }

    /**
     * Phase 2.12-D.1 (D.1.2) &amp; Phase 2.12-E.1: 解析导出区块流式加载与就绪检查的中心坐标。
     * 对于 {@link com.director.timeline.model.camera.path.OrthoPathClip}，正交相机可能沿视线退距数百格，
     * 区块加载中心应锚定在实际拍摄目标中心 {@code targetCenter}，避免目标建筑落在已加载半径之外。
     *
     * <p>Phase 2.12-E.1 补齐与 {@link ExportCameraCoverage} 完全一致的空白区间保持语义：
     * <ul>
     *   <li>片段内部：直接采样活跃 {@code OrthoPathClip} 的 {@code targetCenter}</li>
     *   <li>中段空白 / 末段之后：若前驱保持片段为 {@code OrthoPathClip}，锚定在其末帧保持时刻的 {@code targetCenter}</li>
     *   <li>首段之前：若首个启用片段为 {@code OrthoPathClip}，锚定在其起始时刻的 {@code targetCenter}</li>
     *   <li>轨道为空 / 静音 / 活跃或保持片段为非正交相机：回退到 {@code fallbackCameraPos}</li>
     * </ul>
     */
    static Vec3d resolveChunkStreamingAnchor(TimelineTrack track, float timeSeconds, Vec3d fallbackCameraPos) {
        if (track == null || track.isMuted() || !Float.isFinite(timeSeconds) || timeSeconds < 0f) {
            return fallbackCameraPos;
        }
        var activeClip = track.findActivePathClip(timeSeconds);
        if (activeClip != null) {
            return sampleOrthoTargetOrFallback(activeClip, timeSeconds, fallbackCameraPos);
        }
        var predecessor = ExportCameraCoverage.latestClipEndingOnOrBefore(track, timeSeconds);
        if (predecessor != null) {
            float holdAt = ExportCameraCoverage.holdInstantForClipEnd(predecessor);
            if (Float.isFinite(holdAt)) {
                return sampleOrthoTargetOrFallback(predecessor, holdAt, fallbackCameraPos);
            }
            return fallbackCameraPos;
        }
        var first = ExportCameraCoverage.earliestEnabledClip(track);
        if (first != null && timeSeconds < first.getStartTime()) {
            return sampleOrthoTargetOrFallback(first, first.getStartTime(), fallbackCameraPos);
        }
        return fallbackCameraPos;
    }

    private static Vec3d sampleOrthoTargetOrFallback(
            com.director.timeline.model.camera.path.CameraPathClip clip,
            float sampleTime,
            Vec3d fallbackCameraPos) {
        if (clip instanceof com.director.timeline.model.camera.path.OrthoPathClip orthoClip) {
            Vec3d target = orthoClip.sampleState(sampleTime).targetCenter();
            if (target != null && Double.isFinite(target.x) && Double.isFinite(target.z)) {
                return target;
            }
        }
        return fallbackCameraPos;
    }

    private static List<TimelineTrack> getCameraTracks(TimelineModel model) {
        List<TimelineTrack> result = new ArrayList<>();
        for (TimelineTrack t : model.getTracks()) {
            if (t != null && t.getType() == TrackType.CAMERA) {
                result.add(t);
            }
        }
        return result;
    }

    private static void captureMainFramebuffer(CaptureRequest req) {
        RenderSystem.assertOnRenderThread();

        MinecraftClient client = MinecraftClient.getInstance();
        Framebuffer main = client.getFramebuffer();
        Consumer<NativeImage> consumer = getNativeImageConsumer(req, main);
        if(advanced(req.settings)) {
            NativeImage image=req.channelColor.getAndSet(null);
            if(image==null)throw new IllegalStateException("没有捕获到对应的导出通道");
            consumer.accept(image);
        } else ScreenshotRecorder.takeScreenshot(main, consumer);
    }

    private static @NotNull Consumer<NativeImage> getNativeImageConsumer(CaptureRequest req, Framebuffer main) {
        if (main == null) {
            throw new IllegalStateException("client.getFramebuffer() == null");
        }

        int targetW = Math.max(1, req.settings.width);
        int targetH = Math.max(1, req.settings.height);

        CameraViewportProfile profile = null;
        if (req.settings.cameraMode == VideoExportSettings.CAMERA_TRACK) {
            TimelineModel model = com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
            if (model != null) {
                List<TimelineTrack> cameraTracks = getCameraTracks(model);
                if (!cameraTracks.isEmpty()) {
                    TimelineTrack track = requireCameraTrack(model, req.settings);
                    if (track != null) {
                        profile = track.getCameraViewportProfile();
                    }
                }
            }
        }
        // Freeze mutable editor framing before the asynchronous screenshot callback runs.
        final float cameraAspect = profile == null ? 0 : profile.getAspectRatio();
        final CameraViewportProfile.PreviewScalePolicy scalePolicy = profile == null
                ? CameraViewportProfile.PreviewScalePolicy.FIT : profile.getPreviewScalePolicy();

        CompletableFuture<Void> renderPass = req.renderPass;
        return (NativeImage img) -> {
            CapturedVideoFrame captured = new CapturedVideoFrame(img, targetW, targetH, cameraAspect, scalePolicy,
                    req.settings.usesOffscreenRendering() ? targetW / (float) targetH : 0);
            captured.setDepth(req.depth);
            captured.setTransparent(req.settings.transparentBackground);
            RenderPassHandoff.completeAfter(req.future, renderPass, captured, CapturedVideoFrame::close);
        };
    }

}
