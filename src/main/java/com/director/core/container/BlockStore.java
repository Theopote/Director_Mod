package com.director.core.container;

import com.director.core.container.visibility.ContainerBlockUpdateFlags;
import net.minecraft.block.BlockState;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.block.entity.BlockEntity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.ConcurrentHashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * BlockStore：用于存储一个容器中的全部原始方块快照：
 * - BlockState
 * - BlockEntity（NBT）
 * <p>
 * 可被 ContainerVisibilityService 与动画系统调用。
 * 
 * @author Director Team
 * @version 5.3
 */
public class BlockStore {

    public static class Entry {
        public BlockState state;
        public NbtCompound beNbt; // 可为空

        public Entry(BlockState state, NbtCompound beNbt) {
            this.state = state;
            this.beNbt = beNbt;
        }

        public Entry copy() {
            return new Entry(state, beNbt == null ? null : beNbt.copy());
        }
    }

    private final Map<BlockPos, Entry> data = new ConcurrentHashMap<>();
    private volatile long revision;

    /** Runtime snapshot-write version for client readiness proofs. */
    public long getRevision() { return revision; }

    public void clear() {
        if (!data.isEmpty()) {
            com.director.core.container.visibility.ClientSectionInvalidation.getInstance().invalidatePositions(data.keySet());
            data.clear();
            revision++;
        }
    }

    public boolean isEmpty() {
        return data.isEmpty();
    }

    public Map<BlockPos, Entry> raw() {
        return data;
    }

    /** 
     * 捕获某个 pos 当前世界中的方块 (state + be)
     */
    public void capture(World world, BlockPos pos) {
        if (world == null || pos == null || !isChunkLoaded(world, pos.getX() >> 4, pos.getZ() >> 4)) {
            return;
        }
        putCaptured(world, pos);
        revision++;
        com.director.core.container.visibility.ClientSectionInvalidation.getInstance().invalidateVisual(pos);
    }

    /** 
     * 恢复所有快照到世界
     */
    public void apply(net.minecraft.server.world.ServerWorld world) {
        if (world == null) {
            return;
        }

        // 缓存已处理的区块，避免重复加载造成卡顿放大
        java.util.Set<Long> ensuredChunks = new java.util.HashSet<>();

        for (Map.Entry<BlockPos, Entry> e : data.entrySet()) {
            BlockPos pos = e.getKey();
            Entry entry = e.getValue();

            // 确保区块已加载：容器在隐藏状态下会把世界方块写成 AIR 并落盘；
            // 若重启后直接“显示/释放”，这些区块可能尚未加载，若跳过就会导致方块无法归还。
            int chunkX = pos.getX() >> 4;
            int chunkZ = pos.getZ() >> 4;
            long chunkKey = (((long) chunkX) << 32) ^ (chunkZ & 0xffffffffL);
            if (!ensuredChunks.contains(chunkKey)) {
                ensuredChunks.add(chunkKey);
                try {
                    if (!world.getChunkManager().isChunkLoaded(chunkX, chunkZ)) {
                        // 强制加载（同步）
                        world.getChunk(chunkX, chunkZ);
                    }
                } catch (Exception ignored) {
                    // 若区块加载失败，则后续 setBlockState 也很可能无效，直接继续下一块
                }
            }

            if (!world.getChunkManager().isChunkLoaded(chunkX, chunkZ)) {
                continue; // 确实无法加载时，保底跳过
            }

            // DIR-040-02: never write season-temporary snow back as container base data.
            BlockState targetState = entry.state;
            if (targetState != null && com.director.season.SeasonComposition.rejectSnowAsContainerBase(pos, targetState)) {
                targetState = com.director.season.SeasonComposition.resolveSnowBaseline(pos);
            }
            if (targetState == null) {
                continue;
            }

            // 写回方块（SKIP_BLOCK_ADDED_CALLBACK：避免雕刻南瓜等触发 BlockPattern NPE）
            try {
                BlockState before = world.getBlockState(pos);
                world.setBlockState(pos, targetState, ContainerBlockUpdateFlags.BATCH);
                com.director.season.SeasonComposition.notifyBaseBlockCommitted(
                        pos, null, com.director.season.SeasonComposition.Side.SERVER, before, targetState);
            } catch (Exception writeError) {
                continue;
            }

            // 写回 BlockEntity
            if (entry.beNbt != null) {
                try {
                    BlockEntity newBe = world.getBlockEntity(pos);
                    if (newBe != null) {
                        BlockEntityNbtIO.restore(newBe, entry.beNbt, world.getRegistryManager());
                    }
                } catch (Exception ignored) {
                }
            }
        }
    }

    /**
     * 移除某个方块快照（容器删除方块时使用）
     */
    public void remove(BlockPos pos) {
        if (pos != null && data.remove(pos) != null) {
            revision++;
            com.director.core.container.visibility.ClientSectionInvalidation.getInstance().invalidateVisual(pos);
        }
    }

    /**
     * 获取方块快照
     */
    public Entry get(BlockPos pos) {
        return pos == null ? null : data.get(pos);
    }

    /**
     * 获取所有方块位置
     */
    public java.util.Collection<BlockPos> positions() {
        return data.keySet();
    }

    /**
     * 获取方块数量
     */
    public int size() {
        return data.size();
    }

    /**
     * Result of a batch world capture (DIR-048-03/04).
     * Existing store entries are never overwritten — they appear in {@link #alreadyPresent}.
     */
    public static final class CaptureBatchResult {
        private final Set<BlockPos> captured = new LinkedHashSet<>();
        private final Set<BlockPos> alreadyPresent = new LinkedHashSet<>();
        private final Set<BlockPos> missingChunk = new LinkedHashSet<>();
        private final Set<BlockPos> failed = new LinkedHashSet<>();

