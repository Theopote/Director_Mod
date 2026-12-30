package com.director.core.container.commands;

import java.util.*;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import static com.director.core.container.commands.ReplacementDistribution.*;
import static org.junit.jupiter.api.Assertions.*;

class ReplacementDistributionTest {
    @Test void gradientsRespectAxisAndReverse() {
        for (var mode:List.of(HEIGHT,EAST,SOUTH)) {
            var start=new BlockPos(-10,-10,-10);
            var end=switch(mode) {
                case HEIGHT -> start.up();
                case EAST -> start.east();
                default -> start.south();
            };
            var input=Map.of(start,"a",end,"a");
            for (boolean reverse:List.of(false,true)) {
                var result=ReplacementPlan.build(input,null,List.of("b","c"),null,100,7,
                        mode.order(input.keySet(),7,8,reverse));
                assertEquals("b",result.changes().get(reverse ? end : start));
                assertEquals("c",result.changes().get(reverse ? start : end));
            }
        }
    }

    @Test void radialUsesFullSelectionAndHalfBlockCenter() {
        var order=RADIAL.order(List.of(new BlockPos(-7,0,0),new BlockPos(2,0,0)),0,8,false);
        assertEquals(.25,order.applyAsDouble(new BlockPos(-3,0,0)));
        assertEquals(.25,order.applyAsDouble(new BlockPos(-2,0,0)));
        assertEquals(4.25,order.applyAsDouble(new BlockPos(-2,2,0)));
    }

    @Test void changingPatternPreservesSubsetAndQuotas() {
        var input=new LinkedHashMap<BlockPos,String>();
        for (int i=0;i<400;i++) input.put(new BlockPos(i%20-10,3,i/20-10),"a");
        var targets=List.of("b","c");
        var weights=List.of(1,3);
        var baseline=ReplacementPlan.build(input,null,targets,weights,50,37);
        for (var mode:values()) {
            var result=ReplacementPlan.build(input,null,targets,weights,50,37,
                    mode.order(input.keySet(),37,8,false));
            assertEquals(baseline.changes().keySet(),result.changes().keySet());
            assertEquals(50,Collections.frequency(result.changes().values(),"b"));
            assertEquals(result,ReplacementPlan.build(input.reversed(),null,targets,weights,50,37,
                    mode.order(input.keySet(),37,8,false)));
            if (mode==NOISE) {
                assertNotEquals(result,baseline);
                assertNotEquals(result,ReplacementPlan.build(input,null,targets,weights,50,37,
                        mode.order(input.keySet(),37,2,false)));
            }
        }
        assertThrows(IllegalArgumentException.class,()->NOISE.order(input.keySet(),37,0,false));
    }
}
