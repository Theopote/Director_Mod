package com.director.core.animation.effect;

import com.director.client.debug.DirectorPerformanceDiagnostics;
import com.director.core.animation.WholeContainerAnimationConfig;
import com.director.core.animation.WholeContainerVoxelDebris;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-G.0 Section 9 (H.2 & H.3) tests closing F.R coverage gaps:
 * <ul>
 *   <li>H.2: Actual {@link BlockParticleBudget} consumption counts in main pass vs auxiliary pass,
 *       exhaustion rejection, simulation-window reset, live/export isolation, and clean session end;</li>
 *   <li>H.3: Full per-shard {@link WholeContainerVoxelDebris.ShardPose} equality (position, rotation,
 *       scale, blockPos), time progression, out-of-window emptiness, and rewind determinism.</li>
 * </ul>
 */
class Phase210G0BudgetAndDebrisTest {

    @AfterEach
    void tearDown() {
        DirectorPerformanceDiagnostics.get().setEnabled(false);
        DirectorPerformanceDiagnostics.get().reset();
    }

    @Test
    void exportBudgetActualConsumptionAuxiliaryZeroCostWindowResetAndIsolation() {
        Object fakeWorld = new Object();
        DirectorPerformanceDiagnostics diag = DirectorPerformanceDiagnostics.get();
        diag.setEnabled(true);

        // Consume part of LIVE budget first to prove export isolation
        int liveUsed = 0;
        for (int i = 0; i < 50; i++) {
            if (BlockParticleBudget.acquire(fakeWorld, 12345L)) {
                liveUsed++;
            }
        }
        assertEquals(50, liveUsed);

        long session = BlockParticleBudget.beginExportSession();
        try {
            // 1. Auxiliary pass consumes ZERO budget
            BlockParticleBudget.setExportFrame(1.00f, true);
            for (int i = 0; i < 100; i++) {
                assertFalse(BlockParticleBudget.acquireObject(fakeWorld),
                        "Auxiliary pass must never consume export particle budget");
            }

            // 2. Main pass in the same 50ms window gets the FULL 2048 budget
            BlockParticleBudget.setExportFrame(1.00f, false);
            int mainAccepted = 0;
            for (int i = 0; i < BlockParticleBudget.LIMIT + 25; i++) {
                if (BlockParticleBudget.acquireObject(fakeWorld)) {
                    mainAccepted++;
                }
            }
            assertEquals(BlockParticleBudget.LIMIT, mainAccepted,
                    "Main pass must accept exactly LIMIT (2048) particles and reject overflow");
            assertFalse(BlockParticleBudget.acquireObject(fakeWorld),
                    "Further requests in exhausted window must be rejected");

            // Diagnostics observed both accepted and rejected counts
            var snap = diag.snapshot();
            assertEquals(BlockParticleBudget.LIMIT, snap.particleAccepted());
            assertTrue(snap.particleRejected() >= 26);

            // 3. Another frame inside the SAME 50ms window (1.03s) stays exhausted
            BlockParticleBudget.setExportFrame(1.03f, false);
            assertFalse(BlockParticleBudget.acquireObject(fakeWorld),
                    "Same 50ms simulation window must not reset budget mid-window");

            // 4. Advancing to next 50ms window (1.06s) restores full budget
            BlockParticleBudget.setExportFrame(1.06f, false);
            assertTrue(BlockParticleBudget.acquireObject(fakeWorld),
                    "New 50ms simulation window must refresh export particle budget");
        } finally {
            BlockParticleBudget.endExportSession(session);
        }

        // 5. Export session ended cleanly with no residual state
        assertFalse(BlockParticleBudget.isExportSessionActive());
        assertTrue(BlockParticleBudget.acquire(fakeWorld, 12345L),
                "Live preview budget must remain intact and usable after export ends");
    }

