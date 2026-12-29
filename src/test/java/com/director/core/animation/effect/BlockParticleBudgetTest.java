package com.director.core.animation.effect;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class BlockParticleBudgetTest {
    @Test void capsAllEffectsTogetherAndResetsOnTickOrWorldChange() {
        BlockParticleBudget.endWave();
        Object world = new Object();
        for (int i=0;i<BlockParticleBudget.LIMIT;i++) assertTrue(BlockParticleBudget.acquire(world, 1));
        assertFalse(BlockParticleBudget.acquire(world, 1));
        assertTrue(BlockParticleBudget.acquire(world, 2));
        assertTrue(BlockParticleBudget.acquire(new Object(), 2));
    }

    @Test void simultaneousEmittersShareTheWindowAndReleaseIt() {
        Object world = new Object();
        try {
            BlockParticleBudget.nextEmitter(100);
            int first = 0;
            while (BlockParticleBudget.acquire(world, 9)) first++;
            assertEquals(20, first);
            BlockParticleBudget.nextEmitter(99);
            int second = 0;
            while (BlockParticleBudget.acquire(world, 9)) second++;
            assertEquals(20, second);
            BlockParticleBudget.endWave();
            assertTrue(BlockParticleBudget.acquire(world, 9));
            assertTrue(BlockParticleBudget.acquire(world, 9));
        } finally {
            BlockParticleBudget.endWave();
        }
    }
    @Test void parametersRejectNonFiniteAndClampHugeIntensity() {
        var params = new java.util.HashMap<String,Object>();
        for (Object value : new Object[]{Float.NaN, Float.POSITIVE_INFINITY, "Infinity"}) {
            params.put("intensity", value);
            assertEquals(1f, com.director.core.animation.effect.ui.EffectUIUtils.getFloat(params,"intensity",1f,0f,5f));
        }
        params.put("intensity", 1e30f);
        assertEquals(5f, com.director.core.animation.effect.ui.EffectUIUtils.getFloat(params,"intensity",1f,0f,5f));
    }

    @Test void waveShareIsRecomputedWhenTimeWindowChanges() {
        var world=new Object();BlockParticleBudget.endWave();BlockParticleBudget.acquire(world,100);
        try {
            for(int i=1;i<2000;i++) BlockParticleBudget.acquire(world,100);
            BlockParticleBudget.nextEmitter(4);
            int count=0;while(BlockParticleBudget.acquire(world,101)) count++;
            assertEquals(BlockParticleBudget.LIMIT/4,count);
        } finally {BlockParticleBudget.endWave();}
    }
    @Test void integerRemainderIsRedistributedAndGlobalLimitStillHolds() {
        var world=new Object();BlockParticleBudget.endWave();
        try {
            int emitted=0;
            for(int left=100;left>=1;left--) {
                BlockParticleBudget.nextEmitter(left);
                while(BlockParticleBudget.acquire(world,300)) emitted++;
            }
            assertEquals(BlockParticleBudget.LIMIT,emitted);
            assertFalse(BlockParticleBudget.acquire(world,300));
        } finally {BlockParticleBudget.endWave();}
    }
    @Test void unusedSharesRemainAvailableForALaterEmitter() {
        var world=new Object();BlockParticleBudget.endWave();
        try {
            BlockParticleBudget.nextEmitter(10000);
            assertTrue(BlockParticleBudget.acquire(world,400));
            BlockParticleBudget.nextEmitter(1);
            int remainder=0;while(BlockParticleBudget.acquire(world,400)) remainder++;
            assertEquals(BlockParticleBudget.LIMIT-1,remainder);
        } finally {BlockParticleBudget.endWave();}
    }

    // --- Phase 2.10-F.1 (F0-P1-04 / F1-02) deterministic offline-export budget tests ---

    @Test void exportSameSimTimeProducesIdenticalBudgetAcrossIndependentSessions() {
        Object worldA = new Object();
        Object worldB = new Object();
        long s1 = BlockParticleBudget.beginExportSession();
        int count1 = 0;
        try {
            BlockParticleBudget.setExportFrame(1.25f, false);
            while (BlockParticleBudget.acquireObject(worldA)) count1++;
        } finally {
            BlockParticleBudget.endExportSession(s1);
        }

        long s2 = BlockParticleBudget.beginExportSession();
        int count2 = 0;
        try {
            BlockParticleBudget.setExportFrame(1.25f, false);
            while (BlockParticleBudget.acquireObject(worldB)) count2++;
        } finally {
            BlockParticleBudget.endExportSession(s2);
        }

        assertEquals(BlockParticleBudget.LIMIT, count1);
        assertEquals(count1, count2);
    }

    @Test void exportMultipleFramesWithinSame50msWindowShareBudgetAt24_30_60Fps() {
        Object world = new Object();
        // 60 FPS: 0.000s, 0.0166s, 0.0333s all fall in window 0 ([0.00, 0.05))
        long s60 = BlockParticleBudget.beginExportSession();
        try {
            BlockParticleBudget.setExportFrame(0.0f, false);
            for (int i = 0; i < 800; i++) assertTrue(BlockParticleBudget.acquireObject(world));
            BlockParticleBudget.setExportFrame(1f / 60f, false);
            for (int i = 0; i < 800; i++) assertTrue(BlockParticleBudget.acquireObject(world));
            BlockParticleBudget.setExportFrame(2f / 60f, false);
            int rem = 0;
            while (BlockParticleBudget.acquireObject(world)) rem++;
            assertEquals(BlockParticleBudget.LIMIT - 1600, rem);
            assertFalse(BlockParticleBudget.acquireObject(world));
        } finally {
            BlockParticleBudget.endExportSession(s60);
        }

        // 30 FPS: 0.000s and 0.0333s share window 0; 0.0666s advances to window 1
        long s30 = BlockParticleBudget.beginExportSession();
        try {
            BlockParticleBudget.setExportFrame(0.0f, false);
            for (int i = 0; i < 1500; i++) assertTrue(BlockParticleBudget.acquireObject(world));
            BlockParticleBudget.setExportFrame(1f / 30f, false);
            int remSameWindow = 0;
            while (BlockParticleBudget.acquireObject(world)) remSameWindow++;
            assertEquals(BlockParticleBudget.LIMIT - 1500, remSameWindow);
            BlockParticleBudget.setExportFrame(2f / 30f, false);
            assertTrue(BlockParticleBudget.acquireObject(world));
        } finally {
            BlockParticleBudget.endExportSession(s30);
        }

        // 24 FPS: 0.000s and 0.04166s share window 0; 0.08333s advances to window 1
        long s24 = BlockParticleBudget.beginExportSession();
        try {
            BlockParticleBudget.setExportFrame(0.0f, false);
            for (int i = 0; i < 1000; i++) assertTrue(BlockParticleBudget.acquireObject(world));
            BlockParticleBudget.setExportFrame(1f / 24f, false);
            int remSameWindow = 0;
            while (BlockParticleBudget.acquireObject(world)) remSameWindow++;
            assertEquals(BlockParticleBudget.LIMIT - 1000, remSameWindow);
            BlockParticleBudget.setExportFrame(2f / 24f, false);
            assertTrue(BlockParticleBudget.acquireObject(world));
        } finally {
            BlockParticleBudget.endExportSession(s24);
        }
    }

    @Test void exportCrossing50msSimulationWindowResetsBudgetCleanly() {
        Object world = new Object();
        long s = BlockParticleBudget.beginExportSession();
        try {
            BlockParticleBudget.setExportFrame(0.049f, false);
            for (int i = 0; i < BlockParticleBudget.LIMIT; i++) assertTrue(BlockParticleBudget.acquireObject(world));
            assertFalse(BlockParticleBudget.acquireObject(world));

            BlockParticleBudget.setExportFrame(0.050f, false);
            int nextWindowCount = 0;
            while (BlockParticleBudget.acquireObject(world)) nextWindowCount++;
            assertEquals(BlockParticleBudget.LIMIT, nextWindowCount);
        } finally {
            BlockParticleBudget.endExportSession(s);
        }
    }

    @Test void exportNonZeroStartTimeInitializesWindowCorrectly() {
        Object world = new Object();
        assertEquals(246L, BlockParticleBudget.simulationWindow(12.34f));
        long s = BlockParticleBudget.beginExportSession();
        try {
            BlockParticleBudget.setExportFrame(12.34f, false);
            for (int i = 0; i < BlockParticleBudget.LIMIT; i++) assertTrue(BlockParticleBudget.acquireObject(world));
            assertFalse(BlockParticleBudget.acquireObject(world));

            // Still inside [12.30, 12.35)
            BlockParticleBudget.setExportFrame(12.349f, false);
            assertFalse(BlockParticleBudget.acquireObject(world));

            // Crosses into [12.35, 12.40)
            BlockParticleBudget.setExportFrame(12.351f, false);
            assertTrue(BlockParticleBudget.acquireObject(world));
        } finally {
            BlockParticleBudget.endExportSession(s);
        }
    }

    @Test void exportRepeatedSameFrameDoesNotRefreshBudget() {
        Object world = new Object();
        long s = BlockParticleBudget.beginExportSession();
        try {
            BlockParticleBudget.setExportFrame(2.10f, false);
            for (int i = 0; i < 1200; i++) assertTrue(BlockParticleBudget.acquireObject(world));
            // Repeated render of exact same export timestamp must NOT reset window
            BlockParticleBudget.setExportFrame(2.10f, false);
            int rem = 0;
            while (BlockParticleBudget.acquireObject(world)) rem++;
            assertEquals(BlockParticleBudget.LIMIT - 1200, rem);
        } finally {
            BlockParticleBudget.endExportSession(s);
        }
    }

    @Test void exportAuxiliaryPassNeitherConsumesNorResetsBudget() {
        Object world = new Object();
        long s = BlockParticleBudget.beginExportSession();
        try {
            BlockParticleBudget.setExportFrame(3.00f, false);
            for (int i = 0; i < 1000; i++) assertTrue(BlockParticleBudget.acquireObject(world));

            // Auxiliary pass at same time must fail acquisition and not touch budget
            BlockParticleBudget.setExportFrame(3.00f, true);
            assertFalse(BlockParticleBudget.acquireObject(world));

            // Returning to main pass preserves exact remaining budget (1048)
            BlockParticleBudget.setExportFrame(3.00f, false);
            int rem = 0;
            while (BlockParticleBudget.acquireObject(world)) rem++;
            assertEquals(BlockParticleBudget.LIMIT - 1000, rem);
        } finally {
            BlockParticleBudget.endExportSession(s);
        }
    }

    @Test void exportBlockAndActorParticlesShareGlobal2048Budget() {
        Object world = new Object();
        long s = BlockParticleBudget.beginExportSession();
        try {
            BlockParticleBudget.setExportFrame(0.50f, false);
            // Simulate block effect emitter wave taking half
            BlockParticleBudget.nextEmitter(2);
            int blockEmitted = 0;
            while (BlockParticleBudget.acquireObject(world)) blockEmitted++;
            BlockParticleBudget.endWave();
            assertEquals(BlockParticleBudget.LIMIT / 2, blockEmitted);

            // Simulate actor particle events consuming remaining global cap
            int actorEmitted = 0;
            while (BlockParticleBudget.acquireObject(world)) actorEmitted++;
            assertEquals(BlockParticleBudget.LIMIT - blockEmitted, actorEmitted);
            assertFalse(BlockParticleBudget.acquireObject(world));
        } finally {
            BlockParticleBudget.endExportSession(s);
            BlockParticleBudget.endWave();
        }
    }

    @Test void exportSessionsAreIsolatedAndStaleSessionIdIsIgnored() {
        Object world = new Object();
        long s1 = BlockParticleBudget.beginExportSession();
        try {
            BlockParticleBudget.setExportFrame(0.0f, false);
            for (int i = 0; i < BlockParticleBudget.LIMIT; i++) assertTrue(BlockParticleBudget.acquireObject(world));
            assertFalse(BlockParticleBudget.acquireObject(world));
        } finally {
            BlockParticleBudget.endExportSession(s1);
        }
        assertFalse(BlockParticleBudget.isExportSessionActive());

        // Start a brand-new export session at the SAME timestamp 0.0s -> full budget available
        long s2 = BlockParticleBudget.beginExportSession();
        try {
            assertTrue(BlockParticleBudget.isExportSessionActive());
            // Ending stale s1 must NOT terminate s2
            BlockParticleBudget.endExportSession(s1);
            assertTrue(BlockParticleBudget.isExportSessionActive());

            BlockParticleBudget.setExportFrame(0.0f, false);
            assertTrue(BlockParticleBudget.acquireObject(world));
        } finally {
            BlockParticleBudget.endExportSession(s2);
        }
        assertFalse(BlockParticleBudget.isExportSessionActive());
    }

    @Test void endingOrCancelingExportRestoresLiveBudgetCleanly() {
        Object world = new Object();
        BlockParticleBudget.endWave();
        // Exhaust live window 777
        for (int i = 0; i < BlockParticleBudget.LIMIT; i++) assertTrue(BlockParticleBudget.acquire(world, 777));
        assertFalse(BlockParticleBudget.acquire(world, 777));

        // Run & cancel an export session; must not corrupt live window state
        long s = BlockParticleBudget.beginExportSession();
        BlockParticleBudget.setExportFrame(5.0f, false);
        assertTrue(BlockParticleBudget.acquireObject(world));
        BlockParticleBudget.endExportSession(s);

        assertFalse(BlockParticleBudget.isExportSessionActive());
        // Live mode resumes normally on next window 778
        assertTrue(BlockParticleBudget.acquire(world, 778));
    }

    @Test void exportWorldSwitchResetsBudgetWithoutLeftover() {
        Object world1 = new Object();
        Object world2 = new Object();
        long s = BlockParticleBudget.beginExportSession();
        try {
            BlockParticleBudget.setExportFrame(1.00f, false);
            for (int i = 0; i < BlockParticleBudget.LIMIT; i++) assertTrue(BlockParticleBudget.acquireObject(world1));
            assertFalse(BlockParticleBudget.acquireObject(world1));

            // Switching ClientWorld resets budget cleanly
            assertTrue(BlockParticleBudget.acquireObject(world2));
        } finally {
            BlockParticleBudget.endExportSession(s);
        }
    }

    @Test void exportNextEmitterAcrossWindowBoundarySeesFreshBudget() {
        Object world = new Object();
        long s = BlockParticleBudget.beginExportSession();
        try {
            BlockParticleBudget.setExportFrame(0.00f, false);
            for (int i = 0; i < BlockParticleBudget.LIMIT; i++) assertTrue(BlockParticleBudget.acquireObject(world));
            assertFalse(BlockParticleBudget.acquireObject(world));

            // Advance to next 50 ms window BEFORE calling nextEmitter(4)
            BlockParticleBudget.setExportFrame(0.05f, false);
            BlockParticleBudget.nextEmitter(4);
            int emitted = 0;
            while (BlockParticleBudget.acquireObject(world)) emitted++;
            assertEquals(BlockParticleBudget.LIMIT / 4, emitted);
        } finally {
            BlockParticleBudget.endExportSession(s);
            BlockParticleBudget.endWave();
        }
    }
}
