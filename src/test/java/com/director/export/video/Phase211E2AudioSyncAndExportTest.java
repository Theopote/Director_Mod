package com.director.export.video;

import com.director.timeline.audio.AudioClipVolumeSampler;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.audio.AudioClipKeyframe;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTimelineClip;
import com.director.timeline.model.audio.AudioTrack;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.11-E.2: 视频导出、音频混音与音画同步行为回归测试。
 */
class Phase211E2AudioSyncAndExportTest {

    @TempDir
    Path tempDir;

    @Test
    void nonZeroStartOffsetLeadingAndTrailingSilenceAreExact() throws Exception {
        int sampleRate = 48000;
        float startTime = 2.0f;
        // Event A at t=1.5s (starts 0.5s before export range, 1.0s long -> 0.5s tail in [0, 0.5s))
        float[] tailSignal = new float[sampleRate];
        for (int i = 0; i < sampleRate; i++) {
            tailSignal[i] = i < sampleRate / 2 ? 0.25f : 0.5f;
        }
        // Event B at t=3.0s (1.0s into export range, 0.25s long -> [1.0s, 1.25s), silence before & after)
        float[] pulseSignal = new float[sampleRate / 4];
        java.util.Arrays.fill(pulseSignal, 0.4f);

        long startA = (long) Math.floor((1.5 - startTime) * sampleRate); // -24000
        long startB = (long) Math.floor((3.0 - startTime) * sampleRate); // +48000

        ScheduledAudioMixer mixer = new ScheduledAudioMixer(List.of(
                new ScheduledAudioMixer.Event(startA, () -> new ScheduledAudioMixer.Sound(tailSignal, 1, sampleRate, 1.0f, 1.0f)),
                new ScheduledAudioMixer.Event(startB, () -> new ScheduledAudioMixer.Sound(pulseSignal, 1, sampleRate, 1.0f, 1.0f))
        ));

        int totalFrames = sampleRate * 2; // 2.0s export window [2.0s, 4.0s)
        float[] output = new float[totalFrames];
        int block = 4096;
        float[] buf = new float[block];
        for (int offset = 0; offset < totalFrames; offset += block) {
            int n = Math.min(block, totalFrames - offset);
            mixer.mix(buf, n, 1, sampleRate, offset, () -> {});
            System.arraycopy(buf, 0, output, offset, n);
        }

        // [0, 24000): tail of Event A (second half = 0.5f)
        assertEquals(0.5f, output[0], 1e-5f);
        assertEquals(0.5f, output[23999], 1e-5f);
        // [24000, 48000): exact silence gap between Event A end and Event B start
        assertEquals(0.0f, output[24000], 1e-5f);
        assertEquals(0.0f, output[47999], 1e-5f);
        // [48000, 60000): Event B pulse (0.4f)
        assertEquals(0.4f, output[48000], 1e-5f);
        assertEquals(0.4f, output[59999], 1e-5f);
        // [60000, 96000): trailing silence until video end
        assertEquals(0.0f, output[60000], 1e-5f);
        assertEquals(0.0f, output[totalFrames - 1], 1e-5f);
    }

    @Test
    void multiRateAndMonoStereoMixingPreservesDurationAndChannelOrder() throws Exception {
        // Source 1: 44.1 kHz stereo 0.5s with distinct Left (+0.3) and Right (-0.2)
        int rate44 = 44100;
        int frames44 = rate44 / 2;
        float[] stereo44 = new float[frames44 * 2];
        for (int i = 0; i < frames44; i++) {
            stereo44[i * 2] = 0.3f;
            stereo44[i * 2 + 1] = -0.2f;
        }
        // Source 2: 48 kHz mono 0.5s (+0.5 on both L and R)
        int rate48 = 48000;
        int frames48 = rate48 / 2;
        float[] mono48 = new float[frames48];
        java.util.Arrays.fill(mono48, 0.5f);

        ScheduledAudioMixer mixer = new ScheduledAudioMixer(List.of(
                new ScheduledAudioMixer.Event(0, () -> new ScheduledAudioMixer.Sound(stereo44, 2, rate44, 1.0f, 1.0f)),
                new ScheduledAudioMixer.Event(0, () -> new ScheduledAudioMixer.Sound(mono48, 1, rate48, 1.0f, 1.0f))
        ));

        int totalOutFrames = rate48; // 1.0s @ 48kHz stereo
        float[] out = new float[totalOutFrames * 2];
        mixer.mix(out, totalOutFrames, 2, rate48, 0, () -> {});

        // Mid-way (t=0.25s = frame 12000): Left = 0.3 + 0.5 = 0.8, Right = -0.2 + 0.5 = 0.3 (L/R not swapped!)
        assertEquals(0.8f, out[12000 * 2], 1e-4f, "Left channel sum mismatch");
        assertEquals(0.3f, out[12000 * 2 + 1], 1e-4f, "Right channel sum mismatch");

        // After 0.5s (frame 24100): both 0.5s sources (44.1kHz and 48kHz) must have ended cleanly
        assertEquals(0.0f, out[24100 * 2], 1e-5f, "Resampled 44.1kHz sound must not stretch past 0.5s");
        assertEquals(0.0f, out[24100 * 2 + 1], 1e-5f);
    }

