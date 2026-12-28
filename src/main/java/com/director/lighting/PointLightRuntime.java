package com.director.lighting;

import com.director.mixin.accessor.LightWorldRendererAccessor;
import com.director.timeline.model.TimelineModel;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.chunk.ChunkRenderData;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.ChunkSectionPos;
import java.util.List;

/** Live entity lighting and batched terrain lighting have separate immutable snapshots. */
public final class PointLightRuntime {
    private static final LightBuildSnapshots builds = new LightBuildSnapshots();
    private static ClientWorld world;
    private static final LightTerrainRefresh refresh = new LightTerrainRefresh(builds);
    private static long sampleNanos,pendingSince;
    private static int rebuiltSections;
    /** DIR-072-03: Separate logic sampling cache from per-frame runtime flush/maintenance. */
    private static TimelineModel cachedModel;
    private static boolean lightModelDirty = true;
    private static boolean cachedLogicValid = false;
    private static int cachedTimeBits = 0;
    private static long cachedProjectRevision = Long.MIN_VALUE;
    private static long cachedEditRevision = Long.MIN_VALUE;
    private static long cachedActorEditRevision = Long.MIN_VALUE;
    private static long cachedWorldSessionGen = Long.MIN_VALUE;
    private static boolean cachedHasAttachments = false;
    private static List<PointLight> cachedResolvedLights = List.of();
    private static long logicalSampleCount = 0L;
    private static long logicCacheHitCount = 0L;
    private static final TimelineModel.ModelChangeListener LIGHT_MODEL_LISTENER = changeType -> {
        if ("marker_added".equals(changeType) || "marker_removed".equals(changeType)) {
            return;
        }
        lightModelDirty = true;
    };
    public record Diagnostics(int lights,int sections,double sampleMillis,double pendingMillis) {}
    public static Diagnostics diagnostics() {
        return new Diagnostics(refresh.requested().size(),rebuiltSections,sampleNanos/1e6,
                pendingSince==0?0:(System.nanoTime()-pendingSince)/1e6);
    }
    public static long logicalSampleCount() { return logicalSampleCount; }
    public static long logicCacheHitCount() { return logicCacheHitCount; }
    public static void invalidateLogicCache() { cachedLogicValid = false; lightModelDirty = true; }
    private PointLightRuntime() {}
    public static LightBuildSnapshots buildSnapshots() { return builds; }
    public static int sample(int vanilla, double x, double y, double z) {
        return PointLightSampler.packed(builds.sampling(refresh.requested()), vanilla, x, y, z);
    }
    public static boolean hasLights() {
        return builds.sampling(refresh.requested()).stream().anyMatch(light -> light.enabled() && light.brightness() > 0);
    }
    static TimelineModel cachedModelForTest() { return cachedModel; }
    private static void bindModelListener(TimelineModel model) {
        if (cachedModel == model) return;
        if (cachedModel != null) cachedModel.removeModelChangeListener(LIGHT_MODEL_LISTENER);
        cachedModel = model;
        if (cachedModel != null) cachedModel.addModelChangeListener(LIGHT_MODEL_LISTENER);
        cachedLogicValid = false;
        lightModelDirty = true;
    }
    /**
     * DIR-072-03 Part A: Incremental logic evaluation separated from runtime maintenance.
     * Reuses resolved lights when time, model, revisions, world session, and attachments are unchanged.
     */
    static List<PointLight> evaluateLightsIncremental(TimelineModel model, boolean worldAvailable) {
        bindModelListener(model);
        if (!worldAvailable || model == null) {
            cachedLogicValid = false;
            cachedHasAttachments = false;
            cachedResolvedLights = List.of();
            return List.of();
        }
        float time = model.getCurrentTime();
        int timeBits = Float.floatToIntBits(time);
        long projectRev = model.getProjectRevision();
        long lightRev = model.getLightEditRevision();
        long actorRev = model.getActorEditContextRevision();
        long worldGen = com.director.client.WorldPlaySession.currentGeneration();
        // DIR-072-R02: Attached lights depend on live actor preview entity transforms/async spawns
        // and camera snapshots even while paused, so never skip re-resolving when attachments exist.
        boolean attachmentMayMove = cachedHasAttachments;
        if (cachedLogicValid && !lightModelDirty && !attachmentMayMove
                && timeBits == cachedTimeBits
                && projectRev == cachedProjectRevision
                && lightRev == cachedEditRevision
                && actorRev == cachedActorEditRevision
                && worldGen == cachedWorldSessionGen) {
            logicCacheHitCount++;
            return cachedResolvedLights;
        }
        logicalSampleCount++;
        List<PointLight> sampled = LightTimelineSampler.sample(model, time);
        List<PointLight> resolved;
        boolean hasAttachments = false;
        if (sampled.isEmpty()) {
            resolved = List.of();
        } else {
            var out = new java.util.ArrayList<PointLight>(sampled.size());
            for (var light : sampled) {
                if (light.rig() != null && light.rig().actorId() != null) hasAttachments = true;
                var attached = LightAttachments.resolve(model, light);
                if (attached != null) out.add(attached);
            }
            resolved = out.isEmpty() ? List.of() : List.copyOf(out);
        }
        cachedTimeBits = timeBits;
        cachedProjectRevision = projectRev;
        cachedEditRevision = lightRev;
        cachedActorEditRevision = actorRev;
        cachedWorldSessionGen = worldGen;
        cachedHasAttachments = hasAttachments;
        cachedResolvedLights = resolved;
        cachedLogicValid = true;
        lightModelDirty = false;
        return resolved;
    }
    public static void update(TimelineModel model) {
        long started=System.nanoTime();
        var client = MinecraftClient.getInstance();
        if (client == null) return;
        if (world != client.world) {
            world = client.world;
            refresh.reset();
            cachedLogicValid = false;
            lightModelDirty = true;
            pendingSince=0;rebuiltSections=0;
        }
        // Part A: Incremental logic evaluation
        List<PointLight> resolved = evaluateLightsIncremental(model, client.world != null);
        refresh.request(resolved);
        sampleNanos=System.nanoTime()-started;
        // Part B: Runtime maintenance ALWAYS runs (async job convergence & chunk rebuild scheduling)
        if(refresh.hasTerrainWork() && pendingSince==0) pendingSince=System.nanoTime();
        flush(client);
    }
    public static void clear() {
        // DIR-072-R03: Detach model listener and release static reference to prevent retention/stale events.
        bindModelListener(null);
        cachedLogicValid = false;
        lightModelDirty = true;
        cachedHasAttachments = false;
        cachedResolvedLights = List.of();
        sampleNanos = 0L;
        pendingSince = 0L;
        rebuiltSections = 0;
        refresh.request(List.of());
        var client = MinecraftClient.getInstance();
        if (client == null || client.world != world || client.world == null) {
            world = client == null ? null : client.world;
            refresh.reset();
        } else flush(client);
    }
    public static List<PointLight> visibleLights() { return refresh.requested(); }
    /** Called before export capture: newly dirtied terrain must be drawn at least once. */
    public static void onWorldRendered() {
        refresh.rendered();
        var client=MinecraftClient.getInstance();
        flush(client);
        if(pendingSince!=0 && client!=null && client.world!=null && client.worldRenderer!=null
                && !refresh.awaiting(settled(client))) pendingSince=0;
    }
    public static boolean awaitTerrain() {
        var client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.worldRenderer == null) return false;
        flush(client);
        return refresh.hasTerrainWork() && refresh.awaiting(settled(client));
    }
    private static boolean settled(MinecraftClient client) {
        if (builds.activeJobs() != 0 || !client.worldRenderer.isTerrainRenderComplete()) return false;
        // Sodium replaces vanilla BuiltChunkStorage with a 0-distance dummy (nullifyBuiltChunkStorage)
        // and routes isTerrainRenderComplete() to SodiumWorldRenderer directly.
        if (com.director.compat.SodiumRenderCompatState.isSodiumLoaded()) return true;
        // Vanilla's completion predicate omits running workers and unscheduled dirty sections.
        for (var chunk : client.worldRenderer.getBuiltChunks()) {
            if (chunk.needsRebuild()
                    && (chunk.getCurrentRenderData() != ChunkRenderData.HIDDEN || chunk.shouldBuild())) return false;
        }
        return true;
    }
    private static void flush(MinecraftClient client) {
        if (client == null || world == null || client.world != world || client.worldRenderer == null
                || !refresh.pending()) return;
        var changed = refresh.publish(settled(client));
        if (changed == null || changed.isEmpty()) return;
        rebuiltSections=0;
        var accessor = (LightWorldRendererAccessor) client.worldRenderer;
        var storage = accessor.director$getLightChunkStorage();
        boolean useSodiumPath = com.director.compat.SodiumRenderCompatState.isSodiumLoaded() || storage == null;
        if (!useSodiumPath) {
            // Vanilla: iterate resident sections once, including sections outside the current camera frustum.
            // Work stays bounded by render distance even for very long linear emitters.
            for (var chunk : storage.chunks) {
                long pos = chunk.getSectionPos();
                int x = ChunkSectionPos.unpackX(pos), y = ChunkSectionPos.unpackY(pos), z = ChunkSectionPos.unpackZ(pos);
                for (var bounds : changed) {
                    if (LightSectionBounds.intersects(bounds, x, y, z)) {
                        chunk.scheduleRebuild(false);
                        rebuiltSections++;
                        refresh.requireRender();
                        break;
                    }
                }
            }
        } else {
            // Sodium / Iris: Sodium keeps a 0-distance dummy BuiltChunkStorage (nullifyBuiltChunkStorage),
            // so schedule affected sections via WorldRenderer.scheduleChunkRender -> SodiumWorldRenderer.scheduleRebuildForChunk.
            var camBlock = client.gameRenderer != null && client.gameRenderer.getCamera() != null
                    ? client.gameRenderer.getCamera().getBlockPos()
                    : (client.player != null ? client.player.getBlockPos() : net.minecraft.util.math.BlockPos.ORIGIN);
            int vd = client.options != null ? Math.max(1, client.options.getClampedViewDistance()) : 12;
            int minSy = world.getBottomSectionCoord();
            int maxSy = world.getTopSectionCoord();
            rebuiltSections = scheduleSodiumSections(
                    changed,
                    camBlock.getX() >> 4, camBlock.getZ() >> 4, vd,
                    minSy, maxSy,
                    (sx, sy, sz) -> {
                        accessor.director$scheduleLightChunkRender(sx, sy, sz, false);
                        refresh.requireRender();
                    });
        }
    }

    @FunctionalInterface
    interface SectionRebuildSink {
        void schedule(int sectionX, int sectionY, int sectionZ);
    }

    /**
     * Computes unique affected section coordinates for Sodium chunk invalidation, clamped to the
     * active camera view distance and world height so even long line lights stay bounded.
     */
    static int scheduleSodiumSections(
            List<PointLightChanges.Bounds> changed,
            int camSectionX, int camSectionZ, int viewDistance,
            int minSectionY, int maxSectionY,
            SectionRebuildSink sink) {
        if (changed == null || changed.isEmpty() || sink == null) return 0;
        int minAllowedX = camSectionX - Math.max(1, viewDistance);
        int maxAllowedX = camSectionX + Math.max(1, viewDistance);
        int minAllowedZ = camSectionZ - Math.max(1, viewDistance);
        int maxAllowedZ = camSectionZ + Math.max(1, viewDistance);
        var scheduled = new java.util.HashSet<Long>();
        int count = 0;
        for (var b : changed) {
            int x0 = Math.max(minAllowedX, Math.floorDiv(b.minX() - 1, 16));
            int x1 = Math.min(maxAllowedX, Math.floorDiv(b.maxX() + 1, 16));
            int y0 = Math.max(minSectionY, Math.floorDiv(b.minY() - 1, 16));
            int y1 = Math.min(maxSectionY, Math.floorDiv(b.maxY() + 1, 16));
            int z0 = Math.max(minAllowedZ, Math.floorDiv(b.minZ() - 1, 16));
            int z1 = Math.min(maxAllowedZ, Math.floorDiv(b.maxZ() + 1, 16));
            for (int sx = x0; sx <= x1; sx++) {
                for (int sy = y0; sy <= y1; sy++) {
                    for (int sz = z0; sz <= z1; sz++) {
                        if (scheduled.add(ChunkSectionPos.asLong(sx, sy, sz))) {
                            sink.schedule(sx, sy, sz);
                            count++;
                        }
                    }
                }
            }
        }
        return count;
    }
}
