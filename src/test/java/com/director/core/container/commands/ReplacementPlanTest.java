package com.director.core.container.commands;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReplacementPlanTest {
    @Test void quotasAndPositionsAreStable() {
        var input=new LinkedHashMap<Integer,String>();
        for(int i=0;i<100;i++) input.put(i,"stone");
        var targets=List.of("a","b","c");
        var weights=List.of(60,30,10);
        var plan=ReplacementPlan.build(input,null,targets,weights,50,123);
        assertEquals(50,plan.sampled());
        assertEquals(List.of(30,15,5),targets.stream()
                .map(t->Collections.frequency(plan.changes().values(),t)).toList());
        assertEquals(plan,ReplacementPlan.build(input.reversed(),null,targets,weights,50,123));
        assertNotEquals(plan,ReplacementPlan.build(input,null,targets,weights,50,124));
    }

    @Test void simultaneousSwapSkipsIdenticalStates() {
        var result=ReplacementPlan.build(Map.of(1,"a",2,"b",3,"c"),
                Map.of(1,"b",2,"a",3,"c"),List.of("b","a","c"),null,100,0);
        assertEquals(Map.of(1,"b",2,"a"),result.changes());
        assertEquals(1,result.same());
        assertThrows(UnsupportedOperationException.class,()->result.changes().clear());
    }

    @Test void refusesIncompleteMappingOrInvalidProportions() {
        var input=Map.of(1,"a");
        var targets=List.of("b");
        assertThrows(IllegalArgumentException.class,()->ReplacementPlan.build(input,Map.of(),targets,null,100,0));
        assertThrows(IllegalArgumentException.class,()->ReplacementPlan.build(input,null,targets,List.of(0),100,0));
        assertThrows(IllegalArgumentException.class,()->ReplacementPlan.build(input,null,targets,null,101,0));
        assertTrue(ReplacementPlan.build(input,null,targets,null,1,0).changes().isEmpty());
    }
}
