package com.director.client.focus;

import com.director.client.DirectorClientController;
import com.director.client.renderer.ContainerBoundsRenderer;
import com.director.export.video.VideoExportManager;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.registry.RegistryKey;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.joml.Matrix4f;

/**
 * 定位后的 3 秒临时目标高亮渲染器（纯编辑辅助，严禁进入视频导出画面）。
 *
 * <p>复用 {@link ContainerBoundsRenderer#drawBoxEdges} 并完全委托 {@link RenderLayer#getLines()}
 * 管理底层 GL 渲染状态，不直接覆盖全局 {@code GlStateManager} 状态，避免污染后续渲染阶段。
 */
public final class WorldFocusHighlightOverlay {

    public static final long DEFAULT_DURATION_NANOS = 3_000_000_000L;
    private static final long FADE_OUT_NANOS = 600_000_000L;

    private static final WorldFocusHighlightOverlay INSTANCE = new WorldFocusHighlightOverlay();

    public record ActiveHighlight(
            Box bounds,
            String label,
            RegistryKey<World> dimension,
            long sessionEpoch,
            long expireAtNanos
    ) {}

    private volatile ActiveHighlight activeHighlight;

    private WorldFocusHighlightOverlay() {}

    public static WorldFocusHighlightOverlay getInstance() {
        return INSTANCE;
    }

    public void show(WorldFocusTarget target) {
        show(target, 0L, System.nanoTime(), DEFAULT_DURATION_NANOS);
    }

    public void show(WorldFocusTarget target, long sessionEpoch) {
        show(target, sessionEpoch, System.nanoTime(), DEFAULT_DURATION_NANOS);
    }

    public void show(WorldFocusTarget target, long nowNanos, long durationNanos) {
        show(target, 0L, nowNanos, durationNanos);
    }

    public void show(WorldFocusTarget target, long sessionEpoch, long nowNanos, long durationNanos) {
        if (target == null || target.bounds() == null || !WorldFocusTarget.isFiniteBox(target.bounds())) {
            activeHighlight = null;
            return;
        }
        long dur = Math.max(1L, durationNanos);
        activeHighlight = new ActiveHighlight(
                target.bounds().expand(0.03),
                target.displayName(),
                target.dimension(),
                sessionEpoch,
                nowNanos + dur
        );
    }

    public ActiveHighlight getActiveHighlight() {
        return activeHighlight;
    }

    public boolean isActiveAt(long nowNanos) {
        ActiveHighlight current = activeHighlight;
        return current != null && nowNanos < current.expireAtNanos();
    }

    public void clear() {
        activeHighlight = null;
    }

    public void render(MatrixStack matrices, VertexConsumerProvider vertexConsumers) {
        ActiveHighlight current = activeHighlight;
        if (current == null || matrices == null || vertexConsumers == null) {
            return;
        }
        if (VideoExportManager.getInstance().isExporting()
                || !DirectorClientController.getInstance().isDirectorModeActive()) {
            return;
        }
        long now = System.nanoTime();
        long remaining = current.expireAtNanos() - now;
        if (remaining <= 0L) {
            activeHighlight = null;
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.gameRenderer == null) {
            activeHighlight = null;
            return;
        }
        if (current.dimension() != null && !current.dimension().equals(client.world.getRegistryKey())) {
            activeHighlight = null;
            return;
        }

        float alpha = remaining < FADE_OUT_NANOS
                ? Math.max(0.0f, Math.min(1.0f, (float) remaining / (float) FADE_OUT_NANOS))
                : 0.95f;

        Vec3d cameraPos = client.gameRenderer.getCamera().getPos();
        matrices.push();
        try {
            matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z);
            // 完全委托 RenderLayer.getLines() 管理混合/深度/剔除状态，避免直接覆盖全局 GlStateManager
            VertexConsumer consumer = vertexConsumers.getBuffer(RenderLayer.getLines());
            Matrix4f matrix = matrices.peek().getPositionMatrix();
            ContainerBoundsRenderer.drawBoxEdges(consumer, matrix, current.bounds(), 0.25f, 0.80f, 1.0f, alpha);
        } finally {
            matrices.pop();
        }
    }
}
