package com.director.timeline.playback;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.ui.coordinator.UIPlaybackBridge;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.6.1: DIR-024-01…07 playback clock, debt, precision, and end boundaries. */
class Phase261PlaybackClockRegressionTest {

    private TimelineModel model;
    private PlaybackOrchestrator orchestrator;
    private UIPlaybackBridge bridge;
    private int debtClears;

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(120f);
        orchestrator = PlaybackOrchestrator.get();
        orchestrator.bindModel(model);
        bridge = new UIPlaybackBridge();
        debtClears = 0;
        orchestrator.setPlaybackDebtClear(() -> {
            debtClears++;
            bridge.clearPlaybackDebt();
        });
    }

    @AfterEach
    void tearDown() {
        model.setPlaying(false);
        orchestrator.setPlaybackDebtClear(null);
        orchestrator.bindModel(null);
        bridge.clearPlaybackDebt();
    }

    @Test
    void sameWallTimeAtDifferentFpsReachesSamePlayheadViaDebtPath() {
        float wall = 1.0f;
        float[] fpsList = {30f, 60f, 120f, 144f, 240f};
        float[] results = new float[fpsList.length];
        for (int i = 0; i < fpsList.length; i++) {
            model.setCurrentTime(0f);
            model.setPlaybackSpeed(1f);
            model.setPlaying(true);
            bridge.clearPlaybackDebt();
            float dt = 1f / fpsList[i];
            int frames = Math.round(wall * fpsList[i]);
            for (int f = 0; f < frames; f++) {
                bridge.tickPreviewFrameSeconds(dt);
            }
            // Drain remaining debt at normal step size.
            for (int drain = 0; drain < 20; drain++) {
                if (bridge.getPlaybackDebtSeconds() <= 1e-6f) {
                    break;
                }
                bridge.tickPreviewFrameSeconds(0.001f);
            }
            results[i] = model.getCurrentTime();
        }
        for (int i = 1; i < results.length; i++) {
            assertEquals(results[0], results[i], 0.05f,
                    "FPS " + fpsList[i] + " should match 30 FPS playhead after same wall time");
        }
        assertEquals(1.0f, results[0], 0.05f);
    }

    @Test
    void sustainedFiveFpsKeepsDebtBounded() {
        model.setPlaying(true);
        bridge.clearPlaybackDebt();
        // 5 FPS → 0.2s/frame; step 0.1, cap debt 0.5
        for (int i = 0; i < 100; i++) {
            bridge.tickPreviewFrameSeconds(0.2f);
            assertTrue(bridge.getPlaybackDebtSeconds() <= 0.5f + 1e-4f,
                    "debt must stay within preview budget");
        }
        assertTrue(bridge.isCatchUpDegraded() || bridge.getPlaybackDebtSeconds() <= 0.5f);
        // After 20s wall at 5 FPS with 0.1 step/frame: ~10s advanced + bounded debt, not 20s debt.
        assertTrue(model.getCurrentTime() < 15f,
                "sustained low FPS must not fully catch up unbounded wall time");
        assertTrue(model.getCurrentTime() > 5f);
    }

    @Test
    void occasionalHitchIsCaughtUpWithinBudget() {
        model.setCurrentTime(0f);
        model.setPlaying(true);
        bridge.clearPlaybackDebt();
        bridge.tickPreviewFrameSeconds(0.016f);
        float afterNormal = model.getCurrentTime();
        bridge.tickPreviewFrameSeconds(0.2f); // hitch within MAX_FRAME
        bridge.tickPreviewFrameSeconds(0.016f);
        bridge.tickPreviewFrameSeconds(0.016f);
        bridge.tickPreviewFrameSeconds(0.016f);
        assertTrue(model.getCurrentTime() > afterNormal + 0.15f,
                "hitch debt should repay over following frames");
        assertTrue(bridge.getPlaybackDebtSeconds() < 0.2f);
    }

    @Test
    void longHangDoesNotReplaySuspendedTime() {
        model.setCurrentTime(0f);
        model.setPlaying(true);
        bridge.clearPlaybackDebt();
        bridge.tickPreviewFrameSeconds(0.016f); // consume play-edge clear
        float before = model.getCurrentTime();
        bridge.tickPreviewFrameSeconds(1.5f); // >= SUSPEND_GAP
        float after = model.getCurrentTime();
        assertEquals(before + 0.1f, after, 1e-3f,
                "hang advances at most one MAX_STEP, not the full suspended gap");
        assertEquals(0f, bridge.getPlaybackDebtSeconds(), 1e-5f);
    }

    @Test
    void legitimateZeroDeltaDoesNotInventSixtieth() {
        model.setCurrentTime(1f);
        model.setPlaying(true);
        bridge.clearPlaybackDebt();
        float before = model.getCurrentTime();
        bridge.tickPreviewFrameSeconds(0f);
        assertEquals(before, model.getCurrentTime(), 1e-6f);
        assertTrue(model.isPlaying());
    }

    @Test
    void resolveFrameDeltaClassifiesNullAsUnavailableNotFixedFps() {
        var delta = UIPlaybackBridge.resolveFrameDelta(null);
        assertEquals(UIPlaybackBridge.DeltaStatus.UNAVAILABLE, delta.status());
        assertEquals(0f, UIPlaybackBridge.resolveFrameDeltaSeconds(null), 0f);
    }

    @Test
    void nonFiniteAndNegativeDeltasDoNotAdvance() {
        model.setCurrentTime(2f);
        model.setPlaying(true);
        float before = model.getCurrentTime();
        bridge.tickPreviewFrameSeconds(Float.NaN);
        bridge.tickPreviewFrameSeconds(Float.POSITIVE_INFINITY);
        bridge.tickPreviewFrameSeconds(-0.1f);
        assertEquals(before, model.getCurrentTime(), 1e-6f);
    }

    @Test
    void pauseResumeBetweenFramesClearsDebt() {
        model.setPlaying(true);
        bridge.tickPreviewFrameSeconds(0.2f);
        assertTrue(bridge.getPlaybackDebtSeconds() > 0f || model.getCurrentTime() > 0f);
        int clearsBefore = debtClears;
        model.setPlaying(false);
        model.setPlaying(true);
        bridge.tickPreviewFrameSeconds(0.016f);
        assertTrue(debtClears > clearsBefore);
        assertEquals(0f, bridge.getPlaybackDebtSeconds(), 1e-4f);
    }

    @Test
    void seekDoesNotConsumeStaleDebt() {
        model.setPlaying(true);
        bridge.tickPreviewFrameSeconds(0.016f); // consume play-edge debt clear
        bridge.tickPreviewFrameSeconds(0.2f);
        assertTrue(bridge.getPlaybackDebtSeconds() > 0f, "hitch should leave unpaid debt");
        model.setCurrentTime(5f);
        float timeAtSeek = model.getCurrentTime();
        bridge.tickPreviewFrameSeconds(0.016f);
        // Stale hitch debt must not be applied after seek; only the new frame advances.
        assertEquals(timeAtSeek + 0.016f, model.getCurrentTime(), 0.02f);
        assertTrue(bridge.getPlaybackDebtSeconds() < 0.05f);
    }

    @Test
    void speedChangeDoesNotAmplifyOldDebt() {
        model.setPlaybackSpeed(1f);
        model.setPlaying(true);
        bridge.tickPreviewFrameSeconds(0.016f); // consume play-edge debt clear
        bridge.tickPreviewFrameSeconds(0.2f);
        assertTrue(bridge.getPlaybackDebtSeconds() > 0f);
        model.setPlaybackSpeed(8f);
        float timeBefore = model.getCurrentTime();
        bridge.tickPreviewFrameSeconds(0.016f);
        // After epoch clear, only the new frame (scaled by 8x inside orchestrator) applies.
        assertEquals(timeBefore + 0.016f * 8f, model.getCurrentTime(), 0.02f);
        assertTrue(bridge.getPlaybackDebtSeconds() < 0.05f);
    }

    @Test
    void playbackRangeChangeClearsDebtViaClockEpoch() {
        model.setPlaying(true);
        bridge.tickPreviewFrameSeconds(0.2f);
        long epoch = model.getPlaybackClockEpoch();
        model.setInPoint(1f);
        model.setOutPoint(5f);
        assertTrue(model.getPlaybackClockEpoch() > epoch);
        bridge.tickPreviewFrameSeconds(0.016f);
        assertTrue(bridge.getPlaybackDebtSeconds() < 0.05f);
    }

    @Test
    void longRunDoubleAccumulationStaysAccurate() throws Exception {
        model.setDuration(10_000f);
        model.setCurrentTimePrecise(0.0);
        model.setPlaybackSpeed(1f);
        model.setPlaying(true);
        // Drive advanceTime only — avoids subsystem cost while verifying double accumulation.
        var advance = PlaybackOrchestrator.class.getDeclaredMethod("advanceTime", float.class, boolean.class);
        advance.setAccessible(true);
        double step = 1.0 / 60.0;
        int frames = 60 * 60; // 1 minute at 60 FPS (float would already lose sub-ms; double keeps it)
        for (int i = 0; i < frames; i++) {
            advance.invoke(orchestrator, (float) step, true);
        }
        assertEquals(60.0, model.getCurrentTimePrecise(), 1e-3);

        // Jump near 1h and continue — float resolution ~0.25ms; double must stay aligned.
        model.advancePlaybackTimePrecise(3599.0);
        for (int i = 0; i < 60; i++) {
            advance.invoke(orchestrator, (float) step, true);
        }
        assertEquals(3600.0, model.getCurrentTimePrecise(), 1e-3);
    }

    @Test
    void zeroLengthRangeStopsPlaying() {
        model.setInPoint(3f);
        model.setOutPoint(3f);
        model.setCurrentTime(3f);
        model.setPlaying(true);
        orchestrator.tick(0.016f);
        assertFalse(model.isPlaying());
        assertEquals(3f, model.getCurrentTime(), 1e-4f);
    }

    @Test
    void exactOutWithZeroDeltaStopsNonLoopingPlayback() {
        model.setInPoint(0f);
        model.setOutPoint(5f);
        model.setLoopEnabled(false);
        model.setCurrentTime(5f);
        model.setPlaying(true);
        orchestrator.tick(0f);
        assertFalse(model.isPlaying());
        assertEquals(5f, model.getCurrentTime(), 1e-5f);
    }

    @Test
    void advancePlaybackTimeDoesNotBumpClockEpoch() {
        model.setCurrentTime(1f);
        long epoch = model.getPlaybackClockEpoch();
        long seek = model.getAudioSeekRevision();
        model.advancePlaybackTime(1.5f);
        assertEquals(epoch, model.getPlaybackClockEpoch());
        assertEquals(seek, model.getAudioSeekRevision());
        assertEquals(1.5f, model.getCurrentTime(), 1e-5f);
    }

    @Test
    void editorSeekBumpsClockEpoch() {
        long epoch = model.getPlaybackClockEpoch();
        model.setCurrentTime(2f);
        assertTrue(model.getPlaybackClockEpoch() > epoch);
    }
}
