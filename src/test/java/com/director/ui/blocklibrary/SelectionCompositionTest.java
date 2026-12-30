package com.director.ui.blocklibrary;

import com.director.core.voxel.VoxelStructure.State;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SelectionCompositionTest {
    private final State x = new State("minecraft:oak_log",Map.of("axis","x"));
    private final State y = new State("minecraft:oak_log",Map.of("axis","y"));
    private final State brick = new State("minecraft:bricks",Map.of());

    @Test void mergesVariantsAndPreservesReducibleRatios() {
        var scan = new SelectionComposition();
        for (int i=0;i<120;i++) { scan.add(x); scan.add(y); scan.add(x); scan.add(brick); }
        var result = scan.finish();
        assertEquals(480,result.included());
        assertEquals(360,result.entries().getFirst().count());
        assertEquals(2,result.entries().getFirst().variants());
        assertEquals(x,result.choices().getFirst().block());
        assertEquals(List.of(3,1),result.choices().stream().map(BlockLibraryStore.Choice::weight).toList());
    }

    @Test void tiesAreStableAndRareBlocksKeepPositiveWeights() {
        var a = new SelectionComposition();
        var b = new SelectionComposition();
        List.of(y,x,brick,brick).forEach(a::add);
        List.of(brick,brick,x,y).forEach(b::add);
        assertEquals(a.finish(),b.finish());
        assertEquals(brick,a.finish().choices().getFirst().block());
        assertEquals(x,a.finish().choices().getLast().block());
        for (int i=0;i<9999;i++) a.add(y);
        assertEquals(100,a.finish().choices().getFirst().weight());
        assertEquals(1,a.finish().choices().getLast().weight());
    }

    @Test void emptyAndOverflowAreExplicit() {
        var scan = new SelectionComposition();
        assertTrue(scan.finish().choices().isEmpty());
        for (int i=0;i<70;i++) scan.add(new State("test:block"+i,Map.of()));
        scan.add(brick);
        scan.add(brick);
        var result = scan.finish();
        assertEquals(64,result.choices().size());
        assertEquals(brick,result.choices().getFirst().block());
        assertEquals(65,result.included());
        assertEquals(7,result.omitted());
        assertEquals(7,result.omittedTypes());
    }
}
