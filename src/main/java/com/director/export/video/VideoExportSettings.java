package com.director.export.video;

import com.director.i18n.DirectorI18n;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 🎥 VideoExportSettings - 视频导出设置（UI 可直接绑定）
 *
 * <p>承载导出对话框字段与基础校验。编码由 {@link FFmpegVideoEncoder}（H.264 MP4）
 * 或 {@link PngSequenceEncoder}（PNG 序列）消费。</p>
 */
public class VideoExportSettings implements Cloneable {

    // ==================== 输出 ====================

    /** 输出文件路径（建议 .mp4）。由对话框写入。 */
    public String outputPath = "";

    // ==================== 分辨率 / FPS ====================

    public int width = 1920;
    public int height = 1080;
    public int fps = 30;

    /** Opt-in until native-resolution rendering has been validated on the client GPU. */
    public boolean nativeResolution = false;

    /** Linear render scale. Output dimensions and encoder FPS remain unchanged. */
    public float supersampling = 1f;
    public boolean waitForScene = false;
    public int sceneTimeoutSeconds = 60;
    public boolean resumeSequence = false;
    public boolean transparentBackground = false;
    public boolean exportDepth = false;
    /** Filled from the frozen project on the client thread, never edited by the dialog. */
    public transient String exportIdentity = "";
    /** Optional architectural blueprint overlay layout for PNG still export (Phase 3.0). */
    public transient com.director.client.camera.BlueprintOverlayLayout.Layout blueprintOverlayLayout = null;
    /** When true, single-frame PNG still export skips live container block-particle rejection (Phase 3.0 ortho/blueprint). */
    public transient boolean skipBlockParticleDiagnostics = false;

    public boolean usesOffscreenRendering() { return nativeResolution || supersampling > 1f
            || format == FORMAT_PNG_SEQUENCE || transparentBackground || exportDepth; }
    public boolean isVideo() { return format == FORMAT_H264_MP4 || format == FORMAT_WEBM; }
    public int renderWidth() { return (int) Math.ceil(width * (double) supersampling); }
    public int renderHeight() { return (int) Math.ceil(height * (double) supersampling); }

    // ==================== 导出范围 ====================

    public static final int RANGE_TIMELINE = 0;
    public static final int RANGE_CUSTOM = 1;

    public int rangeMode = RANGE_TIMELINE;
    public float customStartTime = 0f;
    public float customEndTime = 10f;

    // ==================== 摄像机来源 ====================

    public static final int CAMERA_PLAYER = 0;
    public static final int CAMERA_TRACK = 1;

    public int cameraMode = CAMERA_PLAYER;

    /** UI 下拉选择的“摄像机轨道”索引（相对于仅 CAMERA 轨道的列表）。 */
    public int cameraTrackIndex = 0;

    /** 可选：存储轨道名（更稳定）。 */
    public String cameraTrackName = "";

    // ==================== 编码 / 格式 ====================

    public static final int FORMAT_H264_MP4 = 0;
    public static final int FORMAT_PNG_SEQUENCE = 1;
    public static final int FORMAT_PNG_STILL = 2;
    public static final int FORMAT_WEBM = 3;

    /** Exact timeline time for a still; no synthetic end time or FPS rounding. */
    public float stillTime = 0f;

    public int format = FORMAT_H264_MP4;

    // ==================== 编码参数（MP4 / x264）====================

    /**
     * x264 preset：影响编码速度 vs 压缩效率（不直接等同“画质”）。
     * 常用：ultrafast / fast / medium / slow
     */
    public String x264Preset = "slow";

    /**
     * x264 CRF：影响质量 vs 码率/体积。越小越清晰、文件越大、编码更慢。
     * 常用范围：16 - 28；默认 18 ~ 23。
     */
    public int x264Crf = 18;

    // ==================== 音频（WAV -> FFmpeg 混流）====================

    /** 是否导出音频并混入 MP4（仅 MP4 有意义，PNG 序列会忽略） */
    public boolean enableAudio = true;

    /** WAV 采样率（Hz） */
    public int audioSampleRate = 48000;

    /** 声道数（1=mono, 2=stereo） */
    public int audioChannels = 2;

    // ==================== 校验与派生 ====================

    public Path getOutputPathAsPath() {
        try {
            if (outputPath == null) {
                return null;
            }
            String trimmed = outputPath.trim();
            if (trimmed.isEmpty()) {
                return null;
            }
            return Paths.get(trimmed);
        } catch (Exception e) {
            return null;
        }
    }

    public VideoExportSettings copy() {
        try {
            return (VideoExportSettings) clone();
        } catch (CloneNotSupportedException impossible) {
            throw new AssertionError(impossible);
        }
    }

    public static final int MAX_EXPORT_FRAMES = 1_000_000;

