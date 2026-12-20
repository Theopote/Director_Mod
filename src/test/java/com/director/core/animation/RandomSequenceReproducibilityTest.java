package com.director.core.animation;

import com.director.core.animation.effect.EffectInstance;
import com.director.core.animation.effect.EffectType;
import com.director.core.animation.sequence.BlockSequenceEntry;
import com.director.core.animation.sequence.BlockSequenceGenerator;
import com.director.core.animation.sequence.SequenceParameters;
import com.director.core.animation.sequence.evaluator.FillType;
import com.director.core.animation.sequence.evaluator.FloodSeedMode;
import com.director.core.container.AnimationMode;
import com.director.core.container.Container;
import net.minecraft.util.math.BlockPos;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-054: random sequence & geometric RNG reproducibility on production APIs. */
class RandomSequenceReproducibilityTest {

    private static Container containerWith(BlockPos... positions) {
        Container container = new Container("rng-" + System.nanoTime());
        container.addBlocks(List.of(positions));
        return container;
    }

    private static SequenceParameters floodRandomParams(FloodSeedMode mode) {
        SequenceParameters params = new SequenceParameters();
        params.setFillType(FillType.FLOOD);
        params.setFloodSeedMode(mode);
        return params;
    }

    private static List<BlockPos> positionsOf(List<BlockSequenceEntry> entries) {
        return entries.stream().map(BlockSequenceEntry::getPos).collect(Collectors.toList());
    }

    @Test
    void sameSeedProducesIdenticalAssemblePoseAcrossOneHundredSamples() {
        ClipAnimationConfig config = ClipAnimationConfig.defaultConfig();
        config.setMode(AnimationMode.ASSEMBLE);
        config.setDuration(1f);
        config.setDelay(0f);
        BlockPos pos = new BlockPos(3, 5, 7);
        var entry = new com.director.core.animation.sequence.BlockSequenceEntry(pos, 0f, 0, 0f);
        long seed = UUID.randomUUID().getLeastSignificantBits() ^ pos.asLong();
        Matrix4f first = new Matrix4f(BlockAnimationEngine.samplePreview(
                pos, null, config, entry, 0f, 2f, 0.5f, seed)
                .getTransform().peek().getPositionMatrix());
        for (int i = 0; i < 100; i++) {
            assertEquals(first, new Matrix4f(BlockAnimationEngine.samplePreview(
                    pos, null, config, entry, 0f, 2f, 0.5f, seed)
                    .getTransform().peek().getPositionMatrix()));
        }
    }

    @Test
    void controllerStyleSeedDiffersPerBlockAfterEngineXorFix() {
        ClipAnimationConfig config = ClipAnimationConfig.defaultConfig();
        config.setMode(AnimationMode.ASSEMBLE);
        config.setDuration(1f);
        config.setDelay(0f);
        long containerLsb = 0xABCDEF0123456789L;
        BlockPos a = new BlockPos(1, 2, 3);
        BlockPos b = new BlockPos(4, 5, 6);
        long seedA = containerLsb ^ a.asLong();
        long seedB = containerLsb ^ b.asLong();
        var entryA = new com.director.core.animation.sequence.BlockSequenceEntry(a, 0f, 0, 0f);
        var entryB = new com.director.core.animation.sequence.BlockSequenceEntry(b, 0f, 0, 0f);
        Matrix4f ma = new Matrix4f(BlockAnimationEngine.samplePreview(
                a, null, config, entryA, 0f, 1f, 0.5f, seedA)
                .getTransform().peek().getPositionMatrix());
        Matrix4f mb = new Matrix4f(BlockAnimationEngine.samplePreview(
                b, null, config, entryB, 0f, 1f, 0.5f, seedB)
                .getTransform().peek().getPositionMatrix());
        assertNotEquals(ma, mb);
    }

