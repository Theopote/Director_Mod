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
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;

/**
 * 统一的世界对象快速定位服务（Phase UX.1 — World Object Focus）。
 *
 * <p>核心约束：
 * <ul>
 *   <li>仅移动用户编辑观察视角，严禁修改拍摄摄像机轨道、关键帧、路径、播放头或工程 dirty 状态。</li>
 *   <li>不产生撤销记录，不重建动画/音频/体素网格。</li>
 *   <li>播放中、视频导出中或正在预览拍摄镜头时拒绝执行并给出明确提示。</li>
 * </ul>
 */
public final class WorldFocusService {

    private static final Logger LOGGER = LoggerFactory.getLogger(WorldFocusService.class);
    private static final WorldFocusService INSTANCE = new WorldFocusService(new MinecraftFocusEnvironment());

    private final FocusEnvironment environment;

    public WorldFocusService(FocusEnvironment environment) {
        this.environment = Objects.requireNonNull(environment, "environment");
    }

    public static WorldFocusService getInstance() {
        return INSTANCE;
    }

    public record FocusResult(
            boolean success,
            String message,
            WorldFocusTarget target,
            WorldFocusCameraFraming.CameraPose appliedPose
    ) {
        public static FocusResult ok(WorldFocusTarget target, WorldFocusCameraFraming.CameraPose pose) {
            return new FocusResult(true, "已定位到「" + target.displayName() + "」", target, pose);
        }

        public static FocusResult fail(String reason) {
            return new FocusResult(false, reason, null, null);
        }
    }

    /**
     * 环境抽象，便于纯单元测试在不启动 Minecraft 客户端的情况下验证完整定位流程与安全守卫。
     */
    public interface FocusEnvironment {
        boolean isExporting();
        boolean isDirectorActive();
        boolean isShootingCameraPreviewActive();
        boolean isWorldAvailable();
        RegistryKey<World> currentDimension();
        float currentEditorYawDeg();
        double verticalFovDeg();
        double viewportAspectRatio();
        double maxFocusDistanceBlocks();
        boolean isTargetChunkLoaded(Vec3d targetCenter);
        boolean isCandidatePoseSafe(WorldFocusCameraFraming.CameraPose pose);
        boolean applyEditorCameraPose(WorldFocusCameraFraming.CameraPose pose, RegistryKey<World> expectedDimension);
        void showHighlight(WorldFocusTarget target);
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
     * 执行一次「在世界中定位」操作（保持播放头、拍摄摄像机、选中片段及工程状态完全不变）。
     */
    public FocusResult focusClip(TimelineModel model, TimelineClip clip, TimelineTrack track) {
        if (environment.isExporting()) {
            return failAndNotify("视频导出中，无法执行世界定位");
        }
        if (model == null || clip == null || track == null) {
            return failAndNotify("未选择有效的片段，无法定位");
        }
        if (model.isPlaying()) {
            return failAndNotify("时间线正在播放，请暂停后再定位");
        }
        if (environment.isShootingCameraPreviewActive()) {
            return failAndNotify("当前正在预览拍摄镜头，请切换回编辑视角后再定位");
        }
        if (!environment.isDirectorActive() || !environment.isWorldAvailable()) {
            return failAndNotify("当前世界不可用，无法执行定位");
        }

        WorldFocusTargetResolver.Resolution resolution =
                WorldFocusTargetResolver.resolve(model, clip, track, model.getCurrentTime());
        if (!resolution.isSuccess()) {
            return failAndNotify("无法定位：" + resolution.failureReason());
        }

        WorldFocusTarget target = resolution.target();
        RegistryKey<World> currentDim = environment.currentDimension();
        if (target.dimension() != null && currentDim != null && !target.dimension().equals(currentDim)) {
            return failAndNotify("目标「" + target.displayName() + "」位于其他维度，无法定位");
        }
        if (!environment.isTargetChunkLoaded(target.center())) {
            return failAndNotify("目标「" + target.displayName() + "」所在区块尚未加载，无法定位");
        }

        List<WorldFocusCameraFraming.CameraPose> candidates = WorldFocusCameraFraming.generateCandidates(
                target,
                environment.currentEditorYawDeg(),
                environment.verticalFovDeg(),
                environment.viewportAspectRatio(),
                environment.maxFocusDistanceBlocks()
        );
        if (candidates.isEmpty()) {
            return failAndNotify("无法为「" + target.displayName() + "」计算有效观察位置");
        }

        WorldFocusCameraFraming.CameraPose chosen = null;
        for (WorldFocusCameraFraming.CameraPose candidate : candidates) {
            if (candidate.isFinite() && environment.isCandidatePoseSafe(candidate)) {
                chosen = candidate;
                break;
            }
        }
        if (chosen == null) {
            return failAndNotify("目标「" + target.displayName() + "」周围被地形或建筑遮挡，未找到安全观察位置");
        }

        if (!environment.applyEditorCameraPose(chosen, currentDim)) {
            return failAndNotify("无法移动编辑视角（当前环境不支持本地视角定位）");
        }

        environment.showHighlight(target);
        FocusResult ok = FocusResult.ok(target, chosen);
        environment.notifyFeedback(ok.message());
        return ok;
    }

