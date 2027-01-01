package com.director.ui.video;

import com.director.client.camera.BlueprintOverlayLayout;
import com.director.core.DirectorServices;
import com.director.export.video.*;
import com.director.i18n.DirectorI18n;
import com.director.timeline.model.*;
import com.director.timeline.model.camera.CameraProjectionMode;
import com.director.timeline.model.camera.path.BlueprintOverlayConfig;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.OrthoPathClip;
import com.director.timeline.model.camera.path.OrthoViewPreset;
import com.director.ui.DirectorUIManager;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.type.*;
import java.nio.file.*;
import java.util.*;

/** Still export uses the same exclusive render queue and state restoration as video. */
public final class StillExportDialog {
    private static boolean requested;
    private static final ImString path = new ImString(1024);
    private static final ImInt width = new ImInt(1920), height = new ImInt(1080), camera = new ImInt();
    private static final ImInt outputType = new ImInt(0); // 0 = Clean PNG, 1 = Architectural Blueprint PNG
    private static final ImInt blueprintTheme = new ImInt(0); // 0 = Light, 1 = Dark
    private static final ImBoolean bpBorder = new ImBoolean(true);
    private static final ImBoolean bpTitleBlock = new ImBoolean(true);
    private static final ImBoolean bpScaleBar = new ImBoolean(true);
    private static final ImBoolean bpNorthArrow = new ImBoolean(true);
    private static final ImString bpTitle = new ImString(128);
    private static boolean nativeResolution = true, overwrite;
    private static TimelineModel openedModel;
    private static float time;
    private static String error = "";
    private StillExportDialog() {}

    public static void open() {
        openedModel = DirectorServices.get().containerTimeline().getTimelineModel();
        time = openedModel == null ? 0 : openedModel.getCurrentTime();
        requested = true;
        overwrite = false;
        error = "";
        camera.set(0);
        outputType.set(0);
        if (openedModel != null) {
            var tracks = openedModel.getAllTracks().stream().filter(t -> t.getType() == TrackType.CAMERA).toList();
            TimelineTrack active = com.director.timeline.playback.camera.TimelineCameraController.getInstance().getActiveCameraTrack();
            int index = tracks.indexOf(active);
            if (index >= 0) {
                camera.set(index + 1);
                syncBlueprintDefaultsFromTrack(active, time);
            }
        }
    }

    private static void syncBlueprintDefaultsFromTrack(TimelineTrack track, float sampleTime) {
        OrthoPathClip ortho = resolveOrthoClipAt(track, sampleTime);
        if (ortho == null) {
            return;
        }
        BlueprintOverlayConfig cfg = ortho.getBlueprintConfig();
        outputType.set(cfg.isEnabled() ? 1 : 0);
        blueprintTheme.set(cfg.getTheme() == BlueprintOverlayConfig.Theme.DARK_BLUEPRINT ? 1 : 0);
        bpBorder.set(cfg.isShowBorder());
        bpTitleBlock.set(cfg.isShowTitleBlock());
        bpScaleBar.set(cfg.isShowScaleBar());
        bpNorthArrow.set(cfg.isShowNorthArrow());
        bpTitle.set(cfg.getCustomTitle());
    }

    /** Resolves active or ExportCameraCoverage-held OrthoPathClip on a track at time (read-only). */
    private static OrthoPathClip resolveOrthoClipAt(TimelineTrack track, float sampleTime) {
        if (track == null || track.isMuted() || !Float.isFinite(sampleTime) || sampleTime < 0f) {
            return null;
        }
        CameraPathClip active = track.findActivePathClip(sampleTime);
        if (active != null) {
            return active instanceof OrthoPathClip ortho ? ortho : null;
        }
        CameraPathClip pred = ExportCameraCoverage.latestClipEndingOnOrBefore(track, sampleTime);
        if (pred != null) {
            return pred instanceof OrthoPathClip ortho ? ortho : null;
        }
        CameraPathClip first = ExportCameraCoverage.earliestEnabledClip(track);
        if (first != null && sampleTime < first.getStartTime()) {
            return first instanceof OrthoPathClip ortho ? ortho : null;
        }
        return null;
    }

    private static String tr(String key) {
        return DirectorI18n.translate(key);
    }

