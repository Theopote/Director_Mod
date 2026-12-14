package com.director.core.animation;

import com.director.core.animation.sequence.*;
import com.director.core.container.AnimationMode;
import com.director.core.container.Container;
import net.minecraft.util.math.BlockPos;
import com.director.core.container.visibility.BlockVisualStateManager.RenderEntry;

import java.lang.management.ManagementFactory;
import java.util.*;
import java.util.function.Supplier;

/** Opt-in CPU microbenchmark. Does not render GPU frames or mutate a Minecraft world. */
public final class BlockAnimationBenchmark {
    private static volatile Object sink;

    public static void main(String[] args) {
        var blocks = new ArrayList<BlockPos>(100_000);
        for (int i = 0; i < 100_000; i++) blocks.add(new BlockPos(i % 100, i / 10000, i / 100 % 100));
        Collections.shuffle(blocks, new Random(42));
        measureMeshes(blocks);
        measurePaused(blocks.subList(0, 8192));
        var container = new Container("benchmark");
        container.addBlocks(blocks);
        var params = new SequenceParameters();
        params.setConcurrencyMode(ConcurrencyMode.ONE_BY_ONE);
        params.setTimeMappingStrategy(TimeMappingStrategy.NORMALIZED_LINEAR);
        var ordered = BlockSequenceGenerator.generate(blocks, container, params);
        measure("order-100k", () -> BlockSequenceGenerator.generate(blocks, container, params));
        measure("schedule-100k", () -> PerBlockSchedule.create(ordered, params, 10));
        var entries = PerBlockSchedule.create(ordered, params, 10).entries();
        for (var mode : List.of(AnimationMode.FADE_IN, AnimationMode.ASSEMBLE)) {
            var config = ClipAnimationConfig.defaultConfig();
            config.setMode(mode);
            config.setDelay(0);
            config.setDuration(1);
            var frames = new BlockAnimationSnapshot[10_000];
            measure(mode.name() + "-10k", () -> {
                for (int i = 0; i < frames.length; i++) {
                    var e = entries.get(i + 1);
                    frames[i] = BlockAnimationEngine.samplePreview(e.getPos(), null, config, e, 0, 10, 1, 42);
                }
                return frames;
            });
            int hash = 1;
            int identity = new org.joml.Matrix4f().hashCode();
            for (var frame : frames) {
                hash = 31 * hash + Float.hashCode(frame.getAlpha());
                hash = 31 * hash + (frame.getTransform() == null ? identity : frame.getTransform().peek().getPositionMatrix().hashCode());
            }
            System.out.println(mode.name() + " digest=" + hash);
        }
    }

    private static void measurePaused(List<BlockPos> blocks) {
        var tracker = new com.director.core.container.visibility.ClientSectionInvalidation();
        var previous = new OcclusionSurfaceRenderer.Inputs(List.of());
        for (var pos : blocks) previous.append(null, pos, null, .5f, true);
        var cached = previous.finish();
        var keys = OcclusionSurfaceRenderer.sectionKeys(cached);
        measure("shell-rebuild-8192", () -> {
            var inputs = new ArrayList<OcclusionSurfaceRenderer.Input>();
            for (var pos : blocks) inputs.add(new OcclusionSurfaceRenderer.Input(null, pos, null, .5f, true));
            var positions = new ArrayList<BlockPos>(inputs.size());
            for (var input : inputs) positions.add(input.pos());
            long fingerprint = tracker.fingerprintPositions(positions);
            if (!cached.equals(inputs)) throw new AssertionError();
            return fingerprint;
        });
        measure("shell-reuse-8192", () -> {
            var inputs = new OcclusionSurfaceRenderer.Inputs(cached);
            for (var pos : blocks) inputs.append(null, pos, null, .5f, true);
            if (inputs.finish() != cached) throw new AssertionError();
            return tracker.fingerprint(keys);
        });
    }

    private static void measureMeshes(List<BlockPos> blocks) {
        var entries = new ArrayList<RenderEntry>();
        var states = new HashMap<BlockPos, Integer>();
        for (var pos : blocks) {
            entries.add(new RenderEntry(pos, null, null, null, null, null));
            states.put(pos, 1);
        }
        var previous = new HashMap<>(states);
        var membership = new StaticMeshMembership(Map.of());
        measure("mesh-stable-100k", () -> {
            var groups = new StaticMeshMembership.Groups();
            for (var entry : entries) groups.addEntry(entry);
            membership.update(groups, previous, states);
            var handled = new StaticMeshMembership.Handled();
            for (var section : groups.long2ObjectEntrySet()) handled.include(membership, section.getLongKey());
            int count = 0;
            for (var pos : blocks) if (handled.contains(pos)) count++;
            if (count != blocks.size()) throw new AssertionError(count);
            return handled;
        });
    }

    private static void measure(String name, Supplier<?> operation) {
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
        for (int i = 0; i < 8; i++) sink = operation.get();
        long[] elapsed = new long[15], allocated = new long[15];
        for (int i = 0; i < elapsed.length; i++) {
            long bytes = bean.getCurrentThreadAllocatedBytes(), start = System.nanoTime();
            sink = operation.get();
            elapsed[i] = System.nanoTime() - start;
            allocated[i] = bean.getCurrentThreadAllocatedBytes() - bytes;
        }
        Arrays.sort(elapsed);
        Arrays.sort(allocated);
        System.out.printf(Locale.ROOT, "%s median %.3f ms, %.3f MiB%n", name, elapsed[7] / 1e6, allocated[7] / 1048576d);
    }
}
