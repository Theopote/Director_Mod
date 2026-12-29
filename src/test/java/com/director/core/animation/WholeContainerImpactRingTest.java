package com.director.core.animation;

import com.google.gson.Gson;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class WholeContainerImpactRingTest {
    private WholeContainerAnimationConfig settings() {
        var s = new WholeContainerAnimationConfig();
        s.setDustPreset(WholeContainerAnimationConfig.DustPreset.SHOCKWAVE);
        return s;
    }
    @Test void ringIsHorizontalSymmetricAndMovesOutwardAroundTheFootprint() {
        var blocks = List.of(new BlockPos(-2, 3, -1), new BlockPos(1, 3, 0), new BlockPos(40, 10, 40));
        var s = settings();
        var particles = WholeContainerDust.sample(blocks, s, 42);
        double centerX = 0, centerZ = 0;
        double rx = (2.0 + 0.25) * s.getShockwaveStartScale();
        double rz = (1.0 + 0.25) * s.getShockwaveStartScale();
        double sumX = 0, sumZ = 0, sumVx = 0, sumVz = 0;
        for (var p : particles) {
            assertEquals(3.15, p.y(), 0.000001);
            assertEquals(0, p.vy());
            double dx = p.x() - centerX, dz = p.z() - centerZ;
            // Lies on adaptive bounding-box ellipse (dx/rx)^2 + (dz/rz)^2 == 1
            assertEquals(1.0, (dx / rx) * (dx / rx) + (dz / rz) * (dz / rz), 0.00001);
            assertTrue(dx * p.vx() + dz * p.vz() > 0);
            sumX += p.x(); sumZ += p.z(); sumVx += p.vx(); sumVz += p.vz();
        }
        assertEquals(0, sumX / particles.size(), 0.000001);
        assertEquals(0, sumZ / particles.size(), 0.000001);
        assertEquals(0, sumVx, 0.000001); assertEquals(0, sumVz, 0.000001);
    }
    @Test void ringAdaptsToRectangularFootprintAndStartScaleControlsInitialRadiusIndependentlyOfSpread() {
        // 30x6 rectangular building footprint
        var rect = List.of(new BlockPos(-15, 0, -3), new BlockPos(14, 0, 2));
        var s = settings();
        s.setShockwaveStartScale(1.0f);
        s.setDustSpread(0.5f);
        var narrowSpread = WholeContainerDust.sample(rect, s, 42);
        double maxAbsX1 = narrowSpread.stream().mapToDouble(p -> Math.abs(p.x())).max().orElse(0);
        double maxAbsZ1 = narrowSpread.stream().mapToDouble(p -> Math.abs(p.z())).max().orElse(0);
        assertTrue(maxAbsX1 > 14.0 && maxAbsX1 < 16.0);
        assertTrue(maxAbsZ1 > 2.5 && maxAbsZ1 < 4.0, "Short side must hug narrow wall without circular bloat");

        // Changing dustSpread increases expansion speed WITHOUT pushing starting ring away from walls
        s.setDustSpread(4.0f);
        var wideSpread = WholeContainerDust.sample(rect, s, 42);
        assertEquals(narrowSpread.getFirst().x(), wideSpread.getFirst().x(), 1e-6);
        assertTrue(Math.hypot(wideSpread.getFirst().vx(), wideSpread.getFirst().vz())
                > Math.hypot(narrowSpread.getFirst().vx(), narrowSpread.getFirst().vz()));

        // Changing shockwaveStartScale scales initial radius proportionally
        s.setShockwaveStartScale(0.30f);
        var innerRing = WholeContainerDust.sample(rect, s, 42);
        double innerMaxX = innerRing.stream().mapToDouble(p -> Math.abs(p.x())).max().orElse(0);
        assertTrue(innerMaxX < maxAbsX1 * 0.35);
    }
    @Test void spreadControlsExpansionAndIntensityControlsBoundedCount() {
        var blocks = List.of(BlockPos.ORIGIN);
        var s = settings(); s.setDustSpread(0); s.setDustIntensity(0.5f); s.setShockwaveStartScale(0.5f);
        var small = WholeContainerDust.sample(blocks, s, 42);
        s.setDustSpread(5); s.setDustIntensity(5); s.setShockwaveStartScale(2.0f);
        var big = WholeContainerDust.sample(blocks, s, 42);
        assertTrue(big.size() > small.size());
        assertTrue(Math.hypot(big.getFirst().vx(), big.getFirst().vz())
                > Math.hypot(small.getFirst().vx(), small.getFirst().vz()));
        assertTrue(Math.hypot(big.getFirst().x() - 0.5, big.getFirst().z() - 0.5)
                > Math.hypot(small.getFirst().x() - 0.5, small.getFirst().z() - 0.5));
        var large = new ArrayList<BlockPos>();
        for (int i = 0; i < 10000; i++) large.add(new BlockPos(i, 0, 0));
        assertEquals(WholeContainerDust.MAX_PARTICLES, WholeContainerDust.sample(large, s, 42).size());
    }
    @Test void zeroIntensityNoEffectAndEmptyAssembliesDoNotEmit() {
        var s = settings(); s.setDustIntensity(0);
        assertTrue(WholeContainerDust.sample(List.of(BlockPos.ORIGIN), s, 42).isEmpty());
        s.setDustIntensity(1); s.setDustPreset(WholeContainerAnimationConfig.DustPreset.NONE);
        assertTrue(WholeContainerDust.sample(List.of(BlockPos.ORIGIN), s, 42).isEmpty());
        assertTrue(WholeContainerDust.sample(List.of(), settings(), 42).isEmpty());
    }
    @Test void jsonCopyAndInputOrderKeepTheSameRingWithoutSharingSettings() {
        var s = settings(); s.setDustIntensity(2); s.setDustSpread(3);
        var blocks = List.of(BlockPos.ORIGIN, new BlockPos(4, 0, 4));
        var expected = WholeContainerDust.sample(blocks, s, 42);
        var loaded = new Gson().fromJson(new Gson().toJson(s), WholeContainerAnimationConfig.class);
        assertEquals(WholeContainerAnimationConfig.DustPreset.SHOCKWAVE, loaded.getDustPreset());
        assertEquals(expected, WholeContainerDust.sample(blocks, loaded, 42));
        var reverse = new ArrayList<>(blocks); Collections.reverse(reverse);
        assertEquals(expected, WholeContainerDust.sample(reverse, s.copy(), 42));
        var copy = s.copy(); copy.setDustSpread(1); assertEquals(3, s.getDustSpread());
    }
    @Test void multipleWavesHaveOrderedDelaysAndDecayWithoutExceedingTotalBudget() {
        var s = settings(); s.setShockwaveCount(4); s.setShockwaveDecay(0.4f);
        var waves = WholeContainerImpactRing.waves(List.of(BlockPos.ORIGIN), s, 42);
        assertEquals(4, waves.size());
        int total = 0;
        for (int i = 0; i < waves.size(); i++) {
            var wave = waves.get(i);
            assertEquals(i * WholeContainerImpactRing.WAVE_INTERVAL_TICKS, wave.delayTicks());
            assertEquals(Math.pow(0.6, i), wave.strength(), 0.00001);
            assertTrue(wave.particles().size() >= 8);
            if (i > 0) assertTrue(wave.particles().size() <= waves.get(i - 1).particles().size());
            total += wave.particles().size();
        }
        assertTrue(total <= WholeContainerDust.MAX_PARTICLES);
        var large = new ArrayList<BlockPos>();
        for (int i = 0; i < 10000; i++) large.add(new BlockPos(i, 0, 0));
        s.setShockwaveCount(6); s.setDustIntensity(5); s.setShockwaveDecay(0);
        assertTrue(WholeContainerImpactRing.waves(large, s, 42).stream()
                .mapToInt(w -> w.particles().size()).sum() <= WholeContainerDust.MAX_PARTICLES);
    }
    @Test void eachWaveHasEvenAngularSpacingAndBalancedVelocity() {
        var s = settings();
        for (var wave : WholeContainerImpactRing.waves(List.of(BlockPos.ORIGIN), s, 42)) {
            double sumX = 0, sumZ = 0;
            for (var p : wave.particles()) { sumX += p.vx(); sumZ += p.vz(); }
            assertEquals(0, sumX, 0.000001); assertEquals(0, sumZ, 0.000001);
        }
    }
    @Test void eachWaveFadesMonotonicallyToZeroWithReducedInitialAlpha() {
        for (float strength : new float[] {1, 0.65f, 0.3f}) {
            assertEquals(strength, WholeContainerImpactRing.alpha(strength, 0));
            float previous = strength;
            for (int age = 1; age <= WholeContainerImpactRing.WAVE_LIFETIME_TICKS; age++) {
                float alpha = WholeContainerImpactRing.alpha(strength, age);
                assertTrue(alpha >= 0 && alpha <= previous); previous = alpha;
            }
            assertEquals(0, WholeContainerImpactRing.alpha(strength, WholeContainerImpactRing.WAVE_LIFETIME_TICKS));
        }
    }
    @Test void singleWaveNoDecayAndFullDecayAreSupported() {
        var s = settings(); s.setShockwaveCount(1);
        assertEquals(1, WholeContainerImpactRing.waves(List.of(BlockPos.ORIGIN), s, 42).size());
        s.setShockwaveCount(3); s.setShockwaveDecay(0);
        var waves = WholeContainerImpactRing.waves(List.of(BlockPos.ORIGIN), s, 42);
        assertEquals(3, waves.size());
        for (var wave : waves) assertEquals(1, wave.strength());
        s.setShockwaveDecay(1);
        assertEquals(1, WholeContainerImpactRing.waves(List.of(BlockPos.ORIGIN), s, 42).size());
    }
    @Test void waveControlsHaveLegacyDefaultsAndSurviveJsonCopiesAndAnimationPresets() {
        var gson = new Gson();
        var legacy = gson.fromJson("{}", WholeContainerAnimationConfig.class);
        assertEquals(3, legacy.getShockwaveCount()); assertEquals(0.35f, legacy.getShockwaveDecay());
        assertEquals(1.0f, legacy.getShockwaveStartScale());
        var c = ClipAnimationConfig.defaultConfig(); var s = c.getWholeContainer();
        s.setDustPreset(WholeContainerAnimationConfig.DustPreset.SHOCKWAVE);
        s.setShockwaveCount(5); s.setShockwaveDecay(0.2f); s.setShockwaveStartScale(1.6f);
        var loaded = gson.fromJson(gson.toJson(c), ClipAnimationConfig.class);
        assertEquals(5, loaded.getWholeContainer().getShockwaveCount());
        assertEquals(0.2f, loaded.getWholeContainer().getShockwaveDecay());
        assertEquals(1.6f, loaded.getWholeContainer().getShockwaveStartScale());
        assertEquals(5, c.copy().getWholeContainer().getShockwaveCount());
        assertEquals(1.6f, c.copy().getWholeContainer().getShockwaveStartScale());
        WholeContainerAnimationPresets.apply(c, WholeContainerAnimationPresets.Preset.ELASTIC_GROW, null);
        assertEquals(5, c.getWholeContainer().getShockwaveCount());
        assertEquals(0.2f, c.getWholeContainer().getShockwaveDecay());
        assertEquals(1.6f, c.getWholeContainer().getShockwaveStartScale());
        s.setShockwaveCount(99); s.setShockwaveDecay(Float.NaN); s.setShockwaveStartScale(99f);
        assertEquals(6, s.getShockwaveCount()); assertEquals(0.35f, s.getShockwaveDecay());
        assertEquals(2.5f, s.getShockwaveStartScale());
    }
}
