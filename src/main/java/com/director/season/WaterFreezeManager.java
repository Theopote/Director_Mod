package com.director.season;

import com.director.timeline.playback.season.SeasonSample;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.Heightmap;
import java.util.*;

/** Client-thread, bounded surface scanning. No world reads or writes run on a worker. */
public final class WaterFreezeManager {
    private static final WaterFreezeManager INSTANCE = new WaterFreezeManager();
    private static final int RADIUS = 128, BUDGET = 1024;
    private final Map<BlockPos, BlockState> originalWaterStates = new LinkedHashMap<>();
    private final Map<BlockPos, BlockState> ownedIceStates = new HashMap<>();
    private final List<BlockPos> candidates = new ArrayList<>();
    private SeasonSample lastSample;
    private ClientWorld ownerWorld;
    private BlockPos center;
    private int evaluationCursor, remainingEvaluations, chunkStamp;
    private final SeasonScanWindow scanWindow = new SeasonScanWindow(RADIUS);
    private WaterFreezeManager() {}
    public static WaterFreezeManager get() { return INSTANCE; }
    public void onSeasonSampleUpdated(SeasonSample sample) { applySeasonSample(sample); }
    public void onSeasonSampleChanged(SeasonSample sample) { applySeasonSample(sample); }
    public void applySeasonSample(SeasonSample sample) {
        float before = coverage();
        SeasonSample next = sample == null ? null : sample.copy();
        // DIR-035-01: identical freeze targets must not restart evaluation work.
        if (Objects.equals(lastSample, next)) {
            return;
        }
        lastSample = next;
        if (coverage() <= .01f) { restoreOwned(); remainingEvaluations = 0; }
        else if (before != coverage()) remainingEvaluations = candidates.size();
    }

    /**
     * DIR-035-02 / DIR-036: mark a column dirty after external terrain edits.
     * Must not write blocks here — writes from invalidate re-entered setBlockState and
     * could ConcurrentModification during close (DIR-036-02).
     * Must not drop owned ice / original water without restore — that orphaned ice in
     * container regions (DIR-036-01).
     */
    public void invalidateColumn(BlockPos pos) {
        if (pos == null || applyingFreezeBlocks) {
            return;
        }
        scanWindow.invalidate(pos);
        // Keep ownedIceStates / originalWaterStates; clearAll/restoreOwned handles session exit.
        remainingEvaluations = candidates.size();
    }

    /** Package/test: whether ice ownership is retained for a surface key. */
    boolean hasOwnedIceForTest(BlockPos surface) {
        return ownedIceStates.containsKey(surface);
    }

    /** Package/test: seed owned ice without world writes. */
    void putOwnedIceForTest(BlockPos surface, BlockState originalWater, BlockState ice) {
        originalWaterStates.put(surface.toImmutable(), originalWater);
        ownedIceStates.put(surface.toImmutable(), ice);
        if (!candidates.contains(surface)) {
            candidates.add(surface.toImmutable());
        }
    }

    private boolean applyingFreezeBlocks;
    private float coverage() {
        return lastSample != null && lastSample.enabled && Float.isFinite(lastSample.freezeStrength)
                ? Math.max(0, Math.min(.92f, lastSample.freezeStrength)) : 0;
    }

    public boolean ownsPosition(BlockPos pos) {
        return pos != null && ownedIceStates.containsKey(pos);
    }

    public BlockState sessionOriginalState(BlockPos pos) {
        return pos == null ? null : originalWaterStates.get(pos);
    }

