package com.director.timeline.playback.season;

import com.director.client.world.WorldRenderOverride;
import com.director.season.NoiseField;
import com.director.season.SeasonSnowManager;
import com.director.season.WaterFreezeManager;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.season.SeasonKeyframe;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-035-01 / DIR-035-05: season sample order, mute, and preview/tick parity. */
class SeasonSamplingConsistencyTest {

    @BeforeAll
    static void services() {
        com.director.core.DirectorServices.initialize();
    }

    @AfterEach
    void cleanup() {
        TimelineSeasonController.getInstance().clear();
        WorldRenderOverride.clearAll();
    }

    private static SeasonKeyframe key(float t, float amount, int thickness, float freeze) {
        var k = new SeasonKeyframe("s@" + t, t);
        k.setSnowAmount(amount);
        k.setSnowThickness(thickness);
        k.setFreezeStrength(freeze);
        return k;
    }

    private TimelineModel bind(SeasonKeyframe... keys) {
        var m = new TimelineModel(new TimelineViewportState());
        m.setSuppressPersistenceWrites(true);
        var tr = new TimelineTrack("season", TrackType.SEASON);
        for (var k : keys) tr.addAutomationKeyframe(k);
        m.addTrack(tr);
        var c = TimelineSeasonController.getInstance();
        c.setEnabled(true);
        c.init(m);
        return m;
    }

    private static void assertSampleClose(SeasonSample a, SeasonSample b) {
        assertEquals(a.enabled, b.enabled);
        assertEquals(a.snowAmount, b.snowAmount, 1e-5f);
        assertEquals(a.snowThickness, b.snowThickness);
        assertEquals(a.snowlineHeight, b.snowlineHeight, 1e-5f);
        assertEquals(a.freezeStrength, b.freezeStrength, 1e-5f);
    }

    @Test
    void samplerOrderIndependentAtSameTime() {
        var keys = List.of(key(0, 0f, 1, 0f), key(10, 0.9f, 4, 0.7f));
        var forward = new SeasonTrackSampler(keys);
        SeasonSample played = null;
        for (float t = 0f; t <= 5f; t += 0.5f) {
            played = forward.sampleAt(t);
        }
        var reverse = new SeasonTrackSampler(keys);
        reverse.sampleAt(10f);
        reverse.sampleAt(7f);
        var scrubbed = reverse.sampleAt(5f);
        var cold = new SeasonTrackSampler(keys).sampleAt(5f);
        assertSampleClose(played, scrubbed);
        assertSampleClose(played, cold);
        for (int i = 0; i < 20; i++) {
            assertSampleClose(cold, new SeasonTrackSampler(keys).sampleAt(5f));
        }
    }

    @Test
    void snowLayerTargetsAreDeterministicFromNoiseAndParams() {
        BlockPos pos = new BlockPos(12, 70, -8);
        float noise = NoiseField.snowCoverage(pos);
        float drift = NoiseField.snowThickness(pos);
        float threshold = 0.55f;
        int a = NoiseField.snowLayers(5, drift, threshold, noise, false);
        int b = NoiseField.snowLayers(5, drift, threshold, noise, false);
        assertEquals(a, b);
        assertEquals(a, NoiseField.snowLayers(5, drift, threshold, noise, false));
    }

    @Test
    void identicalSeasonSampleDoesNotCreatePendingWorkFromScratch() throws Exception {
        var sample = new SeasonSample();
        sample.enabled = true;
        sample.snowAmount = 0.8f;
        sample.snowThickness = 3;
        sample.freezeStrength = 0.5f;
        var snow = SeasonSnowManager.get();
        snow.onSeasonSampleUpdated(sample);
        boolean before = snow.hasPendingWork();
        snow.onSeasonSampleUpdated(sample.copy());
        snow.onSeasonSampleUpdated(sample.copy());
        // Without a world/camera, geometry never starts — pending should stay stable, not grow.
        assertEquals(before, snow.hasPendingWork());
        WaterFreezeManager.get().applySeasonSample(sample);
        boolean iceBefore = WaterFreezeManager.get().hasPendingWork();
        WaterFreezeManager.get().applySeasonSample(sample.copy());
        assertEquals(iceBefore, WaterFreezeManager.get().hasPendingWork());
        snow.onSeasonSampleUpdated(null);
        WaterFreezeManager.get().applySeasonSample(null);
    }

    @Test
    void previewAtClearsWhenSamplerEmptyLikeTimelineTick() {
        var k = key(0, 0.9f, 3, 0.4f);
        var m = bind(k);
        var c = TimelineSeasonController.getInstance();
        c.onTimelineTick(0);
        assertTrue(c.getCurrentSample().enabled);
        assertTrue(c.hasOverride());

        m.getTracks().getFirst().removeAutomationKeyframe(k.getId());
        c.rebuildFromActiveTrack();
        assertFalse(c.getCurrentSample().enabled);

        // Re-bind a key, enable override, then preview with empty sampler path via rebuild.
        m.getTracks().getFirst().addAutomationKeyframe(k);
        c.rebuildFromActiveTrack();
        c.previewAt(0);
        assertTrue(c.getCurrentSample().enabled);

        m.getTracks().getFirst().removeAutomationKeyframe(k.getId());
        // previewAt must clear even if we only scrub after emptying keys + rebuild.
        c.rebuildFromActiveTrack();
        c.previewAt(0);
        assertFalse(c.getCurrentSample().enabled);
        assertFalse(c.hasOverride());
    }

    @Test
    void muteUnmuteAndDisableClearAndRestore() {
        bind(key(0, 0f, 1, 0f), key(10, 1f, 5, 0.9f));
        var c = TimelineSeasonController.getInstance();
        c.onTimelineTick(5);
        float mid = c.getCurrentSample().snowAmount;
        assertTrue(mid > 0);

        c.setEnabled(false);
        c.onTimelineTick(5);
        assertFalse(c.hasOverride());

        c.setEnabled(true);
        c.onTimelineTick(5);
        assertEquals(mid, c.getCurrentSample().snowAmount, 1e-5f);

        c.previewAt(5);
        assertEquals(mid, c.getCurrentSample().snowAmount, 1e-5f);
    }

    @Test
    void summerWinterTransitionMatchesForwardAndReverse() {
        bind(key(0, 0f, 1, 0f), key(10, 0.85f, 4, 0.6f));
        var c = TimelineSeasonController.getInstance();
        List<SeasonSample> forward = new ArrayList<>();
        for (float t = 0f; t <= 10f; t += 1f) {
            c.onTimelineTick(t);
            forward.add(c.getCurrentSample().copy());
        }
        List<SeasonSample> reverse = new ArrayList<>();
        for (float t = 10f; t >= 0f; t -= 1f) {
            c.onTimelineTick(t);
            reverse.add(0, c.getCurrentSample().copy());
        }
        for (int i = 0; i < forward.size(); i++) {
            assertSampleClose(forward.get(i), reverse.get(i));
        }
    }

    @Test
    void invalidateColumnIsLocalNoOpWithoutWorld() {
        assertDoesNotThrow(() -> SeasonSnowManager.get().invalidateColumn(new BlockPos(0, 64, 0)));
        assertDoesNotThrow(() -> WaterFreezeManager.get().invalidateColumn(new BlockPos(0, 64, 0)));
        assertDoesNotThrow(() ->
                com.director.season.SeasonWorldEffects.notifyExternalBlockChange(new BlockPos(1, 70, 1)));
    }
}
