package com.director.core.animation;
import com.director.core.animation.effect.*;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class OneShotDispatchContractTest {
    @Test void crossedWindowsDispatchOnceAtZeroAndRewindRearms() {
        BlockAnimationEngine.resetEffects();
        try {
            var config=ClipAnimationConfig.defaultConfig();
            var effect=new EffectInstance(EffectType.DUST_BURST);effect.setStartOffset(.6f);effect.setDuration(.1f);
            effect.setTriggerMode(EffectInstance.TriggerMode.ONE_SHOT);config.addEffect(effect);
            var snapshot=new BlockAnimationSnapshot(BlockPos.ORIGIN,null);
            var dispatched=new java.util.ArrayList<Float>();
            BlockAnimationEngine.EffectRenderer recorder=(impl,state,t,instance,seed)->dispatched.add(t);
            for(float raw:new float[]{.1f,.95f,.95f,.2f,.7f,.9f}) {
                snapshot.setRawProgress(raw);BlockAnimationEngine.applyEffects(snapshot,config,raw,12,recorder);
            }
            assertEquals(java.util.List.of(0f,0f),dispatched);
        } finally {BlockAnimationEngine.resetEffects();}
    }
    @Test void initialSeekIntoMiddleDoesNotBurstAndLoopStartDoesNotRepeatOnPausedFrame() {
        BlockAnimationEngine.resetEffects();
        try {
            var config=ClipAnimationConfig.defaultConfig();
            var effect=new EffectInstance(EffectType.DUST_BURST);effect.setStartOffset(0);
            effect.setTriggerMode(EffectInstance.TriggerMode.ONE_SHOT);config.addEffect(effect);
            var snapshot=new BlockAnimationSnapshot(BlockPos.ORIGIN,null);
            var dispatched=new java.util.ArrayList<Float>();
            BlockAnimationEngine.EffectRenderer recorder=(impl,state,t,instance,seed)->dispatched.add(t);
            for(float raw:new float[]{.5f,1f,0f,0f}) {
                snapshot.setRawProgress(raw);BlockAnimationEngine.applyEffects(snapshot,config,raw,12,recorder);
            }
            assertEquals(java.util.List.of(0f),dispatched);
        } finally {BlockAnimationEngine.resetEffects();}
    }
}
