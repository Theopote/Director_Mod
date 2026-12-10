package com.director.core.container;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ContainerCenterContractTest {
    @Test void centerIsCoordinateMeanRatherThanBoundingBoxMidpoint() {
        var container=new Container("center");
        container.addBlocks(java.util.List.of(BlockPos.ORIGIN,new BlockPos(1,0,0),new BlockPos(9,0,0)));
        assertEquals(new BlockPos(3,0,0),container.getCenter());
    }
    @Test void geometryEditInvalidatesAnExplicitCachedCenter() {
        var container=new Container("center");container.addBlocks(java.util.List.of(BlockPos.ORIGIN));
        container.setCenter(new BlockPos(100,20,30));assertEquals(new BlockPos(100,20,30),container.getCenter());
        container.addBlocks(java.util.List.of(new BlockPos(4,0,0)));assertEquals(new BlockPos(2,0,0),container.getCenter());
    }
    @Test void negativeMeansTruncateTowardZeroAndEmptyHasNoCenter() {
        var container=new Container("center");assertNull(container.getCenter());
        container.addBlocks(java.util.List.of(new BlockPos(-1,0,0),new BlockPos(-2,0,0)));
        assertEquals(new BlockPos(-1,0,0),container.getCenter());
    }
}
