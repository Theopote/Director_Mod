package com.director.ui.blocklibrary;

import com.director.core.voxel.StructureBlocks;
import com.director.core.voxel.VoxelImage;
import com.director.core.voxel.VoxelStructure;
import com.director.mixin.SpriteContentsAccessor;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.model.BlockModelPart;
import net.minecraft.util.math.Direction;
import java.util.ArrayList;

/** Read the current atlas without retaining any native image. */
public final class BlockTextureColor {
    static VoxelImage.Swatch sample(VoxelStructure.State value) {
        var state = StructureBlocks.resolve(value);
        if (!StructureBlocks.fillable(state)) throw new IllegalArgumentException();
        int rgb;
        try {
            rgb = front(state);
        } catch (RuntimeException unavailable) {
            rgb = -1;
        }
        return rgb < 0 ? StructureBlocks.imageSwatch(value) : new VoxelImage.Swatch(value, rgb);
    }

    public static int preview(VoxelStructure.State value) {
        try {
            var state = StructureBlocks.resolveForSelection(value);
            int color = front(state);
            if (color>=0) return color;
            var map = state.getMapColor(net.minecraft.world.EmptyBlockView.INSTANCE,
                    net.minecraft.util.math.BlockPos.ORIGIN);
            return map==net.minecraft.block.MapColor.CLEAR ? -1 : map.color & 0xffffff;
        } catch (RuntimeException unavailable) { return -1; }
    }

    private static int front(BlockState state) {
        var model = MinecraftClient.getInstance().getBlockRenderManager().getModel(state);
        var parts = new ArrayList<BlockModelPart>();
        model.addParts(net.minecraft.util.math.random.Random.create(0), parts);
        int result = -1;
        boolean found = false;
        for (var part : parts) {
            for (var side : new Direction[]{Direction.SOUTH, null}) {
                for (var quad : part.getQuads(side)) {
                    if (quad.face() != Direction.SOUTH) continue;
                    if (found || quad.hasTint()) return -1;
                    found = true;
                    var sprite = quad.sprite().getContents();
                    if (sprite.isAnimated() || sprite.getId().getPath().equals("missingno")
                            || !((Object)sprite instanceof SpriteContentsAccessor access)) return -1;
                    var image = access.director$getImage();
                    if (image.getWidth() != sprite.getWidth() || image.getHeight() != sprite.getHeight()) return -1;
                    result = ImagePalette.average(sprite.getWidth(), sprite.getHeight(), image::getColorArgb);
                }
            }
        }
        return result;
    }
}
