package com.director.client.focus;

import com.director.client.DirectorClientController;
import com.director.client.renderer.ContainerBoundsRenderer;
import com.director.export.video.VideoExportManager;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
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
import org.lwjgl.opengl.GL11;

/**
 * 定位后的 3 秒临时目标高亮渲染器（纯编辑辅助，严禁进入视频导出画面）。
 * 复用 {@link ContainerBoundsRenderer#drawBoxEdges}，不修改 Sodium/Iris 渲染管线。
 */
public final class WorldFocusHighlightOverlay {

    public static final long DEFAULT_DURATION_NANOS = 3_000_000_000L;
    private static final long FADE_OUT_NANOS = 600_000_000L;

    private static final WorldFocusHighlightOverlay INSTANCE = new WorldFocusHighlightOverlay();

    public record ActiveHighlight(Box bounds, String label, RegistryKey<World> dimension, long expireAtNanos) {}

    private volatile ActiveHighlight activeHighlight;

    private WorldFocusHighlightOverlay() {}

    public static WorldFocusHighlightOverlay getInstance() {
        return INSTANCE;
    }

    public void show(WorldFocusTarget target) {
        show(target, System.nanoTime(), DEFAULT_DURATION_NANOS);
    }

    public void show(WorldFocusTarget target, long nowNanos, long durationNanos) {
        if (target == null || target.bounds() == null || !WorldFocusTarget.isFiniteBox(target.bounds())) {
            activeHighlight = null;
            return;
        }
        long dur = Math.max(1L, durationNanos);
        activeHighlight = new ActiveHighlight(
                target.bounds().expand(0.03),
                target.displayName(),
                target.dimension(),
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
        if (current == null) {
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

            GlStateManager._enableBlend();
            GlStateManager._blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GlStateManager._disableCull();
            GlStateManager._depthMask(false);
            RenderSystem.lineWidth(2.5f);

            VertexConsumer consumer = vertexConsumers.getBuffer(RenderLayer.getLines());
            Matrix4f matrix = matrices.peek().getPositionMatrix();
            // 清晰天蓝色包围盒高亮
            ContainerBoundsRenderer.drawBoxEdges(consumer, matrix, current.bounds(), 0.25f, 0.80f, 1.0f, alpha);
        } finally {
            RenderSystem.lineWidth(1.0f);
            GlStateManager._depthMask(true);
            GlStateManager._enableCull();
            GlStateManager._disableBlend();
            matrices.pop();
        }
    }
}
