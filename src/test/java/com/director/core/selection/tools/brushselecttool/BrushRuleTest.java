package com.director.core.selection.tools.brushselecttool;

import com.director.core.selection.block_filters.BlockFilterPipeline;
import java.util.*;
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
}
