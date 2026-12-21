package com.director.core.animation;

import com.director.core.container.visibility.BlockVisualStateManager;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Groups H & I (DIR-072-05) + DIR-072-R01 exhaustive production filter verification:
 * exercises {@link BlockAnimationRenderer#filterActiveEntries} and
 * {@link BlockAnimationRenderer#isTranslucentPassEntry} directly.
 */
class DualPassRenderPartitionTest {

    private static BlockVisualStateManager.RenderEntry entryWith(
            int x, float animAlpha, float visualAlpha, boolean depthWrite) {
        BlockPos pos = new BlockPos(x, 64, 0);
        BlockAnimationSnapshot snap = new BlockAnimationSnapshot(pos, null);
        snap.setVisible(true);
        snap.setAlpha(animAlpha);
        BlockVisualStateManager.BlockVisualState visual = depthWrite
                ? (visualAlpha >= 0.999f
                        ? BlockVisualStateManager.BlockVisualState.normal()
                        : BlockVisualStateManager.BlockVisualState.ghost(visualAlpha, true))
                : BlockVisualStateManager.BlockVisualState.ghost(visualAlpha, false);
        return new BlockVisualStateManager.RenderEntry(pos, null, visual, null, null, snap);
    }

    private static BlockVisualStateManager.RenderEntry opaque(int id) {
        return entryWith(id, 1.0f, 1.0f, true);
    }

    private static BlockVisualStateManager.RenderEntry translucent(int id) {
        return entryWith(id, 0.5f, 1.0f, true);
    }

    @Test
    void groupHAndI_opaqueAndTranslucentPassesAreMutuallyExclusiveAndExhaustiveAcrossAlphaBoundary() {
        float[] alphas = {0.01f, 0.25f, 0.5f, 0.998f, 0.999f, 1.0f};
        for (int i = 0; i < alphas.length; i++) {
            float a = alphas[i];
            var entry = entryWith(i, a, 1.0f, true);
            boolean isTranslucent = BlockAnimationRenderer.isTranslucentPassEntry(entry);
            boolean isOpaque = !isTranslucent;
            assertTrue(isOpaque ^ isTranslucent, "Entry must belong to exactly one pass at alpha=" + a);
            if (a < 0.999f) {
                assertTrue(isTranslucent, "alpha=" + a + " must route to END_MAIN translucent pass");
            } else {
                assertTrue(isOpaque, "alpha=" + a + " must route to AFTER_ENTITIES opaque pass");
            }
        }
        assertTrue(BlockAnimationRenderer.isTranslucentPassEntry(entryWith(10, 1.0f, 0.5f, true)));
        assertTrue(BlockAnimationRenderer.isTranslucentPassEntry(entryWith(11, 1.0f, 1.0f, false)));
    }

    @Test
    void dir072R01_namedPatternsZeroAllocAndOrderPreservation() {
        // Empty collection
        assertTrue(BlockAnimationRenderer.filterActiveEntries(
                List.of(), BlockAnimationRenderer.RenderPassFilter.OPAQUE_ONLY, e -> false).isEmpty());

        // Single keep -> returns exact same collection reference (zero allocation)
        List<BlockVisualStateManager.RenderEntry> singleKeep = List.of(opaque(1));
        assertSame(singleKeep, BlockAnimationRenderer.filterActiveEntries(
                singleKeep, BlockAnimationRenderer.RenderPassFilter.OPAQUE_ONLY, e -> false));

        // Single skip -> returns empty list
        assertTrue(BlockAnimationRenderer.filterActiveEntries(
                List.of(translucent(1)), BlockAnimationRenderer.RenderPassFilter.OPAQUE_ONLY, e -> false).isEmpty());

        // All kept -> returns original collection reference (zero allocation)
        List<BlockVisualStateManager.RenderEntry> allOpaque = List.of(opaque(1), opaque(2), opaque(3));
        assertSame(allOpaque, BlockAnimationRenderer.filterActiveEntries(
                allOpaque, BlockAnimationRenderer.RenderPassFilter.OPAQUE_ONLY, e -> false));

        // All skipped -> returns empty list (zero allocation)
        Collection<BlockVisualStateManager.RenderEntry> allSkipped = BlockAnimationRenderer.filterActiveEntries(
                allOpaque, BlockAnimationRenderer.RenderPassFilter.TRANSLUCENT_ONLY, e -> false);
        assertTrue(allSkipped.isEmpty());

        // Exact R01 regression pattern: [KEEP, KEEP, KEEP, SKIP, SKIP]
        var a = opaque(1);
        var b = opaque(2);
        var c = opaque(3);
        var d = translucent(4);
        var e = translucent(5);
        assertEquals(List.of(a, b, c), BlockAnimationRenderer.filterActiveEntries(
                List.of(a, b, c, d, e), BlockAnimationRenderer.RenderPassFilter.OPAQUE_ONLY, x -> false));
        assertEquals(List.of(d, e), BlockAnimationRenderer.filterActiveEntries(
                List.of(a, b, c, d, e), BlockAnimationRenderer.RenderPassFilter.TRANSLUCENT_ONLY, x -> false));

        // [KEEP, KEEP, SKIP, SKIP], [SKIP, SKIP, KEEP, KEEP], [KEEP, SKIP, KEEP, SKIP], [SKIP, KEEP, SKIP, KEEP]
        assertEquals(List.of(a, b), BlockAnimationRenderer.filterActiveEntries(
                List.of(a, b, d, e), BlockAnimationRenderer.RenderPassFilter.OPAQUE_ONLY, x -> false));
        assertEquals(List.of(a, b), BlockAnimationRenderer.filterActiveEntries(
                List.of(d, e, a, b), BlockAnimationRenderer.RenderPassFilter.OPAQUE_ONLY, x -> false));
        assertEquals(List.of(a, b), BlockAnimationRenderer.filterActiveEntries(
                List.of(a, d, b, e), BlockAnimationRenderer.RenderPassFilter.OPAQUE_ONLY, x -> false));
        assertEquals(List.of(a, b), BlockAnimationRenderer.filterActiveEntries(
                List.of(d, a, e, b), BlockAnimationRenderer.RenderPassFilter.OPAQUE_ONLY, x -> false));

        // [KEEP, SKIP, SKIP] and [SKIP, SKIP, KEEP]
        assertEquals(List.of(a), BlockAnimationRenderer.filterActiveEntries(
                List.of(a, d, e), BlockAnimationRenderer.RenderPassFilter.OPAQUE_ONLY, x -> false));
        assertEquals(List.of(a), BlockAnimationRenderer.filterActiveEntries(
                List.of(d, e, a), BlockAnimationRenderer.RenderPassFilter.OPAQUE_ONLY, x -> false));
    }

    @Test
    void dir072R01_completedHandoffBridgesAtHeadMiddleTailAndAllFilter() {
        var e1 = opaque(1);
        var e2 = opaque(2);
        var e3 = opaque(3);
        var e4 = translucent(4);

        // Handoff bridge at head
        assertEquals(List.of(e2, e3), BlockAnimationRenderer.filterActiveEntries(
                List.of(e1, e2, e3), BlockAnimationRenderer.RenderPassFilter.ALL, x -> x == e1));
        // Handoff bridge at middle
        assertEquals(List.of(e1, e3), BlockAnimationRenderer.filterActiveEntries(
                List.of(e1, e2, e3), BlockAnimationRenderer.RenderPassFilter.ALL, x -> x == e2));
        // Handoff bridge at tail (previously triggered R01!)
        assertEquals(List.of(e1, e2), BlockAnimationRenderer.filterActiveEntries(
                List.of(e1, e2, e3), BlockAnimationRenderer.RenderPassFilter.ALL, x -> x == e3));

        // Complementary passes union equals all non-bridge entries with zero duplicates
        List<BlockVisualStateManager.RenderEntry> mixed = List.of(e1, e2, e3, e4);
        var opaquePass = BlockAnimationRenderer.filterActiveEntries(
                mixed, BlockAnimationRenderer.RenderPassFilter.OPAQUE_ONLY, x -> x == e3);
        var translucentPass = BlockAnimationRenderer.filterActiveEntries(
                mixed, BlockAnimationRenderer.RenderPassFilter.TRANSLUCENT_ONLY, x -> x == e3);
        assertEquals(List.of(e1, e2), opaquePass);
        assertEquals(List.of(e4), translucentPass);
        Set<BlockVisualStateManager.RenderEntry> union = new HashSet<>();
        union.addAll(opaquePass);
        union.addAll(translucentPass);
        assertEquals(opaquePass.size() + translucentPass.size(), union.size());
        assertEquals(Set.of(e1, e2, e4), union);
    }

    @Test
    void dir072R01_exhaustivePermutationsLengths0To8MatchReferenceFilter() {
        for (int len = 0; len <= 8; len++) {
            int totalMasks = 1 << len;
            for (int mask = 0; mask < totalMasks; mask++) {
                List<BlockVisualStateManager.RenderEntry> input = new ArrayList<>(len);
                List<BlockVisualStateManager.RenderEntry> expectedOpaque = new ArrayList<>();
                List<BlockVisualStateManager.RenderEntry> expectedTranslucent = new ArrayList<>();
                for (int i = 0; i < len; i++) {
                    boolean keepOpaque = ((mask >> i) & 1) != 0;
                    var entry = keepOpaque ? opaque(i) : translucent(i);
                    input.add(entry);
                    if (keepOpaque) expectedOpaque.add(entry);
                    else expectedTranslucent.add(entry);
                }

                var actualOpaque = BlockAnimationRenderer.filterActiveEntries(
                        input, BlockAnimationRenderer.RenderPassFilter.OPAQUE_ONLY, e -> false);
                var actualTranslucent = BlockAnimationRenderer.filterActiveEntries(
                        input, BlockAnimationRenderer.RenderPassFilter.TRANSLUCENT_ONLY, e -> false);

                assertEquals(expectedOpaque, new ArrayList<>(actualOpaque),
                        "OPAQUE_ONLY mismatch for len=" + len + " mask=" + Integer.toBinaryString(mask));
                assertEquals(expectedTranslucent, new ArrayList<>(actualTranslucent),
                        "TRANSLUCENT_ONLY mismatch for len=" + len + " mask=" + Integer.toBinaryString(mask));

                // Zero-allocation invariant checks
                if (expectedOpaque.size() == len && len > 0) {
                    assertSame(input, actualOpaque);
                }
                if (expectedTranslucent.size() == len && len > 0) {
                    assertSame(input, actualTranslucent);
                }
            }
        }
    }
}
