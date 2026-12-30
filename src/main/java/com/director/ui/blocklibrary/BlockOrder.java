package com.director.ui.blocklibrary;

import com.director.core.voxel.VoxelStructure.State;
import java.util.*;

/** Ordered picker draft; the weight travels with the selected block. */
final class BlockOrder {
    static void move(Map<String,State> draft,String source,String destination) {
        if (source.equals(destination) || !draft.containsKey(source) || !draft.containsKey(destination)) return;
        var items = new ArrayList<>(draft.values());
        int index = items.indexOf(draft.get(destination));
        items.remove(draft.get(source));
        items.add(index,draft.get(source));
        rebuild(draft,items);
    }

    static void reverse(Map<String,State> draft) {
        var items = new ArrayList<>(draft.values());
        Collections.reverse(items);
        rebuild(draft,items);
    }

    static <T> boolean replace(Map<String,State> draft,Map<String,T> weights,String old,State value) {
        if (!draft.containsKey(old) || !old.equals(value.id()) && draft.containsKey(value.id())) return false;
        var items = new ArrayList<>(draft.values());
        items.set(items.indexOf(draft.get(old)),value);
        if (!old.equals(value.id())) {
            weights.remove(value.id());
            if (weights.containsKey(old)) weights.put(value.id(),weights.remove(old));
        }
        rebuild(draft,items);
        return true;
    }

    private static void rebuild(Map<String,State> draft,List<State> items) {
        draft.clear();
        for (var item : items) draft.put(item.id(),item);
    }
}
