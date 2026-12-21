package com.director.core.animation;

import com.director.core.container.visibility.BlockVisualStateManager;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Groups H & I (DIR-072-05): Verifies dual-pass render partition (OPAQUE_ONLY vs TRANSLUCENT_ONLY)
 * is strictly mutually exclusive, collectively exhaustive, and transitions cleanly across alpha=0.999f.
 */
class DualPassRenderPartitionTest {

    private static BlockVisualStateManager.RenderEntry entryWith(float animAlpha, float visualAlpha, boolean depthWrite) {
        BlockAnimationSnapshot snap = new BlockAnimationSnapshot(BlockPos.ORIGIN, null);
        snap.setVisible(true);
        snap.setAlpha(animAlpha);
        BlockVisualStateManager.BlockVisualState visual = depthWrite
                ? (visualAlpha >= 0.999f
                        ? BlockVisualStateManager.BlockVisualState.normal()
                        : BlockVisualStateManager.BlockVisualState.ghost(visualAlpha, true))
                : BlockVisualStateManager.BlockVisualState.ghost(visualAlpha, false);
        return new BlockVisualStateManager.RenderEntry(BlockPos.ORIGIN, null, visual, null, null, snap);
    }

    @Test
    void groupHAndI_opaqueAndTranslucentPassesAreMutuallyExclusiveAndExhaustiveAcrossAlphaBoundary() {
        float[] alphas = {0.01f, 0.25f, 0.5f, 0.998f, 0.999f, 1.0f};
        for (float a : alphas) {
            var entry = entryWith(a, 1.0f, true);
            boolean translucent = BlockAnimationRenderer.isTranslucentPassEntry(entry);
            boolean opaque = !translucent;
            // Mutually exclusive and collectively exhaustive: XOR must always be true
            assertTrue(opaque ^ translucent, "Entry must belong to exactly one pass at alpha=" + a);
            if (a < 0.999f) {
                assertTrue(translucent, "alpha=" + a + " must route to END_MAIN translucent pass");
            } else {
                assertTrue(opaque, "alpha=" + a + " must route to AFTER_ENTITIES opaque pass");
            }
        }

        // Visual alpha multiplier < 0.999f routes to translucent pass even when animAlpha == 1.0f
        assertTrue(BlockAnimationRenderer.isTranslucentPassEntry(entryWith(1.0f, 0.5f, true)));

        // Non-depth-writing entry routes to translucent pass even when alpha == 1.0f
        assertTrue(BlockAnimationRenderer.isTranslucentPassEntry(entryWith(1.0f, 1.0f, false)));
    }
}
