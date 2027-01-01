package com.director.client.focus;

import com.director.client.DirectorClientController;
import com.director.client.camera.CameraRenderOverride;
import com.director.core.container.ContainerStatusFeedback;
import com.director.export.video.VideoExportManager;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import net.minecraft.client.MinecraftClient;
import net.minecraft.registry.RegistryKey;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 统一的世界对象快速定位服务（Phase UX.1 / UX.1-R1）。
 *
 * <p>核心约束：
 * <ul>
 *   <li>仅移动用户编辑观察视角，严禁修改拍摄摄像机轨道、关键帧、路径、播放头或工程 dirty 状态。</li>
 *   <li>异步定位结果严格区分 {@link FocusStatus#PENDING}、{@link FocusStatus#SUBMITTED}、
 *       {@link FocusStatus#FAILED}、{@link FocusStatus#CANCELLED}，绝不将任务入队提前报告为成功。</li>
 *   <li>通过 {@code requestId} 与 {@code sessionEpoch} 保证连续请求与状态切换时旧请求自动失效，
 *       且服务端线程不读取任何非线程安全的 UI 或 {@link TimelineModel}。</li>
 * </ul>
 */
public final class WorldFocusService {

    private static final Logger LOGGER = LoggerFactory.getLogger(WorldFocusService.class);
    private static final WorldFocusService INSTANCE = new WorldFocusService(new MinecraftFocusEnvironment());

    private final FocusEnvironment environment;
    private final AtomicLong requestSequence = new AtomicLong(0L);
    private final AtomicLong activeRequestId = new AtomicLong(0L);
    private final AtomicLong sessionEpoch = new AtomicLong(1L);

    public WorldFocusService(FocusEnvironment environment) {
        this.environment = Objects.requireNonNull(environment, "environment");
    }

    public static WorldFocusService getInstance() {
        return INSTANCE;
    }

    /**
     * 判断当前是否处于应禁止自由世界定位的拍摄预览态：
     * 仅在成片预览（Program Preview）或时间线正在播放/拖动且由时间线接管镜头时拦截；
     * 自由编辑模式停播后的静态暂停画面允许直接定位并自动释放控制权。
     */
    public static boolean isShootingCameraPreviewBlocked() {
        var camCtrl = com.director.timeline.playback.camera.TimelineCameraController.getInstance();
        if (camCtrl.isProgramPreviewMode()) {
            return true;
        }
        var model = camCtrl.getTimelineModel();
        boolean playingOrScrubbing = model != null && (model.isPlaying() || model.isScrubbing());
        return playingOrScrubbing && CameraRenderOverride.get().isTimelineOwner();
    }

    /**
     * 定位请求状态：明确区分「已提交服务端移动」与「排队中/失败/已取消」。
     */
    public enum FocusStatus {
        PENDING,
        SUBMITTED,
        FAILED,
        CANCELLED
    }

    public record TeleportOutcome(FocusStatus status, String failureReason) {
        public static TeleportOutcome submitted() {
            return new TeleportOutcome(FocusStatus.SUBMITTED, null);
        }

        public static TeleportOutcome failed(String reason) {
            return new TeleportOutcome(FocusStatus.FAILED, reason);
        }

        public static TeleportOutcome cancelled() {
            return new TeleportOutcome(FocusStatus.CANCELLED, null);
        }
    }

    public record FocusResult(
            long requestId,
            FocusStatus status,
            String message,
            WorldFocusTarget target,
            WorldFocusCameraFraming.CameraPose appliedPose,
            boolean possiblyOccluded
    ) {
        public boolean isAccepted() {
            return status == FocusStatus.PENDING || status == FocusStatus.SUBMITTED;
        }

        public boolean success() {
            return status == FocusStatus.SUBMITTED;
        }

        public static FocusResult pending(long requestId, WorldFocusTarget target,
                                          WorldFocusCameraFraming.CameraPose pose, boolean possiblyOccluded) {
            return new FocusResult(requestId, FocusStatus.PENDING, "正在定位到「" + target.displayName() + "」",
                    target, pose, possiblyOccluded);
        }

        public static FocusResult submitted(long requestId, WorldFocusTarget target,
                                            WorldFocusCameraFraming.CameraPose pose, boolean possiblyOccluded) {
            String msg = possiblyOccluded
                    ? "已定位到「" + target.displayName() + "」（视角可能存在遮挡）"
                    : "已定位到「" + target.displayName() + "」";
            return new FocusResult(requestId, FocusStatus.SUBMITTED, msg, target, pose, possiblyOccluded);
        }

        public static FocusResult fail(String reason) {
            return new FocusResult(0L, FocusStatus.FAILED, reason, null, null, false);
        }

        public static FocusResult cancelled(long requestId) {
            return new FocusResult(requestId, FocusStatus.CANCELLED, "定位请求已取消", null, null, false);
        }
    }

    /**
     * 环境抽象，支持无 Minecraft 客户端的异步单元测试（含延迟提交、服务端拒绝、遮挡与飞行权限模拟）。
     */
    public interface FocusEnvironment {
        boolean isExporting();
        boolean isDirectorActive();
        boolean isShootingCameraPreviewActive();
        default void releaseStaticCameraPreview() {}
        boolean isWorldAvailable();
        boolean isPlayerInVehicle();
        boolean canPlayerSafelyHover();
        RegistryKey<World> currentDimension();
        float currentEditorYawDeg();
        double verticalFovDeg();
        double viewportAspectRatio();
        double maxFocusDistanceBlocks();
        boolean isTargetChunkLoaded(Vec3d targetCenter);
        boolean isCandidatePoseSafe(WorldFocusCameraFraming.CameraPose pose);
        /** 轻量级目标可见性评分 [0.0, 1.0]，仅用于对安全候选位置排序。 */
        double measureTargetVisibility(WorldFocusCameraFraming.CameraPose pose, WorldFocusTarget target);
        /** 异步提交编辑视角移动；绝不阻塞客户端线程，完成后在客户端线程调用 onCompleteOnClient。 */
        void submitEditorCameraPose(
                long requestId,
                long expectedEpoch,
                WorldFocusCameraFraming.CameraPose pose,
                RegistryKey<World> expectedDimension,
                BooleanSupplier stillValidCheck,
                Consumer<TeleportOutcome> onCompleteOnClient);
        void showHighlight(WorldFocusTarget target, long sessionEpoch);
        void clearHighlight();
        void notifyFeedback(String message);
    }

    /**
     * 轻量检查当前片段在菜单中是否可点击（不触发昂贵空间计算）。
     */
    public boolean canShowEnabledInMenu(TimelineModel model, TimelineClip clip, TimelineTrack track) {
        if (model == null || clip == null || track == null) {
            return false;
        }
        if (!WorldFocusTargetResolver.supportsClip(clip, track)) {
            return false;
        }
        if (environment.isExporting() || model.isPlaying()) {
            return false;
        }
        if (track.getType() == com.director.timeline.model.TrackType.CONTAINER
                && !(clip instanceof com.director.core.voxel.VoxelClip)
                && !(clip instanceof com.director.lighting.LightTimelineClip)
                && !(clip instanceof com.director.timeline.model.entity.EntityTimelineClip)
                && clip.getBoundContainerId() == null) {
            return false;
        }
        return true;
    }

    /**
     * 线程安全的请求有效性校验（可由集成服务端线程安全调用，不读取 UI 或 TimelineModel）。
     */
    public boolean isRequestStillValid(long requestId, long expectedEpoch) {
        return requestId > 0L
                && activeRequestId.get() == requestId
                && sessionEpoch.get() == expectedEpoch
                && !environment.isExporting()
                && !environment.isShootingCameraPreviewActive()
                && environment.isDirectorActive();
    }

    public long currentSessionEpoch() {
        return sessionEpoch.get();
    }

    public long activeRequestId() {
        return activeRequestId.get();
    }

    /**
     * 发起一次异步「在世界中定位」请求：
     * <ul>
     *   <li>预检失败立即返回 {@link FocusStatus#FAILED}；</li>
     *   <li>提交服务端后先返回 {@link FocusStatus#PENDING}（或同步测试环境下立即完成返回最终状态）；</li>
     *   <li>仅在服务端实际接受并提交移动后，才在客户端回调中显示目标高亮与成功提示。</li>
     * </ul>
     */
    public FocusResult focusClip(TimelineModel model, TimelineClip clip, TimelineTrack track) {
        return focusClip(model, clip, track, null);
    }

    public FocusResult focusClip(TimelineModel model, TimelineClip clip, TimelineTrack track,
                                 Consumer<FocusResult> completionListener) {
        if (environment.isExporting()) {
            return failAndNotify("视频导出中，无法执行世界定位", completionListener);
        }
        if (model == null || clip == null || track == null) {
            return failAndNotify("未选择有效的片段，无法定位", completionListener);
        }
        if (model.isPlaying()) {
            return failAndNotify("时间线正在播放，请暂停后再定位", completionListener);
        }
        if (environment.isShootingCameraPreviewActive()) {
            return failAndNotify("当前正在预览拍摄镜头，请切换回编辑视角后再定位", completionListener);
        }
        if (!environment.isDirectorActive() || !environment.isWorldAvailable()) {
            return failAndNotify("当前世界不可用，无法执行定位", completionListener);
        }
        if (environment.isPlayerInVehicle()) {
            return failAndNotify("正在乘坐载具，无法执行世界定位", completionListener);
        }

        WorldFocusTargetResolver.Resolution resolution =
                WorldFocusTargetResolver.resolve(model, clip, track, model.getCurrentTime());
        if (!resolution.isSuccess()) {
            return failAndNotify("无法定位：" + resolution.failureReason(), completionListener);
        }

        return focusResolvedTarget(model, resolution.target(), completionListener);
    }

    /**
     * 在世界中定位容器对象（按包围盒 45° 自动取景并临时高亮，不修改拍摄摄像机与工程状态）。
     */
    public FocusResult focusContainer(TimelineModel model, com.director.core.container.Container container) {
        if (environment.isExporting()) {
            return failAndNotify("视频导出中，无法执行世界定位", null);
        }
        if (container == null) {
            return failAndNotify("未选择有效的容器，无法定位", null);
        }
        if (model != null && model.isPlaying()) {
            return failAndNotify("时间线正在播放，请暂停后再定位", null);
        }
        if (environment.isShootingCameraPreviewActive()) {
            return failAndNotify("当前正在预览拍摄镜头，请切换回编辑视角后再定位", null);
        }
        if (!environment.isDirectorActive() || !environment.isWorldAvailable()) {
            return failAndNotify("当前世界不可用，无法执行定位", null);
        }
        if (environment.isPlayerInVehicle()) {
            return failAndNotify("正在乘坐载具，无法执行世界定位", null);
        }
        float sampleTime = model != null ? model.getCurrentTime() : 0f;
        WorldFocusTargetResolver.Resolution resolution =
                WorldFocusTargetResolver.resolveContainer(container, sampleTime);
        if (!resolution.isSuccess()) {
            return failAndNotify("无法定位：" + resolution.failureReason(), null);
        }
        return focusResolvedTarget(model, resolution.target(), null);
    }

    /**
     * 在世界中定位路径库条目（按全部有效航点包围盒 45° 自动取景并临时高亮，不修改拍摄摄像机与工程状态）。
     */
    public FocusResult focusPath(TimelineModel model, com.director.actor.path.ActorPathDefinition path) {
        return focusPath(model, path, null);
    }

    /**
     * 在世界中定位灯光对象（45° 自动取景，不修改拍摄摄像机与工程状态）。
     */
    public FocusResult focusLight(TimelineModel model, com.director.lighting.PointLight light) {
        if (environment.isExporting()) {
            return failAndNotify("视频导出中，无法执行世界定位", null);
        }
        if (light == null) {
            return failAndNotify("未选择有效的灯光，无法定位", null);
        }
        if (model != null && model.isPlaying()) {
            return failAndNotify("时间线正在播放，请暂停后再定位", null);
        }
        if (environment.isShootingCameraPreviewActive()) {
            return failAndNotify("当前正在预览拍摄镜头，请切换回编辑视角后再定位", null);
        }
        if (!environment.isDirectorActive() || !environment.isWorldAvailable()) {
            return failAndNotify("当前世界不可用，无法执行定位", null);
        }
        if (environment.isPlayerInVehicle()) {
            return failAndNotify("正在乘坐载具，无法执行世界定位", null);
        }
        var verts = com.director.lighting.LightGeometry.vertices(light);
        double minX = light.x(), minY = light.y(), minZ = light.z();
        double maxX = light.x(), maxY = light.y(), maxZ = light.z();
        for (var v : verts) {
            minX = Math.min(minX, v.x()); minY = Math.min(minY, v.y()); minZ = Math.min(minZ, v.z());
            maxX = Math.max(maxX, v.x()); maxY = Math.max(maxY, v.y()); maxZ = Math.max(maxZ, v.z());
        }
        double pad = 0.75;
        Box bounds = new Box(minX - pad, minY - pad, minZ - pad, maxX + pad, maxY + pad, maxZ + pad);
        WorldFocusTarget target = new WorldFocusTarget(
                WorldFocusTarget.ObjectType.ACTOR,
                light.id(),
                light.name(),
                environment.currentDimension(),
                bounds.getCenter(),
                bounds,
                null,
                0f);
        return focusResolvedTarget(model, target, null);
    }

    public FocusResult focusPath(TimelineModel model,
                                 com.director.actor.path.ActorPathDefinition path,
                                 Consumer<FocusResult> completionListener) {
        if (environment.isExporting()) {
            return failAndNotify("视频导出中，无法执行世界定位", completionListener);
        }
        if (path == null) {
            return failAndNotify("未选择有效的路径，无法定位", completionListener);
        }
        if (model != null && model.isPlaying()) {
            return failAndNotify("时间线正在播放，请暂停后再定位", completionListener);
        }
        if (environment.isShootingCameraPreviewActive()) {
            return failAndNotify("当前正在预览拍摄镜头，请切换回编辑视角后再定位", completionListener);
        }
        if (!environment.isDirectorActive() || !environment.isWorldAvailable()) {
            return failAndNotify("当前世界不可用，无法执行定位", completionListener);
        }
        if (environment.isPlayerInVehicle()) {
            return failAndNotify("正在乘坐载具，无法执行世界定位", completionListener);
        }

        WorldFocusTarget target = resolvePathTarget(path, environment.currentDimension());
        if (target == null) {
            return failAndNotify("路径「" + path.getName() + "」缺少有效航点，无法定位", completionListener);
        }
        return focusResolvedTarget(model, target, completionListener);
    }

    /** 从路径定义解析只读世界定位目标（计算全航点 AABB 并给予最小 0.5 格高度余量）。 */
    public static WorldFocusTarget resolvePathTarget(com.director.actor.path.ActorPathDefinition path,
                                                     RegistryKey<World> dimension) {
        if (path == null) {
            return null;
        }
        List<org.joml.Vector3f> waypoints = path.getWaypoints();
        if (waypoints == null || waypoints.isEmpty()) {
            return null;
        }
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        int validCount = 0;
        for (org.joml.Vector3f p : waypoints) {
            if (p == null || !p.isFinite()) continue;
            validCount++;
            if (p.x < minX) minX = p.x;
            if (p.y < minY) minY = p.y;
            if (p.z < minZ) minZ = p.z;
            if (p.x > maxX) maxX = p.x;
            if (p.y > maxY) maxY = p.y;
            if (p.z > maxZ) maxZ = p.z;
        }
        if (validCount == 0) {
            return null;
        }
        double padX = (maxX - minX) < 1.0 ? 0.5 : 0.25;
        double padY = (maxY - minY) < 1.0 ? 0.5 : 0.25;
        double padZ = (maxZ - minZ) < 1.0 ? 0.5 : 0.25;
        Box bounds = new Box(minX - padX, minY - padY, minZ - padZ, maxX + padX, maxY + padY, maxZ + padZ);
        return new WorldFocusTarget(
                WorldFocusTarget.ObjectType.ACTOR,
                path.getId(),
                path.getName(),
                dimension,
                bounds.getCenter(),
                bounds,
                null,
                0f
        );
    }

    private FocusResult focusResolvedTarget(TimelineModel model,
                                            WorldFocusTarget target,
                                            Consumer<FocusResult> completionListener) {
        RegistryKey<World> currentDim = environment.currentDimension();
        if (target.dimension() != null && currentDim != null && !target.dimension().equals(currentDim)) {
            return failAndNotify("目标「" + target.displayName() + "」位于其他维度，无法定位", completionListener);
        }
        if (!environment.isTargetChunkLoaded(target.center())) {
            return failAndNotify("目标「" + target.displayName() + "」所在区块尚未加载，无法定位", completionListener);
        }

        List<WorldFocusCameraFraming.CameraPose> candidates = WorldFocusCameraFraming.generateCandidates(
                target,
                environment.currentEditorYawDeg(),
                environment.verticalFovDeg(),
                environment.viewportAspectRatio(),
                environment.maxFocusDistanceBlocks()
        );
        if (candidates.isEmpty()) {
            return failAndNotify("无法为「" + target.displayName() + "」计算有效观察位置", completionListener);
        }

        // 在安全候选位置中结合轻量级可见性评分排序（保持默认 yaw+45° 优先）
        WorldFocusCameraFraming.CameraPose bestSafe = null;
        double bestVisibility = -1.0;
        for (WorldFocusCameraFraming.CameraPose candidate : candidates) {
            if (!candidate.isFinite() || !environment.isCandidatePoseSafe(candidate)) {
                continue;
            }
            double visibility = environment.measureTargetVisibility(candidate, target);
            if (bestSafe == null || visibility > bestVisibility + 1e-4) {
                bestSafe = candidate;
                bestVisibility = visibility;
                if (bestVisibility >= 0.999) {
                    break;
                }
            }
        }
        if (bestSafe == null) {
            String reason = environment.canPlayerSafelyHover()
                    ? "目标「" + target.displayName() + "」周围被地形或建筑遮挡，未找到安全观察位置"
                    : "当前模式不支持安全悬停，未找到可安全站立的观察位置";
            return failAndNotify(reason, completionListener);
        }

        boolean possiblyOccluded = bestVisibility <= 0.0;
        long requestId = requestSequence.incrementAndGet();
        long expectedEpoch = sessionEpoch.get();
        activeRequestId.set(requestId);

        final WorldFocusCameraFraming.CameraPose chosenPose = bestSafe;
        final FocusResult[] immediateResult = new FocusResult[1];

        // 自由编辑停止状态下的静态暂停画面：主动定位世界对象时自动释放时间线控制权给玩家
        environment.releaseStaticCameraPreview();

        environment.submitEditorCameraPose(
                requestId,
                expectedEpoch,
                chosenPose,
                currentDim,
                () -> isRequestStillValid(requestId, expectedEpoch),
                outcome -> {
                    FocusResult finalResult = handleAsyncCompletion(
                            requestId, expectedEpoch, model, target, chosenPose, possiblyOccluded, outcome);
                    immediateResult[0] = finalResult;
                    if (completionListener != null) {
                        completionListener.accept(finalResult);
                    }
                }
        );

        return immediateResult[0] != null
                ? immediateResult[0]
                : FocusResult.pending(requestId, target, chosenPose, possiblyOccluded);
    }

    private FocusResult handleAsyncCompletion(long requestId,
                                              long expectedEpoch,
                                              TimelineModel model,
                                              WorldFocusTarget target,
                                              WorldFocusCameraFraming.CameraPose chosenPose,
                                              boolean possiblyOccluded,
                                              TeleportOutcome outcome) {
        if (outcome == null || outcome.status() == FocusStatus.CANCELLED
                || !isRequestStillValid(requestId, expectedEpoch)
                || (model != null && model.isPlaying())) {
            return FocusResult.cancelled(requestId);
        }
        if (outcome.status() == FocusStatus.SUBMITTED) {
            environment.showHighlight(target, expectedEpoch);
            FocusResult ok = FocusResult.submitted(requestId, target, chosenPose, possiblyOccluded);
            environment.notifyFeedback(ok.message());
            return ok;
        }
        String reason = outcome.failureReason() != null && !outcome.failureReason().isBlank()
                ? outcome.failureReason()
                : "无法移动编辑视角（服务端拒绝本次定位请求）";
        LOGGER.info("[WorldFocus] {}", reason);
        environment.notifyFeedback(reason);
        return FocusResult.fail(reason);
    }

    // ==================== Lifecycle Invalidation Hooks ====================

    /** 播放开始时使所有待执行定位请求失效（不清除正常高亮也可按需失效）。 */
    public void onPlaybackStarted() {
        invalidatePendingRequestsOnly();
    }

    /** 视频导出开始时立即失效待执行定位请求并清除高亮。 */
    public void onExportStarted() {
        invalidateSessionAndClearHighlight();
    }

    /** 切换至拍摄摄像机预览时使待执行定位请求失效。 */
    public void onShootingCameraActivated() {
        invalidatePendingRequestsOnly();
    }

    /** 同一维度切换或重载工程时失效待执行请求并立即清理旧工程高亮。 */
    public void onProjectSwitched() {
        invalidateSessionAndClearHighlight();
    }

    /** 退出 Director、切换世界或客户端断连时失效全部请求并清理高亮。 */
    public void onWorldChangedOrDeactivated() {
        invalidateSessionAndClearHighlight();
    }

    private void invalidatePendingRequestsOnly() {
        sessionEpoch.incrementAndGet();
        activeRequestId.set(0L);
    }

    private void invalidateSessionAndClearHighlight() {
        sessionEpoch.incrementAndGet();
        activeRequestId.set(0L);
        environment.clearHighlight();
    }

    private FocusResult failAndNotify(String reason, Consumer<FocusResult> completionListener) {
        LOGGER.info("[WorldFocus] {}", reason);
        environment.notifyFeedback(reason);
        FocusResult failed = FocusResult.fail(reason);
        if (completionListener != null) {
            completionListener.accept(failed);
        }
        return failed;
    }

    // ==================== Default Minecraft Client Environment ====================

    private static final class MinecraftFocusEnvironment implements FocusEnvironment {

        @Override
        public boolean isExporting() {
            return VideoExportManager.getInstance().isExporting();
        }

        @Override
        public boolean isDirectorActive() {
            return DirectorClientController.getInstance().isDirectorModeActive();
        }

        @Override
        public boolean isShootingCameraPreviewActive() {
            return isShootingCameraPreviewBlocked();
        }

        @Override
        public void releaseStaticCameraPreview() {
            if (CameraRenderOverride.get().isTimelineOwner()) {
                com.director.timeline.playback.camera.TimelineCameraController.getInstance().releaseCameraToPlayer();
            }
        }

        @Override
        public boolean isWorldAvailable() {
            MinecraftClient client = MinecraftClient.getInstance();
            return client != null && client.world != null && client.player != null && client.player.isAlive();
        }

        @Override
        public boolean isPlayerInVehicle() {
            MinecraftClient client = MinecraftClient.getInstance();
            return client != null && client.player != null && client.player.hasVehicle();
        }

        @Override
        public boolean canPlayerSafelyHover() {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.player == null) {
                return false;
            }
            return client.player.getAbilities().allowFlying
                    || client.player.isCreative()
                    || client.player.isSpectator();
        }

        @Override
        public RegistryKey<World> currentDimension() {
            MinecraftClient client = MinecraftClient.getInstance();
            return (client != null && client.world != null) ? client.world.getRegistryKey() : null;
        }

        @Override
        public float currentEditorYawDeg() {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.player != null) {
                return client.player.getYaw();
            }
            return 0f;
        }

        @Override
        public double verticalFovDeg() {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.options != null) {
                return client.options.getFov().getValue();
            }
            return 70.0;
        }

        @Override
        public double viewportAspectRatio() {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.getWindow() != null) {
                int w = client.getWindow().getFramebufferWidth();
                int h = client.getWindow().getFramebufferHeight();
                if (w > 0 && h > 0) {
                    return (double) w / (double) h;
                }
            }
            return 16.0 / 9.0;
        }

        @Override
        public double maxFocusDistanceBlocks() {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.options != null) {
                int viewChunks = client.options.getViewDistance().getValue();
                return Math.max(WorldFocusCameraFraming.MIN_ALLOWED_MAX_DISTANCE, viewChunks * 16.0 * 0.75);
            }
            return WorldFocusCameraFraming.DEFAULT_MAX_DISTANCE;
        }

        @Override
        public boolean isTargetChunkLoaded(Vec3d targetCenter) {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.world == null || !WorldFocusTarget.isFiniteVec(targetCenter)) {
                return false;
            }
            BlockPos pos = BlockPos.ofFloored(targetCenter);
            if (!client.world.getWorldBorder().contains(pos)) {
                return false;
            }
            if (client.world.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                return true;
            }
            // 单人模式且玩家可安全悬空（创造/旁观/飞行）时允许跨未加载区块远距离定位，传送后由集成服务端加载目标区块
            return client.getServer() != null && canPlayerSafelyHover();
        }

        @Override
        public boolean isCandidatePoseSafe(WorldFocusCameraFraming.CameraPose pose) {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.world == null || client.player == null || pose == null || !pose.isFinite()) {
                return false;
            }
            double eyeHeight = client.player.getStandingEyeHeight();
            Vec3d feetPos = pose.eyePosition().subtract(0.0, eyeHeight, 0.0);
            BlockPos feetBlock = BlockPos.ofFloored(feetPos);
            if (!client.world.getWorldBorder().contains(feetBlock)) {
                return false;
            }
            if (feetPos.y < client.world.getBottomY() || pose.eyePosition().y > client.world.getTopYInclusive() + 64) {
                return false;
            }
            if (!client.world.getChunkManager().isChunkLoaded(feetBlock.getX() >> 4, feetBlock.getZ() >> 4)) {
                return client.getServer() != null && canPlayerSafelyHover();
            }
            Box movedBox = client.player.getBoundingBox().offset(feetPos.subtract(client.player.getEntityPos()));
            if (!client.world.isSpaceEmpty(client.player, movedBox)) {
                return false;
            }
            // UX1-R05: 无飞行权限时不得传送至悬空位置，必须脚下有支撑方块
            if (!canPlayerSafelyHover()) {
                Box belowFeet = movedBox.offset(0.0, -1.25, 0.0);
                if (client.world.isSpaceEmpty(client.player, belowFeet)) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public double measureTargetVisibility(WorldFocusCameraFraming.CameraPose pose, WorldFocusTarget target) {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.world == null || client.player == null || pose == null || target == null) {
                return 0.0;
            }
            List<Vec3d> samplePoints = WorldFocusCameraFraming.sampleVisibilityPoints(target);
            if (samplePoints.isEmpty()) {
                return 0.0;
            }
            int visible = 0;
            Vec3d eye = pose.eyePosition();
            for (Vec3d pt : samplePoints) {
                var hit = client.world.raycast(new RaycastContext(
                        eye, pt, RaycastContext.ShapeType.VISUAL, RaycastContext.FluidHandling.NONE, client.player));
                if (hit.getType() == HitResult.Type.MISS
                        || WorldFocusCameraFraming.isHitOnTargetSurface(hit.getPos(), target)) {
                    visible++;
                }
            }
            return (double) visible / (double) samplePoints.size();
        }

        @Override
        public void submitEditorCameraPose(long requestId,
                                           long expectedEpoch,
                                           WorldFocusCameraFraming.CameraPose pose,
                                           RegistryKey<World> expectedDimension,
                                           BooleanSupplier stillValidCheck,
                                           Consumer<TeleportOutcome> onCompleteOnClient) {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.player == null || client.world == null || pose == null || !pose.isFinite()) {
                onCompleteOnClient.accept(TeleportOutcome.failed("当前世界或玩家不可用，无法执行定位"));
                return;
            }
            var server = client.getServer();
            if (server == null) {
                onCompleteOnClient.accept(TeleportOutcome.failed("当前多人服务器环境不支持直接移动编辑视角"));
                return;
            }
            var playerId = client.player.getUuid();
            var dimension = expectedDimension != null ? expectedDimension : client.world.getRegistryKey();
            double eyeHeight = client.player.getStandingEyeHeight();
            Vec3d feetPos = pose.eyePosition().subtract(0.0, eyeHeight, 0.0);
            float yaw = pose.yawDeg();
            float pitch = pose.pitchDeg();

            server.execute(() -> {
                TeleportOutcome outcome;
                if (!stillValidCheck.getAsBoolean()) {
                    outcome = TeleportOutcome.cancelled();
                } else {
                    var serverPlayer = server.getPlayerManager().getPlayer(playerId);
                    var level = server.getWorld(dimension);
                    if (level == null || serverPlayer == null || serverPlayer.getEntityWorld() != level
                            || !serverPlayer.isAlive()) {
                        outcome = TeleportOutcome.failed("玩家已离线、死亡或切换维度，定位已中止");
                    } else if (!server.isHost(serverPlayer.getPlayerConfigEntry())) {
                        outcome = TeleportOutcome.failed("仅宿主机玩家支持本地编辑视角定位");
                    } else if (serverPlayer.hasVehicle()) {
                        outcome = TeleportOutcome.failed("正在乘坐载具，无法执行世界定位");
                    } else {
                        BlockPos block = BlockPos.ofFloored(feetPos);
                        Box movedBox = serverPlayer.getBoundingBox().offset(feetPos.subtract(serverPlayer.getEntityPos()));
                        boolean canHover = serverPlayer.getAbilities().allowFlying
                                || serverPlayer.isCreative() || serverPlayer.isSpectator();
                        if (!level.getWorldBorder().contains(block)
                                || !level.getChunkManager().isChunkLoaded(block.getX() >> 4, block.getZ() >> 4)) {
                            outcome = TeleportOutcome.failed("目标观察位置所在区块未加载或超出世界边界");
                        } else if (!level.isSpaceEmpty(serverPlayer, movedBox)) {
                            outcome = TeleportOutcome.failed("服务端检测到目标观察位置被方块阻挡");
                        } else if (!canHover && level.isSpaceEmpty(serverPlayer, movedBox.offset(0.0, -1.25, 0.0))) {
                            outcome = TeleportOutcome.failed("当前模式不支持安全悬停，无法定位到空中观察位置");
                        } else if (!stillValidCheck.getAsBoolean()) {
                            outcome = TeleportOutcome.cancelled();
                        } else {
                            // 仅在玩家本身具备飞行权限时自动开启飞行，绝不修改游戏模式或授予飞行权限
                            if (serverPlayer.getAbilities().allowFlying && !serverPlayer.getAbilities().flying) {
                                serverPlayer.getAbilities().flying = true;
                                serverPlayer.sendAbilitiesUpdate();
                            }
                            serverPlayer.networkHandler.requestTeleport(feetPos.x, feetPos.y, feetPos.z, yaw, pitch);
                            outcome = TeleportOutcome.submitted();
                        }
                    }
                }
                final TeleportOutcome finalOutcome = outcome;
                client.execute(() -> onCompleteOnClient.accept(finalOutcome));
            });
        }

        @Override
        public void showHighlight(WorldFocusTarget target, long sessionEpoch) {
            WorldFocusHighlightOverlay.getInstance().show(target, sessionEpoch);
        }

        @Override
        public void clearHighlight() {
            WorldFocusHighlightOverlay.getInstance().clear();
        }

        @Override
        public void notifyFeedback(String message) {
            if (message != null && !message.isBlank()) {
                ContainerStatusFeedback.show(message);
            }
        }
    }
}
