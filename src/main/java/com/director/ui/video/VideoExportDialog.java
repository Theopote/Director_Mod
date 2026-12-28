package com.director.ui.video;

import com.director.core.DirectorServices;
import com.director.i18n.DirectorI18n;
import net.fabricmc.loader.api.FabricLoader;
import com.director.export.video.FFmpegLocator;
import com.director.export.video.VideoExportManager;
import com.director.export.video.VideoExportQueue;
import com.director.export.video.VideoExportSettings;
import com.director.ui.DirectorUIManager;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraViewportProfile;

import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiInputTextFlags;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImFloat;
import imgui.type.ImInt;
import imgui.type.ImBoolean;
import imgui.type.ImString;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 🎥 VideoExportDialog - 视频导出对话框（遵循 Director 现有 Popup Dialog 风格）
 *
 * <p>使用 open() 设置 shouldOpen 标记；在 UIManager 每帧调用 renderIfNeeded() 即可。</p>
 */
public final class VideoExportDialog {

    private static boolean shouldOpen = false;
    private static final VideoExportSettings settings = new VideoExportSettings();

    // UI buffers
    private static final ImString outputPathBuffer = new ImString(512);
    private static final ImInt widthInt = new ImInt(settings.width);
    private static final ImInt heightInt = new ImInt(settings.height);
    private static final ImInt fpsInt = new ImInt(settings.fps);
    private static final ImInt formatInt = new ImInt(settings.format);
    private static final ImInt rangeModeInt = new ImInt(settings.rangeMode);
    private static final ImFloat rangeStartFloat = new ImFloat(settings.customStartTime);
    private static final ImFloat rangeEndFloat = new ImFloat(settings.customEndTime);
    private static final ImInt cameraModeInt = new ImInt(settings.cameraMode);
    private static final ImInt cameraTrackIndexInt = new ImInt(settings.cameraTrackIndex);
    private static final ImBoolean audioEnabledBool = new ImBoolean(settings.enableAudio);
    private static final ImInt x264PresetIndexInt = new ImInt(3); // slow default
    private static final ImInt x264CrfInt = new ImInt(settings.x264Crf);
    private static String lastError = null;
    
    // 用于跟踪摄像机轨道选择变化，自动填充分辨率
    private static int lastCameraTrackIndex = -1;

    // 覆盖确认弹窗状态
    private static final String OVERWRITE_POPUP_ID = "###DirectorVideoExportOverwriteConfirm";
    private static VideoExportSettings pendingStartSettings = null;
    private static String pendingOverwriteWarning = null;
    private static boolean closeParentAfterOverwrite = false;

    // FFmpeg 状态缓存（仅用于 UI 展示/校验）
    private record FFmpegProbe(FFmpegLocator.Result result, boolean executable) {}
    private static java.util.concurrent.CompletableFuture<FFmpegProbe> ffmpegProbe;
    private static boolean ffmpegChecked = false;
    private static boolean ffmpegOk = false;
    private static String ffmpegPath = null;
    private static String ffmpegError = null;

    private VideoExportDialog() {}

    private static String tr(String key, Object... args) {
        return DirectorI18n.translate("gui.director.video_export." + key, args);
    }

    private static String overwritePopupTitle() {
        return Icons.WARNING + " " + tr("exists_title") + OVERWRITE_POPUP_ID;
    }

    public static void open() {
        shouldOpen = true;
        lastError = null;
        closeParentAfterOverwrite = false;
        ffmpegChecked = false;
        ffmpegProbe = null;
        ffmpegOk = false;
        ffmpegPath = null;
        ffmpegError = null;
        // 默认填充：如果之前设置过 outputPath，则带回
        if (settings.outputPath != null && !settings.outputPath.isBlank()) {
            outputPathBuffer.set(settings.outputPath);
        } else {
            outputPathBuffer.set("");
        }
        // Phase 2.9-B.2: 默认同步当前激活摄像机轨道，确保导出默认方案与预览一致
        syncDefaultCameraTrackFromActive();
        // Keep the last selected framing; reopening must not overwrite manual resolution.
    }

    private static void syncDefaultCameraTrackFromActive() {
        if (!DirectorServices.isInitialized()) return;
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        var active = com.director.timeline.playback.camera.TimelineCameraController.getInstance().getActiveCameraTrack();
        if (model == null || active == null) return;
        int camIdx = 0;
        for (var t : model.getTracks()) {
            if (t != null && t.getType() == TrackType.CAMERA) {
                if (t == active) {
                    settings.cameraTrackIndex = camIdx;
                    settings.cameraTrackName = t.getName() != null ? t.getName() : "";
                    cameraTrackIndexInt.set(camIdx);
                    return;
                }
                camIdx++;
            }
        }
    }

