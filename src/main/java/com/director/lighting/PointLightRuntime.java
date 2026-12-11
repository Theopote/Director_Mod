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
    public record Diagnostics(int lights,int sections,double sampleMillis,double pendingMillis) {}
    public static Diagnostics diagnostics() {
        return new Diagnostics(refresh.requested().size(),rebuiltSections,sampleNanos/1e6,
                pendingSince==0?0:(System.nanoTime()-pendingSince)/1e6);
    }
    private PointLightRuntime() {}
    public static LightBuildSnapshots buildSnapshots() { return builds; }
    public static int sample(int vanilla, double x, double y, double z) {
        return PointLightSampler.packed(builds.sampling(refresh.requested()), vanilla, x, y, z);
    }
    public static boolean hasLights() {
        return builds.sampling(refresh.requested()).stream().anyMatch(light -> light.enabled() && light.brightness() > 0);
    }
    public static void update(TimelineModel model) {
        long started=System.nanoTime();
        var client = MinecraftClient.getInstance();
        if (client == null) return;
        if (world != client.world) {
            world = client.world;
            refresh.reset();
            pendingSince=0;rebuiltSections=0;
        }
        refresh.request(client.world == null || model == null ? List.of()
                : LightTimelineSampler.sample(model, model.getCurrentTime()).stream()
                    .map(light -> LightAttachments.resolve(model,light)).filter(java.util.Objects::nonNull).toList());
        sampleNanos=System.nanoTime()-started;
        if(refresh.hasTerrainWork() && pendingSince==0) pendingSince=System.nanoTime();
        flush(client);
    }
    public static void clear() {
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
        var storage = ((LightWorldRendererAccessor) client.worldRenderer).director$getLightChunkStorage();
        if (storage == null) return; // New storage builds with the published snapshot when created.
        // Iterate resident sections once, including sections outside the current camera frustum.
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
    }
}
