package com.director.core.animation;

import com.director.core.animation.sequence.BlockSequenceEntry;
import com.director.core.container.AnimationMode;
import net.minecraft.util.math.BlockPos;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-051-01 / DIR-051-03: pose sampling is a pure function of (config, clip window, time, seed).
 * Uses production evaluators {@link BlockAnimationEngine#samplePreview} and
 * {@link WholeContainerAnimation#sample} — not a reimplemented formula.
 */
class BlockAnimationSamplingDeterminismTest {

    private static ClipAnimationConfig fadeConfig() {
        ClipAnimationConfig config = ClipAnimationConfig.defaultConfig();
        config.setMode(AnimationMode.FADE_IN);
        config.setEasing("LINEAR");
        config.setDuration(1f);
        config.setDelay(0f);
        config.setPhase(ClipAnimationConfig.AnimationPhase.ENTER);
        config.getParams().clear();
        config.getParams().put("startOpacity", 0f);
        config.getParams().put("endOpacity", 1f);
        return config;
    }

    private static ClipAnimationConfig assembleConfig() {
        ClipAnimationConfig config = ClipAnimationConfig.defaultConfig();
        config.setMode(AnimationMode.ASSEMBLE);
        config.setEasing("LINEAR");
        config.setDuration(1f);
        config.setDelay(0f);
        config.setPhase(ClipAnimationConfig.AnimationPhase.ENTER);
        return config;
    }

    private static ClipAnimationConfig wholeTransformConfig() {
        ClipAnimationConfig config = ClipAnimationConfig.defaultConfig();
        config.setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        config.setDuration(2f);
        config.setDelay(0f);
        config.setEasing("LINEAR");
        var settings = config.getWholeContainer();
        settings.setEffect(WholeContainerAnimationConfig.Effect.TRANSFORM);
        settings.setOffset(4f, -8f, 12f);
        settings.setRotation(90f, 180f, -45f);
        settings.setScale(0.5f);
        settings.setTranslationEnabled(true);
        settings.setRotationEnabled(true);
        settings.setScaleEnabled(true);
        settings.setOpacityEnabled(false);
        return config;
    }

    private static BlockSequenceEntry entry(BlockPos pos, float normalized) {
        return new BlockSequenceEntry(pos, normalized, 0, normalized);
    }

    private static Pose capturePerBlock(ClipAnimationConfig config, BlockPos pos, float normalized,
                                        float clipStart, float clipEnd, float now, long seed) {
        BlockAnimationSnapshot snap = BlockAnimationEngine.samplePreview(
                pos, null, config, entry(pos, normalized), clipStart, clipEnd, now, seed);
        return Pose.from(snap);
    }

    private record Pose(boolean visible, boolean finished, float alpha, float raw, float eased, Matrix4f matrix) {
        static Pose from(BlockAnimationSnapshot snap) {
            Matrix4f matrix = null;
            if (snap.getTransform() != null) {
                matrix = new Matrix4f(snap.getTransform().peek().getPositionMatrix());
            }
            return new Pose(snap.isVisible(), snap.isAnimationFinished(), snap.getAlpha(),
                    snap.getRawProgress(), snap.getEasedProgress(), matrix);
        }

        void assertSameAs(Pose other) {
            assertEquals(visible, other.visible);
            assertEquals(finished, other.finished);
            assertEquals(alpha, other.alpha, 1e-6f);
            assertEquals(raw, other.raw, 1e-6f);
            assertEquals(eased, other.eased, 1e-6f);
            if (matrix == null) {
                assertNull(other.matrix);
            } else {
                assertNotNull(other.matrix);
                assertEquals(matrix, other.matrix);
            }
        }
    }

    @Test
    void sameTimeSampledOneHundredTimesIsIdentical() {
        ClipAnimationConfig config = assembleConfig();
        BlockPos pos = new BlockPos(2, 4, 6);
        Pose first = capturePerBlock(config, pos, 0f, 0f, 2f, 0.5f, 42L);
        for (int i = 0; i < 100; i++) {
            first.assertSameAs(capturePerBlock(config, pos, 0f, 0f, 2f, 0.5f, 42L));
        }
    }

    @Test
    void sequentialSamplesMatchDirectSeekToTargetTime() {
        ClipAnimationConfig config = fadeConfig();
        BlockPos pos = BlockPos.ORIGIN;
        float target = 0.37f;
        Pose direct = capturePerBlock(config, pos, 0f, 0f, 1f, target, 7L);

        Pose walked = null;
        for (int i = 0; i <= 37; i++) {
            walked = capturePerBlock(config, pos, 0f, 0f, 1f, i / 100f, 7L);
        }
        assertNotNull(walked);
        direct.assertSameAs(walked);
    }

    @Test
    void samplingLaterThenEarlierMatchesDirectEarlierSample() {
        ClipAnimationConfig config = assembleConfig();
        BlockPos pos = new BlockPos(1, 2, 3);
        Pose earlyDirect = capturePerBlock(config, pos, 0.25f, 0f, 2f, 0.4f, 99L);
        capturePerBlock(config, pos, 0.25f, 0f, 2f, 1.5f, 99L);
        earlyDirect.assertSameAs(capturePerBlock(config, pos, 0.25f, 0f, 2f, 0.4f, 99L));

        WholeContainerAnimation.Frame mid = WholeContainerAnimation.sample(wholeTransformConfig(), 10f, 20f, 11f, false);
        WholeContainerAnimation.sample(wholeTransformConfig(), 10f, 20f, 18f, false);
        assertEquals(mid, WholeContainerAnimation.sample(wholeTransformConfig(), 10f, 20f, 11f, false));
    }

    @Test
    void startAndEndBoundaryBehaviorIsStable() {
        ClipAnimationConfig config = fadeConfig();
        BlockPos pos = BlockPos.ORIGIN;
        Pose before = capturePerBlock(config, pos, 0f, 0f, 1f, -0.01f, 1L);
        // isVisible() requires alpha > 0; delay/pre-start frames are hidden.
        assertFalse(before.visible());
        assertEquals(0f, before.raw(), 1e-6f);

        Pose atStart = capturePerBlock(config, pos, 0f, 0f, 1f, 0f, 1L);
        // FADE_IN at t=0 has alpha=startOpacity(0) → isVisible() false by product contract.
        assertEquals(0f, atStart.raw(), 1e-6f);
        assertEquals(0f, atStart.alpha(), 1e-6f);
        assertFalse(atStart.finished());
        assertFalse(atStart.visible());

        Pose mid = capturePerBlock(config, pos, 0f, 0f, 1f, 0.5f, 1L);
        assertTrue(mid.visible());
        assertEquals(0.5f, mid.raw(), 1e-6f);
        assertEquals(0.5f, mid.alpha(), 1e-6f);

        Pose atEnd = capturePerBlock(config, pos, 0f, 0f, 1f, 1f, 1L);
        assertTrue(atEnd.visible());
        assertTrue(atEnd.finished());
        assertEquals(1f, atEnd.raw(), 1e-6f);
        assertEquals(1f, atEnd.alpha(), 1e-6f);

        Pose after = capturePerBlock(config, pos, 0f, 0f, 1f, 1.5f, 1L);
        atEnd.assertSameAs(after);
    }

    @Test
    void zeroDurationAndNonFiniteTimeStaySafe() {
        ClipAnimationConfig instant = ClipAnimationConfig.defaultConfig();
        instant.setMode(AnimationMode.INSTANT);
        instant.setDuration(0.0001f);
        instant.setDelay(0f);
        Pose after = capturePerBlock(instant, BlockPos.ORIGIN, 0f, 0f, 1f, 0.5f, 3L);
        assertTrue(after.visible());

        ClipAnimationConfig fade = fadeConfig();
        Pose nan = capturePerBlock(fade, BlockPos.ORIGIN, 0f, 0f, 1f, Float.NaN, 3L);
        Pose atStart = capturePerBlock(fade, BlockPos.ORIGIN, 0f, 0f, 1f, 0f, 3L);
        nan.assertSameAs(atStart);

        Pose inf = capturePerBlock(fade, BlockPos.ORIGIN, 0f, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.5f, 3L);
        assertTrue(Float.isFinite(inf.alpha()));
        assertTrue(Float.isFinite(inf.raw()));

        WholeContainerAnimation.Frame wholeNan =
                WholeContainerAnimation.sample(wholeTransformConfig(), 10f, 20f, Float.NaN, false);
        assertEquals(WholeContainerAnimation.sample(wholeTransformConfig(), 10f, 20f, 10f, false), wholeNan);
    }

    @Test
    void nonZeroClipStartUsesLocalWindowNotAbsoluteTime() {
        ClipAnimationConfig config = fadeConfig();
        config.setDelay(0.5f);
        // Clip [10, 12], delay 0.5 → window starts at 10.5
        Pose mid = capturePerBlock(config, BlockPos.ORIGIN, 0f, 10f, 12f, 11f, 5L);
        assertTrue(mid.visible());
        assertEquals(0.5f, mid.raw(), 1e-5f);

        Pose duringDelay = capturePerBlock(config, BlockPos.ORIGIN, 0f, 10f, 12f, 10.25f, 5L);
        assertFalse(duringDelay.visible());
    }

    @Test
    void samplingDoesNotMutateAuthoredConfigParams() {
        ClipAnimationConfig config = assembleConfig();
        config.getParams().put("marker", "base");
        Map<String, Object> before = Map.copyOf(config.getParams());
        for (int i = 0; i < 20; i++) {
            capturePerBlock(config, new BlockPos(i, 0, 0), 0f, 0f, 1f, 0.3f, 11L);
        }
        assertEquals(before, config.getParams());
        assertEquals("base", config.getParams().get("marker"));
    }

    @Test
    void repeatPlaybackDoesNotAccumulateTransform() {
        ClipAnimationConfig config = assembleConfig();
        BlockPos pos = new BlockPos(8, 8, 8);
        List<Pose> cycleA = new ArrayList<>();
        List<Pose> cycleB = new ArrayList<>();
        float[] times = {0f, 0.25f, 0.5f, 0.75f, 1f, 1.25f};
        for (float t : times) {
            cycleA.add(capturePerBlock(config, pos, 0f, 0f, 2f, t, 42L));
        }
        for (float t : times) {
            cycleB.add(capturePerBlock(config, pos, 0f, 0f, 2f, t, 42L));
        }
        for (int i = 0; i < times.length; i++) {
            cycleA.get(i).assertSameAs(cycleB.get(i));
        }
    }

    @Test
    void wholeContainerSeekAndRewindMatchDirectSample() {
        ClipAnimationConfig config = wholeTransformConfig();
        WholeContainerAnimation.Frame target =
                WholeContainerAnimation.sample(config, 0f, 10f, 1f, false);
        for (float t = 0f; t <= 1f; t += 0.05f) {
            WholeContainerAnimation.sample(config, 0f, 10f, t, false);
        }
        assertEquals(target, WholeContainerAnimation.sample(config, 0f, 10f, 1f, false));
        WholeContainerAnimation.sample(config, 0f, 10f, 3f, false);
        assertEquals(target, WholeContainerAnimation.sample(config, 0f, 10f, 1f, false));
    }

    @Test
    void easingRejectsNonFiniteProgress() {
        assertEquals(0f, com.director.core.animation.easing.EasingFunction.LINEAR.apply(Float.NaN), 0f);
        assertEquals(0f, com.director.core.animation.easing.EasingFunction.LINEAR.apply(Float.POSITIVE_INFINITY), 0f);
        assertEquals(0.5f, com.director.core.animation.easing.EasingFunction.LINEAR.apply(0.5f), 0f);
    }
}
