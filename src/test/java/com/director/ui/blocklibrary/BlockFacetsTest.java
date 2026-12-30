package com.director.ui.blocklibrary;

import java.nio.file.*;
import java.io.IOException;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class BlockFacetsTest {
    @Test void dyeNamesAvoidMapQueriesAndOtherColorsHaveFallbacks() {
        assertEquals(12,BlockFacets.color("light_blue_wool",()->fail("unneeded")));
        assertEquals(2,BlockFacets.color("light_gray_glass",()->fail("unneeded")));
        assertEquals(6,BlockFacets.color("brick",()->0xff0000));
        assertEquals(17,BlockFacets.color("missing",()->-1));
        assertEquals(1,BlockFacets.color("snow",()->0xffffff));
    }

    @Test void materialsPreferSpecificFamiliesAndUseTags() {
        assertEquals(1,BlockFacets.material("blue_stained_glass",""));
        assertEquals(4,BlockFacets.material("glazed_terracotta",""));
        assertEquals(6,BlockFacets.material("custom","#minecraft:logs"));
        assertEquals(7,BlockFacets.material("waxed_cut_copper",""));
        assertEquals(8,BlockFacets.material("sandstone",""));
    }

    @Test void membershipSurvivesOtherEditsAndReopening(@TempDir Path root) throws IOException {
        var file = root.resolve("library.json");
        var library = new BlockLibraryStore(file);
        library.createCategory("Wall",List.of("test:a"));
        library.createCategory("Roof",List.of("test:a"));
        assertThrows(IllegalArgumentException.class,()->library.createCategory("WALL",List.of()));
        assertThrows(IllegalArgumentException.class,()->library.renameCategory("Wall","roof"));
        library.changeCategory("Wall",List.of("test:b"),true);
        library.changeCategory("Wall",List.of("test:a"),false);
        library.renameCategory("Wall","WALL");
        library.favorite("test:b");
        library.remember(List.of("test:a"));
        var restored = new BlockLibraryStore(file);
        assertTrue(List.copyOf(restored.data().categories().keySet()).contains("WALL"));
        assertEquals(Set.of("test:b"),restored.data().categories().get("wall"));
        restored.deleteCategory("wall");
        assertEquals(Set.of("test:a"),new BlockLibraryStore(file).data().categories().get("Roof"));
        assertTrue(restored.data().favorites().contains("test:b"));
    }

    @Test void filtersIntersectAndSkipUnnecessaryColorLookups() {
        var filter = new BlockFacets.Filter("mod:",3,6,Set.of("mod:red_wool","mod:blue_wool","mod2:red_wool"));
        assertTrue(filter.matches("mod:red_wool",3,()->6));
        assertFalse(filter.matches("mod:blue_wool",3,()->13));
        assertFalse(filter.matches("mod2:red_wool",3,()->fail("namespace")));
        assertFalse(filter.matches("mod:red_wool",2,()->fail("material")));
        assertFalse(filter.matches("mod:red_carpet",3,()->fail("membership")));
        assertTrue(new BlockFacets.Filter("",0,0,null).matches("any:block",5,()->fail("no color filter")));
    }
}
