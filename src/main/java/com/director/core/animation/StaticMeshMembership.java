package com.director.core.animation;

import com.director.core.container.visibility.BlockVisualStateManager.RenderEntry;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkSectionPos;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import com.director.core.container.visibility.ClientSectionInvalidation;
import java.util.*;

/** Exact membership, independent of hash collisions and per-frame RenderEntry identities. */
final class StaticMeshMembership {
    /** Keep draw order while avoiding one boxed section key per block. */
    static final class Groups extends Long2ObjectLinkedOpenHashMap<List<RenderEntry>> {
        void addEntry(RenderEntry entry) {
            long section = ClientSectionInvalidation.section(entry.pos());
            var entries = get(section);
            if (entries == null) {
                entries = new ArrayList<>();
                put(section, entries);
            }
            entries.add(entry);
        }
    }

    /** Per-pass index. Only sections shared by multiple clips need a combined mask. */
    static final class Handled {
        private final Long2ObjectOpenHashMap<Set<BlockPos>> single = new Long2ObjectOpenHashMap<>();
        private final Long2ObjectOpenHashMap<BitSet> shared = new Long2ObjectOpenHashMap<>();

        void include(StaticMeshMembership membership, long section) {
            var members = membership.positions.get(section);
            var mask = shared.get(section);
            if (mask == null) {
                var first = single.putIfAbsent(section, members);
                if (first == null || first == members) return;
                single.remove(section);
                mask = new BitSet(4096);
                for (var pos : first) mask.set(localIndex(pos));
                shared.put(section, mask);
            }
            for (var pos : members) mask.set(localIndex(pos));
        }

        boolean contains(BlockPos pos) {
            long section = ClientSectionInvalidation.section(pos);
            var members = single.get(section);
            if (members != null) return members.contains(pos);
            var mask = shared.get(section);
            return mask != null && mask.get(localIndex(pos));
        }

        private static int localIndex(BlockPos pos) {
            return ((pos.getX() & 15) << 8) | ((pos.getY() & 15) << 4) | (pos.getZ() & 15);
        }
    }

    private final Map<Long, Set<BlockPos>> positions = new HashMap<>();
    StaticMeshMembership(Map<Long, List<RenderEntry>> groups) {
        groups.forEach((section, entries) -> positions.put(section, members(entries)));
    }

    private static Set<BlockPos> members(List<RenderEntry> entries) {
        var result = new HashSet<BlockPos>();
        for (var entry : entries) result.add(entry.pos());
        return result;
    }

    private boolean matchesSection(long section, List<RenderEntry> entries) {
        var old = positions.get(section);
        if (old == null || old.size() != entries.size()) return false;
        for (var entry : entries) if (!old.contains(entry.pos())) return false;
        return true;
    }

    boolean matches(Map<Long, List<RenderEntry>> groups) {
        if (positions.size() != groups.size()) return false;
        for (var group : groups.entrySet())
            if (!matchesSection(group.getKey(), group.getValue())) return false;
        return true;
    }

    // The assembly view includes blocks that are not eligible for the solid GPU layer.
    // Their state can still affect face culling and ambient occlusion in a neighboring mesh.
    <T> LongOpenHashSet update(Map<Long, List<RenderEntry>> groups,
                             Map<BlockPos, T> previous, Map<BlockPos, T> current) {
        var dirty = new LongOpenHashSet();
        var keys = positions.keySet().iterator();
        while (keys.hasNext()) {
            long section = keys.next();
            if (!groups.containsKey(section)) {
                dirty.add(section);
                keys.remove();
            }
        }
        for (var group : groups.entrySet()) {
            if (matchesSection(group.getKey(), group.getValue())) continue;
            dirty.add(group.getKey().longValue());
            positions.put(group.getKey(), members(group.getValue()));
        }
        int retained = 0;
        for (var entry : current.entrySet()) {
            var pos = entry.getKey();
            T old = previous.get(pos);
            if (old != null) retained++;
            if (!Objects.equals(old, entry.getValue())) markNeighbors(dirty, pos);
        }
        // Snapshots contain only non-null states. Skip the reverse scan for pure additions.
        if (retained != previous.size()) {
            for (var pos : previous.keySet())
                if (!current.containsKey(pos)) markNeighbors(dirty, pos);
        }
        return dirty;
    }

    private static void markNeighbors(LongOpenHashSet dirty, BlockPos pos) {
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        for (int sx = (x - 1) >> 4; sx <= (x + 1) >> 4; sx++)
            for (int sy = (y - 1) >> 4; sy <= (y + 1) >> 4; sy++)
                for (int sz = (z - 1) >> 4; sz <= (z + 1) >> 4; sz++)
                    dirty.add(ChunkSectionPos.asLong(sx, sy, sz));
    }
}
