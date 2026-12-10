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
}
