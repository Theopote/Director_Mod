package com.director.ui.blocklibrary;

import com.director.core.voxel.VoxelStructure.State;
import com.director.ui.blocklibrary.BlockLibraryStore.Choice;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class BlockPaletteFileTest {
    @TempDir Path root;
    private final Choice log = new Choice(new State("minecraft:oak_log",Map.of("axis","z")),3);
    private final Choice brick = new Choice(new State("minecraft:bricks",Map.of()),1);
    private final BlockPaletteFile group = new BlockPaletteFile(1,"木与砖",List.of(log,brick));

    @Test void roundTripIncludesOnlyTheSelectedGroup() throws IOException {
        var path = root.resolve("palette.json");
        group.write(path);
        assertEquals(group,BlockPaletteFile.read(path));
        assertThrows(FileAlreadyExistsException.class,()->group.write(path));
        assertEquals(group,BlockPaletteFile.read(path));
        assertFalse(Files.readString(path).contains("favorites"));
    }

    @Test void rejectsMalformedGroupsAndUnrecognizedFields() throws IOException {
        assertThrows(IllegalArgumentException.class,()->new BlockPaletteFile(1,"empty",List.of()));
        assertThrows(IllegalArgumentException.class,()->new BlockPaletteFile(1,"duplicate",List.of(log,log)));
        var path = root.resolve("palette.json");
        group.write(path);
        var valid = Files.readString(path);
        for (var content : List.of("null","{",valid.replace("1,","2,"),
                valid.replace(": 3",": 0"),valid.replace("name","extra"),
                " ".repeat(256*1024+1))) {
            Files.writeString(path,content);
            assertThrows(IOException.class,()->BlockPaletteFile.read(path));
        }
    }

    @Test void stripUsesWeightsForMixturesAndEqualWidthsForOrderedColors() {
        assertArrayEquals(new float[]{0,.75f,1},PalettePreview.boundaries(group.choices(),true));
        assertArrayEquals(new float[]{0,.5f,1},PalettePreview.boundaries(group.choices(),false));
        assertArrayEquals(new float[]{0,1},PalettePreview.boundaries(List.of(log),true));
    }
}
