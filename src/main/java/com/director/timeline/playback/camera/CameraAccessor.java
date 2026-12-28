package com.director.timeline.playback.camera;

import net.minecraft.client.MinecraftClient;

/**
 * CameraAccessor - 封装所有对 Minecraft 原生 Camera 的读写。
 *
 * <p>⭐ 单一摄像机系统：
 * <ul>
 *   <li>采样：从游戏摄像机读取当前状态（位置/旋转/FOV等）</li>
 *   <li>应用：将 CameraSample 同步到玩家实体（补偿眼高）</li>
 *   <li>实际渲染时通过 CameraMixin 和 GameRendererMixin 覆盖</li>
 * </ul>
 */
public final class CameraAccessor {

    private CameraAccessor() {}

    static float configuredFov() {
        var client = MinecraftClient.getInstance();
        if (client == null || client.options == null) return CameraSample.EMPTY.fov();
        return client.options.getFov().getValue();
    }

    /**
     * 将 CameraSample 同步到玩家实体（补偿眼高），用于显式移动玩家实体。
     */
    public static void applySampleToPlayerEntity(MinecraftClient client, CameraSample sample) {
        if (client == null || client.player == null || sample == null) {
            return;
        }
        double eye = client.player.getEyeY() - client.player.getY();
        // 只补偿竖直方向的眼高（MC 相机在头部中心，默认无横向偏移）
        double px = sample.position().x;
        double py = sample.position().y - eye;
        double pz = sample.position().z;
        client.player.refreshPositionAndAngles(px, py, pz, sample.yaw(), sample.pitch());
        client.player.setPos(px, py, pz);
        applyOrientationToPlayer(client, sample);
    }

    /** Applies the camera heading while keeping the player's actual position. */
    public static void applyOrientationToPlayer(MinecraftClient client, CameraSample sample) {
        if (client == null || client.player == null || sample == null) {
            return;
        }
        client.player.setYaw(sample.yaw());
        client.player.setPitch(sample.pitch());
        client.player.lastYaw = sample.yaw();
        client.player.lastPitch = sample.pitch();
        client.player.setHeadYaw(sample.yaw());
        client.player.lastHeadYaw = sample.yaw();
        client.player.setBodyYaw(sample.yaw());
        client.player.lastBodyYaw = sample.yaw();
    }

    /**
     * Seamlessly hands camera control back to the player at the stopped camera's exact
     * world position and orientation (when the player can fly, e.g., Creative/Spectator),
     * avoiding jarring snap-back to the player's previous standing spot.
     *
     * <p>In Survival mode without flight privileges, falls back safely to orientation-only
     * so the player is never teleported into mid-air.</p>
     */
    public static void handoffCameraToPlayer(MinecraftClient client, CameraSample sample) {
        if (client == null || client.player == null || sample == null || sample == CameraSample.EMPTY) {
            return;
        }
        if (sample.position() == null || !Double.isFinite(sample.position().lengthSquared())
                || !Float.isFinite(sample.yaw()) || !Float.isFinite(sample.pitch())) {
            return;
        }
        var player = client.player;
        boolean canFly = player.getAbilities().allowFlying || player.isCreative() || player.isSpectator();
        if (!canFly) {
            applyOrientationToPlayer(client, sample);
            return;
        }

        double eye = player.getEyeY() - player.getY();
        double px = sample.position().x;
        double py = sample.position().y - eye;
        double pz = sample.position().z;
        float yaw = sample.yaw();
        float pitch = sample.pitch();

        if (player.getAbilities().allowFlying && !player.getAbilities().flying) {
            player.getAbilities().flying = true;
        }
        player.setVelocity(net.minecraft.util.math.Vec3d.ZERO);
        applySampleToPlayerEntity(client, sample);

        // Keep integrated singleplayer server in sync so it never rubber-bands the player back.
        var server = client.getServer();
        var playerUuid = player.getUuid();
        if (server != null && playerUuid != null) {
            server.execute(() -> {
                var serverPlayer = server.getPlayerManager().getPlayer(playerUuid);
                if (serverPlayer == null || serverPlayer.isRemoved()) return;
                if (!(serverPlayer.getAbilities().allowFlying || serverPlayer.isCreative() || serverPlayer.isSpectator())) {
                    return;
                }
                var level = serverPlayer.getEntityWorld();
                var blockPos = net.minecraft.util.math.BlockPos.ofFloored(px, py, pz);
                if (!level.getWorldBorder().contains(blockPos)
                        || !level.getChunkManager().isChunkLoaded(blockPos.getX() >> 4, blockPos.getZ() >> 4)) {
                    return;
                }
                if (serverPlayer.getAbilities().allowFlying && !serverPlayer.getAbilities().flying) {
                    serverPlayer.getAbilities().flying = true;
                    serverPlayer.sendAbilitiesUpdate();
                }
                serverPlayer.networkHandler.requestTeleport(px, py, pz, yaw, pitch);
            });
        }
    }

    /**
     * ⭐ 从游戏摄像机直接采样当前状态（用于设置关键帧时立即获取玩家视角）
     * 
     * <p>用途：
     * <ul>
     *   <li>设置关键帧时，如果当前 owner 是 TIMELINE，切回 PLAYER 后需要立即获取玩家视角</li>
     *   <li>不等待 CameraMixin 在下一帧更新 CameraRuntime.currentSample</li>
     * </ul>
     * 
     * <p>⭐ 关键修复：从 Camera 对象读取，而不是从 player 读取
     * - Camera 的 yaw/pitch 是实际渲染时使用的值
     * - Player 的 yaw/pitch 可能和 Camera 有差异（特别是在第三人称视角时）
     * - 确保设置关键帧时捕获的朝向和播放时一致
     * 
     * @param client MinecraftClient 实例
     * @return 当前游戏摄像机的状态快照，如果无法获取则返回 null
     */
    public static CameraSample sampleFromGameCamera(MinecraftClient client) {
        if (client == null || client.player == null || client.gameRenderer == null) {
            return null;
        }

        // ⭐ 关键修复：从 Camera 对象读取，而不是从 player 读取
        // Camera 的 yaw/pitch 是实际渲染时使用的值，确保和播放时一致
        net.minecraft.client.render.Camera camera = client.gameRenderer.getCamera();
        if (camera == null) {
            return null;
        }

        // 从 Camera 对象获取位置和旋转（这是实际渲染时使用的值）
        net.minecraft.util.math.Vec3d pos = camera.getPos();
        float yaw = camera.getYaw();
        float pitch = camera.getPitch();

        // 从 GameRenderer 获取当前渲染 FOV（包含动态 FOV），保持时间线与实时画面一致
        float tickDelta = 0f;
        if (client.getRenderTickCounter() != null) {
            tickDelta = client.getRenderTickCounter().getTickProgress(false);
        }
        float baseFov;
        if (client.gameRenderer instanceof com.director.mixin.accessor.GameRendererAccessor accessor) {
            baseFov = accessor.director$invokeGetFov(camera, tickDelta, true);
        } else {
            baseFov = (float) client.options.getFov().getValue();
        }

        // 创建 CameraSample（使用默认值填充其他参数）
        return new CameraSample(
                pos,
                yaw,
                pitch,
                0.0f,      // roll 对玩家视角无意义
                baseFov,
                0.05f,     // near plane
                1024.0f,   // far plane
                false,      // depth of field disabled
                10.0f,     // focus distance
                2.8f       // aperture
        );
    }
}
