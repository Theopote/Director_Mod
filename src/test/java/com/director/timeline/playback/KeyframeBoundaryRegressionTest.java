package com.director.timeline.playback;

import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.season.SeasonKeyframe;
import com.director.timeline.model.time.TimeKeyframe;
import com.director.timeline.model.weather.WeatherKeyframe;
import com.director.timeline.playback.season.SeasonTrackSampler;
import com.director.timeline.playback.time.TimeTrackSampler;
import com.director.timeline.playback.weather.WeatherTrackSampler;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-026-01 / 026-06: half-open intervals, STEP middle keys, sanitize, duplicate times. */
class KeyframeBoundaryRegressionTest {

    @Test
    void weatherStepSwitchesImmediatelyAtMiddleKey() {
        var a = new WeatherKeyframe("clear", 0f);
        a.setInterpolation(TimelineInterpolation.STEP);
        a.setRainStrength(0f);
        var mid = new WeatherKeyframe("rain", 5f, WeatherKeyframe.WeatherType.HEAVY_RAIN, TimelineInterpolation.STEP);
        mid.setRainStrength(1f);
        var end = new WeatherKeyframe("clear2", 10f);
        end.setRainStrength(0f);

        var track = new TimelineTrack("w", TrackType.WEATHER);
        track.addAutomationKeyframe(a);
        track.addAutomationKeyframe(mid);
        track.addAutomationKeyframe(end);
        var sampler = new WeatherTrackSampler(track);

        assertEquals(0f, sampler.sampleAt(4.999f).rainIntensity, 1e-4f);
        assertEquals(1f, sampler.sampleAt(5.0f).rainIntensity, 1e-4f, "exact middle key must STEP to mid");
        assertEquals(1f, sampler.sampleAt(5.001f).rainIntensity, 1e-4f);
        assertEquals(0f, sampler.sampleAt(10.0f).rainIntensity, 1e-4f);
    }

    @Test
    void weatherSameTimeKeysAreDeterministicByIdOrder() {
        UUID firstId = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID secondId = UUID.fromString("00000000-0000-0000-0000-000000000002");
        var low = new WeatherKeyframe(firstId, "a", 5f, WeatherKeyframe.WeatherType.HEAVY_RAIN, TimelineInterpolation.STEP);
        low.setRainStrength(0.2f);
        var high = new WeatherKeyframe(secondId, "b", 5f, WeatherKeyframe.WeatherType.HEAVY_RAIN, TimelineInterpolation.STEP);
        high.setRainStrength(0.8f);

        var track = new TimelineTrack("w", TrackType.WEATHER);
        // Insert higher id first — sort must still prefer id order at equal times.
        track.addAutomationKeyframe(high);
        track.addAutomationKeyframe(low);
        var start = new WeatherKeyframe("s", 0f);
        start.setInterpolation(TimelineInterpolation.STEP);
        track.addAutomationKeyframe(start);
        var sampler = new WeatherTrackSampler(track);

        float at = sampler.sampleAt(5f).rainIntensity;
        float again = new WeatherTrackSampler(track).sampleAt(5f).rainIntensity;
        assertEquals(at, again, 0f);
        // Last key with time<=5 after sort(time,id) is `high` (second id).
        assertEquals(0.8f, at, 1e-4f);
    }

    @Test
    void weatherRejectsNonFiniteBySanitizingToZero() {
        var key = new WeatherKeyframe("only", 0f, WeatherKeyframe.WeatherType.HEAVY_RAIN, TimelineInterpolation.STEP);
        key.setRainStrength(0.5f);
        var track = new TimelineTrack("w", TrackType.WEATHER);
        track.addAutomationKeyframe(key);
        var sampler = new WeatherTrackSampler(track);
        float expected = sampler.sampleAt(0f).rainIntensity;
        assertTrue(expected > 0f);
        assertEquals(expected, sampler.sampleAt(Float.NaN).rainIntensity, 1e-4f);
        assertEquals(expected, sampler.sampleAt(Float.NEGATIVE_INFINITY).rainIntensity, 1e-4f);
    }

    @Test
    void timeTrackStepHitsMiddleKeyImmediately() {
        var k0 = new TimeKeyframe("a", 0f);
        k0.setWorldTimeTicks(0L);
        k0.setPathInterpolation(TimeKeyframe.TimeInterpolation.STEP);
        var k1 = new TimeKeyframe("b", 5f);
        k1.setWorldTimeTicks(6000L);
        k1.setPathInterpolation(TimeKeyframe.TimeInterpolation.STEP);
        var k2 = new TimeKeyframe("c", 10f);
        k2.setWorldTimeTicks(12000L);

        var sampler = new TimeTrackSampler();
        sampler.setKeyframes(List.of(k0, k1, k2));

        double before = sampler.sample(4.999f).orElseThrow().getWorldTimeOfDay();
        double at = sampler.sample(5.0f).orElseThrow().getWorldTimeOfDay();
        double after = sampler.sample(5.001f).orElseThrow().getWorldTimeOfDay();
        assertEquals(0.0, before, 1e-3);
        assertEquals(6000.0, at, 1e-3);
        assertEquals(6000.0, after, 1e-3);
    }

    @Test
    void seasonExactMiddleKeyReturnsThatKeyframe() {
        var a = new SeasonKeyframe("a", 0f);
        a.setHumidity(0.1f);
        a.setInterpolation(SeasonKeyframe.Interpolation.LINEAR);
        var b = new SeasonKeyframe("b", 5f);
        b.setHumidity(0.9f);
        b.setInterpolation(SeasonKeyframe.Interpolation.LINEAR);
        var c = new SeasonKeyframe("c", 10f);
        c.setHumidity(0.2f);

        var sampler = new SeasonTrackSampler(List.of(a, b, c));

        assertEquals(0.9f, sampler.sampleAt(5.0f).humidity, 1e-4f);
        assertEquals(0.1f, sampler.sampleAt(0.0f).humidity, 1e-4f);
        assertEquals(0.2f, sampler.sampleAt(10.0f).humidity, 1e-4f);
    }

    @Test
    void halfOpenHelperMatchesPolicy() {
        assertTrue(KeyframeSamplingSupport.inHalfOpen(5f, 5f, 10f));
        assertFalse(KeyframeSamplingSupport.inHalfOpen(10f, 5f, 10f));
        assertEquals(0f, KeyframeSamplingSupport.sanitizeSampleTime(Float.NaN));
        assertEquals(0f, KeyframeSamplingSupport.sanitizeSampleTime(-3f));
        assertEquals(4f, KeyframeSamplingSupport.sanitizeSampleTime(4f));
    }
}
