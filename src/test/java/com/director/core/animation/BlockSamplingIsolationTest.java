package com.director.core.animation;

import com.director.core.animation.effect.EffectInstance;
import com.director.core.animation.effect.EffectType;
import com.director.core.animation.effect.ui.EffectUIUtils;
import com.director.core.animation.sequence.BlockSequenceEntry;
import com.director.core.animation.transform.AnimationTransformerFactory;
import com.director.core.container.AnimationMode;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BlockSamplingIsolationTest {
    private static float sample(ClipAnimationConfig config) {
        var entry = new BlockSequenceEntry(BlockPos.ORIGIN, 0, 0, 0);
        return BlockAnimationEngine.samplePreview(BlockPos.ORIGIN, null, config, entry, 0, 1, .5f, 42).getAlpha();
    }

    @Test void defaultsAreSharedButNeverWritable() {
        var factory = AnimationTransformerFactory.getInstance();
        for (var mode : AnimationMode.values()) {
            var defaults = factory.defaultsFor(mode);
            assertSame(defaults, factory.defaultsFor(mode));
            assertEquals(factory.getTransformer(mode).getDefaultParams(), defaults);
            assertThrows(UnsupportedOperationException.class, () -> defaults.put("alpha", 0f));
        }
    }

    @Test void fadeMultiplierAndTransformerOutputsStayLocalToOneSample() {
        var config = ClipAnimationConfig.defaultConfig();
        config.setMode(AnimationMode.FADE_IN);
        config.setEasing("LINEAR");
        config.setDuration(1);
        config.setDelay(0);
        config.setPhase(ClipAnimationConfig.AnimationPhase.ENTER);
        var params = config.getParams();
        params.clear();
        params.put("startOpacity", .5f);
        params.put("opacityFade", "true");
        params.put("opacityFadeIntensity", "2");
        var original = Map.copyOf(params);
        assertEquals(.75f * .25f, sample(config), 1e-6f);
        assertEquals(original, params);
        params.clear();
        assertEquals(.5f, sample(config), 1e-6f);
        assertTrue(params.isEmpty());
        params.put("opacityFade", true);
        params.put("opacityFadeIntensity", Float.NaN);
        assertEquals(.25f, sample(config), 1e-6f);
        config.setPhase(ClipAnimationConfig.AnimationPhase.EXIT);
        assertEquals(.5f, sample(config), 1e-6f);
    }

    @Test void invalidEffectInputsCannotPropagateNonFiniteNumbers() {
        var effect = new EffectInstance(EffectType.DUST_BURST);
        effect.setStartOffset(Float.NaN);
        effect.setDuration(Float.POSITIVE_INFINITY);
        assertEquals(0f, effect.getStartOffset());
        assertEquals(0f, effect.getDuration());
        effect.setStartOffset(4);
        effect.setDuration(-1);
        assertEquals(1f, effect.getStartOffset());
        assertEquals(0f, effect.getDuration());
        effect.getParams().put("radius", "Infinity");
        effect.getParams().put("count", Double.NaN);
        assertEquals(.6f, effect.getFloat("radius", .6f));
        assertEquals(2, EffectUIUtils.getInt(effect.getParams(), "count", 2));
        var frame = new BlockAnimationSnapshot(BlockPos.ORIGIN, null);
        frame.setAlpha(Float.NaN);
        assertEquals(0f, frame.getAlpha());
    }

    @Test void fadeKeepsLegacyAxisScalingAndOpaqueOverlay() {
        for (var mode : new AnimationMode[]{AnimationMode.FADE_IN, AnimationMode.FADE_OUT}) {
            var config = ClipAnimationConfig.defaultConfig();
            config.setMode(mode);
            config.setEasing("LINEAR");
            config.setDuration(1);
            config.setDelay(0);
            var params = config.getParams();
            params.clear();
            params.put("startOpacity", .2f);
            params.put("endOpacity", .8f);
            var entry = new BlockSequenceEntry(BlockPos.ORIGIN, 0, 0, 0);
            var fade = BlockAnimationEngine.samplePreview(BlockPos.ORIGIN, null, config, entry, 0, 1, .5f, 42);
            assertNull(fade.getTransform());
            assertEquals(.5f, fade.getAlpha(), 1e-6f);
            params.put("scaleX", .5f);
            var scaled = BlockAnimationEngine.samplePreview(BlockPos.ORIGIN, null, config, entry, 0, 1, .5f, 42);
            assertEquals(fade.getAlpha(), scaled.getAlpha());
            assertEquals(.5f, scaled.getTransform().peek().getPositionMatrix().m00(), 1e-6f);
            params.clear();
            params.put("startOpacity", 1f);
            params.put("endOpacity", 1f);
            assertNotNull(BlockAnimationEngine.samplePreview(BlockPos.ORIGIN, null, config, entry, 0, 1, .5f, 42).getTransform());
        }
    }

    @Test void assembleReseedsEverySample() {
        var config = ClipAnimationConfig.defaultConfig();
        config.setMode(AnimationMode.ASSEMBLE);
        config.setDuration(1);
        config.setDelay(0);
        var pos = new BlockPos(3, 5, 7);
        var entry = new BlockSequenceEntry(pos, 0, 0, 0);
        java.util.function.LongFunction<org.joml.Matrix4f> matrix = seed ->
                new org.joml.Matrix4f(BlockAnimationEngine.samplePreview(pos, null, config, entry, 0, 1, .5f, seed)
                        .getTransform().peek().getPositionMatrix());
        var first = matrix.apply(42);
        assertNotEquals(first, matrix.apply(43));
        assertEquals(first, matrix.apply(42));
    }
}
