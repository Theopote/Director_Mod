package com.director.lighting;

import com.director.client.debug.DirectorPerformanceDiagnostics;
import com.director.mixin.accessor.LightWorldRendererAccessor;
import com.director.timeline.model.TimelineModel;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.chunk.ChunkRenderData;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.ChunkSectionPos;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Live entity lighting and batched terrain lighting have separate immutable snapshots. */
public final class PointLightRuntime {
    private static final LightBuildSnapshots builds = new LightBuildSnapshots();
    private static ClientWorld world;
    private static final LightTerrainRefresh refresh = new LightTerrainRefresh(builds);
    private static long sampleNanos,pendingSince;
    private static int rebuiltSections;
    /** DIR-072-03 & Phase 2.10-G.2: Two-stage incremental sampling cache separated from runtime maintenance. */
    private static TimelineModel cachedModel;
    private static boolean lightModelDirty = true;
    private static boolean cachedLogicValid = false;
    private static int cachedTimeBits = 0;
    private static long cachedProjectRevision = Long.MIN_VALUE;
    private static long cachedEditRevision = Long.MIN_VALUE;
    private static long cachedActorEditRevision = Long.MIN_VALUE;
    private static long cachedWorldSessionGen = Long.MIN_VALUE;
    private static boolean cachedExportCoverage = false;
    private static boolean cachedHasAttachments = false;
    private static List<PointLight> cachedSampledLights = List.of();
    private static Map<UUID, LightAttachments.ResolvedPose> cachedAttachmentPoses = Map.of();
    private static List<PointLight> cachedResolvedLights = List.of();
    private static long logicalSampleCount = 0L;
    private static long timelineSampleCount = 0L;
    private static long logicCacheHitCount = 0L;
    private static long attachmentPoseSampleCount = 0L;
    private static long attachmentPoseReuseCount = 0L;
    private static long attachmentTransformCount = 0L;
    private static long lightCacheRebuildCount = 0L;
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
    public static long timelineSampleCount() { return timelineSampleCount; }
    public static long logicCacheHitCount() { return logicCacheHitCount; }
    public static long attachmentPoseSampleCount() { return attachmentPoseSampleCount; }
    public static long attachmentPoseReuseCount() { return attachmentPoseReuseCount; }
    public static long attachmentTransformCount() { return attachmentTransformCount; }
    public static long lightCacheRebuildCount() { return lightCacheRebuildCount; }
    public static void invalidateLogicCache() { cachedLogicValid = false; lightModelDirty = true; }
    private PointLightRuntime() {}
    public static LightBuildSnapshots buildSnapshots() { return builds; }
    public static int sample(int vanilla, double x, double y, double z) {
        return PointLightSampler.packed(builds.samplingPrepared(refresh.requestedPrepared()), vanilla, x, y, z);
    }
    public static boolean hasLights() {
        return builds.samplingPrepared(refresh.requestedPrepared()).hasActiveLights();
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
     * DIR-072-03 & Phase 2.10-G.2 Part A: Two-stage incremental logic evaluation separated from runtime maintenance.
     * <ul>
     *   <li>Stage 1 caches timeline light sampling ({@link LightTimelineSampler#sample}) independently of live attachment poses.</li>
     *   <li>Stage 2 deduplicates per-pass attachment target pose resolution (resolving each unique actor/camera at most once per pass)
     *       and compares resolved poses bit-for-bit against the previous evaluation, avoiding redundant transforms and cache rebuilds
     *       when attached actors/camera are stationary while updating immediately on any 1-ULP movement.</li>
     * </ul>
     */
    static List<PointLight> evaluateLightsIncremental(TimelineModel model, boolean worldAvailable) {
        return evaluateLightsIncremental(model, worldAvailable,
                LightAttachments.LIVE_POSE_RESOLVER, LightAttachments.isExportCoverageActive());
    }

    static List<PointLight> evaluateLightsIncremental(TimelineModel model, boolean worldAvailable,
                                                      LightAttachments.PoseResolver poseResolver,
                                                      boolean useExportCoverage) {
        bindModelListener(model);
        if (!worldAvailable || model == null) {
            cachedLogicValid = false;
            cachedHasAttachments = false;
            cachedSampledLights = List.of();
            cachedAttachmentPoses = Map.of();
            cachedResolvedLights = List.of();
            return List.of();
        }
        float time = model.getCurrentTime();
        int timeBits = Float.floatToIntBits(time);
        long projectRev = model.getProjectRevision();
        long lightRev = model.getLightEditRevision();
        long actorRev = model.getActorEditContextRevision();
        long worldGen = com.director.client.WorldPlaySession.currentGeneration();

        boolean stage1Hit = cachedLogicValid && !lightModelDirty
                && timeBits == cachedTimeBits
                && projectRev == cachedProjectRevision
                && lightRev == cachedEditRevision
                && worldGen == cachedWorldSessionGen;

        if (stage1Hit && !cachedHasAttachments && actorRev == cachedActorEditRevision) {
            logicCacheHitCount++;
            var diag = DirectorPerformanceDiagnostics.get();
            if (diag.isEnabled()) {
                diag.recordLightAttachmentStats(0, 0, 0, 0, false);
            }
            return cachedResolvedLights;
        }

        List<PointLight> sampled;
        boolean hasAttachments;
        logicalSampleCount++;
        if (stage1Hit) {
            sampled = cachedSampledLights;
            hasAttachments = cachedHasAttachments;
        } else {
            timelineSampleCount++;
            sampled = LightTimelineSampler.sample(model, time);
            hasAttachments = false;
            for (int i = 0; i < sampled.size(); i++) {
                PointLight light = sampled.get(i);
                if (light.rig() != null && light.rig().actorId() != null) {
                    hasAttachments = true;
                    break;
                }
            }
        }

        List<PointLight> resolved;
        int attachedCount = 0;
        int passPoseSamples = 0;
        int passPoseReuses = 0;
        int passTransforms = 0;
        boolean rebuilt = false;

        if (sampled.isEmpty()) {
            resolved = List.of();
            rebuilt = !cachedResolvedLights.isEmpty();
            cachedAttachmentPoses = Map.of();
        } else if (!hasAttachments) {
            resolved = sampled;
            rebuilt = !stage1Hit || !cachedAttachmentPoses.isEmpty();
            cachedAttachmentPoses = Map.of();
        } else {
            // Stage 2: Resolve each unique attachment target at most once in this evaluation pass.
            Map<UUID, LightAttachments.ResolvedPose> passPoses = new HashMap<>(4);
            boolean posesUnchanged = stage1Hit && (useExportCoverage == cachedExportCoverage);
            for (int i = 0; i < sampled.size(); i++) {
                PointLight light = sampled.get(i);
                UUID target = light.rig() != null ? light.rig().actorId() : null;
                if (target == null) continue;
                attachedCount++;
                LightAttachments.ResolvedPose pose = passPoses.get(target);
                if (pose == null) {
                    pose = poseResolver.resolve(model, target, useExportCoverage);
                    if (pose == null) pose = LightAttachments.ResolvedPose.ABSENT;
                    passPoses.put(target, pose);
                    passPoseSamples++;
                    if (posesUnchanged) {
                        LightAttachments.ResolvedPose prev = cachedAttachmentPoses.get(target);
                        if (prev == null || !pose.sameExact(prev)) {
                            posesUnchanged = false;
                        }
                    }
                } else {
                    passPoseReuses++;
                }
            }
            if (posesUnchanged && passPoses.size() == cachedAttachmentPoses.size()) {
                // Every sampled light and every unique attachment target's exact pose is bit-for-bit identical.
                cachedActorEditRevision = actorRev;
                logicCacheHitCount++;
                attachmentPoseSampleCount += passPoseSamples;
                attachmentPoseReuseCount += passPoseReuses;
                var diag = DirectorPerformanceDiagnostics.get();
                if (diag.isEnabled()) {
                    diag.recordLightAttachmentStats(attachedCount, passPoseSamples, passPoseReuses, 0, false);
                }
                return cachedResolvedLights;
            }
            var out = new java.util.ArrayList<PointLight>(sampled.size());
            for (int i = 0; i < sampled.size(); i++) {
                PointLight light = sampled.get(i);
                UUID target = light.rig() != null ? light.rig().actorId() : null;
                if (target == null) {
                    out.add(light);
                    continue;
                }
                LightAttachments.ResolvedPose pose = passPoses.get(target);
                if (pose != null && pose.present()) {
                    out.add(LightAttachments.transform(light, pose.x(), pose.y(), pose.z(), pose.yaw(), pose.pitch()));
                    passTransforms++;
                }
            }
            resolved = out.isEmpty() ? List.of() : List.copyOf(out);
            cachedAttachmentPoses = passPoses;
            rebuilt = true;
        }

        cachedTimeBits = timeBits;
        cachedProjectRevision = projectRev;
        cachedEditRevision = lightRev;
        cachedActorEditRevision = actorRev;
        cachedWorldSessionGen = worldGen;
        cachedExportCoverage = useExportCoverage;
        cachedHasAttachments = hasAttachments;
        cachedSampledLights = sampled;
        cachedResolvedLights = resolved;
        cachedLogicValid = true;
        lightModelDirty = false;
        attachmentPoseSampleCount += passPoseSamples;
        attachmentPoseReuseCount += passPoseReuses;
        attachmentTransformCount += passTransforms;
        if (rebuilt) {
            lightCacheRebuildCount++;
        }
        var diag = DirectorPerformanceDiagnostics.get();
        if (diag.isEnabled()) {
            diag.recordLightAttachmentStats(attachedCount, passPoseSamples, passPoseReuses, passTransforms, rebuilt);
        }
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
            cachedSampledLights = List.of();
            cachedAttachmentPoses = Map.of();
            cachedResolvedLights = List.of();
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
        cachedExportCoverage = false;
        cachedSampledLights = List.of();
        cachedAttachmentPoses = Map.of();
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
        var scheduled = new LongOpenHashSet();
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
