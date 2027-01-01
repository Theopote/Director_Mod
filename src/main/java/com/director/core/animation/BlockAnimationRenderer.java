package com.director.core.animation;

import com.director.core.container.visibility.BlockVisualStateManager;
import com.director.core.visual.BlockRenderMode;
import com.director.timeline.model.TimelineClip;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.*;
import net.minecraft.client.render.block.BlockRenderManager;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import com.mojang.blaze3d.opengl.GlStateManager;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.ArrayList;
import net.minecraft.world.BlockRenderView;
import net.minecraft.block.BlockRenderType;
import net.minecraft.client.render.model.BlockModelPart;

/**
 * BlockAnimationRenderer v3.1 - 重构版
 * <p>
 * 渲染职责：
 * 1. 基于 BlockAnimationContext / BlockAnimationEngine 得到 BlockAnimationSnapshot
 * 2. 从 BlockVisualStateManager 查询覆盖可见性状态（遮挡透明、轨道隐藏等）
 * 3. 合并动画透明度 × 可见性透明度
 * 4. 将 snapshot 的“局部变换矩阵”叠加到世界矩阵上
 * 5. 使用自定义 RenderLayer 渲染半透明/ghost 方块
 * 6. 触发粒子等 BlockEffect
 * <p>
 * 核心约定：
 * - BlockAnimationSnapshot.transform 只包含局部矩阵（围绕方块中心），不含世界平移
 * - 本 Renderer 负责 translate(pos) 再乘上 snapshot.transform
 *
 * @author Director Team
 * @version 3.1
 */
public class BlockAnimationRenderer {
    private static final Identifier BLOCK_ATLAS_TEXTURE =
            Identifier.ofVanilla("textures/atlas/blocks.png");

    private static final Logger LOGGER = LoggerFactory.getLogger(BlockAnimationRenderer.class);

    /** Render-pass partition so opaque virtual blocks render in AFTER_ENTITIES (G-Buffer, before weather/fog)
     *  while translucent/fading blocks render in END_MAIN (after translucent). */
    public enum RenderPassFilter {
        ALL,
        OPAQUE_ONLY,
        TRANSLUCENT_ONLY
    }

    /** Returns true when {@code entry} requires translucent blending or non-depth-writing pass (END_MAIN). */
    static boolean isTranslucentPassEntry(BlockVisualStateManager.RenderEntry entry) {
        if (entry == null || entry.overrideSnapshot() == null) {
            return false;
        }
        var visualState = entry.visualState() != null
                ? entry.visualState()
                : BlockVisualStateManager.BlockVisualState.normal();
        if (!visualState.shouldWriteDepth()) {
            return true;
        }
        float finalAlpha = entry.overrideSnapshot().getAlpha() * visualState.getAlphaMultiplier();
        if (finalAlpha < 0.999f) {
            return true;
        }
        BlockState state = entry.blockState();
        if (state != null) {
            BlockRenderLayer layer = RenderLayers.getBlockLayer(state);
            return layer == BlockRenderLayer.TRANSLUCENT || layer == BlockRenderLayer.TRIPWIRE;
        }
        return false;
    }


    /**
     * 批量渲染当前帧所有"需要覆盖层渲染"的条目（时间线主通路）
     * <p>
     * 🔥 修复：直接使用控制器传入的 snapshot，不再用世界时间重采样
     * - 时间线路径必须使用 TimelineClipBlockController 传入的 overrideSnapshot
     * - 避免用世界时间（world.getTime()）重采样导致动画跳到结束状态
     * - 确保使用时间线时间采样的正确动画状态
     */
    public static void renderEntries(
            @NotNull ClientWorld world,
            @NotNull MatrixStack matrices,
            @NotNull VertexConsumerProvider consumers,
            @NotNull Collection<BlockVisualStateManager.RenderEntry> entries) {
        renderEntries(world, matrices, consumers, entries, RenderPassFilter.ALL);
    }

