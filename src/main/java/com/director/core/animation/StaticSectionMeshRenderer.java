package com.director.core.animation;

import com.director.client.renderer.mesh.SectionGpuBufferCache;
import com.director.core.container.visibility.BlockVisualStateManager.RenderEntry;
import com.director.timeline.model.TimelineClip;
import net.minecraft.block.BlockState;
import net.minecraft.block.BlockRenderType;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.*;
import net.minecraft.client.util.BufferAllocator;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkSectionPos;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/** Persistent opaque, stationary overlay geometry; unsupported entries keep the native path. */
public final class StaticSectionMeshRenderer {
    private static org.joml.Matrix4f activeProjection;
    public static void setActiveProjection(org.joml.Matrix4f projection) {
        activeProjection = new org.joml.Matrix4f(projection);
    }
    private static final AtomicLong INVALIDATION = new AtomicLong();
    private static StaticSectionMeshRenderer instance;
    private final SectionGpuBufferCache gpu = new SectionGpuBufferCache(64L * 1024 * 1024);
    private final Map<TimelineClip, Assembly> assemblies = new LinkedHashMap<>(16, .75f, true);
    private Object world;
    private long epoch = -1, version;
    private int retainedPositions;
    private long hits, builds, lastLog;
    private long stableSince;
    private boolean failed;
    private long failureTime, failureRevision;
    private int failureAttempts;

    private static final class Assembly {
        Map<BlockPos, BlockState> states;
        final Map<Long, Mesh> meshes = new HashMap<>();
        final Map<Long, Object> lightTokens = new HashMap<>();
        StaticMeshMembership membership;
        final long version;
        Assembly(Map<BlockPos, BlockState> states, long version) { this.states = states; this.version = version; }
    }
    private record Material(TimelineClip clip, RenderLayer layer) {}
    // Negative indices retain only the required byte count after budget rejection.
    private record Mesh(SectionGpuBufferCache.Key key, int indices, int bytes) {}

    static long invalidationEpoch() { return INVALIDATION.get(); }

    public static void invalidate() { INVALIDATION.incrementAndGet(); }

    /** World renderer lifecycle callbacks run on the render thread, including disconnect. */
    public static void release() {
        invalidate();
        OcclusionSurfaceRenderer.clearCache();
        com.director.client.renderer.VoxelRenderer.clearCache();
        if (instance == null) return;
        try { instance.gpu.close(); }
        catch (RuntimeException failure) {
            org.slf4j.LoggerFactory.getLogger("DirectorSectionMeshes").warn("Could not release all cached GPU buffers", failure);
        } finally {
            instance.assemblies.clear(); instance.retainedPositions = 0;
            instance.world = null; instance.epoch = -1;
        }
    }

    static StaticMeshMembership.Handled draw(ClientWorld world, MatrixStack matrices, Collection<RenderEntry> entries,
            Map<TimelineClip, Map<BlockPos, BlockState>> states, Map<TimelineClip, WholeContainerRenderView> views,
            Set<BlockPos> excluded, Predicate<RenderEntry> stationaryOpaque) {
        if (IrisTerrainCompat.shaderPackInUse() || states.isEmpty()) return new StaticMeshMembership.Handled();
        if (instance == null) instance = new StaticSectionMeshRenderer();
        return instance.render(world, matrices, entries, states, views, excluded, stationaryOpaque);
    }

