package com.director.core.container.commands;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BlockEditBatchTest {
    private final Map<Integer,Integer> world = new LinkedHashMap<>(), before = new LinkedHashMap<>(), after = new LinkedHashMap<>();
    BlockEditBatchTest() {
        for(int i=0; i<600; i++) { before.put(i,i); after.put(i,i+1); }
        world.putAll(before);
    }

    private void check(int pos,int value) {
        if (world.get(pos)!=value) throw new IllegalStateException();
    }

    @Test void detectsLateConflictBeforeFirstWrite() {
        world.put(599,-1);
        assertThrows(IllegalStateException.class,()->BlockEditBatch.apply(before,after,this::check,(p,v)->fail()));
        assertEquals(-1,world.get(599));
    }

    @Test void compensatesFailureAfterWriteInThirdBatch() {
        assertThrows(IllegalStateException.class,()->BlockEditBatch.apply(before,after,this::check,(p,v)->{
            world.put(p,v);
            if (p==550 && v==551) throw new IllegalStateException();
        }));
        assertEquals(before,world);
    }

    @Test void undoAndRedoCompareExpectedState() {
        BlockEditBatch.apply(before,after,this::check,world::put);
        assertEquals(after,world);
        BlockEditBatch.apply(after,before,this::check,world::put);
        assertEquals(before,world);
        BlockEditBatch.apply(before,after,this::check,world::put);
        world.put(17,-1);
        assertThrows(IllegalStateException.class,()->BlockEditBatch.apply(after,before,this::check,world::put));
        assertEquals(-1,world.get(17));
    }
}
