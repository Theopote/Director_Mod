package com.director.core.animation;

import com.director.client.renderer.BlockColorRenderContext;
import com.director.core.animation.WholeContainerVoxelDebris.ShardPose;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.block.BlockRenderManager;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.registry.RegistryKey;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.RotationAxis;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * World-space renderer for deterministic 3D whole-container voxel debris chunks (Plan B).
 * <p>
 * Stateless per frame: {@link com.director.timeline.playback.block.TimelineClipBlockController}
 * replaces the active shard list on every update, so scrubbing, seeking, pausing, and offline video
 * export always render the exact analytical 3D pose with zero residual debris.
 */
public final class WholeContainerDebrisRenderer {

    public record RenderShard(ShardPose pose, BlockState state) {}

    private static final Map<RegistryKey<World>, List<RenderShard>> SHARDS_BY_WORLD = new ConcurrentHashMap<>();

    private WholeContainerDebrisRenderer() {}

    public static void clearWorld(RegistryKey<World> levelKey) {
        if (levelKey != null) {
            SHARDS_BY_WORLD.remove(levelKey);
        }
    }

    public static void clearAll() {
        SHARDS_BY_WORLD.clear();
    }

    public static void addShards(RegistryKey<World> levelKey, List<RenderShard> shards) {
        if (levelKey == null || shards == null || shards.isEmpty()) return;
        SHARDS_BY_WORLD.compute(levelKey, (k, existing) -> {
            List<RenderShard> list = existing != null ? existing : new ArrayList<>(shards.size());
            list.addAll(shards);
            return list;
        });
    }

    public static void render(ClientWorld world, MatrixStack matrices, VertexConsumerProvider consumers) {
        if (world == null || matrices == null || consumers == null) return;
        List<RenderShard> shards = SHARDS_BY_WORLD.get(world.getRegistryKey());
        if (shards == null || shards.isEmpty()) return;

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.gameRenderer == null || client.gameRenderer.getCamera() == null) return;
        BlockRenderManager blockRenderer = client.getBlockRenderManager();
        if (blockRenderer == null) return;

        Vec3d cameraPos = client.gameRenderer.getCamera().getPos();
        matrices.push();
        matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z);
        try {
            for (RenderShard shard : shards) {
                ShardPose p = shard.pose();
                BlockState state = shard.state();
                if (p == null || state == null || state.isAir() || p.scale() <= 0.01f) continue;

                matrices.push();
                matrices.translate(p.x(), p.y(), p.z());
                matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(p.rotY()));
                matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(p.rotX()));
                matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(p.rotZ()));
                matrices.scale(p.scale(), p.scale(), p.scale());
                matrices.translate(-0.5, -0.5, -0.5);

                BlockPos lightPos = BlockPos.ofFloored(p.x(), p.y(), p.z());
                int light = WorldRenderer.getLightmapCoordinates(world, lightPos);
                BlockColorRenderContext.push(world, p.sourcePos());
                try {
                    blockRenderer.renderBlockAsEntity(state, matrices, consumers, light, OverlayTexture.DEFAULT_UV);
                } finally {
                    BlockColorRenderContext.pop();
                }
                matrices.pop();
            }
        } finally {
            matrices.pop();
        }
    }
}
