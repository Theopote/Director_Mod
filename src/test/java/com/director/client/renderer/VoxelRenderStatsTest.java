package com.director.client.renderer;

import com.director.core.voxel.*;
import java.util.Map;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VoxelRenderStatsTest {
    private static VoxelGraphic shape() {
        return VoxelStructure.capture("a",Map.of(BlockPos.ORIGIN,
                new VoxelStructure.State("minecraft:stone",Map.of())));
    }

    @Test void submissionsArePerPassAndHitRateOnlyCountsLookupsForSameGeometry() {
        var clip = new VoxelClip("a",0,3,shape());
        VoxelRenderStats.nextPass();
        var stats = VoxelRenderStats.begin(clip,false);
        VoxelRenderStats.lookup(clip,false);
        stats.submit(1);
        assertEquals(1,VoxelRenderStats.current(clip).submitted());
        VoxelRenderStats.nextPass();
        assertNull(VoxelRenderStats.current(clip));
        assertEquals(0,VoxelRenderStats.begin(clip,false).submitted());
        VoxelRenderStats.nextPass();
        assertTrue(VoxelRenderStats.begin(clip,true).dynamic());
        assertEquals(1,stats.lookups());
        VoxelRenderStats.nextPass();
        assertFalse(VoxelRenderStats.begin(clip,false).dynamic());
        VoxelRenderStats.lookup(clip,true);
        assertEquals(50,stats.percent());
        assertNull(VoxelRenderStats.current(clip.snapshot()));
        clip.setGraphic(shape());
        assertNull(VoxelRenderStats.current(clip));
        assertEquals(0,VoxelRenderStats.begin(clip,false).lookups());
        VoxelRenderStats.clear();
        assertNull(VoxelRenderStats.current(clip));
    }
}