    /**
     * Container base write hook. Safe only on the client thread; server callers must use
     * {@link SeasonWorldEffects#noteExternalBlockWrite} via {@link SeasonComposition#notifyBaseBlockCommitted}.
     */
    public void onBaseBlockCommitted(BlockPos pos) {
        if (pos == null) {
            return;
        }
        net.minecraft.client.MinecraftClient client = MinecraftClient.getInstance();
        if (client != null && !client.isOnThread()) {
            SeasonWorldEffects.noteExternalBlockWrite(pos);
            return;
        }
        invalidateColumn(pos);
        if (ownerWorld == null || !ownedIceStates.containsKey(pos)) {
            return;
        }
        BlockState actual = ownerWorld.getBlockState(pos);
        if (actual.isOf(Blocks.WATER)) {
            remainingEvaluations = Math.max(remainingEvaluations, 1);
            if (!candidates.contains(pos)) {
                candidates.add(pos.toImmutable());
            }
            evaluate(pos);
        } else if (!actual.isOf(Blocks.ICE)) {
            ownedIceStates.remove(pos);
            originalWaterStates.remove(pos);
            candidates.remove(pos);
            SeasonComposition.diag("ice-release-base", pos, actual, null, null);
        }
    }
    public void tick(ClientWorld world, Vec3d cameraPos) {
        if (world == null || cameraPos == null) return;
        if (ownerWorld != world) { restoreOwned(); resetGeometry(); ownerWorld = world; }
        if (coverage() <= .01f) return;
        BlockPos pos = BlockPos.ofFloored(cameraPos);
        int stamp = SeasonWorldEffects.loadedChunkStamp(world, pos, 8);
        if (center == null || Math.floorDiv(pos.getX(),16) != Math.floorDiv(center.getX(),16) || Math.floorDiv(pos.getZ(),16) != Math.floorDiv(center.getZ(),16) || stamp != chunkStamp) {
            scanWindow.moveTo(pos,c->world.getChunkManager().isChunkLoaded(SeasonScanWindow.x(c)>>4,SeasonScanWindow.z(c)>>4));
            retireOutsideWindow();
            center = new BlockPos(Math.floorDiv(pos.getX(),16)*16+8,0,Math.floorDiv(pos.getZ(),16)*16+8);
            chunkStamp = stamp;
        }
        for (int n=0; n<BUDGET; n++) {
            Long column=scanWindow.poll();if(column==null)break;
            int x=SeasonScanWindow.x(column),z=SeasonScanWindow.z(column);
            if(!world.getChunkManager().isChunkLoaded(x>>4,z>>4))continue;
            scanWindow.visited(column);
            BlockPos surface=world.getTopPosition(Heightmap.Type.WORLD_SURFACE,new BlockPos(x,0,z)).down();
            BlockState state=world.getBlockState(surface);
            if(state.isOf(Blocks.WATER) && !originalWaterStates.containsKey(surface)) {
                originalWaterStates.put(surface,state);candidates.add(surface);evaluate(surface);
            }
        }
        for (int n=0; n<BUDGET && remainingEvaluations>0 && !candidates.isEmpty(); n++,remainingEvaluations--) {
            if (evaluationCursor>=candidates.size()) evaluationCursor=0;
            evaluate(candidates.get(evaluationCursor++));
        }
    }
    private void evaluate(BlockPos pos) {
        if (!ownerWorld.getChunkManager().isChunkLoaded(pos.getX()>>4,pos.getZ()>>4)) return;
        BlockState actual=ownerWorld.getBlockState(pos), owned=ownedIceStates.get(pos);
        // DIR-037: container/base took the cell — release without rewriting solids (no water↔ice flicker).
        if (owned != null && !actual.equals(owned) && !actual.isOf(Blocks.WATER) && !actual.isOf(Blocks.ICE)) {
            ownedIceStates.remove(pos);
            originalWaterStates.remove(pos);
            return;
        }
        if (owned != null && actual.isOf(Blocks.WATER)) {
            // Overlay was wiped (packet/hide); keep original water and re-apply if still freezing.
            ownedIceStates.remove(pos);
        }
        applyingFreezeBlocks = true;
        try {
            if (NoiseField.iceCoverage(pos)<coverage()) {
                if (actual.isOf(Blocks.WATER)) {
                    originalWaterStates.put(pos,actual);
                    BlockState ice=Blocks.ICE.getDefaultState();
                    ownerWorld.setBlockState(pos,ice,3); ownedIceStates.put(pos,ice);
                    SeasonComposition.diag("ice-place", pos, actual, ice, ice);
                }
            } else if (ownedIceStates.containsKey(pos)) {
                BlockState water = originalWaterStates.get(pos);
                if (water != null && actual.isOf(Blocks.ICE)) {
                    ownerWorld.setBlockState(pos, water, 3);
                    SeasonComposition.diag("ice-melt", pos, actual, water, water);
                }
                ownedIceStates.remove(pos);
            }
        } finally {
            applyingFreezeBlocks = false;
        }
    }
    private void restoreOwned() {
        if (ownerWorld != null) for (var e:ownedIceStates.entrySet()) {
            BlockPos pos=e.getKey();
            if (ownerWorld.getChunkManager().isChunkLoaded(pos.getX()>>4,pos.getZ()>>4)
                    && ownerWorld.getBlockState(pos).equals(e.getValue()))
                ownerWorld.setBlockState(pos,originalWaterStates.get(pos),3);
        }
        ownedIceStates.clear();
    }
    private void retireOutsideWindow() {
        Iterator<BlockPos> it=candidates.iterator();
        while(it.hasNext()) {
            BlockPos pos=it.next();
            if(scanWindow.contains(pos) && ownerWorld.getChunkManager().isChunkLoaded(pos.getX()>>4,pos.getZ()>>4))continue;
            BlockState owned=ownedIceStates.remove(pos),original=originalWaterStates.remove(pos);
            if(owned!=null && ownerWorld.getChunkManager().isChunkLoaded(pos.getX()>>4,pos.getZ()>>4)
                    && ownerWorld.getBlockState(pos).equals(owned))ownerWorld.setBlockState(pos,original,3);
            it.remove();
        }
        evaluationCursor=0;remainingEvaluations=candidates.size();
    }
    private void resetGeometry() { originalWaterStates.clear(); candidates.clear(); center=null; scanWindow.clear(); evaluationCursor=0; remainingEvaluations=0; }
    public boolean hasPendingWork() { return coverage()>.01f && (center==null || scanWindow.pending() || remainingEvaluations>0); }
    public void clearAll() { lastSample=null; restoreOwned(); resetGeometry(); ownerWorld=null; }
    /** World unload is reusable; there is no permanently closed singleton executor. */
    public void shutdown() { clearAll(); }
    public void tick() { var mc=MinecraftClient.getInstance(); if(mc!=null && mc.world!=null && mc.player!=null) tick(mc.world,mc.player.getEntityPos()); }
}