    public static void renderIfNeeded(DirectorUIManager uiManager) {
        final String popupId = Icons.VIDEO + " " + tr("title") + "###VideoExportDialog";

        if (shouldOpen) {
            ImGui.openPopup(popupId);
            shouldOpen = false;
        }

        // 居中并限制窗口高度不超过视口，防止底部按钮掉出屏幕
        var viewport = ImGui.getMainViewport();
        var center = viewport.getCenter();
        float maxW = Math.max(UITheme.scaled(520f), viewport.getWorkSizeX() * 0.9f);
        float maxH = Math.max(UITheme.scaled(360f), viewport.getWorkSizeY() * 0.88f);
        float defaultW = Math.min(UITheme.scaled(600f), maxW);
        float defaultH = Math.min(UITheme.scaled(740f), maxH);
        ImGui.setNextWindowPos(center.x, center.y, ImGuiCond.Appearing, 0.5f, 0.5f);
        ImGui.setNextWindowSize(defaultW, defaultH, ImGuiCond.Appearing);
        ImGui.setNextWindowSizeConstraints(UITheme.scaled(460f), UITheme.scaled(320f), maxW, maxH);

        if (ImGui.beginPopupModal(popupId, ImGuiWindowFlags.None)) {
            renderBody(uiManager);
            ImGui.endPopup();
        } else {
            // 如果 popup 已关闭，清掉错误（避免下次打开残留）
            lastError = null;
            closeParentAfterOverwrite = false;
        }
    }

