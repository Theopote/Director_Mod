package com.director.ui.timeline.render;

import com.director.core.voxel.VoxelFlow;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FlowKeyInteractionTest {
    @Test void dragChecksAbsoluteTimeAndRoundedCollisions() {
        var f=new VoxelFlow(4,false,0,1,List.of(new VoxelFlow.Key(.1,1,false),new VoxelFlow.Key(2,0,false)));
        assertTrue(FlowKeyInteraction.canPlace(f,0,10,14,10.1f,false));
        assertFalse(FlowKeyInteraction.canPlace(f,0,10,14,10.1f,true));
        assertFalse(FlowKeyInteraction.canPlace(f,0,10,14,12,false));
        assertFalse(FlowKeyInteraction.canPlace(f,0,10,14,14,false));
        assertFalse(FlowKeyInteraction.canPlace(f,0,10,14,9,false));
        assertTrue(FlowKeyInteraction.canPlace(f,0,10,14,10,true));
    }

    @Test void chartDragReordersKeysAndUsesDisplayedDirection() {
        var curve=com.director.core.voxel.VoxelPaint.Easing.SMOOTH;
        var flow=new VoxelFlow(4,true,0,1,List.of(new VoxelFlow.Key(1,1,true,2,curve,0),
                new VoxelFlow.Key(2,0,false)));
        assertNull(FlowRateChart.edit(flow,0,10,14,1,1));
        assertNull(FlowRateChart.edit(flow,0,10,14,-2,1));
        var moved=FlowRateChart.edit(flow,0,10,14,2,1.5);
        assertEquals(new VoxelFlow.Key(3,-.5f,true,2,curve,0),moved.keys().getLast());
        assertEquals(1,flow.keys().getFirst().time());
        assertEquals(-16,FlowRateChart.edit(flow,0,10,14,0,100).keys().getFirst().rate());
    }
}