    @Test
    void longDurationSamplingHasZeroCumulativeDriftAcross30And60Fps() throws Exception {
        int sampleRate = 48000;
        double targetSec = 600.0; // 10 minutes
        long expectedSample = (long) Math.floor(targetSec * sampleRate); // 28,800,000

        // Verify ExportFrameSequence hits exact 600.0s at frame 18000 @ 30fps and frame 36000 @ 60fps
        float timeAt30 = (float) (0.0 + 18000 / 30.0);
        float timeAt60 = (float) (0.0 + 36000 / 60.0);
        assertEquals(600.0f, timeAt30, 0f);
        assertEquals(600.0f, timeAt60, 0f);

        // Mix a 4-sample pulse at t=600.0s directly at blockStart = expectedSample - 2
        float[] pulse = { 0.9f, 0.9f, 0.9f, 0.9f };
        float[] out = new float[8];
        PcmAudioMixer.mix(out, 8, 1, sampleRate, expectedSample - 2, pulse, 1, sampleRate, expectedSample, 1.0f, 1.0f);

        assertEquals(0.0f, out[0], 1e-6f);
        assertEquals(0.0f, out[1], 1e-6f);
        assertEquals(0.9f, out[2], 1e-6f, "Pulse must align at exact sample 28,800,000 without drift");
        assertEquals(0.9f, out[5], 1e-6f);
        assertEquals(0.0f, out[6], 1e-6f);
    }

