package com.director.export.video;

import com.director.i18n.DirectorI18n;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Estimates additional free space needed while staged output and WAV coexist. */
public final class ExportDiskSpace {
    private ExportDiskSpace() {}

    static long estimate(VideoExportSettings settings, int frames, float duration) {
        long rawFrame = (long) settings.width * settings.height * 4;
        // CRF size depends on scene detail. Budget 50 Mbps at 1080p30, scaled by pixels and FPS.
        // Existing output already occupies disk space. Renaming it to the sibling backup needs no
        // additional copy, while the new staged output must fit entirely alongside it.
        double video = settings.isVideo()
                ? Math.max(rawFrame, duration * (50_000_000d / 8)
                    * settings.width * settings.height / (1920d * 1080) * settings.fps / 30d)
                : (double) rawFrame * frames;
        double audio = settings.enableAudio && settings.isVideo()
                ? duration * settings.audioSampleRate * settings.audioChannels * 2d : 0;
        return (long) Math.ceil(video + audio + (settings.exportDepth ? (double) rawFrame * 2 * frames : 0) + 64L * 1024 * 1024);
    }

    public static void require(VideoExportSettings settings, float timelineDuration) throws IOException {
        require(settings,timelineDuration,-1);
    }
    public static void requireRemainingFrames(VideoExportSettings settings,int frames) throws IOException {
        require(settings,frames/(float)settings.fps,frames);
    }
    private static void require(VideoExportSettings settings, float timelineDuration,int remaining) throws IOException {
        Path output = settings.getOutputPathAsPath();
        if (output == null) throw new IOException(DirectorI18n.translate("gui.director.video_export.error.path"));
        Path directory = output.toAbsolutePath().getParent();
        while (directory != null && !Files.exists(directory)) directory = directory.getParent();
        if (directory == null) throw new IOException(DirectorI18n.translate("gui.director.video_export.error.path"));
        boolean still = settings.format == VideoExportSettings.FORMAT_PNG_STILL;
        float duration = still ? 0 : settings.rangeMode == VideoExportSettings.RANGE_CUSTOM
                ? settings.customEndTime - settings.customStartTime : timelineDuration;
        int frames = remaining>=0 ? remaining : still ? 1 : VideoExportSettings.frameCount(0, duration, settings.fps);
        long required = estimate(settings, frames, duration);
        if (Files.getFileStore(directory).getUsableSpace() < required) {
            throw new IOException(DirectorI18n.translate("gui.director.video_export.error.disk_space",
                    (long) Math.ceil(required / (1024d * 1024))));
        }
    }

    public static String error(VideoExportSettings settings, float duration) {
        try {
            require(settings, duration);
            return null;
        } catch (IOException | IllegalArgumentException failure) {
            return failure.getMessage();
        }
    }
}
