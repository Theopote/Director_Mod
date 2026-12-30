package com.director.core.selection.tools.brushselecttool;

import com.director.core.selection.block_filters.BlockFilterPipeline;
import java.util.*;
import com.director.core.voxel.VoxelStructure.State;
import org.junit.jupiter.api.Test;
import com.director.core.selection.block_filters.ToolBlockRule;
import static com.director.core.selection.block_filters.ToolBlockRule.BlockMode.*;
import static org.junit.jupiter.api.Assertions.*;

class BrushRuleTest {
    @Test void independentRulesSnapshotChoicesAndLeaveGlobalUnchanged() {
        var global = new BlockFilterPipeline().add((world,pos,state)->false);
        var choices = new HashSet<>(Set.of("oak"));
        var only = ToolBlockRule.compose(global,ONLY,choices,s->"oak");
        assertFalse(ToolBlockRule.compose(global,GLOBAL,choices,s->"oak").test(null,null,null));
        assertFalse(ToolBlockRule.compose(global,INTERSECT,choices,s->"oak").test(null,null,null));
        assertTrue(ToolBlockRule.compose(global,EXCLUDE,choices,s->"stone").test(null,null,null));
        assertFalse(ToolBlockRule.compose(global,EXCLUDE,choices,s->"oak").test(null,null,null));
        choices.clear();
        assertTrue(only.test(null,null,null));
        assertEquals(1,global.size());
    }

    @Test void emptyLocalRulesCancelEvenWhenExcluding() {
        var global = new BlockFilterPipeline();
        assertSame(global, ToolBlockRule.DEFAULT.pipeline(global));
        for (var mode : List.of(ONLY, EXCLUDE, INTERSECT)) {
            assertNull(new ToolBlockRule(mode, List.of(), true).pipeline(global));
        }
    }

    @Test void exactKeysDistinguishAxesAndChoicesAreImmutable() {
        var x = new State("minecraft:oak_log", Map.of("axis", "x"));
        var y = new State(x.id(), Map.of("axis", "y"));
        var choices = new ArrayList<>(List.of(x));
        var rule = new ToolBlockRule(ONLY, choices, true);
        choices.clear();
        assertEquals(List.of(x), rule.choices());
        assertThrows(UnsupportedOperationException.class, () -> rule.choices().add(y));
        var global = new BlockFilterPipeline();
        assertFalse(ToolBlockRule.compose(global, ONLY, Set.of(x), s -> y).test(null,null,null));
        assertTrue(ToolBlockRule.compose(global, ONLY, Set.of(x.id()), s -> y.id()).test(null,null,null));
        assertTrue(ToolBlockRule.compose(global, INTERSECT, Set.of(x), s -> x).test(null,null,null));
    }
}