        public Set<BlockPos> captured() { return Collections.unmodifiableSet(captured); }
        public Set<BlockPos> alreadyPresent() { return Collections.unmodifiableSet(alreadyPresent); }
        public Set<BlockPos> missingChunk() { return Collections.unmodifiableSet(missingChunk); }
        public Set<BlockPos> failed() { return Collections.unmodifiableSet(failed); }
        public boolean isEmpty() {
            return captured.isEmpty() && alreadyPresent.isEmpty()
                    && missingChunk.isEmpty() && failed.isEmpty();
        }
    }

    /**
     * Capture snapshots for positions that are not already in this store.
     * Never overwrites an existing entry (protects hidden-container AIR from clobbering base data).
     * Does not force-load chunks.
     */
    public CaptureBatchResult captureNewFromWorld(java.util.Collection<BlockPos> positions, World world) {
        CaptureBatchResult result = new CaptureBatchResult();
        if (positions == null || positions.isEmpty() || world == null) {
            return result;
        }

        Set<Long> loadedChunks = new HashSet<>();
        Set<Long> missingChunks = new HashSet<>();
        List<BlockPos> written = new ArrayList<>();
        for (BlockPos pos : positions) {
            if (pos == null) {
                continue;
            }
            BlockPos stored = pos.toImmutable();
            if (data.containsKey(stored)) {
                result.alreadyPresent.add(stored);
                continue;
            }
            int chunkX = stored.getX() >> 4;
            int chunkZ = stored.getZ() >> 4;
            long chunkKey = (((long) chunkX) << 32) ^ (chunkZ & 0xffffffffL);
            if (!loadedChunks.contains(chunkKey)) {
                if (missingChunks.contains(chunkKey)) {
                    result.missingChunk.add(stored);
                    continue;
                }
                if (!isChunkLoaded(world, chunkX, chunkZ)) {
                    missingChunks.add(chunkKey);
                    result.missingChunk.add(stored);
                    continue;
                }
                loadedChunks.add(chunkKey);
            }
            try {
                written.add(putCaptured(world, stored));
                result.captured.add(stored);
            } catch (RuntimeException ex) {
                result.failed.add(stored);
            }
        }
        if (!written.isEmpty()) {
            revision++;
            com.director.core.container.visibility.ClientSectionInvalidation.getInstance().invalidatePositions(written);
        }
        return result;
    }

    /**
     * Batch capture that never overwrites existing snapshots (DIR-048-04).
     * Prefer {@link #captureNewFromWorld} when the caller needs the result breakdown.
     */
    public void addAllFromWorld(java.util.Collection<BlockPos> positions, World world) {
        captureNewFromWorld(positions, world);
    }

    /**
     * 写入一整批快照后只失效被写入的 section 一次。
     */
    public void addAll(Map<BlockPos, Entry> entries) {
        if (entries == null || entries.isEmpty()) return;
        List<BlockPos> written = new ArrayList<>(entries.size());
        for (Map.Entry<BlockPos, Entry> entry : entries.entrySet()) {
            BlockPos pos = entry.getKey();
            Entry value = entry.getValue();
            if (pos == null || value == null) continue;
            BlockPos stored = pos.toImmutable();
            data.put(stored, value);
            written.add(stored);
        }
        if (written.isEmpty()) return;
        revision++;
        com.director.core.container.visibility.ClientSectionInvalidation.getInstance().invalidatePositions(written);
    }

    private BlockPos putCaptured(World world, BlockPos pos) {
        BlockState raw = world.getBlockState(pos);
        // DIR-037-03 / DIR-040-02: never bake season-owned temporary snow/ice into container base snapshots.
        com.director.season.SeasonComposition.Side side = world.isClient()
                ? com.director.season.SeasonComposition.Side.CLIENT
                : com.director.season.SeasonComposition.Side.SERVER;
        BlockState state = com.director.season.SeasonComposition.baseStateForCapture(world, pos, raw, null, side);
        // C.2-F: ClientWorld 的箱子/木桶/熔炉/潜影盒不含服务端真实物品栏 NBT；
        // 若在客户端捕获了非空但空的 {} NBT，会导致服务端隐藏前误判已有快照而跳过捕获，从而永久丢失物品！
        // 因此仅在服务端（!world.isClient()）捕获权威 BlockEntity NBT。
        BlockEntity blockEntity = (!world.isClient() && state == raw) ? world.getBlockEntity(pos) : null;
        NbtCompound nbt = blockEntity != null ? BlockEntityNbtIO.capture(world, blockEntity) : null;
        BlockPos stored = pos.toImmutable();
        data.put(stored, new Entry(state, nbt));
        return stored;
    }

    private static boolean isChunkLoaded(World world, int chunkX, int chunkZ) {
        if (world instanceof net.minecraft.server.world.ServerWorld serverWorld) {
            return serverWorld.getChunkManager().isChunkLoaded(chunkX, chunkZ);
        }
        return world.getChunkManager().getChunk(chunkX, chunkZ) != null;
    }

    /**
     * 添加方块快照（v5.3新增，使用 Entry）
     */
    public void add(BlockPos pos, Entry entry) {
        if (pos == null || entry == null) {
            return;
        }
        data.put(pos.toImmutable(), entry);
        revision++;
        com.director.core.container.visibility.ClientSectionInvalidation.getInstance().invalidateVisual(pos);
    }

    /**
     * 是否包含指定方块（兼容旧代码）
     */
    public boolean contains(BlockPos pos) {
        return pos != null && data.containsKey(pos);
    }
}
