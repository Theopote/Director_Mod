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

    @Test void editingOrderAndReplacingKeepsStatesAndWeights() {
        var draft = new LinkedHashMap<String,State>();
        var weights = new HashMap<String,Integer>();
        for (String id : List.of("a","b","c")) {
            draft.put(id,new State(id,Map.of()));
            weights.put(id,draft.size());
        }
        BlockOrder.move(draft,"a","c");
        assertEquals(List.of("b","c","a"),List.copyOf(draft.keySet()));
        BlockOrder.move(draft,"a","b");
        assertEquals(List.of("a","b","c"),List.copyOf(draft.keySet()));
        BlockOrder.reverse(draft);
        var log = new State("minecraft:oak_log",Map.of("axis","x"));
        assertTrue(BlockOrder.replace(draft,weights,"b",log));
        assertFalse(BlockOrder.replace(draft,weights,"a",log));
        assertEquals(List.of("c",log.id(),"a"),List.copyOf(draft.keySet()));
        assertEquals(log,draft.get(log.id()));
        assertEquals(List.of(3,2,1),draft.keySet().stream().map(weights::get).toList());
        assertFalse(weights.containsKey("b"));
        var rotated = new State(log.id(),Map.of("axis","y"));
        assertTrue(BlockOrder.replace(draft,weights,log.id(),rotated));
        assertEquals(rotated,draft.get(log.id()));
        assertEquals(2,weights.get(log.id()));
    }

    @Test void copyingCreatesIndependentNamesAndPreservesChoiceOrder() throws IOException {
        var path = root.resolve("groups.json");
        var library = new BlockLibraryStore(path);
        var original = "石".repeat(48);
        var items = List.of(new BlockLibraryStore.Choice(new State("test:z",Map.of("axis","x")),23),
                new BlockLibraryStore.Choice(new State("test:a",Map.of()),1));
        library.save(original,items);
        String first = library.copy(original,"副本");
        String second = library.copy(original,"副本");
        assertNotEquals(first,second);
        assertTrue(first.length()<=48 && second.length()<=48);
        library.delete(first);
        var restored = new BlockLibraryStore(path).data().groups();
        assertEquals(items,restored.get(original));
        assertEquals(items,restored.get(second));
        assertFalse(restored.containsKey(first));
    }
}