    public void onWorldChangedOrDeactivated() {
        WorldFocusHighlightOverlay.getInstance().clear();
    }

    private FocusResult failAndNotify(String reason) {
        LOGGER.info("[WorldFocus] {}", reason);
        environment.notifyFeedback(reason);
        return FocusResult.fail(reason);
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
            return CameraRenderOverride.get().isTimelineOwner();
        }

        @Override
        public boolean isWorldAvailable() {
            MinecraftClient client = MinecraftClient.getInstance();
            return client != null && client.world != null && client.player != null && client.player.isAlive();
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
            return client.world.getWorldBorder().contains(pos)
                    && client.world.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4);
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
            if (!client.world.getChunkManager().isChunkLoaded(feetBlock.getX() >> 4, feetBlock.getZ() >> 4)) {
                return false;
            }
            if (feetPos.y < client.world.getBottomY() || pose.eyePosition().y > client.world.getTopYInclusive() + 64) {
                return false;
            }
            Box movedBox = client.player.getBoundingBox().offset(feetPos.subtract(client.player.getEntityPos()));
            return client.world.isSpaceEmpty(client.player, movedBox);
        }

        @Override
        public boolean applyEditorCameraPose(WorldFocusCameraFraming.CameraPose pose, RegistryKey<World> expectedDimension) {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.player == null || client.world == null || pose == null || !pose.isFinite()) {
                return false;
            }
            var server = client.getServer();
            if (server == null) {
                return false;
            }
            var playerId = client.player.getUuid();
            var dimension = expectedDimension != null ? expectedDimension : client.world.getRegistryKey();
            double eyeHeight = client.player.getStandingEyeHeight();
            Vec3d feetPos = pose.eyePosition().subtract(0.0, eyeHeight, 0.0);
            float yaw = pose.yawDeg();
            float pitch = pose.pitchDeg();

            server.execute(() -> {
                var serverPlayer = server.getPlayerManager().getPlayer(playerId);
                var level = server.getWorld(dimension);
                if (level == null || serverPlayer == null || serverPlayer.getEntityWorld() != level
                        || !serverPlayer.isAlive() || !server.isHost(serverPlayer.getPlayerConfigEntry())
                        || serverPlayer.hasVehicle()) {
                    return;
                }
                BlockPos block = BlockPos.ofFloored(feetPos);
                if (!level.getWorldBorder().contains(block)
                        || !level.getChunkManager().isChunkLoaded(block.getX() >> 4, block.getZ() >> 4)) {
                    return;
                }
                Box movedBox = serverPlayer.getBoundingBox().offset(feetPos.subtract(serverPlayer.getEntityPos()));
                if (!level.isSpaceEmpty(serverPlayer, movedBox)) {
                    return;
                }
                if (serverPlayer.getAbilities().allowFlying && !serverPlayer.getAbilities().flying) {
                    serverPlayer.getAbilities().flying = true;
                    serverPlayer.sendAbilitiesUpdate();
                }
                serverPlayer.networkHandler.requestTeleport(feetPos.x, feetPos.y, feetPos.z, yaw, pitch);
            });
            return true;
        }

        @Override
        public void showHighlight(WorldFocusTarget target) {
            WorldFocusHighlightOverlay.getInstance().show(target);
        }

        @Override
        public void notifyFeedback(String message) {
            if (message != null && !message.isBlank()) {
                ContainerStatusFeedback.show(message);
            }
        }
    }
}
