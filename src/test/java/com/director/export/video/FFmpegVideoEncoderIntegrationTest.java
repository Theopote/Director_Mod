package com.director.export.video;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import javax.sound.sampled.*;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

/** Optional real-codec round trip; set DIRECTOR_TEST_FFMPEG to an executable path. */
@EnabledIfEnvironmentVariable(named = "DIRECTOR_TEST_FFMPEG", matches = ".+")
class FFmpegVideoEncoderIntegrationTest {
    @TempDir Path directory;
    @Test void webmRetainsActualAlphaWhenDecodedWithLibvpx() throws Exception {
        String binary=System.getenv("DIRECTOR_TEST_FFMPEG");var settings=new VideoExportSettings();
        settings.width=16;settings.height=16;settings.format=VideoExportSettings.FORMAT_WEBM;
        settings.transparentBackground=true;settings.enableAudio=false;settings.outputPath=directory.resolve("alpha.webm").toString();
        var encoder=new FFmpegVideoEncoder(()->binary,args->new ProcessBuilder(args).redirectErrorStream(true).start(),10000);
        try {
            encoder.init(settings,1);var pixels=ByteBuffer.allocate(16*16*4);
            for(int y=0;y<16;y++)for(int x=0;x<16;x++)pixels.put((byte)255).put((byte)20).put((byte)10).put((byte)(x<5?0:x<11?128:255));
            pixels.flip();encoder.encodeRgbaFrame(pixels,0);encoder.finish();
        } finally {encoder.abort();}
        Path decoded=directory.resolve("alpha.rgba");
        run(binary,List.of("-c:v","libvpx-vp9","-i",settings.outputPath,"-f","rawvideo","-pix_fmt","rgba",decoded.toString()));
        byte[] pixels=Files.readAllBytes(decoded);assertEquals(1024,pixels.length);
        assertEquals(0,pixels[3]&255);assertTrue(Math.abs((pixels[7*4+3]&255)-128)<=3);assertEquals(255,pixels[15*4+3]&255);
    }

    @Test void sixtyFpsOutputKeepsEveryFrameWhenInputArrivesAtFortyFps() throws Exception {
        String binary = System.getenv("DIRECTOR_TEST_FFMPEG");
        var settings = new VideoExportSettings();
        settings.width = 16; settings.height = 16; settings.fps = 60;
        settings.enableAudio = false; settings.x264Preset = "ultrafast";
        settings.outputPath = directory.resolve("slow-input.mp4").toString();
        var encoder = new FFmpegVideoEncoder(() -> binary,
                args -> new ProcessBuilder(args).redirectErrorStream(true).start(), 10000);
        try {
            encoder.init(settings, 60);
            ExportFrameSequence.render(0, 60, 60, (index, time) -> {
                Thread.sleep(25);
                encoder.encodeRgbaFrame(ByteBuffer.allocate(16 * 16 * 4), index);
            });
            encoder.finish();
        } finally { encoder.abort(); }
        Path checksums = directory.resolve("slow-input.framemd5");
        run(binary, List.of("-i", settings.outputPath, "-map", "0:v:0", "-f", "framemd5", checksums.toString()));
        String decoded = Files.readString(checksums);
        assertTrue(decoded.contains("#tb 0: 1/60"), decoded);
        assertEquals(60, decoded.lines().filter(line -> !line.isBlank() && !line.startsWith("#")).count());
    }

    @Test void actualH264AacRoundTripPreservesFrameCountPadsAudioAndWritesFaststartMetadata() throws Exception {
        String binary = System.getenv("DIRECTOR_TEST_FFMPEG");
        Path wav = directory.resolve("short-audio.wav");
        try (var audio = new AudioInputStream(new ByteArrayInputStream(new byte[4800 * 4]),
                new AudioFormat(48000, 16, 2, true, false), 4800)) {
            AudioSystem.write(audio, AudioFileFormat.Type.WAVE, wav.toFile());
        }
        var settings = new VideoExportSettings();
        settings.width = 16; settings.height = 16; settings.fps = 30;
        settings.outputPath = directory.resolve("round trip.mp4").toString();
        settings.x264Preset = "ultrafast";
        var encoder = new FFmpegVideoEncoder(() -> binary,
                args -> new ProcessBuilder(args).redirectErrorStream(true).start(), 10000);
        encoder.setAudioWavPath(wav);
        try {
            encoder.init(settings, 31);
            for (int frame = 0; frame < 31; frame++) {
                ByteBuffer pixels = ByteBuffer.allocate(16 * 16 * 4);
                for (int pixel = 0; pixel < 256; pixel++) {
                    pixels.put((byte) (frame * 7)).put((byte) (pixel % 16 * 16)).put((byte) 90).put((byte) 255);
                }
                pixels.flip();
                encoder.encodeRgbaFrame(pixels, frame);
            }
            encoder.finish();
        } finally { encoder.abort(); }
        Path video = settings.getOutputPathAsPath();
        String bytes = Files.readString(video, StandardCharsets.ISO_8859_1);
        assertTrue(bytes.indexOf("moov") >= 0 && bytes.indexOf("moov") < bytes.indexOf("mdat"));
        Path decodedVideo = directory.resolve("decoded.rgba");
        run(binary, List.of("-i", video.toString(), "-map", "0:v:0", "-f", "rawvideo", "-pix_fmt", "rgba", decodedVideo.toString()));
        assertEquals(31 * 16 * 16 * 4, Files.size(decodedVideo));
        Path decodedAudio = directory.resolve("decoded.pcm");
        run(binary, List.of("-i", video.toString(), "-map", "0:a:0", "-f", "s16le", "-ar", "48000", "-ac", "2", decodedAudio.toString()));
        long samples = Files.size(decodedAudio) / 4;
        assertTrue(Math.abs(samples - 49600) <= 2048, "Decoded audio frames: " + samples);
        try (var files = Files.list(directory)) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().startsWith(".director-")));
        }
    }

    private void run(String binary, List<String> options) throws Exception {
        List<String> command = new ArrayList<>(List.of(binary, "-v", "error", "-y"));
        command.addAll(options);
        Path diagnostic = Files.createTempFile(directory, "ffmpeg-", ".log");
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(diagnostic.toFile()).start();
        try {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), "FFmpeg decode timeout");
            assertEquals(0, process.exitValue(), Files.readString(diagnostic));
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