    private StaticMeshMembership.Handled render(ClientWorld currentWorld, MatrixStack matrices, Collection<RenderEntry> entries,
            Map<TimelineClip, Map<BlockPos, BlockState>> states, Map<TimelineClip, WholeContainerRenderView> views,
            Set<BlockPos> excluded, Predicate<RenderEntry> stationaryOpaque) {
        if (world != currentWorld) failureAttempts = 0;
        long currentEpoch = INVALIDATION.get();
        if (failed && (System.nanoTime() - failureTime >= retryDelayNanos(failureAttempts)
                || failureAttempts <= 1 && System.nanoTime() - failureTime >= 1_000_000_000L
                && com.director.core.container.visibility.ClientSectionInvalidation.getInstance().revision() != failureRevision)) {
            // Retry through the normal rebuild path, with a cooldown for persistent GPU failures.
            currentEpoch = INVALIDATION.incrementAndGet();
        }
        if (world != currentWorld || epoch != currentEpoch) {
            gpu.close(); assemblies.clear(); retainedPositions = 0;
            world = currentWorld; epoch = currentEpoch;
            stableSince = System.nanoTime(); failed = false;
        }
        // Do not repeatedly tessellate/upload while world restoration or lighting is still changing.
        if (failed || System.nanoTime() - stableSince < 100_000_000L) return new StaticMeshMembership.Handled();
        var groups = new LinkedHashMap<TimelineClip, StaticMeshMembership.Groups>();
        for (var entry : entries) {
            if (!stationaryOpaque.test(entry) || entry.clip() == null || excluded.contains(entry.pos())
                    || entry.clip().getAnimationConfigForEditing() == null || entry.clip().getAnimationConfigForEditing().isWholeContainer()
                    || !entry.visualState().shouldSuppressWorldRendering() || !entry.visualState().shouldWriteDepth()
                    || entry.blockState().getRenderType() != BlockRenderType.MODEL || entry.blockState().hasBlockEntity()
                    || !entry.blockState().getFluidState().isEmpty()
                    || RenderLayers.getBlockLayer(entry.blockState()) != BlockRenderLayer.SOLID) continue;
            groups.computeIfAbsent(entry.clip(), ignored -> new StaticMeshMembership.Groups()).addEntry(entry);
        }
        // Release clips that no longer contribute eligible geometry before admitting new meshes.
        for (var clip : new ArrayList<>(assemblies.keySet()))
            if (!groups.containsKey(clip)) remove(clip);
        var handled = new StaticMeshMembership.Handled();
        int built = 0;
        long deadline = System.nanoTime() + 2_000_000L;
        var layer = RenderLayer.getSolid();
        // Use the active pass matrices, including offline export cameras.
        var clipMatrix = new org.joml.Matrix4f(activeProjection != null ? activeProjection : new org.joml.Matrix4f())
                .mul(com.mojang.blaze3d.systems.RenderSystem.getModelViewMatrix())
                .mul(matrices.peek().getPositionMatrix());
        var frustum = new org.joml.FrustumIntersection(clipMatrix);
        for (var group : groups.entrySet()) {
            var clip = group.getKey();
            var snapshot = states.get(clip);
            if (snapshot == null || snapshot.size() > 1_000_000) {
                if (assemblies.containsKey(clip)) remove(clip);
                continue;
            }
            var assembly = assemblies.get(clip);
            int previousSize = assembly == null ? 0 : assembly.states.size();
            // get() moves the current clip to the end of the access-ordered LRU.
            while (retainedPositions - previousSize + snapshot.size() > 1_000_000
                    || (assembly == null && assemblies.size() >= 64))
                remove(assemblies.keySet().iterator().next());
            if (assembly == null) {
                assembly = new Assembly(snapshot, ++version);
                assembly.membership = new StaticMeshMembership(group.getValue());
                assemblies.put(clip, assembly);
            } else {
                var dirty = assembly.membership.update(group.getValue(), assembly.states, snapshot);
                for (long key : dirty) {
                    var obsolete = assembly.meshes.remove(key);
                    assembly.lightTokens.remove(key);
                    if (obsolete != null) gpu.invalidate(obsolete.key());
                }
                assembly.states = snapshot;
            }
            retainedPositions += snapshot.size() - previousSize;
            // Use current entries even for off-screen sections. Never retain old frame snapshots.
            for (var section : group.getValue().long2ObjectEntrySet()) {
                if (activeProjection != null && !sectionVisible(frustum, section.getLongKey())) {
                    // Suppress the native fallback too; it would redraw the culled section.
                    handled.include(assembly.membership, section.getLongKey());
                    continue;
                }
                var mesh = assembly.meshes.get(section.getLongKey());
                var invalidation = com.director.core.container.visibility.ClientSectionInvalidation.getInstance();
                if (mesh != null && !invalidation.unchanged(currentWorld, section.getLongKey(),
                        assembly.lightTokens.get(section.getLongKey()))) {
                    gpu.invalidate(mesh.key()); assembly.meshes.remove(section.getLongKey());
                    assembly.lightTokens.remove(section.getLongKey()); mesh = null;
                }
                if (mesh != null && mesh.indices() < 0) {
                    if (!gpu.hasCapacity(mesh.bytes())) continue;
                    mesh = null;
                }
                if (mesh != null && mesh.indices() > 0 && gpu.get(mesh.key()) == null) mesh = null;
                if (mesh == null) {
                    if (built >= 2 || built > 0 && System.nanoTime() >= deadline) continue;
                    Object beforeBuild = invalidation.token(currentWorld, section.getLongKey());
                    try {
                        mesh = build(clip, assembly, section.getLongKey(), section.getValue(), views.get(clip), layer);
                    } catch (RuntimeException failure) {
                        failed = true;
                        failureAttempts++;
                        failureTime = System.nanoTime();
                        failureRevision = com.director.core.container.visibility.ClientSectionInvalidation.getInstance().revision();
                        org.slf4j.LoggerFactory.getLogger("DirectorSectionMeshes").warn(
                                "Section mesh upload failed; using native rendering before a delayed retry", failure);
                        return handled;
                    }
                    built++; builds++;
                    if (mesh == null) continue;
                    // Never certify a mesh with a token issued after its world reads.
                    if (!invalidation.unchanged(currentWorld, section.getLongKey(), beforeBuild)) {
                        gpu.invalidate(mesh.key());
                        continue;
                    }
                    assembly.meshes.put(section.getLongKey(), mesh);
                    assembly.lightTokens.put(section.getLongKey(), beforeBuild);
                } else hits++;
                if (mesh.indices() < 0) continue;
                var origin = ChunkSectionPos.from(section.getLongKey()).getMinPos();
                var transform = sectionTransform(com.mojang.blaze3d.systems.RenderSystem.getModelViewMatrix(),
                        matrices.peek().getPositionMatrix(), origin);
                try {
                    if (mesh.indices() == 0 || gpu.draw(mesh.key(), layer, MinecraftClient.getInstance().getFramebuffer(), transform, mesh.indices()))
                        handled.include(assembly.membership, section.getLongKey());
                } catch (RuntimeException failure) {
                    failed = true;
                        failureAttempts++;
                        failureTime = System.nanoTime();
                        failureRevision = com.director.core.container.visibility.ClientSectionInvalidation.getInstance().revision();
                    org.slf4j.LoggerFactory.getLogger("DirectorSectionMeshes").warn(
                            "Section mesh draw failed; using native rendering before a delayed retry", failure);
                    return handled;
                }
            }
        }
        failureAttempts = 0;
        long now = System.nanoTime();
        if (now - lastLog > 5_000_000_000L) {
            org.slf4j.LoggerFactory.getLogger("DirectorSectionMeshes").info(
                    "[Perf][SectionMeshes] hits={} builds={} residentBytes={}", hits, builds, gpu.residentBytes());
            hits = builds = 0; lastLog = now;
        }
        return handled;
    }