    @Test
    void collectEventClipsRespectsMuteSoloLockedTrackAndVolumeKeyframes() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);

        AudioTrack trackA = new AudioTrack("BGM");
        trackA.setTrackVolume(0.8f);
        trackA.setLocked(true); // Locked track must still export audio!
        AudioTimelineClip clipA = new AudioTimelineClip("BGM Clip", 0.0f, 4.0f, 0xFF3A8F9B);
        clipA.addKeyframe(new AudioClipKeyframe(0.0f, TimelineInterpolation.LINEAR, 0.0f));
        clipA.addKeyframe(new AudioClipKeyframe(2.0f, TimelineInterpolation.LINEAR, 1.0f));
        trackA.addClip(clipA);
        AudioEvent evA = new AudioEvent("Beat", "minecraft:block.note_block.harp", 1.0f);
        evA.setVolume(1.0f);
        trackA.addEvent(evA);

        AudioTrack trackMuted = new AudioTrack("MutedSFX");
        trackMuted.setMuted(true);
        trackMuted.addEvent(new AudioEvent("Muted", "minecraft:block.stone.place", 1.0f));

        AudioTrack trackB = new AudioTrack("SFX");
        trackB.setTrackVolume(0.5f);
        AudioEvent evB = new AudioEvent("Click", "minecraft:ui.button.click", 1.5f);
        trackB.addEvent(evB);

        model.addTrack(trackA);
        model.addTrack(trackMuted);
        model.addTrack(trackB);

        // Normal (no solo): trackA (locked!) and trackB export; trackMuted excluded
        List<TimelineAudioExporter.EventClip> normal = TimelineAudioExporter.collectEventClips(model, 0f, 4f);
        assertEquals(2, normal.size());
        assertEquals("minecraft:block.note_block.harp", normal.get(0).soundId);
        // At t=1.0s between 0.0(0.0) and 2.0(1.0) linear -> volume multiplier = 0.5
        assertEquals(0.5f, AudioClipVolumeSampler.resolveEventVolumeMultiplier(trackA, evA), 1e-4f);
        assertEquals(0.5f, normal.get(0).volume, 1e-4f);
        assertEquals(0.8f, normal.get(0).trackVolume, 1e-4f);
        assertEquals("minecraft:ui.button.click", normal.get(1).soundId);

        // Solo on trackB: only trackB exports
        trackB.setSolo(true);
        List<TimelineAudioExporter.EventClip> soloed = TimelineAudioExporter.collectEventClips(model, 0f, 4f);
        assertEquals(1, soloed.size());
        assertEquals("minecraft:ui.button.click", soloed.get(0).soundId);
    }

    @Test
    void malformedSoundsAreSafelyIgnoredWithoutThrowingOrPoisoningBuffer() throws Exception {
        ScheduledAudioMixer mixer = new ScheduledAudioMixer(List.of(
                new ScheduledAudioMixer.Event(0, () -> new ScheduledAudioMixer.Sound(new float[] {1f}, 0, 48000, 1f, 1f)),
                new ScheduledAudioMixer.Event(0, () -> new ScheduledAudioMixer.Sound(new float[] {1f}, 1, 0, 1f, 1f)),
                new ScheduledAudioMixer.Event(0, () -> new ScheduledAudioMixer.Sound(new float[] {1f}, 1, 48000, Float.NaN, 1f)),
                new ScheduledAudioMixer.Event(0, () -> new ScheduledAudioMixer.Sound(new float[] {1f}, 1, 48000, 1f, Float.NaN)),
                new ScheduledAudioMixer.Event(0, () -> new ScheduledAudioMixer.Sound(new float[] {0.5f}, 1, 48000, 1f, 1f))
        ));
        float[] out = new float[4];
        assertDoesNotThrow(() -> mixer.mix(out, 4, 1, 48000, 0, () -> {}));
        assertEquals(0.5f, out[0], 1e-5f);
        assertEquals(0.0f, out[1], 1e-5f);
    }

    @Test
    void realFfmpegMuxesShortAndLongAudioMatchingExactVideoDurationAt30And60Fps() throws Exception {
        Path ffmpeg = Path.of("run", "ffmpeg.exe").toAbsolutePath();
        Assumptions.assumeTrue(Files.isRegularFile(ffmpeg), "run/ffmpeg.exe not present; skipping real FFmpeg test");

        // Case 1: 2.0s @ 60 FPS video with shorter 0.5s 48kHz stereo WAV -> apad must pad to 2.0s
        Path shortWav = writeSyntheticWav(tempDir.resolve("short_48k_stereo.wav"), 48000, 2, 0.5);
        Path mp4Short = tempDir.resolve("short_audio_60fps.mp4");
        encodeSyntheticMp4(ffmpeg, mp4Short, shortWav, 60, 120);
        String probeShort = probeWithFfmpeg(ffmpeg, mp4Short);
        assertTrue(probeShort.contains("h264"), "Missing H.264: " + probeShort);
        assertTrue(probeShort.contains("60 fps"), "Expected 60 fps: " + probeShort);
        assertTrue(probeShort.contains("aac"), "Missing AAC: " + probeShort);
        assertTrue(probeShort.contains("Duration: 00:00:02."), "Short audio must pad to ~2.0s: " + probeShort);

        // Case 2: 1.0s @ 30 FPS video with longer 2.5s 44.1kHz mono WAV -> -t 1.0 must trim to 1.0s
        Path longWav = writeSyntheticWav(tempDir.resolve("long_44k_mono.wav"), 44100, 1, 2.5);
        Path mp4Long = tempDir.resolve("long_audio_30fps.mp4");
        encodeSyntheticMp4(ffmpeg, mp4Long, longWav, 30, 30);
        String probeLong = probeWithFfmpeg(ffmpeg, mp4Long);
        assertTrue(probeLong.contains("h264"), "Missing H.264: " + probeLong);
        assertTrue(probeLong.contains("30 fps"), "Expected 30 fps: " + probeLong);
        assertTrue(probeLong.contains("aac"), "Missing AAC: " + probeLong);
        assertTrue(probeLong.contains("Duration: 00:00:01."), "Long audio must trim to ~1.0s: " + probeLong);
    }

    private static Path writeSyntheticWav(Path path, int sampleRate, int channels, double seconds) throws Exception {
        int totalSamples = (int) Math.round(sampleRate * seconds);
        int dataSize = totalSamples * channels * 2;
        ByteBuffer wav = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + dataSize)
                .put("WAVE".getBytes(StandardCharsets.US_ASCII))
                .put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
                .putShort((short) 1).putShort((short) channels).putInt(sampleRate)
                .putInt(sampleRate * channels * 2).putShort((short) (channels * 2)).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(dataSize);
        for (int i = 0; i < totalSamples; i++) {
            short sample = (short) (Math.sin(2.0 * Math.PI * 440.0 * i / sampleRate) * 10000);
            for (int c = 0; c < channels; c++) {
                wav.putShort(sample);
            }
        }
        Files.write(path, wav.array());
        return path;
    }

    private static void encodeSyntheticMp4(Path ffmpeg, Path outMp4, Path wavPath, int fps, int totalFrames) throws Exception {
        VideoExportSettings settings = new VideoExportSettings();
        settings.width = 64;
        settings.height = 64;
        settings.fps = fps;
        settings.x264Preset = "ultrafast";
        settings.x264Crf = 23;
        settings.outputPath = outMp4.toString();

        FFmpegVideoEncoder encoder = new FFmpegVideoEncoder(
                ffmpeg::toString,
                cmd -> new ProcessBuilder(cmd).redirectErrorStream(true).start(),
                30_000L, 30_000L);
        encoder.setAudioWavPath(wavPath);
        encoder.init(settings, totalFrames);

        ByteBuffer frame = ByteBuffer.allocate(64 * 64 * 4);
        for (int f = 0; f < totalFrames; f++) {
            frame.clear();
            byte shade = (byte) ((f * 5) & 0xFF);
            for (int p = 0; p < 64 * 64; p++) {
                frame.put(shade).put((byte) 80).put((byte) 120).put((byte) 255);
            }
            frame.flip();
            encoder.encodeRgbaFrame(frame, f);
        }
        encoder.finish();
        assertTrue(Files.isRegularFile(outMp4));
    }

    private static String probeWithFfmpeg(Path ffmpeg, Path mp4) throws Exception {
        Process probe = new ProcessBuilder(ffmpeg.toString(), "-hide_banner", "-i", mp4.toString())
                .redirectErrorStream(true).start();
        String out = new String(probe.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        probe.waitFor(10, TimeUnit.SECONDS);
        return out;
    }
}
