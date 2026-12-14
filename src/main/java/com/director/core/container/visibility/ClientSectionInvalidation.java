package com.director.core.container.visibility;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkSectionPos;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;

/** Client-side proofs of unchanged section data/visual state. Does not retain worlds per entry. */
public final class ClientSectionInvalidation {
    private static final ClientSectionInvalidation INSTANCE = new ClientSectionInvalidation();
    private static final int MAX_SECTIONS = 8192;
    private final Map<Long, Object> tokens = new LinkedHashMap<>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, Object> eldest) {
            return size() > MAX_SECTIONS;
        }
    };
    private final Map<Long, Long> sectionEpochs = new HashMap<>();
    private Object world;
    private long revision;
    /** 全表清空或换世界时推进。每个容器指纹都混入它，所以一次全局失效仍会让全部预览失效。 */
    private long fullEpoch;

    public static ClientSectionInvalidation getInstance() { return INSTANCE; }

    public synchronized long revision() { return revision; }

    public synchronized void reset(Object currentWorld) {
        world = currentWorld;
        tokens.clear();
        sectionEpochs.clear();
        fullEpoch = ++revision;
    }

    public synchronized Object token(Object currentWorld, long section) {
        if (currentWorld == null) return null;
        if (world != currentWorld) reset(currentWorld);
        return tokens.computeIfAbsent(section, key -> new Object());
    }

    public synchronized boolean unchanged(Object currentWorld, long section, Object token) {
        return token != null && world == currentWorld && tokens.get(section) == token;
    }

    public synchronized void invalidate(Object currentWorld, long section) {
        if (currentWorld == null || world != currentWorld) return;
        tokens.remove(section);
        // Wake stationary previews too, including proofs conservatively evicted from the LRU.
        recordEpoch(section, ++revision);
    }

    public void invalidateBlock(Object currentWorld, BlockPos pos) {
        // A face or AO sample can cross several axes at a section edge or corner.
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        invalidateRegion(currentWorld, (x - 1) >> 4, (x + 1) >> 4,
                (y - 1) >> 4, (y + 1) >> 4, (z - 1) >> 4, (z + 1) >> 4);
    }

    public synchronized void invalidateVisual(BlockPos pos) {
        if (world == null || pos == null) return;
        long section = section(pos);
        tokens.remove(section);
        recordEpoch(section, ++revision);
    }

    /** 一批写入只推进一次 revision，并且只丢掉这些坐标所在的 section 证明。 */
    public synchronized void invalidatePositions(Iterable<BlockPos> positions) {
        if (world == null || positions == null) return;
        HashSet<Long> sections = new HashSet<>();
        for (BlockPos pos : positions) {
            if (pos != null) sections.add(section(pos));
        }
        if (sections.isEmpty()) return;
        long epoch = ++revision;
        for (long section : sections) {
            tokens.remove(section);
            recordEpoch(section, epoch);
        }
    }

    public synchronized void invalidateAllVisual() {
        if (world == null) return;
        tokens.clear();
        sectionEpochs.clear();
        fullEpoch = ++revision;
    }

    public void invalidateChunk(Object currentWorld, int x, int z, int bottom, int top) {
        if (bottom < top) invalidateRegion(currentWorld, x, x, bottom, top - 1, z, z);
    }

    public void invalidateChunkAndNeighbors(Object currentWorld, int x, int z, int bottom, int top) {
        if (bottom < top) invalidateRegion(currentWorld, x - 1, x + 1, bottom, top - 1, z - 1, z + 1);
    }

    public void invalidateLighting(Object currentWorld, int x, int y, int z) {
        invalidateRegion(currentWorld, x - 1, x + 1, y - 1, y + 1, z - 1, z + 1);
    }

    // Inclusive bounds in section coordinates. Publish the whole change under one lock.
    private synchronized void invalidateRegion(Object currentWorld, int minX, int maxX,
            int minY, int maxY, int minZ, int maxZ) {
        if (currentWorld == null || world != currentWorld) return;
        long epoch = ++revision;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int y = minY; y <= maxY; y++) {
                    long section = ChunkSectionPos.asLong(x, y, z);
                    tokens.remove(section);
                    recordEpoch(section, epoch);
                }
            }
        }
    }

    /** 容器或遮挡输入占用的 section。顺序必须稳定，所以调用方应先排序。 */
    public synchronized long fingerprint(long[] sections) {
        long hash = fullEpoch;
        if (sections == null) return hash;
        for (long section : sections) {
            hash = mix(hash, section);
            Long epoch = sectionEpochs.get(section);
            hash = mix(hash, epoch == null ? 0L : epoch);
        }
        return hash;
    }

    public synchronized long fingerprintPositions(Collection<BlockPos> positions) {
        if (positions == null || positions.isEmpty()) return fingerprint(null);
        HashSet<Long> unique = new HashSet<>();
        for (BlockPos pos : positions) {
            if (pos != null) unique.add(section(pos));
        }
        long[] keys = new long[unique.size()];
        int index = 0;
        for (Long key : unique) keys[index++] = key;
        Arrays.sort(keys);
        return fingerprint(keys);
    }

    private void recordEpoch(long section, long epoch) {
        if (!sectionEpochs.containsKey(section) && sectionEpochs.size() >= MAX_SECTIONS) {
            // Dropping history alone could recreate a fingerprint that predates an edit.
            // Advance the global generation before compacting so every old proof expires.
            sectionEpochs.clear();
            tokens.clear();
            fullEpoch = ++revision;
        }
        sectionEpochs.put(section, epoch);
    }

    private static long mix(long hash, long value) {
        return hash ^ (value + 0x9E3779B97F4A7C15L + (hash << 6) + (hash >>> 2));
    }

    public static long section(BlockPos pos) {
        return ChunkSectionPos.asLong(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
    }
}
