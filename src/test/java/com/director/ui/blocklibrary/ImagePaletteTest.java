package com.director.ui.blocklibrary;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ImagePaletteTest {
    @Test void transparentTexelsDoNotTintTheResult() {
        assertEquals(0xff0000, ImagePalette.average(2,1,(x,y) -> x==0 ? 0xffff0000 : 0x0000ffff));
        assertEquals(0xaa0055, ImagePalette.average(2,1,(x,y) -> x==0 ? 0xffff0000 : 0x800000ff));
        assertEquals(-1, ImagePalette.average(1,1,(x,y) -> 0));
        assertEquals(0, ImagePalette.average(1,1,(x,y) -> 0xff000000));
    }

    @Test void largeTexturesHaveABoundedSampleCount() {
        int[] count = {0};
        assertEquals(0x123456, ImagePalette.average(4096,2049,(x,y) -> {
            assertTrue(x>=0 && x<4096 && y>=0 && y<2049);
            count[0]++;
            return 0xff123456;
        }));
        assertEquals(1024,count[0]);
    }

    @Test void presetsAreDistinctOrderedVanillaBlocks() {
        for (var preset : ImagePalette.Preset.values()) {
            var ids = preset.ids();
            assertEquals(16,ids.size());
            assertEquals(16,ids.stream().distinct().count());
            assertTrue(ids.stream().allMatch(id -> id.startsWith("minecraft:")));
        }
        assertEquals("minecraft:white_concrete",ImagePalette.Preset.CONCRETE.ids().getFirst());
    }

    @Test void gridFitsWholeTilesAndCapsAtEightColumns() {
        assertEquals(1,BlockPicker.columns(10,44,8));
        assertEquals(3,BlockPicker.columns(199,44,8));
        assertEquals(4,BlockPicker.columns(200,44,8));
        assertEquals(8,BlockPicker.columns(1000,44,8));
        assertEquals(4,BlockPicker.columns(400,88,16));
    }
}
