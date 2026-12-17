package com.director.ui.blocklibrary;

import com.director.core.voxel.VoxelStructure.State;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BlockLibraryStoreTest {
    @TempDir Path root;
    @Test void durableFavoritesHistoryAndNamedChoices() throws IOException {
        var path = root.resolve("library.json");
        var store = new BlockLibraryStore(path);
        var log = new State("minecraft:oak_log",Map.of("axis","z"));
        var entries = List.of(new BlockLibraryStore.Choice(log,35));
        store.favorite(log.id());
        store.remember(List.of("minecraft:stone",log.id()));
        store.remember(List.of(log.id()));
        store.save("Wood",entries);
        assertThrows(IllegalArgumentException.class,()->store.save("wood",entries));
        var copy = new BlockLibraryStore(path);
        assertEquals(entries,copy.data().groups().get("wood"));
        assertTrue(copy.data().favorites().contains(log.id()));
        assertEquals(List.of(log.id(),"minecraft:stone"),copy.data().recent());
        copy.delete("Wood");
        assertTrue(new BlockLibraryStore(path).data().groups().isEmpty());
        assertEquals(entries,store.data().groups().get("Wood"));
        assertThrows(IOException.class,()->store.favorite("minecraft:stone"));
        assertThrows(IllegalArgumentException.class,()->new BlockLibraryStore.Choice(log,101));
    }

    @Test void corruptDataIsNeverReplaced() throws IOException {
        var path = root.resolve("library.json");
        Files.writeString(path,"{");
        assertThrows(IOException.class,()->new BlockLibraryStore(path));
        assertEquals("{",Files.readString(path));
    }
}