    @Test
    void floodRandomSequenceIndependentOfInputIterationOrder() {
        BlockPos[] positions = {
                new BlockPos(0, 0, 0), new BlockPos(1, 0, 0), new BlockPos(2, 0, 0),
                new BlockPos(0, 1, 0), new BlockPos(1, 1, 0), new BlockPos(2, 1, 0),
                new BlockPos(0, 0, 1), new BlockPos(1, 0, 1), new BlockPos(2, 0, 1)
        };
        Container container = containerWith(positions);
        SequenceParameters params = floodRandomParams(FloodSeedMode.GLOBAL_RANDOM);

        List<BlockPos> orderA = new ArrayList<>(List.of(positions));
        List<BlockPos> orderB = new ArrayList<>(List.of(positions));
        Collections.reverse(orderB);
        List<BlockPos> orderC = new ArrayList<>(List.of(positions));
        Collections.shuffle(orderC, new java.util.Random(12345));

        List<BlockPos> seqA = positionsOf(BlockSequenceGenerator.generate(orderA, container, params));
        List<BlockPos> seqB = positionsOf(BlockSequenceGenerator.generate(orderB, container, params));
        List<BlockPos> seqC = positionsOf(BlockSequenceGenerator.generate(orderC, container, params));
        assertEquals(seqA, seqB);
        assertEquals(seqA, seqC);
    }

    @Test
    void floodRandomSequenceStableUnderUniformTranslation() {
        BlockPos[] local = {
                new BlockPos(10, 20, 30), new BlockPos(11, 20, 30), new BlockPos(12, 20, 30),
                new BlockPos(10, 21, 30), new BlockPos(11, 21, 30), new BlockPos(12, 21, 31)
        };
        Container original = containerWith(local);
        SequenceParameters params = floodRandomParams(FloodSeedMode.LAYER_RANDOM);
        List<BlockPos> base = positionsOf(BlockSequenceGenerator.generate(List.of(local), original, params));

        int dx = 100, dy = -50, dz = 7;
        BlockPos[] shifted = new BlockPos[local.length];
        for (int i = 0; i < local.length; i++) {
            shifted[i] = local[i].add(dx, dy, dz);
        }
        Container moved = containerWith(shifted);
        List<BlockPos> movedSeq = positionsOf(BlockSequenceGenerator.generate(List.of(shifted), moved, params));

        List<BlockPos> relativeBase = base.stream()
                .map(p -> new BlockPos(p.getX() - 10, p.getY() - 20, p.getZ() - 30))
                .toList();
        List<BlockPos> relativeMoved = movedSeq.stream()
                .map(p -> new BlockPos(p.getX() - (10 + dx), p.getY() - (20 + dy), p.getZ() - (30 + dz)))
                .toList();
        assertEquals(relativeBase, relativeMoved);
    }

    @Test
    void differentFloodSeedModesCanDifferAndRepeatSamplingIsIdempotent() {
        BlockPos[] positions = {
                new BlockPos(0, 0, 0), new BlockPos(2, 0, 0), new BlockPos(0, 2, 0),
                new BlockPos(2, 2, 0), new BlockPos(1, 1, 0)
        };
        Container container = containerWith(positions);
        var random = floodRandomParams(FloodSeedMode.GLOBAL_RANDOM);
        var center = floodRandomParams(FloodSeedMode.LAYER_CENTER);
        List<BlockPos> r1 = positionsOf(BlockSequenceGenerator.generate(List.of(positions), container, random));
        List<BlockPos> r2 = positionsOf(BlockSequenceGenerator.generate(List.of(positions), container, random));
        List<BlockPos> c1 = positionsOf(BlockSequenceGenerator.generate(List.of(positions), container, center));
        assertEquals(r1, r2);
        // Modes are different algorithms; allow equal by chance but usually differ for this set.
        assertEquals(5, r1.size());
        assertEquals(5, c1.size());
        assertEquals(new LinkedHashSet<>(r1).size(), r1.size());
    }

    @Test
    void defaultSequenceStableAcrossShuffledInput() {
        List<BlockPos> a = List.of(new BlockPos(0, 0, 0), new BlockPos(1, 0, 0), new BlockPos(0, 1, 0));
        List<BlockPos> b = List.of(new BlockPos(0, 1, 0), new BlockPos(0, 0, 0), new BlockPos(1, 0, 0));
        Container container = containerWith(a.toArray(BlockPos[]::new));
        assertEquals(
                positionsOf(BlockSequenceGenerator.generate(a, container, null)),
                positionsOf(BlockSequenceGenerator.generate(b, container, null)));
    }

