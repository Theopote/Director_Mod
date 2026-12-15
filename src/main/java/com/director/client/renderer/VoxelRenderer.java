package com.director.client.renderer;

import com.director.core.DirectorServices;
import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelGraphic;
import com.director.timeline.model.TrackType;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.util.math.RotationAxis;

public final class VoxelRenderer {
    private VoxelRenderer() {}

    private static Block block(VoxelGraphic.Material material) {
        return switch (material) {
            case WHITE -> Blocks.WHITE_CONCRETE;
            case BLACK -> Blocks.BLACK_CONCRETE;
            case RED -> Blocks.RED_CONCRETE;
            case BLUE -> Blocks.BLUE_CONCRETE;
            case YELLOW -> Blocks.YELLOW_CONCRETE;
            case LIME -> Blocks.LIME_CONCRETE;
            case CYAN -> Blocks.CYAN_CONCRETE;
            case ORANGE -> Blocks.ORANGE_CONCRETE;
        };
    }

    public static void render(WorldRenderContext ctx) {
        var matrices = ctx.matrices();
        if (matrices == null || ctx.consumers() == null || !DirectorServices.isInitialized()) return;
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) return;
        var client = MinecraftClient.getInstance();
        var camera = client.gameRenderer.getCamera().getPos();
        float time = model.getCurrentTime();
        boolean solo = model.getTracks().stream().anyMatch(t -> t.getType() == TrackType.VOXEL
                && t.isSolo() && t.isVisible() && !t.isMuted());
        for (var track : model.getTracks()) {
            if (solo && !track.isSolo()) continue;
            if (track.getType() != TrackType.VOXEL || !track.isVisible() || track.isMuted()) continue;
            for (var item : track.getClips()) {
                if (!(item instanceof VoxelClip clip) || time < clip.getStartTime() || time >= clip.getEndTime()) continue;
                var g = clip.graphic();
                var pose = com.director.client.gizmo.VoxelGizmo.preview(clip, time);
                var state = block(g.material()).getDefaultState();
                matrices.push();
                try {
                    matrices.translate(pose.x()-camera.x, pose.y()-camera.y, pose.z()-camera.z);
                    matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(pose.yaw()));
                    matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(pose.pitch()));
                    matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(pose.roll()));
                    matrices.scale(pose.scale(), pose.scale(), pose.scale());
                    matrices.translate(g.offsetX(), g.offsetY(), -g.depth()*.5);
                    if (com.director.client.gizmo.VoxelGizmo.showBounds(clip)) {
                        ContainerBoundsRenderer.drawBoxEdges(ctx.consumers().getBuffer(net.minecraft.client.render.RenderLayer.getLines()),
                                matrices.peek().getPositionMatrix(), new net.minecraft.util.math.Box(0,0,0,g.width(),g.height(),g.depth()).expand(.03),
                                .2f, 1f, .8f, 1f);
                    }
                    for (int i = clip.nextCell(0); i >= 0; i = clip.nextCell(i+1)) {
                        matrices.push();
                        try {
                            matrices.translate(i % g.width(), g.height()-1-i/g.width(), 0);
                            for (int z = 0; z < g.depth(); z++) {
                                client.getBlockRenderManager().renderBlockAsEntity(state, matrices, ctx.consumers(),
                                        LightmapTextureManager.MAX_LIGHT_COORDINATE, OverlayTexture.DEFAULT_UV);
                                matrices.translate(0, 0, 1);
                            }
                        } finally { matrices.pop(); }
                    }
                } finally { matrices.pop(); }
            }
        }
    }
}
