package com.director.timeline.playback.weather;

import com.director.client.world.WorldRenderOverride;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.weather.WeatherKeyframe;
import com.director.timeline.playback.TimelineSamplingContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-035-03 / DIR-035-04: deterministic field + export particle isolation. */
class WeatherParticleConsistencyTest {

    @BeforeAll
    static void services() {
        com.director.core.DirectorServices.initialize();
    }

    @AfterEach
    void cleanup() {
        com.director.core.DirectorServices.get().containerTimeline().setTimelineModel(null);
        TimelineWeatherController.getInstance().clear();
        WeatherParticleController.getInstance().clear();
        WorldRenderOverride.clearAll();
    }

    private static WeatherKeyframe rain(float time) {
        return new WeatherKeyframe("rain@" + time, time,
                WeatherKeyframe.WeatherType.HEAVY_RAIN, TimelineInterpolation.LINEAR);
    }

    private static WeatherKeyframe snow(float time) {
        return new WeatherKeyframe("snow@" + time, time,
                WeatherKeyframe.WeatherType.SNOW, TimelineInterpolation.LINEAR);
    }

    private static TimelineTrack track(WeatherKeyframe... keys) {
        var track = new TimelineTrack("weather", TrackType.WEATHER);
        for (var key : keys) track.addAutomationKeyframe(key);
        return track;
    }

    @Test
    void particleFieldIsOrderIndependent() {
        var effects = new WeatherTrackSampler(track(rain(0), snow(5))).effects();
        var forward = WeatherParticleField.sample(effects, 2.5f);
        WeatherParticleField.sample(effects, 6f);
        WeatherParticleField.sample(effects, 0.5f);
        var scrambled = WeatherParticleField.sample(effects, 2.5f);
        assertEquals(forward, scrambled);
        for (int i = 0; i < 10; i++) {
            assertEquals(forward, WeatherParticleField.sample(effects, 2.5f));
        }
    }

    @Test
    void rainSnowSwitchChangesFieldKinds() {
        var raining = WeatherParticleField.sample(new WeatherTrackSampler(track(rain(0))).effects(), 1f);
        assertTrue(raining.stream().anyMatch(p -> p.kind() == WeatherParticleField.Kind.RAIN
                || p.kind() == WeatherParticleField.Kind.SPLASH));

        var snowing = WeatherParticleField.sample(new WeatherTrackSampler(track(snow(0))).effects(), 1f);
        assertTrue(snowing.stream().anyMatch(p -> p.kind() == WeatherParticleField.Kind.SNOW));
        assertNotEquals(raining, snowing);
    }