    @Test
    void geometrySamplingSeekAndRewindMatchDirectSample() {
        ClipAnimationConfig config = ClipAnimationConfig.defaultConfig();
        config.setMode(AnimationMode.ASSEMBLE);
        config.setDuration(1f);
        BlockPos pos = new BlockPos(2, 2, 2);
        // normalized 0 → window [0,1] on clip [0,2]
        var entry = new com.director.core.animation.sequence.BlockSequenceEntry(pos, 0f, 0, 0f);
        long seed = 42L ^ pos.asLong();
        float target = 0.4f;
        var directSnap = BlockAnimationEngine.samplePreview(
                pos, null, config, entry, 0f, 2f, target, seed);
        assertNotNull(directSnap.getTransform());
        Matrix4f direct = new Matrix4f(directSnap.getTransform().peek().getPositionMatrix());
        BlockAnimationEngine.samplePreview(pos, null, config, entry, 0f, 2f, 1.2f, seed);
        Matrix4f afterRewind = new Matrix4f(BlockAnimationEngine.samplePreview(
                pos, null, config, entry, 0f, 2f, target, seed)
                .getTransform().peek().getPositionMatrix());
        assertEquals(direct, afterRewind);
    }

    @Test
    void effectSnapshotKeepsIdWhileCopyGetsFreshId() {
        EffectInstance original = new EffectInstance(EffectType.IMPACT_RIPPLE);
        UUID id = original.getId();
        EffectInstance snap = original.snapshot();
        EffectInstance copy = original.copy();
        assertEquals(id, snap.getId());
        assertNotEquals(id, copy.getId());
        assertEquals(original.getType(), snap.getType());
        assertEquals(original.getType(), copy.getType());
    }

    @Test
    void addingBlocksChangesSequenceButSameFinalSetIsStable() {
        Container container = containerWith(new BlockPos(0, 0, 0), new BlockPos(1, 0, 0));
        SequenceParameters params = floodRandomParams(FloodSeedMode.GLOBAL_RANDOM);
        List<BlockPos> before = positionsOf(BlockSequenceGenerator.generate(
                new ArrayList<>(container.getBlocksView()), container, params));
        container.addBlocks(List.of(new BlockPos(2, 0, 0)));
        List<BlockPos> afterAdd = positionsOf(BlockSequenceGenerator.generate(
                new ArrayList<>(container.getBlocksView()), container, params));
        assertNotEquals(before.size(), afterAdd.size());

        List<BlockPos> shuffled = new ArrayList<>(container.getBlocksView());
        Collections.shuffle(shuffled, new java.util.Random(7));
        assertEquals(afterAdd, positionsOf(BlockSequenceGenerator.generate(shuffled, container, params)));
    }

    @Test
    void clipAnimationConfigCopyIsolatesSequenceParams() {
        ClipAnimationConfig source = ClipAnimationConfig.defaultConfig();
        source.getSequenceParameters().setFloodSeedMode(FloodSeedMode.GLOBAL_RANDOM);
        source.getSequenceParameters().setFillType(FillType.FLOOD);
        ClipAnimationConfig copy = source.copy();
        copy.getSequenceParameters().setFloodSeedMode(FloodSeedMode.LAYER_CENTER);
        assertEquals(FloodSeedMode.GLOBAL_RANDOM, source.getSequenceParameters().getFloodSeedMode());
        assertEquals(FloodSeedMode.LAYER_CENTER, copy.getSequenceParameters().getFloodSeedMode());
    }

    @Test
    void floodRandomGenerateScalesWithoutPerCallOrderInstability() {
        // DIR-054-06: measurable one-shot generate cost (not FPS). Warmup then record nanos.
        int[] sizes = {1_000, 10_000};
        SequenceParameters params = floodRandomParams(FloodSeedMode.GLOBAL_RANDOM);
        for (int size : sizes) {
            List<BlockPos> blocks = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                blocks.add(new BlockPos(i % 64, (i / 64) % 64, i / 4096));
            }
            Container container = new Container("bench-" + size);
            container.addBlocks(blocks);
            // warmup
            BlockSequenceGenerator.generate(blocks, container, params);
            long start = System.nanoTime();
            List<BlockSequenceEntry> once = BlockSequenceGenerator.generate(blocks, container, params);
            long elapsed = System.nanoTime() - start;
            List<BlockPos> shuffled = new ArrayList<>(blocks);
            Collections.shuffle(shuffled, new java.util.Random(99));
            assertEquals(positionsOf(once), positionsOf(BlockSequenceGenerator.generate(shuffled, container, params)));
            // Soft upper bound: avoid hang regressions (10s); record for the review report.
            assertTrue(elapsed < 10_000_000_000L, "size=" + size + " took " + elapsed + "ns");
            System.out.println("[DIR-054-06] FLOOD GLOBAL_RANDOM generate n=" + size
                    + " elapsedNs=" + elapsed);
        }
    }
}