    public static int frameCount(float start, float end, int fps) {
        double exactFrames = ((double) end - start) * fps;
        // Float timeline endpoints can lie just above an exact frame boundary.
        double nearest = Math.rint(exactFrames);
        double frames = Math.abs(exactFrames - nearest) <= 0.00001 ? nearest : Math.ceil(exactFrames);
        if (!Float.isFinite(start) || !Float.isFinite(end) || start < 0 || end <= start
                || fps < 1 || fps > 240 || frames > MAX_EXPORT_FRAMES) {
            throw new IllegalArgumentException("Invalid export range or frame count (maximum " + MAX_EXPORT_FRAMES + " frames)");
        }
        return Math.max(1, (int) frames);
    }

    public boolean validate() {
        return validationErrorKey() == null;
    }

    /** A user-facing reason, or null when the settings can be submitted. */
    public String validationError() {
        String key = validationErrorKey();
        return key == null ? null : DirectorI18n.translate(key);
    }

    public String validationError(float timelineDuration) {
        String basic = validationError();
        if (basic != null) return basic;
        if (rangeMode == RANGE_TIMELINE && format != FORMAT_PNG_STILL) {
            try {
                frameCount(0f, timelineDuration, fps);
            } catch (IllegalArgumentException invalid) {
                return DirectorI18n.translate("gui.director.video_export.error.frame_range");
            }
        }
        return null;
    }

    String validationErrorKey() {
        if (width < 16 || height < 16 || width > 8192 || height > 8192)
            return "gui.director.video_export.error.resolution";
        if (supersampling != 1f && supersampling != 1.5f && supersampling != 2f)
            return "gui.director.video_export.error.supersampling";
        if (renderWidth() > 8192 || renderHeight() > 8192)
            return "gui.director.video_export.error.render_dimensions";
        if (sceneTimeoutSeconds < 10 || sceneTimeoutSeconds > 300)
            return "gui.director.video_export.error.scene_timeout";
        if (fps < 1 || fps > 240) return "gui.director.video_export.error.fps";
        if (format != FORMAT_H264_MP4 && format != FORMAT_PNG_SEQUENCE && format != FORMAT_PNG_STILL && format != FORMAT_WEBM) return "gui.director.video_export.error.format";
        if (resumeSequence && format != FORMAT_PNG_SEQUENCE) return "gui.director.video_export.error.sequence_only";
        if (exportDepth && format != FORMAT_PNG_SEQUENCE) return "gui.director.video_export.error.sequence_only";
        if (transparentBackground && format == FORMAT_H264_MP4) return "gui.director.video_export.error.alpha_format";
        if (format == FORMAT_PNG_STILL && (!Float.isFinite(stillTime) || stillTime < 0)) return "gui.director.video_export.error.still_time";
        if (rangeMode != RANGE_TIMELINE && rangeMode != RANGE_CUSTOM) return "gui.director.video_export.error.range_mode";
        if (cameraMode != CAMERA_PLAYER && cameraMode != CAMERA_TRACK) return "gui.director.video_export.error.camera_mode";
        if (rangeMode == RANGE_CUSTOM && format != FORMAT_PNG_STILL) {
            try {
                frameCount(customStartTime, customEndTime, fps);
            } catch (IllegalArgumentException invalid) {
                return "gui.director.video_export.error.frame_range";
            }
        }
        if (isVideo()) {
            if ((width & 1) != 0 || (height & 1) != 0) return "gui.director.video_export.error.mp4_dimensions";
            if (x264Crf < 0 || x264Crf > (format == FORMAT_WEBM ? 63 : 51)) return "gui.director.video_export.error.crf";
            if (format == FORMAT_H264_MP4 && (x264Preset == null || !java.util.Set.of("ultrafast", "superfast", "veryfast", "faster", "fast",
                    "medium", "slow", "slower", "veryslow", "placebo")
                    .contains(x264Preset.trim().toLowerCase(java.util.Locale.ROOT)))) return "gui.director.video_export.error.preset";
            if (enableAudio) {
                if (audioSampleRate < 8000 || audioSampleRate > 192000) return "gui.director.video_export.error.sample_rate";
                if (audioChannels < 1 || audioChannels > 2) return "gui.director.video_export.error.channels";
            }
        }
        Path path = getOutputPathAsPath();
        if (path == null || path.getFileName() == null) return "gui.director.video_export.error.path";
        String name = path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        if (format == FORMAT_H264_MP4 && !name.endsWith(".mp4")) return "gui.director.video_export.error.mp4_extension";
        if (format == FORMAT_WEBM && !name.endsWith(".webm")) return "gui.director.video_export.error.webm_extension";
        if (format == FORMAT_PNG_STILL && !name.endsWith(".png")) return "gui.director.video_export.error.png_extension";
        int dot = name.lastIndexOf('.');
        if (format == FORMAT_PNG_SEQUENCE && (name.isBlank() || dot == 0 || name.equals("..")))
            return "gui.director.video_export.error.sequence_directory";
        return null;
    }
}