    @Test
    void wholeContainer3dDebrisPerShardFieldsAreDeterministicAcrossTimeAndRewind() {
        WholeContainerAnimationConfig settings = new WholeContainerAnimationConfig();
        settings.setDustPreset(WholeContainerAnimationConfig.DustPreset.COLOSSAL_IMPACT);
        settings.setDebris3dEnabled(true);
        settings.setDebrisRatio(0.85f);
        settings.setEffectDuration(1.5f);

        List<BlockPos> blocks = List.of(
                new BlockPos(10, 64, 10), new BlockPos(11, 64, 10), new BlockPos(12, 64, 10),
                new BlockPos(10, 64, 11), new BlockPos(11, 64, 11), new BlockPos(12, 64, 11),
                new BlockPos(10, 65, 10), new BlockPos(11, 65, 10), new BlockPos(12, 65, 10),
                new BlockPos(10, 65, 11), new BlockPos(11, 65, 11), new BlockPos(12, 65, 11)
        );

        float triggerTime = 5.0f;
        long seed = 987654321L;

        // Before trigger window -> empty
        assertTrue(WholeContainerVoxelDebris.sample(blocks, settings, seed, triggerTime, 4.99f).isEmpty());
        // After trigger window -> empty (no residual debris)
        assertTrue(WholeContainerVoxelDebris.sample(blocks, settings, seed, triggerTime, 6.60f).isEmpty());

        // Sample twice at t=5.25s and compare EVERY ShardPose field
        List<WholeContainerVoxelDebris.ShardPose> run1 =
                WholeContainerVoxelDebris.sample(blocks, settings, seed, triggerTime, 5.25f);
        List<WholeContainerVoxelDebris.ShardPose> run2 =
                WholeContainerVoxelDebris.sample(blocks, settings, seed, triggerTime, 5.25f);

        assertFalse(run1.isEmpty());
        assertEquals(run1.size(), run2.size());
        assertTrue(run1.size() <= WholeContainerVoxelDebris.MAX_SHARDS);

        for (int i = 0; i < run1.size(); i++) {
            var a = run1.get(i);
            var b = run2.get(i);
            assertEquals(a.sourcePos(), b.sourcePos(), "Shard " + i + " sourcePos mismatch");
            assertEquals(a.x(), b.x(), 1e-6, "Shard " + i + " x mismatch");
            assertEquals(a.y(), b.y(), 1e-6, "Shard " + i + " y mismatch");
            assertEquals(a.z(), b.z(), 1e-6, "Shard " + i + " z mismatch");
            assertEquals(a.rotX(), b.rotX(), 1e-5f, "Shard " + i + " rotX mismatch");
            assertEquals(a.rotY(), b.rotY(), 1e-5f, "Shard " + i + " rotY mismatch");
            assertEquals(a.rotZ(), b.rotZ(), 1e-5f, "Shard " + i + " rotZ mismatch");
            assertEquals(a.scale(), b.scale(), 1e-5f, "Shard " + i + " scale mismatch");
        }

        // Different timestamp (t=5.75s) must show actual physical motion/rotation progression
        List<WholeContainerVoxelDebris.ShardPose> later =
                WholeContainerVoxelDebris.sample(blocks, settings, seed, triggerTime, 5.75f);
        assertEquals(run1.size(), later.size());
        boolean anyMoved = false;
        for (int i = 0; i < run1.size(); i++) {
            if (Math.abs(run1.get(i).x() - later.get(i).x()) > 1e-3
                    || Math.abs(run1.get(i).y() - later.get(i).y()) > 1e-3
                    || Math.abs(run1.get(i).rotY() - later.get(i).rotY()) > 1e-2) {
                anyMoved = true;
                break;
            }
        }
        assertTrue(anyMoved, "Shards must advance position/rotation over time");

        // Rewinding back to t=5.25s produces bit-for-bit identical ShardPoses
        List<WholeContainerVoxelDebris.ShardPose> rewound =
                WholeContainerVoxelDebris.sample(blocks, settings, seed, triggerTime, 5.25f);
        assertEquals(run1, rewound, "Rewinding must reproduce exact ShardPose list");
    }
}
