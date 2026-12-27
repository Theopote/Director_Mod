package com.director.client.renderer;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.RenderPhase;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.util.Identifier;

/**
 * 🎨 RenderLayers (Minecraft 1.21.10+)
 *
 * 1.21.10 的渲染管线中，旧版基于 RenderPhase 常量/RenderSystem 纹理绑定的自定义层实现不再兼容。
 * 为了保证稳定性，常规层优先复用 vanilla 的 RenderLayer；Gizmo 双 Pass 遮挡渲染则通过
 * RenderPipeline.builder 显式指定 DepthTestFunction（LEQUAL / GREATER）。
 */
public final class RenderLayers {

    private static final Identifier WHITE_TEXTURE = Identifier.of("director", "textures/misc/white.png");

    private static final RenderLayer GIZMO_FILL_VISIBLE = createGizmoFillLayer(
        "gizmo_fill_visible", DepthTestFunction.LEQUAL_DEPTH_TEST
    );
    private static final RenderLayer GIZMO_FILL_OCCLUDED = createGizmoFillLayer(
        "gizmo_fill_occluded", DepthTestFunction.GREATER_DEPTH_TEST
    );
    private static final RenderLayer GIZMO_LINES_VISIBLE = createGizmoLineLayer(
        "gizmo_lines_visible", DepthTestFunction.LEQUAL_DEPTH_TEST
    );
    private static final RenderLayer GIZMO_LINES_OCCLUDED = createGizmoLineLayer(
        "gizmo_lines_occluded", DepthTestFunction.GREATER_DEPTH_TEST
    );

    private RenderLayers() {}

    /** 半透明预览层（面选择/魔棒/拖拽等共用） */
    public static RenderLayer getPreviewLayer() {
        return RenderLayer.getEntityTranslucent(WHITE_TEXTURE);
    }

    /** 选区填充层（白色纹理 × 顶点颜色） */
    public static RenderLayer getSelectionFillLayer() {
        return RenderLayer.getEntityTranslucent(WHITE_TEXTURE);
    }

    /** 套索填充层 */
    public static RenderLayer getLassoFillLayer() {
        return RenderLayer.getEntityTranslucent(WHITE_TEXTURE);
    }

    /** 套索线条层 */
    public static RenderLayer getLassoLineLayer() {
        return RenderLayer.getLines();
    }

    /** 几何预览填充层 */
    public static RenderLayer getGeometryFillLayer() {
        return RenderLayer.getEntityTranslucent(WHITE_TEXTURE);
    }

    /** 几何预览线条层 */
    public static RenderLayer getGeometryLineLayer() {
        return RenderLayer.getLines();
    }

    /** 线框层 */
    public static RenderLayer getLineOverlay() {
        return RenderLayer.getLines();
    }

    /** Gizmo 面手柄/面高亮填充层：可见部分（LEQUAL，不写深度）。使用 POSITION_COLOR 顶点格式。 */
    public static RenderLayer getGizmoFillVisible() {
        return GIZMO_FILL_VISIBLE;
    }

    /** Gizmo 面手柄/面高亮填充层：被遮挡部分（GREATER，不写深度）。使用 POSITION_COLOR 顶点格式。 */
    public static RenderLayer getGizmoFillOccluded() {
        return GIZMO_FILL_OCCLUDED;
    }

    /** Gizmo 线框与箭头层：可见部分（LEQUAL，不写深度）。 */
    public static RenderLayer getGizmoLinesVisible() {
        return GIZMO_LINES_VISIBLE;
    }

    /** Gizmo 线框与箭头层：被遮挡部分（GREATER，不写深度）。 */
    public static RenderLayer getGizmoLinesOccluded() {
        return GIZMO_LINES_OCCLUDED;
    }

    private static RenderLayer createGizmoFillLayer(String name, DepthTestFunction depthTest) {
        RenderPipeline pipeline = com.director.core.animation.IrisTerrainCompat.mapPipeline(
            RenderPipelines.DEBUG_QUADS,
            RenderPipeline.builder(RenderPipelines.POSITION_COLOR_SNIPPET)
                .withLocation(Identifier.of("director", "pipeline/" + name))
                .withVertexFormat(VertexFormats.POSITION_COLOR, VertexFormat.DrawMode.QUADS)
                .withBlend(BlendFunction.TRANSLUCENT)
                .withCull(false)
                .withDepthTestFunction(depthTest)
                .withDepthWrite(false)
                .build()
        );
        return RenderLayer.of(
            "director_" + name,
            256,
            false,
            true,
            pipeline,
            RenderLayer.MultiPhaseParameters.builder()
                .build(false)
        );
    }

    private static RenderLayer createGizmoLineLayer(String name, DepthTestFunction depthTest) {
        RenderPipeline pipeline = com.director.core.animation.IrisTerrainCompat.mapPipeline(
            RenderPipelines.LINES,
            RenderPipeline.builder(RenderPipelines.RENDERTYPE_LINES_SNIPPET)
                .withLocation(Identifier.of("director", "pipeline/" + name))
                .withBlend(BlendFunction.TRANSLUCENT)
                .withDepthTestFunction(depthTest)
                .withDepthWrite(false)
                .build()
        );
        return RenderLayer.of(
            "director_" + name,
            256,
            false,
            true,
            pipeline,
            RenderLayer.MultiPhaseParameters.builder()
                .build(false)
        );
    }
}