    public static void renderEntries(
            @NotNull ClientWorld world,
            @NotNull MatrixStack matrices,
            @NotNull VertexConsumerProvider consumers,
            @NotNull Collection<BlockVisualStateManager.RenderEntry> entries,
            @NotNull RenderPassFilter filter) {
        if (entries.isEmpty()) {
            return;
        }

        // 性能敏感：时间线渲染每帧都会调用，禁止 info 刷屏。
        if (LOGGER.isTraceEnabled()) {
            LOGGER.trace("[BlockAnimationRenderer] renderEntries called with {} entries (filter={})",
                    entries.size(), filter);
        }

        var handoffSections = WholeContainerRenderSections.getInstance();
        Collection<BlockVisualStateManager.RenderEntry> activeEntries = filterActiveEntries(
                entries, filter, entry -> isCompletedHandoffBridge(world, entry, handoffSections)
                        || !isEntryChunkLoaded(world, entry));
        if (activeEntries.isEmpty()) {
            return;
        }

        Vec3d cameraPos = MinecraftClient.getInstance().gameRenderer != null
                && MinecraftClient.getInstance().gameRenderer.getCamera() != null
                        ? MinecraftClient.getInstance().gameRenderer.getCamera().getPos()
                        : Vec3d.ZERO;
        Map<TimelineClip, Map<BlockPos, BlockState>> assemblies = new IdentityHashMap<>();
        Map<TimelineClip, WholeContainerRenderView> views = new IdentityHashMap<>();
        Map<TimelineClip, Map<BlockPos, BlockState>> staticAssemblies = new IdentityHashMap<>();
        Map<TimelineClip, WholeContainerRenderView> staticViews = new IdentityHashMap<>();
        for (var entry : activeEntries) {
            if (entry != null && entry.pos() != null && entry.clip() != null
                    && entry.clip().getAnimationConfigForEditing() != null && entry.clip().getAnimationConfigForEditing().isWholeContainer()
                    && entry.overrideSnapshot() != null && entry.overrideSnapshot().getSharedWorldTransform() != null
                    && entry.blockState() != null)
                assemblies.computeIfAbsent(entry.clip(), key -> new HashMap<>()).put(entry.pos(), entry.blockState());
            else if (isStaticOpaqueEntry(entry))
                staticAssemblies.computeIfAbsent(entry.clip(), key -> new HashMap<>()).put(entry.pos(), entry.blockState());
        }
        for (var group : staticAssemblies.entrySet())
            staticViews.put(group.getKey(), new WholeContainerRenderView(world, group.getValue(),
                    group.getValue().keySet().iterator().next(), new org.joml.Matrix4f()));
        for (var entry : activeEntries) {
            if (entry == null || entry.pos() == null || entry.overrideSnapshot() == null
                    || !assemblies.containsKey(entry.clip()) || views.containsKey(entry.clip())) continue;
            var snapshot = entry.overrideSnapshot();
            var shared = snapshot.getSharedWorldTransform();
            if (shared != null) {
                // Every block queries neighbors/AO/light/color/BlockEntities through the same
                // assembly pivot transform; never promote an arbitrary first block's local matrix.
                views.put(entry.clip(), WholeContainerRenderView.forWorldTransform(
                        world, assemblies.get(entry.clip()), shared, true));
            }
            // Legacy whole-container snapshots without a shared matrix deliberately fall
            // through to the independent-block path below; no first-block transform is reused.
        }
        matrices.push();
        matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z);
        try {
            var shell = OcclusionSurfaceRenderer.prepare(world, activeEntries, IrisTerrainCompat.shaderPackInUse(),
                    StaticSectionMeshRenderer.activeFrustum(matrices));
            var cached = StaticSectionMeshRenderer.draw(world, matrices, activeEntries, staticAssemblies, staticViews,
                    shell.handled(), BlockAnimationRenderer::isStaticOpaqueEntry);
            for (BlockVisualStateManager.RenderEntry entry : activeEntries) {
                if (entry == null || entry.pos() == null || shell.handled().contains(entry.pos()) || cached.contains(entry.pos())) {
                    continue;
                }

                BlockPos pos = entry.pos();
                BlockState state = entry.blockState();
                BlockVisualStateManager.BlockVisualState visualState = entry.visualState() != null ? entry.visualState()
                        : BlockVisualStateManager.BlockVisualState.normal();

                BlockAnimationSnapshot snapshot = entry.overrideSnapshot();
                if (snapshot == null) {
                    continue;
                }

                if (!snapshot.isVisible()) {
                    continue;
                }

                if (visualState.isHidden()) {
                    continue;
                }

                var renderView = views.get(entry.clip());
                // Settled opaque blocks share neighbors and one identity transform. Independent
                // moving/transparent blocks retain the uncullable per-block path below.
                if (renderView == null && isStaticOpaqueEntry(entry)) renderView = staticViews.get(entry.clip());
                if (renderView == null && state != null) {
                    var transform = snapshot.getTransform();
                    // Each block has its own transform. Do not cull faces against other moving blocks.
                    renderView = new WholeContainerRenderView(world, Map.of(pos, state), pos,
                            transform != null ? transform.peek().getPositionMatrix() : new org.joml.Matrix4f(), false);
                }
                renderAnimatedBlockWithVisualState(
                        matrices,
                        consumers,
                        world,
                        pos,
                        snapshot,
                        visualState,
                        state, renderView);
            }
            shell.draw(matrices, consumers);
        } finally {
            matrices.pop();
        }
    }

    private static boolean isEntryChunkLoaded(ClientWorld world, BlockVisualStateManager.RenderEntry entry) {
        if (world == null || entry == null || entry.pos() == null) {
            return true;
        }
        var chunkManager = world.getChunkManager();
        if (chunkManager == null) {
            return true;
        }
        BlockPos pos = entry.pos();
        return chunkManager.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4);
    }

    /**
     * DIR-072-R01: Production entry filter shared by {@link #renderEntries} and regression tests.
     *
     * <p>Correctly distinguishes all-kept (returns {@code entries} with zero allocation),
     * all-skipped (returns {@link List#of()} with zero allocation), and partial-keep
     * (including prefix-kept + suffix-skipped {@code [KEEP, ..., SKIP, ...]}) while
     * evaluating each entry's predicate at most once and preserving input order.</p>
     */
    public static Collection<BlockVisualStateManager.RenderEntry> filterActiveEntries(
            Collection<BlockVisualStateManager.RenderEntry> entries,
            RenderPassFilter filter,
            java.util.function.Predicate<BlockVisualStateManager.RenderEntry> completedBridgeCheck) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        List<BlockVisualStateManager.RenderEntry> filtered = null;
        int keptCount = 0;
        int firstSkippedIdx = -1;
        int idx = 0;
        for (var entry : entries) {
            boolean skipForFilter = filter != RenderPassFilter.ALL
                    && ((filter == RenderPassFilter.OPAQUE_ONLY) == isTranslucentPassEntry(entry));
            boolean skip = skipForFilter || (completedBridgeCheck != null && completedBridgeCheck.test(entry));
            if (skip) {
                if (firstSkippedIdx < 0) {
                    firstSkippedIdx = idx;
                }
            } else {
                keptCount++;
                if (firstSkippedIdx >= 0) {
                    if (filtered == null) {
                        filtered = new ArrayList<>(entries.size());
                        // Every element before firstSkippedIdx was kept; copy directly without re-testing.
                        int copy = 0;
                        for (var prev : entries) {
                            if (copy++ >= firstSkippedIdx) break;
                            filtered.add(prev);
                        }
                    }
                    filtered.add(entry);
                }
            }
            idx++;
        }
        if (firstSkippedIdx < 0) {
            // All entries kept -> zero-allocation fast path
            return entries;
        }
        if (keptCount == 0) {
            // All entries skipped -> zero-allocation fast path
            return List.of();
        }
        if (filtered == null) {
            // Prefix kept + suffix skipped ([KEEP, ..., SKIP, ...]): copy the kept prefix [0, firstSkippedIdx)
            filtered = new ArrayList<>(keptCount);
            int copy = 0;
            for (var prev : entries) {
                if (copy++ >= firstSkippedIdx) break;
                filtered.add(prev);
            }
        }
        return filtered;
    }

    static boolean isCompletedHandoffBridge(
            ClientWorld world,
            BlockVisualStateManager.RenderEntry entry,
            WholeContainerRenderSections handoffSections) {
        if (world == null || handoffSections == null || !isStaticOpaqueEntry(entry)) {
            return false;
        }
        if (entry.visualState().shouldSuppressWorldRendering()) {
            return false;
        }
        if (handoffSections.isBlockSectionPending(world, entry.pos())) {
            return false;
        }
        return entry.blockState().equals(world.getBlockState(entry.pos()));
    }

    private static boolean isStaticOpaqueEntry(BlockVisualStateManager.RenderEntry entry) {
        return entry != null && entry.pos() != null && entry.blockState() != null
                && entry.overrideSnapshot() != null && entry.overrideSnapshot().isVisible()
                && entry.overrideSnapshot().getTransform() == null
                && entry.overrideSnapshot().getSharedWorldTransform() == null
                && entry.overrideSnapshot().getAlpha() >= 0.999f
                && entry.visualState() != null && !entry.visualState().isHidden()
                && entry.visualState().getAlphaMultiplier() >= 0.999f;
    }

    private static void renderAnimatedBlockWithVisualState(
            @NotNull MatrixStack matrices,
            @NotNull VertexConsumerProvider provider,
            @NotNull ClientWorld world,
            @NotNull BlockPos pos,
            @NotNull BlockAnimationSnapshot snapshot,
            @NotNull BlockVisualStateManager.BlockVisualState visualState,
            BlockState blockStateOverride, BlockRenderView assemblyView) {
        // 1. HIDDEN 模式：完全不渲染
        if (visualState.getMode() == BlockRenderMode.HIDDEN) {
            return;
        }
        // Note: active handoff bridge entries intentionally use normal() with suppressWorldRendering=false
        // so chunk rebuilds bake the real block while the bridge covers until upload; completed bridges
        // have already been filtered out by isCompletedHandoffBridge() above.

        // 2. 计算最终 alpha（动画 × 可见性）
        float animAlpha = snapshot.getAlpha();
        if (animAlpha <= 0.0f) {
            return; // 动画还没开始/完全透明
        }

        float finalAlpha = animAlpha * visualState.getAlphaMultiplier();
        if (finalAlpha <= 0.01f) {
            return; // 最终透明度太低，不渲染
        }

        // 3. 深度写入策略
        boolean depthWrite = visualState.shouldWriteDepth();

        BlockState state = blockStateOverride != null ? blockStateOverride : world.getBlockState(pos);
        if (state == null) {
            return;
        }

        // 4. 应用世界平移 + 动画矩阵并渲染
        matrices.push();
        applyBlockModelTransform(matrices, pos, snapshot, assemblyView);

        // 5.3 渲染方块（带 alpha 和深度控制）
        BlockPos lightPos=displayedLightPosition(pos,snapshot);
        renderBlockWithAlphaAndDepth(matrices, provider, world, pos, state, finalAlpha, depthWrite, assemblyView, lightPos);

        matrices.pop();
    }

    /**
     * Composes the block-model-to-camera-relative transform on {@code matrices} (which already holds
     * {@code T(-cameraPos)}):
     * <ul>
     *   <li>Whole-container path ({@code sharedWorldTransform != null}): {@code shared} maps world coordinates
     *       to animated world coordinates, while block models are in {@code [0, 1]} local space, so we apply
     *       {@code shared} first and then {@code T(pos)}: {@code M = T(-cameraPos) * shared * T(pos)}.</li>
     *   <li>Per-block path ({@code sharedWorldTransform == null}): {@code M = T(-cameraPos) * T(pos) * local}.</li>
     * </ul>
     */
    static void applyBlockModelTransform(MatrixStack matrices, BlockPos pos,
            BlockAnimationSnapshot snapshot, BlockRenderView assemblyView) {
        if (snapshot != null && snapshot.getSharedWorldTransform() != null) {
            applyAnimationTransformFromSnapshot(matrices, snapshot, assemblyView);
            matrices.translate(pos.getX(), pos.getY(), pos.getZ());
        } else {
            matrices.translate(pos.getX(), pos.getY(), pos.getZ());
            applyAnimationTransformFromSnapshot(matrices, snapshot, assemblyView);
        }
    }

    static BlockPos displayedLightPosition(BlockPos pos, BlockAnimationSnapshot snapshot) {
        if (snapshot.getSharedWorldTransform() != null) {
            var center = snapshot.getSharedWorldTransform().transformPosition(new org.joml.Vector3f(
                    pos.getX() + 0.5f, pos.getY() + 0.5f, pos.getZ() + 0.5f));
            return BlockPos.ofFloored(center.x, center.y, center.z);
        }
        if(snapshot.getTransform()==null) return pos;
        var center=snapshot.getTransform().peek().getPositionMatrix()
                .transformPosition(new org.joml.Vector3f(.5f,.5f,.5f));
        return BlockPos.ofFloored(pos.getX()+(double)center.x,
                pos.getY()+(double)center.y,pos.getZ()+(double)center.z);
    }

    /**
     * 将 snapshot 的局部矩阵乘到当前 MatrixStack 顶部。
     * <p>
     * 约定：
     * - snapshot.transform 只包含局部动画变换（中心平移 / 旋转 / 缩放 / 微移）
     * - 当前 MatrixStack 已经包含了世界矩阵（包括 translate(pos)）
     * <p>
     * 结果：worldMatrix = worldMatrix * localAnimMatrix
     */
    private static void applyAnimationTransformFromSnapshot(MatrixStack matrices,
            BlockAnimationSnapshot snapshot, BlockRenderView assemblyView) {
        if (snapshot == null) return;
        var shared = snapshot.getSharedWorldTransform();
        if (shared != null) {
            matrices.peek().getPositionMatrix().mul(shared);
            var sharedNormal = assemblyView instanceof WholeContainerRenderView view
                    ? view.getNormalTransform()
                    : new org.joml.Matrix3f(shared);
            matrices.peek().getNormalMatrix().mul(sharedNormal);
            return;
        }
        MatrixStack snapshotStack = snapshot.getTransform();
        // Null is the normal static pose. Logging here once per block stalls large overlays.
        if (snapshotStack == null) return;

        // matrices.top = matrices.top * snapshot.top
        var snapshotMatrix = snapshotStack.peek().getPositionMatrix();
        var currentMatrix = matrices.peek().getPositionMatrix();
        // Resolve normals before changing positions: entries can compute their normal matrix lazily.
        var snapshotNormalMatrix = snapshotStack.peek().getNormalMatrix();
        var currentNormalMatrix = matrices.peek().getNormalMatrix();

        if (LOGGER.isTraceEnabled()) {
            LOGGER.trace("[BlockAnimationRenderer] applyAnimationTransformFromSnapshot: pos={} matrix={}",
                    snapshot.getPos(), snapshotMatrix);
        }

        currentMatrix.mul(snapshotMatrix);
        currentNormalMatrix.mul(snapshotNormalMatrix);
    }

    // 特效触发已统一由 BlockAnimationEngine.sample() 内部负责：
    // - 时间线主通路（RenderEntry overrideSnapshot）也会走 sample() 采样并触发一次
    // - 避免在 Renderer 再额外派发造成双触发/刷屏

    /**
     * 底层工具：真正和 Minecraft 渲染管线打交道的地方
     */
    private static void renderBlockWithAlphaAndDepth(
            @NotNull MatrixStack matrices,
            @NotNull VertexConsumerProvider provider,
            @NotNull ClientWorld world,
            @NotNull BlockPos pos,
            @NotNull BlockState state,
            float alpha,
            boolean depthWrite, BlockRenderView assemblyView, BlockPos lightPos) {
        BlockRenderManager manager = MinecraftClient.getInstance().getBlockRenderManager();
        if (manager == null) {
            return;
        }

        if (assemblyView != null && state.getRenderType() == BlockRenderType.MODEL) {
            // Use native world tessellation: AO, biome tint, randomized model parts and internal face culling.
            var parts = new ArrayList<BlockModelPart>();
            manager.getModel(state).addParts(net.minecraft.util.math.random.Random.create(state.getRenderingSeed(pos)), parts);
            RenderLayer layer = finalWorldLayer(RenderLayers.getBlockLayer(state), alpha, depthWrite);
            VertexConsumer vertices = provider.getBuffer(layer);
            if (alpha < 0.999f) vertices = new AlphaVertexConsumer(vertices, alpha);
            manager.renderBlock(state, pos, assemblyView, matrices, vertices,
                    !(assemblyView instanceof WholeContainerRenderView view) || view.cullNeighbors(), parts);
            return;
        }
        try {
            GlStateManager._depthMask(depthWrite);

            // ✅ biome tint 修复（草/树叶等）：renderBlockAsEntity 会调用 BlockColors#getColor，
            // 但其 world/pos 可能为 null，导致使用默认颜色（看起来偏深/偏灰）。
            // 我们用 ThreadLocal 暂存 world+pos，让 BlockColorsMixin 在 world/pos 为空时回退到这里的上下文。
            com.director.client.renderer.BlockColorRenderContext.push(world, pos);
            try {
                // ✅ 使用世界实时光照（否则动画方块会“永远全亮”，夜晚也不变暗）
                int light = sampleAnimationLightmap(world, lightPos, state);

                // 1.21.10+：使用 BlockRenderManager#renderBlockAsEntity（避免底层 model renderer 签名变化）
                manager.renderBlockAsEntity(
                        state,
                        matrices,
                        withAlpha(provider, alpha),
                        light,
                        OverlayTexture.DEFAULT_UV);
            } finally {
                com.director.client.renderer.BlockColorRenderContext.pop();
            }

        } catch (Exception e) {
            LOGGER.error("渲染方块失败: {}", e.getMessage(), e);
        } finally {
            GlStateManager._depthMask(true);
        }
    }

    /**
     * Samples world lightmap for an animated block via {@link AnimationLightSampler} when
     * {@code lightPos} reads 0 due to a solid/suppressed real block, preserving true darkness in
     * enclosed underground spaces (DIR-061-05: never forces {@code skyLight=15}).
     */
    private static int sampleAnimationLightmap(ClientWorld world, BlockPos lightPos, BlockState state) {
        int light = net.minecraft.client.render.WorldRenderer.getLightmapCoordinates(world, lightPos);
        if (light != 0) {
            return light;
        }
        var levelKey = world.getRegistryKey();
        BlockPos.Mutable probe = new BlockPos.Mutable();
        AnimationLightSampler.LightSample sample = AnimationLightSampler.sampleCompensatedLight(
                new AnimationLightSampler.LightGrid() {
                    @Override
                    public boolean inBounds(int px, int py, int pz) {
                        return py >= world.getBottomY() && py <= world.getTopYInclusive();
                    }

                    @Override
                    public boolean isSuppressed(int px, int py, int pz) {
                        return BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(world, levelKey, px, py, pz);
                    }

                    @Override
                    public boolean isOpaqueOccluder(int px, int py, int pz) {
                        probe.set(px, py, pz);
                        return world.getBlockState(probe).isOpaqueFullCube();
                    }

                    @Override
                    public int getBlockLight(int px, int py, int pz) {
                        probe.set(px, py, pz);
                        return world.getLightLevel(net.minecraft.world.LightType.BLOCK, probe);
                    }

                    @Override
                    public int getSkyLight(int px, int py, int pz) {
                        probe.set(px, py, pz);
                        return world.getLightLevel(net.minecraft.world.LightType.SKY, probe);
                    }
                },
                lightPos.getX(), lightPos.getY(), lightPos.getZ(),
                state.getLuminance(),
                AnimationLightSampler.DEFAULT_MAX_UP_SCAN,
                world.getDimension().hasSkyLight());
        return net.minecraft.client.render.LightmapTextureManager.pack(sample.blockLight(), sample.skyLight());
    }

    public static RenderLayer finalWorldLayer(BlockRenderLayer type, float alpha) {
        return finalWorldLayer(type, alpha, true);
    }

    static RenderLayer finalWorldLayer(BlockRenderLayer type, float alpha, boolean depthWrite) {
        // Entity shaders add directional lighting even without PER_FACE_LIGHTING.
        // World tessellation already includes that shading and AO; use terrain shaders.
        if (!depthWrite) return WholeContainerRenderLayers.FADED_NO_DEPTH;
        if (alpha < 0.999f) return WholeContainerRenderLayers.FADED;
        return switch (type) {
            case SOLID -> RenderLayer.getSolid();
            case CUTOUT -> RenderLayer.getCutout();
            case CUTOUT_MIPPED -> RenderLayer.getCutoutMipped();
            case TRANSLUCENT, TRIPWIRE -> WholeContainerRenderLayers.FADED;
        };
    }

    /** The block-as-entity path uses the block atlas; faded vertices require a blending layer too. */
    static VertexConsumerProvider withAlpha(VertexConsumerProvider provider, float alpha) {
        if (alpha >= 0.999f) return provider;
        return layer -> new AlphaVertexConsumer(provider.getBuffer(
                RenderLayer.getEntityTranslucent(BLOCK_ATLAS_TEXTURE)), alpha);
    }

    @SuppressWarnings("unused")
    private static float clamp01(float v) {
        return v < 0f ? 0f : (Math.min(v, 1f));
    }
}
