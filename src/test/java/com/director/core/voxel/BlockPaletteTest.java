package com.director.core.voxel;

import com.google.gson.Gson;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.director.core.voxel.VoxelGraphic.*;
import static org.junit.jupiter.api.Assertions.*;

class BlockPaletteTest {
    private final Pose pose = new Pose(1,64,1,0,1);
    private final List<VoxelStructure.State> blocks = List.of(
            new VoxelStructure.State("minecraft:oak_log",Map.of("axis","y")),
            new VoxelStructure.State("minecraft:stone",Map.of()));

    @Test void geometryAndTextKeepMaterialsAcrossCopyPlacementAndReload() {
        for (var original : List.of(create("ABC",12,2,Material.WHITE,pose,pose),
                VoxelGeometry.defaults(VoxelGeometry.Kind.BOX).generate("box",Material.WHITE,pose,pose,Anchor.BOTTOM))) {
            var draft = new ArrayList<>(blocks);
            var g = original.withPalette(draft);
            draft.clear();
            var gson = new Gson();
            var loaded = gson.fromJson(gson.toJson(g),VoxelGraphic.class);
            assertEquals(g,loaded);
            var clip = new VoxelClip("shape",0,4,loaded);
            var grid = VoxelPlacement.raster(clip,1,true);
            assertEquals(Set.copyOf(blocks),Set.copyOf(grid.values()));
            assertEquals(grid,VoxelPlacement.raster(clip.snapshot(),1,true));
            assertEquals(blocks,loaded.withPoses(pose,pose).withAnchor(Anchor.CENTER).palette());
            assertEquals(original,g.withPalette(List.of()));
        }
    }

    @Test void smallShapeCanUseLargerPalette() {
        var box = new VoxelGeometry(VoxelGeometry.Kind.BOX,1,1,1,1,1,1)
                .generate("box",Material.RED,pose,pose,Anchor.BOTTOM);
        assertEquals(1,box.withPalette(blocks).structure().cells().size());
        assertThrows(IllegalArgumentException.class,()->box.withPalette(Collections.nCopies(65,blocks.getFirst())));
    }
}