    static long retryDelayNanos(int attempts) {
        return Math.min(60_000_000_000L, 5_000_000_000L << Math.clamp(attempts - 1, 0, 4));
    }

    public static org.joml.FrustumIntersection activeFrustum(MatrixStack matrices) {
        if (activeProjection == null) return null;
        return new org.joml.FrustumIntersection(new org.joml.Matrix4f(activeProjection)
                .mul(com.mojang.blaze3d.systems.RenderSystem.getModelViewMatrix())
                .mul(matrices.peek().getPositionMatrix()));
    }

    static boolean sectionVisible(org.joml.FrustumIntersection frustum, long section) {
        var origin = ChunkSectionPos.from(section).getMinPos();
        // Allow block models that protrude slightly beyond their section boundary.
        return frustum.testAab(origin.getX()-1, origin.getY()-1, origin.getZ()-1,
                origin.getX()+17, origin.getY()+17, origin.getZ()+17);
    }

    static org.joml.Matrix4f sectionTransform(org.joml.Matrix4f renderView,
            org.joml.Matrix4f worldMatrices, BlockPos origin) {
        return new org.joml.Matrix4f(renderView).mul(worldMatrices)
                .translate(origin.getX(), origin.getY(), origin.getZ());
    }

    private Mesh build(TimelineClip clip, Assembly assembly, long section, List<RenderEntry> entries,
            WholeContainerRenderView view, RenderLayer layer) {
        if (view == null) return null;
        var origin = ChunkSectionPos.from(section).getMinPos();
        try (var allocator = new BufferAllocator(262144)) {
            var builder = new BufferBuilder(allocator, layer.getDrawMode(), layer.getVertexFormat());
            var matrices = new MatrixStack();
            var manager = MinecraftClient.getInstance().getBlockRenderManager();
            for (var entry : entries) {
                var pos = entry.pos(); var state = entry.blockState();
                matrices.push(); matrices.translate(pos.getX() - origin.getX(), pos.getY() - origin.getY(), pos.getZ() - origin.getZ());
                var parts = new ArrayList<net.minecraft.client.render.model.BlockModelPart>();
                manager.getModel(state).addParts(net.minecraft.util.math.random.Random.create(state.getRenderingSeed(pos)), parts);
                manager.renderBlock(state, pos, view, matrices, builder, true, parts);
                matrices.pop();
            }
            var buffer = builder.endNullable();
            var key = new SectionGpuBufferCache.Key(section, new Material(clip, layer), assembly.version, epoch);
            if (buffer == null) return new Mesh(key, 0, 0);
            try (buffer) {
                int bytes = buffer.getBuffer().remaining();
                if (gpu.uploadIfSpace(key, buffer.getBuffer()) == null) return new Mesh(key, -1, bytes);
                return new Mesh(key, buffer.getDrawParameters().indexCount(), bytes);
            }
        }
    }

    private void remove(TimelineClip clip) {
        var old = assemblies.remove(clip);
        if (old == null) return;
        retainedPositions -= old.states.size();
        for (var mesh : old.meshes.values()) gpu.invalidate(mesh.key());
    }
}