    private static void renderBody(DirectorUIManager uiManager) {
        // 每帧将 settings 同步到 Im*，确保 UI 切换时值正确
        // 注意：分辨率会在摄像机选择变化时自动更新，这里先同步当前值
        fpsInt.set(settings.fps);
        formatInt.set(settings.format == VideoExportSettings.FORMAT_WEBM ? 2 : settings.format);
        rangeModeInt.set(settings.rangeMode);
        rangeStartFloat.set(settings.customStartTime);
        rangeEndFloat.set(settings.customEndTime);
        cameraModeInt.set(settings.cameraMode);
        cameraTrackIndexInt.set(settings.cameraTrackIndex);
        audioEnabledBool.set(settings.enableAudio);
        x264CrfInt.set(settings.x264Crf);

        boolean exportingNow = VideoExportManager.getInstance().isExporting();
        float footerReserve = UITheme.scaled(118f)
                + (lastError != null ? UITheme.scaled(38f) : 0f)
                + (exportingNow ? UITheme.scaled(32f) : 0f);
        float btnH = UITheme.Spacing.BUTTON_HEIGHT;
        if (ImGui.beginChild("##video_export_scroll", 0f, -footerReserve, false)) {
            // =============================
            // 1. 输出与格式
            // =============================
            if (com.director.ui.properties.Card.begin("video_export.output", tr("output"))) {
                float spx = ImGui.getStyle().getItemSpacing().x;
                float browseW = UITheme.scaled(96f);
                float pathW = Math.max(UITheme.scaled(160f), ImGui.getContentRegionAvailX() - browseW - spx);
                ImGui.pushItemWidth(pathW);
                String outputHint = settings.format == VideoExportSettings.FORMAT_WEBM ? tr("webm_path") : settings.isVideo() ? tr("mp4_path") : tr("png_path");
                ImGui.inputText("##video_export_path", outputPathBuffer, ImGuiInputTextFlags.ReadOnly);
                if (ImGui.isItemHovered() && outputPathBuffer.get() != null && !outputPathBuffer.get().isBlank()) {
                    ImGui.setTooltip(outputPathBuffer.get());
                }
                ImGui.popItemWidth();
                ImGui.sameLine();
                if (ImGui.button(tr("browse"), browseW, btnH)) {
                    openOutputPathDialog();
                }
                if (outputPathBuffer.get() == null || outputPathBuffer.get().isBlank()) {
                    ImGui.textDisabled(outputHint);
                }

                String[] formatOptions = { "H.264 (MP4)", tr("png_sequence"), "WebM (VP9)" };
                if (ImGui.combo(tr("format"), formatInt, formatOptions, formatOptions.length)) {
                    settings.format = formatInt.get() == 2 ? VideoExportSettings.FORMAT_WEBM : formatInt.get();
                    if (settings.format != VideoExportSettings.FORMAT_PNG_SEQUENCE) {
                        settings.resumeSequence = false;
                        settings.exportDepth = false;
                    }
                    if (settings.format == VideoExportSettings.FORMAT_H264_MP4) {
                        settings.transparentBackground = false;
                    }
                    syncOutputPathExtensionForFormat();
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(tr("format_hint"));
                }

                if (settings.format == VideoExportSettings.FORMAT_PNG_SEQUENCE) {
                    if (ImGui.checkbox(tr("resume_sequence"), settings.resumeSequence)) settings.resumeSequence = !settings.resumeSequence;
                    if (ImGui.isItemHovered()) ImGui.setTooltip(tr("sequence_hint"));
                    if (ImGui.checkbox(tr("depth_sequence"), settings.exportDepth)) settings.exportDepth = !settings.exportDepth;
                    if (ImGui.isItemHovered()) ImGui.setTooltip(tr("depth_hint"));
                }
                if (settings.format != VideoExportSettings.FORMAT_H264_MP4) {
                    if (ImGui.checkbox(tr("transparent_background"), settings.transparentBackground)) settings.transparentBackground = !settings.transparentBackground;
                    if (ImGui.isItemHovered()) ImGui.setTooltip(tr("alpha_hint"));
                }
                if (settings.isVideo()) {
                    renderFFmpegStatus();
                }
            }
            com.director.ui.properties.Card.end();

            // =============================
            // 2. 视频参数（分辨率 / 预设 / FPS）
            // =============================
            if (com.director.ui.properties.Card.begin("video_export.video", tr("video_parameters"))) {
                widthInt.set(settings.width);
                heightInt.set(settings.height);
                ImGui.inputInt(tr("width"), widthInt);
                ImGui.inputInt(tr("height"), heightInt);

                float currentAspect = (settings.height > 0) ? (float) settings.width / (float) settings.height : 16f / 9f;
                float spx = ImGui.getStyle().getItemSpacing().x;
                float presetW = Math.max(UITheme.scaled(72f), (ImGui.getContentRegionAvailX() - spx * 2f) / 3f);
                if (drawHighlightButton("1080p", settings.height == 1080, presetW, btnH)) {
                    applyResolutionPreset(currentAspect, 1080);
                }
                if (ImGui.isItemHovered()) ImGui.setTooltip(tr("preset_hint"));
                ImGui.sameLine();
                if (drawHighlightButton("2K (1440p)", settings.height == 1440, presetW, btnH)) {
                    applyResolutionPreset(currentAspect, 1440);
                }
                if (ImGui.isItemHovered()) ImGui.setTooltip(tr("preset_hint"));
                ImGui.sameLine();
                if (drawHighlightButton("4K (2160p)", settings.height == 2160, presetW, btnH)) {
                    applyResolutionPreset(currentAspect, 2160);
                }
                if (ImGui.isItemHovered()) ImGui.setTooltip(tr("preset_hint"));

                ImGui.sliderInt("FPS", fpsInt.getData(), 1, 240);
                if (ImGui.isItemHovered()) ImGui.setTooltip(tr("offline_hint"));

                settings.width = Math.max(16, widthInt.get());
                settings.height = Math.max(16, heightInt.get());
                settings.fps = Math.clamp(fpsInt.get(), 1, 240);
            }
            com.director.ui.properties.Card.end();

            // =============================
            // 3. 范围与摄像机
            // =============================
            if (com.director.ui.properties.Card.begin("video_export.range_camera", tr("range") + " / " + tr("camera"))) {
                String[] rangeOptions = { tr("timeline_range"), tr("custom_range") };
                if (ImGui.combo(tr("range_mode"), rangeModeInt, rangeOptions, rangeOptions.length)) {
                    settings.rangeMode = rangeModeInt.get();
                }
                if (settings.rangeMode == VideoExportSettings.RANGE_CUSTOM) {
                    ImGui.inputFloat(tr("start_time"), rangeStartFloat, 0.1f, 1.0f, "%.2f");
                    ImGui.inputFloat(tr("end_time"), rangeEndFloat, 0.1f, 1.0f, "%.2f");
                    settings.customStartTime = Math.max(0f, rangeStartFloat.get());
                    settings.customEndTime = Math.max(settings.customStartTime, rangeEndFloat.get());
                } else {
                    ImGui.textDisabled(tr("range_hint"));
                }

                String[] cameraOptions = { tr("player_camera"), tr("timeline_camera") };
                if (ImGui.combo(tr("camera_source"), cameraModeInt, cameraOptions, cameraOptions.length)) {
                    settings.cameraMode = cameraModeInt.get();
                }

                List<TimelineTrack> cameraTracks = getCameraTracks();
                if (settings.cameraMode == VideoExportSettings.CAMERA_TRACK) {
                    if (cameraTracks.isEmpty()) {
                        com.director.ui.feedback.InlineNotice.draw(
                                com.director.ui.feedback.InlineNotice.Level.WARNING, tr("no_camera_track"));
                        settings.cameraTrackIndex = 0;
                        settings.cameraTrackName = "";
                        lastCameraTrackIndex = -1;
                    } else {
                        String[] trackNames = cameraTracks.stream()
                                .map(t -> t.getName() != null ? t.getName() : tr("unnamed_track"))
                                .toArray(String[]::new);
                        cameraTrackIndexInt.set(Math.max(0, Math.min(settings.cameraTrackIndex, trackNames.length - 1)));
                        if (ImGui.combo(tr("camera_track"), cameraTrackIndexInt, trackNames, trackNames.length)) {
                            settings.cameraTrackIndex = cameraTrackIndexInt.get();
                            settings.cameraTrackName = trackNames[settings.cameraTrackIndex];
                            autoFillResolutionFromCamera(cameraTracks, settings.cameraTrackIndex);
                            lastCameraTrackIndex = settings.cameraTrackIndex;
                        } else {
                            settings.cameraTrackIndex = cameraTrackIndexInt.get();
                            settings.cameraTrackName = trackNames[settings.cameraTrackIndex];
                            if (lastCameraTrackIndex != settings.cameraTrackIndex) {
                                autoFillResolutionFromCamera(cameraTracks, settings.cameraTrackIndex);
                                lastCameraTrackIndex = settings.cameraTrackIndex;
                            }
                        }
                    }
                } else {
                    lastCameraTrackIndex = -1;
                }
            }
            com.director.ui.properties.Card.end();

            // =============================
            // 4. 编码与音频（视频格式，默认折叠）
            // =============================
            if (settings.isVideo()) {
                if (com.director.ui.properties.Card.begin("video_export.encoding", tr("encoding") + " / " + tr("audio"), false)) {
                    if (settings.format == VideoExportSettings.FORMAT_H264_MP4) {
                        String[] presetOptions = { "ultrafast", "fast", "medium", "slow" };
                        int presetIdx = 3;
                        String p = settings.x264Preset != null ? settings.x264Preset.trim().toLowerCase(Locale.ROOT) : "";
                        for (int i = 0; i < presetOptions.length; i++) {
                            if (presetOptions[i].equals(p)) {
                                presetIdx = i;
                                break;
                            }
                        }
                        x264PresetIndexInt.set(presetIdx);
                        ImGui.combo(tr("preset_speed"), x264PresetIndexInt, presetOptions, presetOptions.length);
                        settings.x264Preset = presetOptions[Math.clamp(x264PresetIndexInt.get(), 0, presetOptions.length - 1)];
                    }
                    int maxCrf = settings.format == VideoExportSettings.FORMAT_WEBM ? 63 : 51;
                    ImGui.sliderInt(tr("crf"), x264CrfInt.getData(), 0, maxCrf);
                    settings.x264Crf = Math.clamp(x264CrfInt.get(), 0, maxCrf);
                    ImGui.textDisabled(tr(settings.format == VideoExportSettings.FORMAT_WEBM ? "webm_hint" : "crf_hint"));

                    if (ImGui.checkbox(tr("audio") + "##enable_audio", audioEnabledBool)) {
                        settings.enableAudio = audioEnabledBool.get();
                    }
                    if (settings.enableAudio) {
                        ImGui.textDisabled(tr("audio_format", settings.audioSampleRate, settings.audioChannels));
                    }
                }
                com.director.ui.properties.Card.end();
            }

            // =============================
            // 5. 渲染质量（默认折叠）
            // =============================
            if (com.director.ui.properties.Card.begin("video_export.quality", tr("render_quality"), false)) {
                ImGui.beginDisabled(settings.supersampling > 1f || settings.format == VideoExportSettings.FORMAT_PNG_SEQUENCE
                        || settings.transparentBackground || settings.exportDepth);
                if (ImGui.checkbox(tr("native_resolution"), settings.usesOffscreenRendering()))
                    settings.nativeResolution = !settings.nativeResolution;
                ImGui.endDisabled();
                ImGui.textDisabled(settings.usesOffscreenRendering() ? tr("native_hint") : tr("window_hint"));

                ImInt sampling = new ImInt(settings.supersampling == 2f ? 2 : settings.supersampling == 1.5f ? 1 : 0);
                if (ImGui.combo(tr("supersampling"), sampling, new String[] { tr("sampling_off"), "1.5×", "2×" }, 3))
                    settings.supersampling = new float[] { 1f, 1.5f, 2f }[sampling.get()];
                if (ImGui.isItemHovered()) ImGui.setTooltip(tr("supersampling_hint"));
                if (settings.usesOffscreenRendering())
                    ImGui.textDisabled(tr("render_size", settings.renderWidth(), settings.renderHeight()));

                if (ImGui.checkbox(tr("wait_scene"), settings.waitForScene)) settings.waitForScene = !settings.waitForScene;
                if (ImGui.isItemHovered()) ImGui.setTooltip(tr("wait_scene_hint"));
                if (settings.waitForScene) {
                    ImInt timeout = new ImInt(settings.sceneTimeoutSeconds);
                    ImGui.sliderInt(tr("scene_timeout"), timeout.getData(), 10, 300);
                    settings.sceneTimeoutSeconds = timeout.get();
                }
            }
            com.director.ui.properties.Card.end();

            // =============================
            // 6. 导出队列（有任务时自动展开，超 4 条限高滚动）
            // =============================
            var queuedPaths = VideoExportQueue.get().outputPaths();
            if (com.director.ui.properties.Card.begin("video_export.queue",
                    tr("queue") + " (" + queuedPaths.size() + ")", !queuedPaths.isEmpty())) {
                if (queuedPaths.isEmpty()) {
                    ImGui.textDisabled(tr("queue_empty"));
                } else {
                    boolean scrollQueue = queuedPaths.size() > 4;
                    if (!scrollQueue || ImGui.beginChild("##video_export_queue_scroll", 0f, UITheme.scaled(120f), true)) {
                        for (int index = 0; index < queuedPaths.size(); index++) {
                            ImGui.bulletText((index + 1) + ". " + queuedPaths.get(index));
                        }
                    }
                    if (scrollQueue) {
                        ImGui.endChild();
                    }
                }
            }
            com.director.ui.properties.Card.end();
        }
        ImGui.endChild();

        // =============================
        // 底部固定区：错误提示与自适应操作栏
        // =============================
        if (exportingNow) {
            com.director.ui.feedback.InlineNotice.drawReason("视频导出进行中，可先将新任务加入队列");
        }
        if (lastError != null) {
            com.director.ui.feedback.InlineNotice.draw(com.director.ui.feedback.InlineNotice.Level.ERROR, lastError);
        }

        ImGui.separator();

        // 覆盖确认弹窗（嵌套在导出对话框内部）
        renderOverwriteConfirmPopupIfNeeded(uiManager);
        if (closeParentAfterOverwrite) {
            closeParentAfterOverwrite = false;
            ImGui.closeCurrentPopup();
            return;
        }

        var gizmo = com.director.client.gizmo.GizmoManager.get();
        if (gizmo.isDraggingHandle() && ImGui.button(tr("finish_current_drag"), -1f, btnH)) {
            gizmo.getController().finishDrag();
            var actorGizmo = com.director.ui.actor.gizmo.ActorGizmoController.getInstance();
            if (actorGizmo.isDragging()) actorGizmo.handleGizmoDragEnd();
            gizmo.endDrag();
        }

        float footerSpx = ImGui.getStyle().getItemSpacing().x;
        float footerAvail = ImGui.getContentRegionAvailX();
        float primaryW = Math.max(UITheme.scaled(100f), (footerAvail - footerSpx * 2f) * 0.44f);
        float secondaryW = Math.max(UITheme.scaled(80f), (footerAvail - footerSpx * 2f - primaryW) * 0.5f);

        ImGui.beginDisabled(exportingNow);
        if (ImGui.button(Icons.EXPORT + " " + tr("start"), primaryW, btnH)) {
            String validation = rejectionReason();
            if (validation != null) {
                lastError = validation;
            } else if (uiManager == null) {
                lastError = tr("ui_unavailable");
            } else {
                ExistingTarget existing = findExistingOutputTarget();
                if (existing != null) {
                    pendingStartSettings = copySettings();
                    pendingOverwriteWarning = existing.warningMessage;
                    ImGui.openPopup(overwritePopupTitle());
                } else {
                    lastError = null;
                    ImGui.closeCurrentPopup();
                    uiManager.startVideoExport(settings);
                }
            }
        }
        ImGui.endDisabled();

        ImGui.sameLine();
        if (ImGui.button(tr("enqueue"), secondaryW, btnH)) {
            String validation = rejectionReason();
            if (validation != null) {
                lastError = validation;
            } else {
                ExistingTarget existing = findExistingOutputTarget();
                if (existing != null) {
                    lastError = existing.warningMessage;
                } else if (VideoExportQueue.get().enqueue(settings)) {
                    lastError = null;
                } else {
                    lastError = settings.validationError();
                }
            }
        }

        ImGui.sameLine();
        if (ImGui.button(tr("cancel"), secondaryW, btnH)) {
            lastError = null;
            ImGui.closeCurrentPopup();
        }

        int queued = VideoExportQueue.get().size();
        float queueBtnW = Math.max(UITheme.scaled(90f), (footerAvail - footerSpx) * 0.5f);
        if (exportingNow || queued == 0) ImGui.beginDisabled();
        if (ImGui.button(tr("start_queue"), queueBtnW, btnH) && uiManager != null && !exportingNow) {
            uiManager.startNextQueuedExport();
        }
        if (exportingNow || queued == 0) ImGui.endDisabled();
        ImGui.sameLine();
        if (queued == 0) ImGui.beginDisabled();
        if (ImGui.button(tr("clear_queue"), queueBtnW, btnH)) VideoExportQueue.get().clear();
        if (queued == 0) ImGui.endDisabled();
    }

