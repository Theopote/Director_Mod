package com.director.core.animation;

import com.director.client.DirectorClient;
import com.director.client.debug.DirectorPerformanceDiagnostics;
import com.director.core.animation.effect.BlockParticleBudget;
import com.director.core.animation.effect.EffectInstance;
import com.director.core.animation.effect.EffectType;
import com.director.core.container.AnimationMode;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.playback.TimelineSamplingContext;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-G.1 tests for tiered {@link BlockAnimationEngine} ONE_SHOT gate semantics:
 * <ul>
 *   <li>ONE_SHOT consumes its trigger even when particle budget is exhausted and never replays when budget recovers;</li>
 *   <li>CONTINUOUS effects resume normally once budget recovers;</li>
 *   <li>Rewinding rearms ONE_SHOT;</li>
 *   <li>Different scopes / clips / blocks / effects remain strictly isolated;</li>
 *   <li>Disconnect / Director close disables performance diagnostics cleanly.</li>
 * </ul>
 */
class Phase210G1EffectGateAndLifecycleTest {

    @AfterEach
    void tearDown() {
        BlockAnimationEngine.resetEffects();
        DirectorPerformanceDiagnostics.get().setEnabled(false);
        DirectorPerformanceDiagnostics.get().reset();
    }

    @Test
    void oneShotConsumesTriggerWhenBudgetExhaustedAndNeverReplaysOnRecovery() {
        ClipAnimationConfig cfg = new TimelineClip("Tower", 0f, 5f, 0xFF4A90E2).getAnimationConfigForEditing();
        cfg.setMode(AnimationMode.FALL_DOWN);
        cfg.setDuration(1.0f);

        EffectInstance oneShot = new EffectInstance(EffectType.DUST_BURST);
        oneShot.setTriggerMode(EffectInstance.TriggerMode.ONE_SHOT);
        oneShot.setStartOffset(0.5f);
        oneShot.setDuration(0.2f);
        cfg.addEffect(oneShot);

        EffectInstance continuous = new EffectInstance(EffectType.GLOW_PULSE);
        continuous.setTriggerMode(EffectInstance.TriggerMode.CONTINUOUS);
        continuous.setStartOffset(0.0f);
        continuous.setDuration(1.0f);
        cfg.addEffect(continuous);

        BlockPos pos = new BlockPos(10, 64, 10);
        AtomicInteger oneShotCalls = new AtomicInteger();
        AtomicInteger continuousCalls = new AtomicInteger();
        boolean[] budgetAvailable = { false };

        BlockAnimationEngine.EffectRenderer spy = (effect, snap, t, inst, seed) -> {
            if (!budgetAvailable[0]) {
                // Simulates budget fast-skip inside effect.render()
                return;
            }
            if (inst.getId().equals(oneShot.getId())) {
                oneShotCalls.incrementAndGet();
            } else if (inst.getId().equals(continuous.getId())) {
                continuousCalls.incrementAndGet();
            }
        };

        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.PREVIEW)) {
            // t=0.2 (before 0.5 threshold) -> arms gate, budget unavailable
            BlockAnimationSnapshot s1 = BlockAnimationEngine.samplePreview(pos, null, cfg, null, 0f, 5f, 0.2f, 1L);
            BlockAnimationEngine.applyEffects(s1, cfg, 0.2f, 1L, spy);
            assertTrue(BlockAnimationEngine.oneShotsArmed(pos, cfg));

            // t=0.6 (crosses 0.5 threshold while budget is EXHAUSTED!) -> gate MUST consume trigger
            BlockAnimationSnapshot s2 = BlockAnimationEngine.samplePreview(pos, null, cfg, null, 0f, 5f, 0.6f, 1L);
            BlockAnimationEngine.applyEffects(s2, cfg, 0.6f, 1L, spy);
            assertEquals(0, oneShotCalls.get(), "Exhausted budget skips particle emission");

            // Budget recovers at t=0.7 -> ONE_SHOT must NOT replay, CONTINUOUS must resume normally!
            budgetAvailable[0] = true;
            BlockAnimationSnapshot s3 = BlockAnimationEngine.samplePreview(pos, null, cfg, null, 0f, 5f, 0.7f, 1L);
            BlockAnimationEngine.applyEffects(s3, cfg, 0.7f, 1L, spy);
            assertEquals(0, oneShotCalls.get(), "Missed ONE_SHOT must NEVER replay after budget recovers");
            assertEquals(1, continuousCalls.get(), "CONTINUOUS effect must resume once budget recovers");

            // Rewind to t=0.2 then advance past 0.5 -> ONE_SHOT rearms and fires once!
            BlockAnimationSnapshot sRewind = BlockAnimationEngine.samplePreview(pos, null, cfg, null, 0f, 5f, 0.2f, 1L);
            BlockAnimationEngine.applyEffects(sRewind, cfg, 0.2f, 1L, spy);
            BlockAnimationSnapshot sReplay = BlockAnimationEngine.samplePreview(pos, null, cfg, null, 0f, 5f, 0.6f, 1L);
            BlockAnimationEngine.applyEffects(sReplay, cfg, 0.6f, 1L, spy);
            assertEquals(1, oneShotCalls.get(), "Rewinding must rearm ONE_SHOT for next forward crossing");
        }
    }

    @Test
    void tieredGateIsolatesScopesAndDisconnectStopsDiagnostics() {
        ClipAnimationConfig cfgA = new TimelineClip("A", 0f, 5f, 0).getAnimationConfigForEditing();
        ClipAnimationConfig cfgB = new TimelineClip("B", 0f, 5f, 0).getAnimationConfigForEditing();
        EffectInstance eff = new EffectInstance(EffectType.FLASH_WHITE);
        eff.setTriggerMode(EffectInstance.TriggerMode.ONE_SHOT);
        cfgA.addEffect(eff);
        cfgB.addEffect(eff.copy());

        BlockPos pos = new BlockPos(5, 64, 5);
        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.PREVIEW)) {
            BlockAnimationEngine.primeEffectsBeforeStart(pos, cfgA, 0.0f);
            assertTrue(BlockAnimationEngine.oneShotsArmed(pos, cfgA));
            assertFalse(BlockAnimationEngine.oneShotsArmed(pos, cfgB),
                    "Priming clip A must not arm clip B at the same BlockPos");
        }

        // Diagnostics lifecycle: enabled -> disconnect -> cleanly disabled
        DirectorPerformanceDiagnostics diag = DirectorPerformanceDiagnostics.get();
        diag.setEnabled(true);
        diag.recordEffectBudgetFastSkip();
        assertEquals(1, diag.snapshot().effectBudgetFastSkips());
        DirectorClient.cleanupSessionOnDisconnect();
        assertFalse(diag.isEnabled(), "Disconnect cleanup must disable performance diagnostics");
    }
}
