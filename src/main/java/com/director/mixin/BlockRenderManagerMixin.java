package com.director.mixin;

import com.director.core.container.visibility.BlockVisualStateManager;
import com.director.mixin.accessor.ChunkRendererRegionAccessor;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.block.BlockRenderManager;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.BlockRenderView;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * 🔥 BlockRenderManagerMixin - 拦截世界方块渲染，隐藏被标记为 suppressWorldRendering 的方块
 * <p>
 * 适配 Minecraft 1.21.10:
 *  - 目标方法签名为 void renderBlock(..., List<BlockModelPart> parts)
 *  - 因此这里必须使用 CallbackInfo 而不是 CallbackInfoReturnable
 *  - 参数列表必须完全匹配目标方法（除了最后的 CallbackInfo）
 */
@Mixin(BlockRenderManager.class)
public class BlockRenderManagerMixin {

    /**
     * 拦截区块构建阶段的方块渲染调用。
     * <p>
     * 方法签名（1.21.10 Yarn）：
     * <p>
     *   void renderBlock(
     *       BlockState state,
     *       BlockPos pos,
     *       BlockRenderView world,
     *       MatrixStack matrices,
     *       VertexConsumer vertexConsumer,
     *       boolean cull,
     *       List<BlockModelPart> parts
     *   )
     */
    @Inject(
        method = "renderBlock(Lnet/minecraft/block/BlockState;" +
                 "Lnet/minecraft/util/math/BlockPos;" +
                 "Lnet/minecraft/world/BlockRenderView;" +
                 "Lnet/minecraft/client/util/math/MatrixStack;" +
                 "Lnet/minecraft/client/render/VertexConsumer;" +
                 "Z" +
                 "Ljava/util/List;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void director$onRenderBlock(
            BlockState state,
            BlockPos pos,
            BlockRenderView world,
            MatrixStack matrices,
            VertexConsumer vertexConsumer,
            boolean cull,
            List<?> parts,
            CallbackInfo ci
    ) {
        // The animation also uses world tessellation, but must render while its real blocks are suppressed.
        if (world instanceof com.director.core.animation.WholeContainerRenderView) return;
        if (!BlockVisualStateManager.hasAnyWorldSuppressedFast()) {
            return;
        }
        World taskWorld = resolveTaskWorld(world);
        if (taskWorld == null) {
            return;
        }
        // DIR-066-03: Query with the task's immutable World instance (ChunkRendererRegion#world)
        // so background ChunkBuilder threads cannot mismatch a newly loaded world during switch.
        if (BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(
                taskWorld, taskWorld.getRegistryKey(), pos)) {
            // 阻止该方块被烘焙进区块网格，由我们的覆盖层渲染接管
            ci.cancel();
        }
    }

    /**
     * DIR-041-04 / DIR-065-04: Suppress vanilla fluid mesh at active virtual-ice coordinates
     * (so SeasonOverlayRenderer draws native Blocks.ICE in the exact water cell with zero
     * Z-fighting) and at container-suppressed coordinates (parity with SodiumDefaultFluidRendererMixin).
     */
    @Inject(
        method = "renderFluid(Lnet/minecraft/util/math/BlockPos;" +
                 "Lnet/minecraft/world/BlockRenderView;" +
                 "Lnet/minecraft/client/render/VertexConsumer;" +
                 "Lnet/minecraft/block/BlockState;" +
                 "Lnet/minecraft/fluid/FluidState;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void director$onRenderFluid(
            BlockPos pos,
            BlockRenderView world,
            VertexConsumer vertexConsumer,
            BlockState blockState,
            net.minecraft.fluid.FluidState fluidState,
            CallbackInfo ci
    ) {
        if (world instanceof com.director.core.animation.WholeContainerRenderView) {
            return;
        }
        World taskWorld = resolveTaskWorld(world);
        if (taskWorld == null) {
            return;
        }
        if (com.director.season.WaterFreezeManager.get().isVirtualIceAt(taskWorld, pos)) {
            ci.cancel();
            return;
        }
        if (!BlockVisualStateManager.hasAnyWorldSuppressedFast()) {
            return;
        }
        if (BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(
                taskWorld, taskWorld.getRegistryKey(), pos)) {
            ci.cancel();
        }
    }

    /**
     * DIR-066-03: Resolve the immutable {@link World} owned by this meshing view.
     * Prefer {@link ChunkRendererRegionAccessor#director$getWorld()} on Vanilla ChunkBuilder
     * worker threads; fall back to {@code MinecraftClient.getInstance().world} only for custom
     * views that do not expose a {@link World}.
     */
    private static World resolveTaskWorld(BlockRenderView view) {
        if (view instanceof ChunkRendererRegionAccessor accessor) {
            return accessor.director$getWorld();
        }
        if (view instanceof World directWorld) {
            return directWorld;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        return client != null ? client.world : null;
    }
}