    @Test
    void exportContextClearsParticlePoolWithoutDroppingSample() throws Exception {
        var sample = new WeatherSample();
        sample.enabled = true;
        sample.rainIntensity = 1f;
        var controller = WeatherParticleController.getInstance();
        controller.updateSample(sample);

        var field = WeatherParticleController.class.getDeclaredField("currentSample");
        field.setAccessible(true);
        assertSame(sample, field.get(controller));

        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
            controller.updateSample(sample);
            assertSame(sample, field.get(controller), "sample retained for post-export restore");
            var particles = WeatherParticleController.class.getDeclaredField("particles");
            particles.setAccessible(true);
            assertTrue(((java.util.Map<?, ?>) particles.get(controller)).isEmpty());
            controller.tick();
            assertTrue(((java.util.Map<?, ?>) particles.get(controller)).isEmpty());
        }
    }

    @Test
    void clearWeatherDuringExportStillClearsPool() throws Exception {
        var particles = WeatherParticleController.getInstance();
        var sample = new WeatherSample();
        sample.enabled = true;
        sample.snowIntensity = 1f;
        particles.updateSample(sample);

        var model = new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        var weatherTrack = track(snow(0));
        model.addTrack(weatherTrack);
        com.director.core.DirectorServices.get().containerTimeline().setTimelineModel(model);
        var weather = TimelineWeatherController.getInstance();
        weather.bindActiveTrack(weatherTrack);
        weather.setEnabled(true);
        weather.updateForPlayback(0);

        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
            weather.bindActiveTrack(null);
            weather.updateForPlayback(0);
            var pool = WeatherParticleController.class.getDeclaredField("particles");
            pool.setAccessible(true);
            assertTrue(((java.util.Map<?, ?>) pool.get(particles)).isEmpty());
        }
    }

    @Test
    void invalidateGroundCacheBumpsGeneration() throws Exception {
        var controller = WeatherParticleController.getInstance();
        var gen = WeatherParticleController.class.getDeclaredField("terrainGeneration");
        gen.setAccessible(true);
        int before = gen.getInt(controller);
        controller.invalidateGroundCache();
        assertEquals(before + 1, gen.getInt(controller));
        com.director.season.SeasonWorldEffects.notifyExternalBlockChange(
                new net.minecraft.util.math.BlockPos(3, 64, 3));
        assertTrue(gen.getInt(controller) > before + 1);
    }

    @Test
    void fieldDoesNotDependOnPreviewPoolHistory() {
        var effects = new WeatherTrackSampler(track(rain(0))).effects();
        var a = WeatherParticleField.sample(effects, 1.25f);
        WeatherParticleField.sample(effects, 4f);
        var b = WeatherParticleField.sample(effects, 1.25f);
        assertEquals(a, b);
    }

    @Test
    void maxSnowIsDenseAtTimeZeroWithNearCameraCoverageAndNoRainSplashes() {
        var snowKey = snow(0);
        snowKey.setPuddleLevel(0.8f); // Even if wetness is manually non-zero, pure snow must not emit rain splashes
        var effects = new WeatherTrackSampler(track(snowKey)).effects();
        var atZero = WeatherParticleField.sample(effects, 0f);

        assertEquals(WeatherParticleField.LIMIT, atZero.size(),
                "Max snow at t=0 should be pre-warmed to full snow density instead of 1/40 sparse startup");
        assertTrue(atZero.stream().allMatch(p -> p.kind() == WeatherParticleField.Kind.SNOW),
                "Pure snow must emit only SNOW particles and never rain SPLASH particles");

        long nearCamera = atZero.stream()
                .filter(p -> Math.abs(p.x()) <= 16.0 && Math.abs(p.z()) <= 16.0 && p.y() <= 24.0)
                .count();
        assertTrue(nearCamera >= 7000,
                "Near-camera volume should hold dense snow coverage, got " + nearCamera);
    }

    @Test
    void weatherPresetSwitchingClearsStaleSnowStrengthAndAppliesFromCustom() {
        var key = snow(0);
        assertEquals(1.0f, key.getSnowStrength(), 1e-5f);
        assertEquals(0.0f, key.getPuddleLevel(), 1e-5f);

        key.applyWeatherPreset(WeatherKeyframe.WeatherType.CLEAR);
        assertEquals(0.0f, key.getSnowStrength(), 1e-5f);
        assertEquals(0.0f, key.getSnowIntensity(), 1e-5f);

        key.setWeatherType(WeatherKeyframe.WeatherType.CUSTOM);
        key.setSnowStrength(0.25f);
        key.applyWeatherPreset(WeatherKeyframe.WeatherType.SNOW);
        assertEquals(1.0f, key.getSnowStrength(), 1e-5f);

        key.applyWeatherPreset(WeatherKeyframe.WeatherType.HEAVY_RAIN);
        assertEquals(0.0f, key.getSnowStrength(), 1e-5f);
    }

    @Test
    void exportSequenceAllowsDeterministicWeatherParticlesWhileExportBlocksThem() throws Exception {
        var blocked = WeatherParticleController.class.getDeclaredMethod("particlesBlocked");
        blocked.setAccessible(true);

        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT_SEQUENCE)) {
            assertFalse((Boolean) blocked.invoke(null),
                    "EXPORT_SEQUENCE must allow deterministic weather particles so exported snow matches preview");
        }
        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
            assertTrue((Boolean) blocked.invoke(null),
                    "Non-sequence EXPORT context must keep particle pool blocked");
        }
    }
}