    private static boolean drawHighlightButton(String label, boolean active, float width, float height) {
        if (active) {
            float[] accent = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, accent[0], accent[1], accent[2], accent[3]);
        }
        try {
            return ImGui.button(label, width, height);
        } finally {
            if (active) {
                ImGui.popStyleColor();
            }
        }
    }

    private static void syncOutputPathExtensionForFormat() {
        String current = outputPathBuffer.get() != null ? outputPathBuffer.get().trim() : "";
        if (current.isBlank()) {
            return;
        }
        String targetExt = settings.format == VideoExportSettings.FORMAT_WEBM ? ".webm"
                : settings.format == VideoExportSettings.FORMAT_PNG_SEQUENCE ? ".png"
                : ".mp4";
        String lower = current.toLowerCase(Locale.ROOT);
        String updated = current;
        if (lower.endsWith(".mp4") || lower.endsWith(".webm") || lower.endsWith(".png")) {
            int dot = current.lastIndexOf('.');
            updated = current.substring(0, dot) + targetExt;
        } else {
            updated = current + targetExt;
        }
        outputPathBuffer.set(updated);
        settings.outputPath = updated;
    }

    /** Same checks the start button used before the overwrite confirmation. */
    private static String rejectionReason() {
        settings.outputPath = outputPathBuffer.get().trim();
        TimelineModel exportModel = DirectorServices.get().containerTimeline().getTimelineModel();
        String validation = net.minecraft.client.MinecraftClient.getInstance().world == null
                ? tr("world_unavailable") : settings.validationError(exportModel == null ? 10f : exportModel.getDuration());
        if (validation == null && !settings.resumeSequence) {
            validation = com.director.export.video.ExportDiskSpace.error(settings,
                    exportModel == null ? 10f : exportModel.getDuration());
        }
        if (validation == null && settings.format == VideoExportSettings.FORMAT_PNG_SEQUENCE) {
            try { com.director.export.video.PngSequenceEncoder.validateExistingTarget(settings.getOutputPathAsPath()); }
            catch (java.io.IOException | RuntimeException failure) { validation = failure.getMessage(); }
        }
        if (validation == null && settings.isVideo()) {
            try { com.director.export.video.FFmpegVideoEncoder.validateExistingTarget(settings.getOutputPathAsPath()); }
            catch (java.io.IOException | RuntimeException failure) {
                validation = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
            }
        }
        if (validation != null) return validation;
        if (settings.isVideo() && !ensureFFmpegReady()) {
            return tr("ffmpeg_not_ready", ffmpegError != null ? ffmpegError : tr("unknown_error"));
        }
        return null;
    }

    private static void renderOverwriteConfirmPopupIfNeeded(DirectorUIManager uiManager) {
        var center = ImGui.getMainViewport().getCenter();
        ImGui.setNextWindowPos(center.x, center.y, ImGuiCond.Appearing, 0.5f, 0.5f);
        if (ImGui.beginPopupModal(overwritePopupTitle(), ImGuiWindowFlags.AlwaysAutoResize)) {
            ImGui.text(tr(pendingStartSettings!=null && pendingStartSettings.format==VideoExportSettings.FORMAT_PNG_SEQUENCE
                    ? "sequence_archive" : "existing_target"));
            if (pendingOverwriteWarning != null) {
                UITheme.spacingSmall();
                ImGui.textWrapped(pendingOverwriteWarning);
            }

            UITheme.spacingSmall();
            ImGui.separator();

            boolean canStart = (pendingStartSettings != null && uiManager != null);

            if (!canStart) {
                ImGui.textDisabled(tr("overwrite_unavailable"));
            }

            if (ImGui.button(Icons.EXPORT + " " + tr(pendingStartSettings!=null && pendingStartSettings.format==VideoExportSettings.FORMAT_PNG_SEQUENCE
                    ? "new_sequence_archive" : "overwrite"), UITheme.scaled(160f), UITheme.Spacing.BUTTON_HEIGHT) && canStart) {
                lastError = null;
                ImGui.closeCurrentPopup(); // 关闭覆盖确认弹窗
                closeParentAfterOverwrite = true; // 回到外层弹窗后关闭导出设置弹窗
                uiManager.startVideoExport(pendingStartSettings);
                pendingStartSettings = null;
                pendingOverwriteWarning = null;
            }

            ImGui.sameLine();

            if (ImGui.button(tr("cancel"), UITheme.scaled(120f), UITheme.Spacing.BUTTON_HEIGHT)) {
                pendingStartSettings = null;
                pendingOverwriteWarning = null;
                ImGui.closeCurrentPopup();
            }

            ImGui.endPopup();
        }
    }

    private record ExistingTarget(String warningMessage) {
    }

    private static ExistingTarget findExistingOutputTarget() {
        if(settings.resumeSequence)return null;
        if (VideoExportDialog.settings.outputPath == null || VideoExportDialog.settings.outputPath.isBlank()) {
            return null;
        }

        try {
            if (VideoExportDialog.settings.isVideo()) {
                Path out = VideoExportDialog.settings.getOutputPathAsPath();
                if (out != null && Files.exists(out)) {
                    return new ExistingTarget(tr("existing_file", out.toAbsolutePath()));
                }
                return null;
            }

            // PNG 序列：输出目录为 parent/<basename>/
            Path outPath = Paths.get(VideoExportDialog.settings.outputPath.trim());
            Path parent = outPath.getParent();
            if (parent == null) {
                parent = Paths.get(".");
            }
            String baseName = stripExtension(outPath.getFileName() != null ? outPath.getFileName().toString() : "export");
            Path dir = parent.resolve(baseName);
            if (Files.exists(dir)) {
                String msg = tr("existing_directory", dir.toAbsolutePath());
                return new ExistingTarget(msg);
            }
        } catch (Exception ignore) {
            // ignore
        }

        return null;
    }

    private static String stripExtension(String name) {
        if (name == null) {
            return "export";
        }
        int idx = name.lastIndexOf('.');
        return idx >= 0 ? name.substring(0, idx) : name;
    }

    private static VideoExportSettings copySettings() {
        return settings.copy();
    }

    private static List<TimelineTrack> getCameraTracks() {
        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null || model.getAllTracks() == null) {
            return List.of();
        }
        List<TimelineTrack> result = new ArrayList<>();
        for (TimelineTrack t : model.getAllTracks()) {
            if (t != null && t.getType() == TrackType.CAMERA) {
                result.add(t);
            }
        }
        return result;
    }
    
    /**
     * ⭐ 从摄像机属性自动填充导出分辨率
     * 
     * <p>当用户选择摄像机轨道时，自动读取摄像机的 CameraViewportProfile，
     * 如果有预览分辨率则直接使用，否则根据画幅比例计算推荐分辨率。
     * 
     * @param cameraTracks 摄像机轨道列表
     * @param trackIndex 选中的摄像机轨道索引
     */
    private static void autoFillResolutionFromCamera(List<TimelineTrack> cameraTracks, int trackIndex) {
        if (cameraTracks == null || trackIndex < 0 || trackIndex >= cameraTracks.size()) {
            return;
        }
        
        TimelineTrack selectedTrack = cameraTracks.get(trackIndex);
        if (selectedTrack == null) {
            return;
        }
        
        CameraViewportProfile profile = selectedTrack.getCameraViewportProfile();
        if (profile == null) {
            return;
        }
        
        // 根据画幅比例计算推荐分辨率（画幅比例是摄像机属性的核心）
        // 即使有预览分辨率，也优先使用画幅比例来推荐分辨率，因为画幅比例才是"摄像机实际导出的画幅"
        float aspectRatio = profile.getAspectRatio();
        int recommendedWidth, recommendedHeight;
        
        // 根据常见的画幅比例，提供标准分辨率推荐
        if (Math.abs(aspectRatio - 16f / 9f) < 0.01f) {
            // 16:9
            recommendedWidth = 1920;
            recommendedHeight = 1080;
        } else if (Math.abs(aspectRatio - 9f / 16f) < 0.01f) {
            // 9:16 (竖屏)
            recommendedWidth = 1080;
            recommendedHeight = 1920;
        } else if (Math.abs(aspectRatio - 1f) < 0.01f) {
            // 1:1 (方形)
            recommendedWidth = 1080;
            recommendedHeight = 1080;
        } else if (Math.abs(aspectRatio - 21f / 9f) < 0.01f) {
            // 21:9 (超宽屏)
            recommendedWidth = 2560;
            recommendedHeight = 1080;
        } else if (Math.abs(aspectRatio - 4f / 3f) < 0.01f) {
            // 4:3
            recommendedWidth = 1920;
            recommendedHeight = 1440;
        } else {
            // 自定义画幅比例：以宽度 1920 为基准，按比例计算高度
            recommendedWidth = 1920;
            recommendedHeight = Math.round(1920f / aspectRatio);
            // 确保高度是偶数（视频编码通常要求）
            if (recommendedHeight % 2 != 0) {
                recommendedHeight++;
            }
        }
        
        settings.width = recommendedWidth;
        settings.height = recommendedHeight;
        widthInt.set(settings.width);
        heightInt.set(settings.height);
    }
    
    /**
     * 应用分辨率预设（根据画幅比例计算）
     * 
     * @param aspectRatio 当前画幅比例（宽/高）
     * @param targetHeight 目标高度（1080、1440、2160等）
     */
    private static void applyResolutionPreset(float aspectRatio, int targetHeight) {
        int calculatedWidth = Math.round(targetHeight * aspectRatio);
        // 确保宽度和高度都是偶数（视频编码通常要求）
        if (calculatedWidth % 2 != 0) {
            calculatedWidth++;
        }
        if (targetHeight % 2 != 0) {
            targetHeight++;
        }
        
        settings.width = calculatedWidth;
        settings.height = targetHeight;
        widthInt.set(settings.width);
        heightInt.set(settings.height);
    }

    private static void renderFFmpegStatus() {
        if (!ffmpegChecked) {
            // 懒检测：第一次显示 MP4 相关 UI 时执行一次
            ensureFFmpegReady();
        }

        ImGui.text(tr("ffmpeg_status"));
        ImGui.sameLine();
        if (ffmpegOk) {
            UITheme.colored(UITheme.Semantic.SUCCESS, Icons.CHECK + " " + tr("ready"));
        } else if (!ffmpegChecked) {
            UITheme.colored(UITheme.Semantic.INFO, tr("ffmpeg_checking"));
        } else {
            UITheme.colored(UITheme.Semantic.DANGER, Icons.ERROR + " " + tr("unavailable"));
        }

        if (ffmpegPath != null) {
            ImGui.textDisabled(ffmpegPath);
        }
        if (!ffmpegOk && ffmpegError != null) {
            ImGui.textDisabled(ffmpegError);
        }

        ImGui.beginDisabled(!ffmpegChecked);
        if (ImGui.button(Icons.REFRESH + " " + tr("check_again"))) {
            ffmpegChecked = false;
            ffmpegProbe = null;
            ensureFFmpegReady();
        }
        ImGui.endDisabled();
    }

    private static boolean ensureFFmpegReady() {
        if (ffmpegChecked) return ffmpegOk;
        if (ffmpegProbe == null) {
            ffmpegError = tr("ffmpeg_checking");
            ffmpegProbe = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                var result = FFmpegLocator.resolve();
                return new FFmpegProbe(result, FFmpegLocator.verifyExecutable(result.path()));
            });
        }
        if (!ffmpegProbe.isDone()) return false;
        ffmpegChecked = true;
        final FFmpegProbe probe;
        try { probe = ffmpegProbe.join(); }
        catch (RuntimeException failure) { ffmpegOk = false; ffmpegError = tr("ffmpeg_cannot_run"); return false; }
        var result = probe.result();
        ffmpegPath = result.path();
        ffmpegOk = probe.executable();
        if (ffmpegOk) { ffmpegError = null; return true; }

        if (result.isPathFallback()) {
            ffmpegError = tr("ffmpeg_not_found");
        } else if (ffmpegPath != null && Files.exists(Path.of(ffmpegPath))) {
            ffmpegError = tr("ffmpeg_cannot_run");
        } else {
            ffmpegError = tr("ffmpeg_missing_path", ffmpegPath);
        }
        return false;
    }

    private static void openOutputPathDialog() {
        String defaultPath = outputPathBuffer.get() != null ? outputPathBuffer.get().trim() : "";

        if (defaultPath.isBlank()) {
            try {
                Path gameDir = FabricLoader.getInstance().getGameDir();
                Path videosDir = gameDir.resolve("videos");
                try {
                    Files.createDirectories(videosDir);
                } catch (Exception ignore) {
                    // ignore
                }
                if (settings.isVideo()) {
                    defaultPath = videosDir.resolve(settings.format == VideoExportSettings.FORMAT_WEBM?"director_export.webm":"director_export.mp4").toAbsolutePath().toString();
                } else {
                    defaultPath = videosDir.resolve("director_export.png").toAbsolutePath().toString();
                }
            } catch (Exception ignore) {
                defaultPath = (settings.isVideo()) ? "director_export.mp4" : "director_export.png";
            }
        }

        String title = (settings.isVideo())
                ? tr("choose_mp4")
                : tr("choose_png");

        String filterDesc;
        String pattern;
        if (settings.isVideo()) {
            filterDesc = tr("mp4_filter");
            pattern = settings.format == VideoExportSettings.FORMAT_WEBM ? "*.webm" : "*.mp4";
            if(settings.format == VideoExportSettings.FORMAT_WEBM)filterDesc="WebM (*.webm)";
        } else {
            // PNG 序列当前以 outputPath 的“文件名”作为目录基名，给用户一个直观的 *.png 选择
            filterDesc = tr("png_filter");
            pattern = "*.png";
        }

        String chosen;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer filters = stack.mallocPointer(1);
            filters.put(stack.UTF8(pattern));
            filters.flip();
            chosen = TinyFileDialogs.tinyfd_saveFileDialog(title, defaultPath, filters, filterDesc);
        } catch (Throwable t) {
            // tinyfd 为 JNI 原生对话框，可能抛出 Error；此处需兜底以免崩溃客户端
            lastError = tr("file_picker_failed", t.getClass().getSimpleName()
                + (t.getMessage() == null ? "" : " - " + t.getMessage()));
            return;
        }

        if (chosen == null || chosen.isBlank()) {
            return; // 用户取消
        }

        String out = chosen.trim();
        if (settings.isVideo()) {
            String extension=settings.format == VideoExportSettings.FORMAT_WEBM?".webm":".mp4";
            if(!out.toLowerCase(Locale.ROOT).endsWith(extension))out+=extension;
        }

        outputPathBuffer.set(out);
        settings.outputPath = out;
        lastError = null;
    }
}


