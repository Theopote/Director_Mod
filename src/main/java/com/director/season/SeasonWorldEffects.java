package com.director.season;

import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.season.TimelineSeasonController;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared render-time season progress and capture barrier.
 * Column dirty notes may arrive from the server thread (chunk packets / visibility writes)
 * while the render thread flushes — the dirty set must be concurrency-safe.
 */
public final class SeasonWorldEffects {
    private static int settleFrames;
    /** Suppress invalidate work during session clear / owned restores (DIR-036). */
    private static volatile boolean suppressExternalInvalidate;
    /** Prevents nested flush; notes may still enqueue for the next drain. */
    private static boolean flushing;
    /** Coalesced XZ columns that need geometry refresh; flushed once per tick. */
    private static final Set<Long> dirtyColumns = ConcurrentHashMap.newKeySet();

    private SeasonWorldEffects() {}

    public static Vec3d cameraPosition(MinecraftClient client) {
        var runtime = CameraRuntime.getInstance();
        if (runtime.isTimelineOwner()) return runtime.getCurrentSample().position();
        return client.gameRenderer.getCamera().getPos();
    }

    public static int loadedChunkStamp(ClientWorld world, BlockPos pos, int radius) {
        int hash = 1, cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
        for (int x = cx - radius; x <= cx + radius; x++)
            for (int z = cz - radius; z <= cz + radius; z++)
                hash = 31 * hash + (world.getChunkManager().isChunkLoaded(x, z) ? 1 : 0);
        return hash;
    }

    public static void terrainChanged() {
        settleFrames = 2;
    }

    /**
     * Hot path from chunk writes: only enqueue a column. Never invalidate/write synchronously
     * (DIR-036-01/02 regression from per-write season hooks).
     */
    public static void noteExternalBlockWrite(BlockPos pos) {
        if (pos == null || suppressExternalInvalidate) {
            return;
        }
        dirtyColumns.add(packColumn(pos.getX(), pos.getZ()));
    }

    /**
     * Explicit, safe notification (tests / controlled callers). Still no world writes here.
     */
    public static void notifyExternalBlockChange(BlockPos pos) {
        noteExternalBlockWrite(pos);
        flushDirtyColumns();
        terrainChanged();
    }

    private static void flushDirtyColumns() {
        if (dirtyColumns.isEmpty() || suppressExternalInvalidate || flushing) {
            return;
        }
        // Drain atomically: ConcurrentHashMap keySet never throws CME under concurrent noteExternalBlockWrite.
        // Do not suppress notes during drain — server visibility must still enqueue for the next tick.
        Set<Long> batch = new HashSet<>(Math.max(16, dirtyColumns.size()));
        dirtyColumns.removeIf(batch::add);
        if (batch.isEmpty()) {
            return;
        }
        flushing = true;
        try {
            for (long column : batch) {
                BlockPos pos = new BlockPos(unpackX(column), 0, unpackZ(column));
                SeasonSnowManager.get().invalidateColumn(pos);
                WaterFreezeManager.get().invalidateColumn(pos);
            }
            com.director.timeline.playback.weather.WeatherParticleController.getInstance()
                    .invalidateGroundCache();
            terrainChanged();
        } finally {
            flushing = false;
        }
    }

    public static void tick() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.gameRenderer == null) return;
        long t0 = System.nanoTime();
        int dirtyBefore = dirtyColumns.size();
        flushDirtyColumns();
        SeasonPerfStats.get().dirtyColumnsFlushed.addAndGet(Math.max(0, dirtyBefore - dirtyColumns.size()));
        Vec3d pos = cameraPosition(client);
        var snow = SeasonSnowManager.get();
        var ice = WaterFreezeManager.get();
        boolean work = snow.hasPendingWork() || ice.hasPendingWork();
        // DIR-041-05: evaluate virtual ice BEFORE virtual snow so frozen water surfaces
        // immediately act as logical snow support surfaces in the same tick.
        ice.tick(client.world, pos);
        snow.tick(client.world, pos);
        TimelineSeasonController.getInstance().flushRerender(false);
        if (work || snow.hasPendingWork() || ice.hasPendingWork()) terrainChanged();
        else if (settleFrames > 0 && settled(client)) settleFrames--;
        SeasonPerfStats.get().tickNanos.addAndGet(System.nanoTime() - t0);
        SeasonPerfStats.get().tickCount.incrementAndGet();
    }

    public static boolean awaitTerrain() {
        TimelineSeasonController.getInstance().flushRerender(true);
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null) return false;
        flushDirtyColumns();
        Vec3d pos = cameraPosition(client);
        // DIR-041-05 / DIR-042-05: ice first, then refresh actors if virtual ice changed while
        // settling, then snow (matches live preview order for export parity).
        long iceVersionBefore = WaterFreezeManager.get().iceDataVersion();
        WaterFreezeManager.get().tick(client.world, pos);
        if (SeasonBackend.isVirtual() && WaterFreezeManager.get().iceDataVersion() != iceVersionBefore) {
            try {
                com.director.actor.runtime.ActorRuntimeController.getInstance().update();
            } catch (Exception ignored) {
                // actor runtime may be inactive during isolated tests
            }
        }
        SeasonSnowManager.get().tick(client.world, pos);
        SeasonSnowManager.get().flushPendingApplications(client.world);
        return SeasonSnowManager.get().hasPendingWork() || WaterFreezeManager.get().hasPendingWork()
                || settleFrames > 0 || !settled(client);
    }

    private static boolean settled(MinecraftClient client) {
        if (com.director.lighting.PointLightRuntime.buildSnapshots().activeJobs() != 0
                || !client.worldRenderer.isTerrainRenderComplete()) return false;
        for (var chunk : client.worldRenderer.getBuiltChunks())
            if (chunk.needsRebuild() && (chunk.getCurrentRenderData()
                    != net.minecraft.client.render.chunk.ChunkRenderData.HIDDEN || chunk.shouldBuild()))
                return false;
        return true;
    }

    public static void clear() {
        suppressExternalInvalidate = true;
        dirtyColumns.clear();
        try {
            TimelineSeasonController.getInstance().clear();
            SeasonSnowManager.get().shutdown();
            WaterFreezeManager.get().clearAll();
            settleFrames = 0;
        } finally {
            suppressExternalInvalidate = false;
        }
    }

    /** Test/package: whether external invalidate is currently suppressed. */
    static boolean isExternalInvalidateSuppressed() {
        return suppressExternalInvalidate;
    }

    private static long packColumn(int x, int z) {
        return ((long) x << 32) ^ (z & 0xffffffffL);
    }

    private static int unpackX(long column) {
        return (int) (column >> 32);
    }

    private static int unpackZ(long column) {
        return (int) column;
    }
}
