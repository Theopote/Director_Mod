package com.director.export.video;

import com.director.client.camera.CameraDepthOfField;
import com.director.client.camera.IrisDepthOfFieldCompat;
import com.director.core.animation.effect.BlockParticleBudget;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.11-C video export final closure &amp; stability test suite.
 * <p>
 * Covers frame counts &amp; non-integer duration, non-zero start time, 30/60 FPS shared timestamp
 * parity, invalid export settings rejection, FFmpeg command construction (CRF/preset/audio),
 * Chinese &amp; space output paths, encoding failure preserving pre-existing user files,
 * cancel idempotency, ExportTimelineSnapshot isolation, repeated export lifecycle cleanup,
 * and an optional real FFmpeg synthetic MP4+WAV verification test when {@code run/ffmpeg.exe} exists.
 */
class Phase211CVideoExportClosureTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void cleanup() {
        PlaybackOrchestrator.get().bindModel(null);
        IrisDepthOfFieldCompat.resetExportFallbackNotice();
        CameraDepthOfField.close();
    }

    // 1, 2, 3, 4. Frame count, non-integer duration, non-zero start time, and 30/60 FPS parity
    @Test
    void frameCountAndExportFrameSequenceAreExactAcrossFpsNonIntegerAndNonZeroStart() throws Exception {
        // Exact integer seconds
        assertEquals(300, VideoExportSettings.frameCount(0f, 10f, 30));
        assertEquals(600, VideoExportSettings.frameCount(0f, 10f, 60));

        // Non-zero start range [2.5, 5.0) -> 2.5s
        assertEquals(75, VideoExportSettings.frameCount(2.5f, 5.0f, 30));
        assertEquals(150, VideoExportSettings.frameCount(2.5f, 5.0f, 60));

        // Non-integer duration: 1.05s @ 30fps = 31.5 -> ceil = 32 frames
        assertEquals(32, VideoExportSettings.frameCount(0f, 1.05f, 30));

        // Ultra-short interval: 0.01s @ 30fps -> 1 frame
        assertEquals(1, VideoExportSettings.frameCount(1.0f, 1.01f, 30));

        // Non-accumulating formula start + index / (double) fps: no duplicate first/last frame
        List<Float> times30 = new ArrayList<>();
        ExportFrameSequence.render(2.0f, 60, 30, (idx, t) -> times30.add(t));
        List<Float> times60 = new ArrayList<>();
        ExportFrameSequence.render(2.0f, 120, 60, (idx, t) -> times60.add(t));

        assertEquals(2.0f, times30.get(0), 0f);
        assertEquals(2.0f, times60.get(0), 0f);
        // Frame 30 @ 30fps and frame 60 @ 60fps both hit exact t = 3.0s
        assertEquals(3.0f, times30.get(30), 0f);
        assertEquals(3.0f, times60.get(60), 0f);
        // Strictly monotonic without duplicate last frame
        assertTrue(times30.get(59) < 4.0f);
        assertTrue(times30.get(59) > times30.get(58));
    }

    // 5. Invalid export parameters rejected before launch
    @Test
    void invalidExportSettingsAreRejectedBeforeStart() {
        VideoExportSettings oddDims = new VideoExportSettings();
        oddDims.outputPath = tempDir.resolve("out.mp4").toString();
        oddDims.width = 1921;
        oddDims.height = 1080;
        assertFalse(oddDims.validate(), "Odd H.264 dimensions must be rejected");

        VideoExportSettings badRange = new VideoExportSettings();
        badRange.outputPath = tempDir.resolve("out.mp4").toString();
        badRange.rangeMode = VideoExportSettings.RANGE_CUSTOM;
        badRange.customStartTime = 5f;
        badRange.customEndTime = 5f;
        assertFalse(badRange.validate(), "Zero-length custom range must be rejected");

        VideoExportSettings badCrf = new VideoExportSettings();
        badCrf.outputPath = tempDir.resolve("out.mp4").toString();
        badCrf.x264Crf = 99;
        assertFalse(badCrf.validate());

        VideoExportSettings badExt = new VideoExportSettings();
        badExt.outputPath = tempDir.resolve("out.avi").toString();
        assertFalse(badExt.validate());
    }

    // 6, 7. FFmpeg command construction (CRF, preset, audio duration, Chinese + space path)
    @Test
    void ffmpegCommandPassesCrfPresetAudioDurationAndSupportsChineseSpacePaths() throws Exception {
        Path chineseDir = tempDir.resolve("导演 导出 测试");
        Path target = chineseDir.resolve("建筑 演示 4K.mp4");
        Path dummyWav = tempDir.resolve("audio.wav");
        Files.write(dummyWav, new byte[64]);

        VideoExportSettings settings = new VideoExportSettings();
        settings.width = 3840;
        settings.height = 2160;
        settings.fps = 60;
        settings.x264Crf = 16;
        settings.x264Preset = "medium";
        settings.outputPath = target.toString();

        AtomicReference<List<String>> capturedCmd = new AtomicReference<>();
        FFmpegVideoEncoder encoder = new FFmpegVideoEncoder(
                () -> "ffmpeg-stub",
                cmd -> {
                    capturedCmd.set(List.copyOf(cmd));
                    return new StubProcess(0, null);
                },
                5_000L, 5_000L);
        encoder.setAudioWavPath(dummyWav);
        encoder.init(settings, 120);
        encoder.abort();

        List<String> cmd = capturedCmd.get();
        assertNotNull(cmd);
        assertTrue(cmd.contains("-crf") && cmd.contains("16"));
        assertTrue(cmd.contains("-preset") && cmd.contains("medium"));
        assertTrue(cmd.contains("3840x2160"));
        assertTrue(cmd.contains("60"));
        assertTrue(cmd.contains("-t") && cmd.contains("2.0"));
        assertTrue(cmd.contains("-af") && cmd.contains("apad"));
        assertTrue(cmd.contains("+faststart"));
        assertTrue(Files.isDirectory(chineseDir));
    }

    // 8. Encoding failure & non-zero exit preserve pre-existing user video file
    @Test
    void encodingFailurePreservesExistingUserOutputFileAndCleansStaging() throws Exception {
        Path target = tempDir.resolve("existing_video.mp4");
        byte[] originalContent = "USER_ORIGINAL_VIDEO_BYTES".getBytes(StandardCharsets.UTF_8);
        Files.write(target, originalContent);

        VideoExportSettings settings = new VideoExportSettings();
        settings.width = 16;
        settings.height = 16;
        settings.fps = 30;
        settings.outputPath = target.toString();

        FFmpegVideoEncoder encoder = new FFmpegVideoEncoder(
                () -> "ffmpeg-stub",
                cmd -> new StubProcess(1, "simulated encoder error"),
                5_000L, 5_000L);
        encoder.init(settings, 1);
        encoder.encodeRgbaFrame(ByteBuffer.allocate(16 * 16 * 4), 0);

        IOException ex = assertThrows(IOException.class, encoder::finish);
        assertTrue(ex.getMessage().contains("退出码 1"));

        // Existing user file MUST remain completely intact
        assertArrayEquals(originalContent, Files.readAllBytes(target));
        // Staging temp file must be cleaned up
        try (var list = Files.list(tempDir)) {
            assertEquals(1L, list.count(), "Temporary staging file must be deleted on failure");
        }
    }

    // 9. Cancel idempotency & immediate abort
    @Test
    void repeatedAbortCallsAreIdempotentAndBlockSubsequentEncoding() throws Exception {
        Path target = tempDir.resolve("canceled.mp4");
        VideoExportSettings settings = new VideoExportSettings();
        settings.width = 16;
        settings.height = 16;
        settings.fps = 30;
        settings.outputPath = target.toString();

        AtomicInteger destroyCount = new AtomicInteger();
        FFmpegVideoEncoder encoder = new FFmpegVideoEncoder(
                () -> "ffmpeg-stub",
                cmd -> new StubProcess(0, null) {
                    @Override public Process destroyForcibly() {
                        destroyCount.incrementAndGet();
                        return this;
                    }
                },
                5_000L, 5_000L);
        encoder.init(settings, 2);
        encoder.requestAbort();
        assertThrows(CancellationException.class,
                () -> encoder.encodeRgbaFrame(ByteBuffer.allocate(16 * 16 * 4), 0));
        assertDoesNotThrow(encoder::abort);
        assertDoesNotThrow(encoder::abort);
        assertTrue(destroyCount.get() >= 1);
        assertFalse(Files.exists(target));
    }

    // 10. ExportTimelineSnapshot isolates frozen export model from live editing mutations
    @Test
    void exportTimelineSnapshotIsolatesFrozenExportFromSubsequentEdits() {
        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        live.setDuration(10f);
        TimelineTrack cam = new TimelineTrack("Cam", TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("Shot", 0f, 10f);
        CameraKeyframe k0 = new CameraKeyframe("K0", 0f);
        k0.setPosition(new Vector3f(0f, 64f, 0f));
        k0.setFov(70f);
        clip.addKeyframe(k0);
        cam.addCameraPathClip(clip);
        live.addTrack(cam);
        long revBefore = live.getEditRevision();

        ExportTimelineSnapshot snap = new ExportTimelineSnapshot(live);
        assertNotSame(live, snap.model());
        assertEquals(live.getDuration(), snap.model().getDuration(), 1e-6f);
        assertEquals(revBefore, live.getEditRevision(), "Creating export snapshot must not mark live model dirty");

        // Mutating frozen model during export does not mutate live model
        snap.model().setCurrentTime(5.0f);
        assertEquals(0.0f, live.getCurrentTime(), 1e-6f);
    }

    // 10b. Deterministic export particle stepping flag & budget across all block effects (GlowPulse, etc.)
    @Test
    void exportParticleSteppingGateAndAllBlockEffectsRemainConsistent() {
        VideoRenderPipeline pipeline = VideoRenderPipeline.getInstance();
        assertFalse(pipeline.isSteppingExportParticles(), "Export particle stepping flag must default to false");
        pipeline.resetExportParticleState();
        assertFalse(pipeline.isSteppingExportParticles());

        long session = BlockParticleBudget.beginExportSession();
        try {
            BlockParticleBudget.setExportFrame(0.0f, false);
            assertEquals(0L, BlockParticleBudget.simulationWindow(0.0f));
            BlockParticleBudget.setExportFrame(2.0f / 30.0f, false);
            assertEquals(1L, BlockParticleBudget.simulationWindow(2.0f / 30.0f));
        } finally {
            BlockParticleBudget.endExportSession(session);
        }

        // All per-block effects (including GlowPulse / 脉冲发光) remain registered
        for (var type : com.director.core.animation.effect.EffectType.values()) {
            assertNotNull(com.director.core.animation.effect.BlockEffectRegistry.get(type),
                    "Effect implementation missing for " + type);
        }
    }

    // 11. Repeated export lifecycle cycles leave zero stale state
    @Test
    void repeatedExportLifecycleRestoresAllResourcesCleanly() {
        PlaybackOrchestrator orchestrator = PlaybackOrchestrator.get();
        for (int i = 0; i < 3; i++) {
            orchestrator.onExportStarted();
            long session = BlockParticleBudget.beginExportSession();
            BlockParticleBudget.setExportFrame(i * 1.0f, false);
            IrisDepthOfFieldCompat.recordExportFallbackNotice(IrisDepthOfFieldCompat.FallbackReason.MISSING_DEPTH);

            BlockParticleBudget.endExportSession(session);
            IrisDepthOfFieldCompat.resetExportFallbackNotice();
            CameraDepthOfField.close();
            orchestrator.onExportFinished();

            assertFalse(BlockParticleBudget.isExportSessionActive());
            assertEquals(IrisDepthOfFieldCompat.FallbackReason.NONE, IrisDepthOfFieldCompat.lastExportFallbackReason());
            assertFalse(CameraDepthOfField.diagnostics().allocated());
        }
    }

    // 12. Real FFmpeg synthetic MP4 + WAV encoding verification (runs only when run/ffmpeg.exe is present)
    @Test
    void realFfmpegEncodesSyntheticRgbaAndWavToPlayableMp4WithChineseSpacePath() throws Exception {
        Path ffmpeg = Path.of("run", "ffmpeg.exe").toAbsolutePath();
        Assumptions.assumeTrue(Files.isRegularFile(ffmpeg), "run/ffmpeg.exe not present; skipping real FFmpeg test");

        // Create a valid 1.0-second 48kHz stereo 16-bit PCM WAV with a 1kHz sync beep at t=0.5s
        int sampleRate = 48000;
        int channels = 2;
        int totalSamples = sampleRate; // 1.0s
        int dataSize = totalSamples * channels * 2;
        Path wavPath = tempDir.resolve("sync_test.wav");
        ByteBuffer wav = ByteBuffer.allocate(44 + dataSize).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + dataSize)
                .put("WAVE".getBytes(StandardCharsets.US_ASCII))
                .put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
                .putShort((short) 1).putShort((short) channels).putInt(sampleRate)
                .putInt(sampleRate * channels * 2).putShort((short) (channels * 2)).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(dataSize);
        for (int i = 0; i < totalSamples; i++) {
            short sample = (i >= sampleRate / 2 && i < sampleRate / 2 + 2400)
                    ? (short) (Math.sin(2.0 * Math.PI * 1000.0 * i / sampleRate) * 12000)
                    : 0;
            wav.putShort(sample).putShort(sample);
        }
        Files.write(wavPath, wav.array());

        Path outMp4 = tempDir.resolve("中文 目录").resolve("合成 验收 30fps.mp4");
        VideoExportSettings settings = new VideoExportSettings();
        settings.width = 64;
        settings.height = 64;
        settings.fps = 30;
        settings.x264Preset = "ultrafast";
        settings.x264Crf = 23;
        settings.outputPath = outMp4.toString();

        FFmpegVideoEncoder encoder = new FFmpegVideoEncoder(
                ffmpeg::toString,
                cmd -> new ProcessBuilder(cmd).redirectErrorStream(true).start(),
                30_000L, 30_000L);
        encoder.setAudioWavPath(wavPath);
        encoder.init(settings, 30);

        ByteBuffer frame = ByteBuffer.allocate(64 * 64 * 4);
        for (int f = 0; f < 30; f++) {
            frame.clear();
            byte r = (byte) (f == 15 ? 255 : 20);
            byte g = (byte) (f * 8);
            byte b = (byte) 40;
            for (int p = 0; p < 64 * 64; p++) {
                frame.put(r).put(g).put(b).put((byte) 255);
            }
            frame.flip();
            encoder.encodeRgbaFrame(frame, f);
        }
        encoder.finish();

        assertTrue(Files.isRegularFile(outMp4), "Expected encoded MP4 file");
        assertTrue(Files.size(outMp4) > 1000, "Expected non-trivial MP4 file size");

        // Probe encoded MP4 using real ffmpeg -i to verify streams, resolution, codec, and fps
        Process probe = new ProcessBuilder(ffmpeg.toString(), "-hide_banner", "-i", outMp4.toString())
                .redirectErrorStream(true).start();
        String probeOut = new String(probe.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        probe.waitFor(10, TimeUnit.SECONDS);

        assertTrue(probeOut.contains("h264"), "Expected H.264 video stream in probe: " + probeOut);
        assertTrue(probeOut.contains("64x64"), "Expected 64x64 resolution in probe: " + probeOut);
        assertTrue(probeOut.contains("30 fps"), "Expected 30 fps in probe: " + probeOut);
        assertTrue(probeOut.contains("aac"), "Expected AAC audio stream in probe: " + probeOut);
        assertTrue(probeOut.contains("Duration: 00:00:01."), "Expected ~1.0s duration in probe: " + probeOut);
    }

    private static class StubProcess extends Process {
        private final int exitCode;
        private final InputStream stdout;
        private final OutputStream stdin = new ByteArrayOutputStream();

        StubProcess(int exitCode, String log) {
            this.exitCode = exitCode;
            this.stdout = new ByteArrayInputStream(
                    log == null ? new byte[0] : log.getBytes(StandardCharsets.UTF_8));
        }

        @Override public OutputStream getOutputStream() { return stdin; }
        @Override public InputStream getInputStream() { return stdout; }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() { return exitCode; }
        @Override public boolean waitFor(long timeout, TimeUnit unit) { return true; }
        @Override public int exitValue() { return exitCode; }
        @Override public void destroy() {}
        @Override public Process destroyForcibly() { return this; }
    }
}