    public static void renderIfNeeded(DirectorUIManager manager) {
        String popup = tr("gui.director.still_export.title") + "##directorStillExport";
        if (requested) {
            ImGui.openPopup(popup);
            requested = false;
        }
        var center = ImGui.getMainViewport().getCenter();
        ImGui.setNextWindowPos(center.x, center.y, imgui.flag.ImGuiCond.Appearing, 0.5f, 0.5f);
        if (!ImGui.beginPopupModal(popup, imgui.flag.ImGuiWindowFlags.AlwaysAutoResize)) return;
        float wrapW = UITheme.scaled(500f);
        float btnH = UITheme.Spacing.BUTTON_HEIGHT;
        ImGui.pushTextWrapPos(ImGui.getCursorPosX() + wrapW);
        try {
            var model = DirectorServices.get().containerTimeline().getTimelineModel();
            var tracks = model == null ? List.<TimelineTrack>of() : model.getAllTracks().stream().filter(t -> t.getType() == TrackType.CAMERA).toList();
            ImGui.text(tr("gui.director.still_export.time") + ": " + String.format(Locale.ROOT, "%.3fs", time));
            ImGui.textDisabled(tr("gui.director.still_export.subtitle"));
            String[] cameras = new String[tracks.size() + 1];
            cameras[0] = tr("gui.director.still_export.camera_player");
            for (int i = 0; i < tracks.size(); i++) {
                cameras[i + 1] = tr("gui.director.still_export.camera_track_prefix") + tracks.get(i).getName();
            }
            if (camera.get() >= cameras.length) camera.set(0);
            if (ImGui.combo(tr("gui.director.still_export.camera"), camera, cameras)) {
                if (camera.get() > 0 && camera.get() - 1 < tracks.size()) {
                    syncBlueprintDefaultsFromTrack(tracks.get(camera.get() - 1), time);
                } else {
                    outputType.set(0);
                }
            }

            TimelineTrack selectedTrack = (camera.get() > 0 && camera.get() - 1 < tracks.size())
                    ? tracks.get(camera.get() - 1)
                    : null;
            OrthoPathClip resolvedOrtho = resolveOrthoClipAt(selectedTrack, time);
            boolean isTrueOrtho = resolvedOrtho != null
                    && resolvedOrtho.getProjectionMode() == CameraProjectionMode.TRUE_ORTHO;

            String[] outputTypes = {
                    tr("gui.director.still_export.type.clean_png"),
                    tr("gui.director.still_export.type.blueprint_png")
            };
            ImGui.combo(tr("gui.director.still_export.output_type"), outputType, outputTypes);

            if (outputType.get() == 1) {
                String[] themes = {
                        tr("gui.director.camera.ortho.bp.theme.light"),
                        tr("gui.director.camera.ortho.bp.theme.dark")
                };
                ImGui.combo(tr("gui.director.camera.ortho.bp.theme"), blueprintTheme, themes);
                ImGui.inputText(tr("gui.director.camera.ortho.bp.custom_title"), bpTitle);
                ImGui.checkbox(tr("gui.director.camera.ortho.bp.border"), bpBorder);
                ImGui.sameLine();
                ImGui.checkbox(tr("gui.director.camera.ortho.bp.title_block"), bpTitleBlock);
                ImGui.sameLine();
                ImGui.beginDisabled(!isTrueOrtho);
                ImGui.checkbox(tr("gui.director.camera.ortho.bp.scale_bar"), bpScaleBar);
                ImGui.endDisabled();
                ImGui.sameLine();
                ImGui.checkbox(tr("gui.director.camera.ortho.bp.north_arrow"), bpNorthArrow);
                if (!isTrueOrtho) {
                    ImGui.textDisabled(tr("gui.director.still_export.scale_bar_ortho_only"));
                }
            }

            float spx = ImGui.getStyle().getItemSpacing().x;
            float presetW = Math.max(UITheme.scaled(60f), (wrapW - spx * 2f) / 3f);
            if (drawPresetButton("1080p (1920×1080)", width.get() == 1920 && height.get() == 1080, presetW, btnH)) {
                width.set(1920);
                height.set(1080);
            }
            ImGui.sameLine();
            if (drawPresetButton("1440p (2560×1440)", width.get() == 2560 && height.get() == 1440, presetW, btnH)) {
                width.set(2560);
                height.set(1440);
            }
            ImGui.sameLine();
            if (drawPresetButton("4K (3840×2160)", width.get() == 3840 && height.get() == 2160, presetW, btnH)) {
                width.set(3840);
                height.set(2160);
            }

            if (drawPresetButton("1:1 (1080×1080)", width.get() == 1080 && height.get() == 1080, presetW, btnH)) {
                width.set(1080);
                height.set(1080);
            }
            ImGui.sameLine();
            if (drawPresetButton("9:16 (1080×1920)", width.get() == 1080 && height.get() == 1920, presetW, btnH)) {
                width.set(1080);
                height.set(1920);
            }
            ImGui.sameLine();
            if (drawPresetButton("4:3 (1600×1200)", width.get() == 1600 && height.get() == 1200, presetW, btnH)) {
                width.set(1600);
                height.set(1200);
            }

            ImGui.inputInt(tr("gui.director.still_export.width"), width);
            ImGui.inputInt(tr("gui.director.still_export.height"), height);
            width.set(Math.max(16, width.get()));
            height.set(Math.max(16, height.get()));
            if (ImGui.checkbox(tr("gui.director.still_export.native_resolution"), nativeResolution)) {
                nativeResolution = !nativeResolution;
            }
            ImGui.textWrapped(nativeResolution
                    ? tr("gui.director.still_export.native_res_on_hint")
                    : tr("gui.director.still_export.native_res_off_hint"));
            ImGui.inputText(tr("gui.director.still_export.file"), path, imgui.flag.ImGuiInputTextFlags.ReadOnly);
            ImGui.sameLine();
            if (ImGui.button(tr("gui.director.still_export.browse"), 0f, btnH)) {
                try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
                    var filters = stack.mallocPointer(1);
                    filters.put(stack.UTF8("*.png")).flip();
                    String result = org.lwjgl.util.tinyfd.TinyFileDialogs.tinyfd_saveFileDialog(
                            tr("gui.director.still_export.title"),
                            path.get().isBlank() ? "frame.png" : path.get(),
                            filters,
                            "PNG image");
                    if (result != null && !result.isBlank()) {
                        String trimmed = result.trim();
                        path.set(trimmed.toLowerCase(Locale.ROOT).endsWith(".png") ? trimmed : trimmed + ".png");
                        overwrite = false;
                        error = "";
                    }
                } catch (Throwable t) {
                    error = tr("gui.director.still_export.file_dialog_error") + ": " + t.getClass().getSimpleName()
                            + (t.getMessage() == null ? "" : " - " + t.getMessage());
                }
            }
            boolean exists = false;
            try {
                exists = !path.get().isBlank() && Files.exists(Path.of(path.get()), LinkOption.NOFOLLOW_LINKS);
            } catch (InvalidPathException invalid) {
                error = tr("gui.director.still_export.invalid_path");
            }
            if (exists && ImGui.checkbox(tr("gui.director.still_export.overwrite"), overwrite)) overwrite = !overwrite;

            boolean blocked = model == null || model != openedModel || model.isPlaying() || model.isScrubbing()
                    || net.minecraft.client.MinecraftClient.getInstance().world == null
                    || VideoExportManager.getInstance().isExporting()
                    || com.director.ui.actor.pose.ActorBonePropertiesPanel.hasNumericDraft()
                    || com.director.ui.actor.pose.ActorBoneGizmoController.getInstance().hasPendingDraft()
                    || com.director.ui.actor.pose.ActorBoneGizmoController.getInstance().isDragging()
                    || com.director.ui.actor.gizmo.ActorGizmoController.getInstance().isDragging();
            if (blocked) {
                InlineNotice.drawReason(tr("gui.director.still_export.blocked_hint"));
            }
            if (error != null && !error.isBlank()) {
                InlineNotice.draw(InlineNotice.Level.ERROR, error);
            }

            UITheme.spacingSmall();
            float actionW = Math.max(UITheme.scaled(90f), (wrapW - spx) * 0.5f);
            ImGui.beginDisabled(blocked || path.get().isBlank() || (exists && !overwrite));
            if (ImGui.button(tr("gui.director.still_export.export_btn"), actionW, btnH)) {
                if (manager == null) {
                    error = tr("gui.director.still_export.manager_unavailable");
                } else {
                    var settings = new VideoExportSettings();
                    settings.format = VideoExportSettings.FORMAT_PNG_STILL;
                    settings.stillTime = time;
                    settings.width = Math.max(16, width.get());
                    settings.height = Math.max(16, height.get());
                    settings.outputPath = path.get();
                    settings.nativeResolution = nativeResolution;
                    settings.enableAudio = false;
                    settings.cameraMode = camera.get() == 0 ? VideoExportSettings.CAMERA_PLAYER : VideoExportSettings.CAMERA_TRACK;
                    settings.cameraTrackIndex = Math.max(0, camera.get() - 1);
                    settings.cameraTrackName = camera.get() == 0 ? null : tracks.get(camera.get() - 1).getName();
                    if (outputType.get() == 1) {
                        settings.skipBlockParticleDiagnostics = true;
                        settings.blueprintOverlayLayout = buildBlueprintLayout(
                                settings.width, settings.height, resolvedOrtho, time);
                    }
                    error = settings.validationError();
                    if (error == null) {
                        manager.startVideoExport(settings);
                        ImGui.closeCurrentPopup();
                    }
                }
            }
            ImGui.endDisabled();
            ImGui.sameLine();
            if (ImGui.button(tr("gui.director.still_export.cancel"), actionW, btnH)) ImGui.closeCurrentPopup();
        } finally {
            ImGui.popTextWrapPos();
            ImGui.endPopup();
        }
    }

    private static BlueprintOverlayLayout.Layout buildBlueprintLayout(
            int widthPx, int heightPx, OrthoPathClip resolvedOrtho, float sampleTime) {
        BlueprintOverlayConfig cfg = new BlueprintOverlayConfig();
        cfg.setEnabled(true);
        cfg.setTheme(blueprintTheme.get() == 1
                ? BlueprintOverlayConfig.Theme.DARK_BLUEPRINT
                : BlueprintOverlayConfig.Theme.LIGHT_DRAFT);
        cfg.setShowBorder(bpBorder.get());
        cfg.setShowTitleBlock(bpTitleBlock.get());
        cfg.setShowScaleBar(bpScaleBar.get());
        cfg.setShowNorthArrow(bpNorthArrow.get());
        cfg.setCustomTitle(bpTitle.get());

        if (resolvedOrtho != null) {
            float clampedTime = Math.clamp(sampleTime, resolvedOrtho.getStartTime(),
                    Math.max(resolvedOrtho.getStartTime(), resolvedOrtho.getEndTime()));
            OrthoPathClip.SampledState state = resolvedOrtho.sampleState(clampedTime);
            cfg.setSubtitle(resolvedOrtho.getBlueprintConfig().getSubtitle());
            return BlueprintOverlayLayout.compute(
                    widthPx, heightPx, heightPx,
                    state.orthoHalfHeight(),
                    state.yaw(),
                    state.pitch(),
                    resolvedOrtho.getProjectionMode(),
                    resolvedOrtho.getViewPreset(),
                    cfg,
                    resolvedOrtho.getName(),
                    tr(resolvedOrtho.getViewPreset().i18nKey())
            );
        }

        // Perspective or player camera: disable strict orthographic scale bar and north arrow automatically
        return BlueprintOverlayLayout.compute(
                widthPx, heightPx, heightPx,
                16.0f,
                0.0f,
                0.0f,
                CameraProjectionMode.PERSPECTIVE,
                OrthoViewPreset.AXONOMETRIC_SW,
                cfg,
                "DIRECTOR",
                tr("gui.director.still_export.perspective_view")
        );
    }

    private static boolean drawPresetButton(String label, boolean active, float width, float height) {
        if (active) {
            float[] accent = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
            ImGui.pushStyleColor(ImGuiCol.Button, accent[0], accent[1], accent[2], accent[3]);
        }
        try {
            return ImGui.button(label, width, height);
        } finally {
            if (active) {
                ImGui.popStyleColor();
            }
        }
    }
}
