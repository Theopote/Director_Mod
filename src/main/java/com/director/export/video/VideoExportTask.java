package com.director.export.video;

import com.director.i18n.DirectorI18n;
import net.minecraft.client.texture.NativeImage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;

/**
 * 视频导出任务（后台线程）
 *
 * <p>
 * 职责：
 * </p>
 * - 解析时间范围与总帧数
 * - 逐帧驱动时间线与相机（在客户端线程）
 * - 抓帧 -> 交给编码器写出
 * - 上报进度/完成/失败
 */
public final class VideoExportTask implements Runnable {
    private static final Logger LOGGER = LoggerFactory.getLogger(VideoExportTask.class);

    private final VideoExportSettings settings;
    private final VideoExportManager.ProgressListener listener;
    private final VideoExportManager manager;
    private final float timelineDuration;

    public VideoExportTask(VideoExportSettings settings,
            VideoExportManager.ProgressListener listener,
            VideoExportManager manager, float timelineDuration) {
        this.settings = settings;
        this.listener = listener;
        this.manager = manager;
        this.timelineDuration = timelineDuration;
    }

    @Override
    public void run() {
        boolean success = false;
        boolean canceled = false;
        String error = null;
        Path audioWav = null;

        VideoEncoder encoder = null;
        try {
            manager.checkCanceled();

            boolean still = settings.format == VideoExportSettings.FORMAT_PNG_STILL;
            float startTime = still ? settings.stillTime : resolveStartTime();
            float endTime = still ? startTime : resolveEndTime();
            int totalFrames = still ? 1 : VideoExportSettings.frameCount(startTime, endTime, settings.fps);

            requireOutputSpace(totalFrames, endTime - startTime);
            notifyProgress(0f, DirectorI18n.translate("gui.director.video_export.progress.total", totalFrames));

            // 1) 导出音频（可选，仅 MP4 有意义）
            if (settings.format == VideoExportSettings.FORMAT_H264_MP4 && settings.enableAudio) {
                notifyProgress(0f, DirectorI18n.translate("gui.director.video_export.progress.audio"));
                AudioExporter audioExporter = new TimelineAudioExporter(manager::checkCanceled, progress ->
                        notifyProgress(0f, DirectorI18n.translate("gui.director.video_export.progress.mix", Math.round(progress * 100))));
                audioWav = audioExporter.exportWav(settings, startTime, endTime);
            }

            // 编码器：根据 format 选择
            if (settings.format == VideoExportSettings.FORMAT_H264_MP4) {
                FFmpegVideoEncoder ffmpeg = new FFmpegVideoEncoder();
                if (audioWav != null) {
                    ffmpeg.setAudioWavPath(audioWav);
                }
                encoder = ffmpeg;
            } else if (still) {
                encoder = new PngStillEncoder();
            } else {
                encoder = new PngSequenceEncoder();
            }
            if (encoder instanceof FFmpegVideoEncoder ffmpeg) manager.registerEncoder(ffmpeg);
            manager.checkCanceled();
            encoder.init(settings, totalFrames);

            VideoRenderPipeline pipeline = VideoRenderPipeline.getInstance();

            long renderStarted = System.nanoTime();
            for (int frameIndex = 0; frameIndex < totalFrames; frameIndex++) {
                manager.checkCanceled();

                float t = startTime + (frameIndex / (float) settings.fps);

                // Each capture transfers ownership to this worker.
                try (NativeImage image = pipeline.renderFrame(t, settings)) {
                    manager.checkCanceled();
                    encoder.encodeFrame(image, frameIndex);
                }

                float progress = (frameIndex + 1) / (float) totalFrames;
                double seconds = Math.max(0.001, (System.nanoTime() - renderStarted) / 1_000_000_000.0);
                double rate = (frameIndex + 1) / seconds;
                notifyProgress(progress, DirectorI18n.translate("gui.director.video_export.progress.frame",
                        frameIndex + 1, totalFrames, rate, (totalFrames - frameIndex - 1) / rate));
            }

            manager.checkCanceled();
            notifyProgress(1f, DirectorI18n.translate("gui.director.video_export.progress.encoding"));
            encoder.finish();
            // A successful publication is the completion point; a later cancel cannot undo it.
            success = true;
            notifyProgress(1f, DirectorI18n.translate("gui.director.video_export.progress.done"));

        } catch (CancellationException ex) {
            canceled = true;
            error = DirectorI18n.translate("gui.director.video_export.progress.canceled");
        } catch (Exception ex) {
            canceled = manager.isCancelRequested();
            if (!canceled) LOGGER.error("[VideoExportTask] 导出失败", ex);
            Throwable cause = ex;
            while (cause instanceof java.util.concurrent.ExecutionException && cause.getCause() != null)
                cause = cause.getCause();
            error = canceled ? DirectorI18n.translate("gui.director.video_export.progress.canceled") : DirectorI18n.translate("gui.director.video_export.progress.failed", cause.getMessage());
        } finally {
            // Abort on the worker only; this is also responsible for releasing encoder resources.
            if (!success && encoder != null) encoder.abort();
            manager.registerEncoder(null);


            // 清理临时音频文件（可按需改为保留）
            if (audioWav != null) {
                try {
                    Files.deleteIfExists(audioWav);
                } catch (Exception ignore) {
                    // ignore
                }
            }
        }

        if (listener != null) {
            if (canceled) listener.onCanceled(error);
            else listener.onCompleted(success, error);
        }
    }

    private void notifyProgress(float progress, String msg) {
        if (listener != null) {
            listener.onProgress(progress, msg);
        }
    }

    private void requireOutputSpace(int frames, float duration) throws java.io.IOException {
        Path directory = settings.getOutputPathAsPath().toAbsolutePath().getParent();
        while (directory != null && !Files.exists(directory)) directory = directory.getParent();
        if (directory == null) throw new java.io.IOException("Output directory is unavailable");
        long rawFrame = (long) settings.width * settings.height * 4;
        long required = settings.format == VideoExportSettings.FORMAT_H264_MP4 ? rawFrame : rawFrame * frames;
        if (settings.enableAudio && settings.format == VideoExportSettings.FORMAT_H264_MP4) {
            required += (long) Math.ceil(Math.max(0, duration) * settings.audioSampleRate * settings.audioChannels * 2d);
        }
        required += 64L * 1024 * 1024;
        if (Files.getFileStore(directory).getUsableSpace() < required) {
            throw new java.io.IOException("Insufficient disk space for export staging (estimated " + required + " bytes)");
        }
    }

    private float resolveStartTime() {
        return switch (settings.rangeMode) {
            case VideoExportSettings.RANGE_CUSTOM -> settings.customStartTime;
            default -> 0f;
        };
    }

    private float resolveEndTime() {
        return switch (settings.rangeMode) {
            case VideoExportSettings.RANGE_CUSTOM -> settings.customEndTime;
            case VideoExportSettings.RANGE_TIMELINE -> timelineDuration;
            default -> timelineDuration;
        };
    }
}
