package com.director.core.voxel;

import com.google.gson.Gson;
import java.awt.Font;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.director.core.voxel.VoxelGraphic.*;
import static org.junit.jupiter.api.Assertions.*;

class TypographyTest {
    private final Pose pose = new Pose(0,0,0,0,1);
    private final Finish finish = new Finish(Material.GOLD_BLOCK, Material.BLUE, Material.STONE);

    private VoxelGraphic sample(int align, int outline, boolean hollow) {
        return new Typography(Font.SANS_SERIF, 3, 12, 1, 3, align, outline, hollow)
                .generate("I\nWWW", 1, Material.WHITE, finish, pose, pose, Anchor.CENTER);
    }

    @Test void alignmentMovesShortRowOnly() {
        var left = sample(0,0,false);
        var right = sample(2,0,false);
        assertEquals(27,left.height());
        assertEquals(left.width(), right.width());
        assertTrue(left.cells().nextSetBit(0) < right.cells().nextSetBit(0));
        int bottom = 15*left.width();
        assertEquals(left.cells().get(bottom,27*left.width()),right.cells().get(bottom,27*left.width()));
    }

    @Test void hollowKeepsOnlyBorderAndPersists() {
        var hollow = sample(1,1,true);
        var filled = sample(1,1,false);
        assertEquals(filled.border(), hollow.mask());
        assertTrue(hollow.cells().cardinality() < filled.cells().cardinality());
        var gson = new Gson();
        assertEquals(filled, gson.fromJson(gson.toJson(filled), VoxelGraphic.class));
        var moved = filled.withAnchor(Anchor.RIGHT).withPoses(pose,pose);
        assertEquals(finish, moved.finish());
        assertEquals(filled.border(), moved.border());
    }

    @Test void oldProjectRetainsMaskWhenChangingMaterials() {
        var gson = new Gson();
        var graphic = create("Test",12,1,Material.RED,pose,pose);
        var json = gson.toJsonTree(graphic).getAsJsonObject();
        for (String field : List.of("style","finish","border")) json.remove(field);
        var legacy = gson.fromJson(json,VoxelGraphic.class);
        assertEquals(graphic,legacy);
        assertEquals(legacy.mask(),legacy.edit("Test",legacy.style(),2,Material.BLACK,finish,pose,pose,Anchor.LEFT).mask());
    }

    @Test void limitsAreCheckedBeforeRendering() {
        assertThrows(IllegalArgumentException.class, () -> create("A\n".repeat(8)+"A",12,1,Material.WHITE,pose,pose));
        assertThrows(IllegalArgumentException.class, () -> sample(0,7,false));
        assertThrows(IllegalArgumentException.class, () -> sample(3,0,false));
        assertThrows(IllegalArgumentException.class, () -> create("X".repeat(64),64,1,Material.WHITE,pose,pose));
    }

    @Test void solidCuboidHasOnlyExteriorFaces() {
        var bits = new BitSet();
        bits.set(0,16);
        var graphic = new VoxelGraphic("X",4,4,Base64.getEncoder().encodeToString(bits.toByteArray()),
                3,Material.WHITE,pose,pose);
        var clip = new VoxelClip("X",0,1,graphic);
        int count = 0;
        for (int i=0;i<16;i++) count += 2 + 3*Integer.bitCount(clip.sides(i));
        assertEquals(80,count);
        assertEquals(0,clip.sides(5));
        assertEquals(5,clip.sides(0));
    }
}
