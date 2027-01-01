package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.export.video.VideoExportManager;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.FollowPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.model.camera.path.RecordedPathClip;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Shared helpers for all camera property adapters:
 * owning track resolution, lock/playback/export guards, Undo/Redo snapshots, and crosshair focus picking.
 */
final class CameraInspectorSupport {

    private CameraInspectorSupport() {
    }

    static TimelineModel findModel() {
        try {
            var svc = DirectorServices.get().containerTimeline();
            if (svc != null && svc.getTimelineModel() != null) {
                return svc.getTimelineModel();
            }
        } catch (Exception ignored) {
        }
        return TimelineCameraController.getInstance().getTimelineModel();
    }

    static TimelineTrack findOwnerTrack(CameraKeyframe keyframe) {
        if (keyframe == null) return null;
        TimelineTrack active = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (active != null && (active.getAutomationKeyframes().contains(keyframe)
                || active.findCustomPathClipForKeyframe(keyframe) != null)) {
            return active;
        }
        TimelineModel model = findModel();
        if (model == null) return null;
        for (TimelineTrack track : model.getTracks()) {
            if (track == null || track.getType() != TrackType.CAMERA) continue;
            if (track.getAutomationKeyframes().contains(keyframe)
                    || track.findCustomPathClipForKeyframe(keyframe) != null) {
                return track;
            }
        }
        return null;
    }

    static TimelineTrack findOwnerTrack(CameraPathClip clip) {
        if (clip == null) return null;
        TimelineTrack active = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (active != null && active.getCameraPathClips().contains(clip)) {
            return active;
        }
        TimelineModel model = findModel();
        if (model == null) return null;
        for (TimelineTrack track : model.getTracks()) {
            if (track == null || track.getType() != TrackType.CAMERA) continue;
            if (track.getCameraPathClips().contains(clip)) {
                return track;
            }
        }
        return null;
    }

    static boolean isEditingDisabled(TimelineTrack track) {
        return disabledReason(track) != null;
    }

    static String disabledReason(TimelineTrack track) {
        if (track != null && track.isLocked()) {
            return com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.disabled.locked");
        }
        if (VideoExportManager.getInstance().isExporting()) {
            return com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.disabled.exporting");
        }
        TimelineModel model = findModel();
        if (model != null && model.isPlaying()) {
            return com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.disabled.playing");
        }
        if (model != null && model.isScrubbing()) {
            return com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.disabled.scrubbing");
        }
        return null;
    }

    static void renderDisabledReason(TimelineTrack track) {
        String reason = disabledReason(track);
        if (reason != null) {
            InlineNotice.drawReason(reason);
        }
    }

    static void recordStateChange(String description, Runnable undo, Runnable redo) {
        TimelineModel model = findModel();
        if (model == null) return;
        TimelineCommandBridge.execute(new StateChangeCommand(model, description, undo, redo));
    }

    static void refreshCameraAfterEdit() {
        TimelineCameraController.getInstance().onKeyframeChanged();
    }

    record FovEditResult(boolean editing, boolean committed) {}

    /** Per-adapter UI buffer for the unified Basic card (Name / Start Time / Duration). */
    static final class BasicCardState {
        private CameraPathClip lastClip;
        private final imgui.type.ImString nameBuffer = new imgui.type.ImString("", 256);
        private boolean nameInputActive;

        void reset() {
            lastClip = null;
            nameInputActive = false;
        }
    }

    /**
     * Moves any {@link CameraPathClip} horizontally to {@code candidateStart} while preserving duration
     * and rejecting same-track overlaps. Returns {@code true} if the clip was updated.
     */
    static boolean applyStartTimeEdit(CameraPathClip clip, TimelineTrack ownerTrack, float candidateStart) {
        if (clip == null || !Float.isFinite(candidateStart)) {
            return false;
        }
        float clampedStart = Math.max(0f, candidateStart);
        float delta = clampedStart - clip.getStartTime();
        if (Math.abs(delta) <= 1e-4f) {
            return false;
        }
        float candidateEnd = clip.getEndTime() + delta;
        if (ownerTrack != null && clip.isEnabled()
                && ownerTrack.hasCameraPathOverlap(clampedStart, candidateEnd, clip)) {
            return false;
        }
        if (clip instanceof CustomPathClip custom) {
            custom.offsetTime(delta);
        } else if (clip instanceof com.director.timeline.model.camera.path.OrthoPathClip ortho) {
            ortho.offsetKeyframes(delta);
            ortho.setStartTime(clampedStart);
            ortho.setEndTime(candidateEnd);
        } else {
            clip.setStartTime(clampedStart);
            clip.setEndTime(candidateEnd);
        }
        return true;
    }

    /**
     * Updates the duration of any {@link CameraPathClip} (minimum 0.1s) while rejecting same-track
     * overlaps and remapping {@link CustomPathClip} keyframes proportionally.
     */
    static boolean applyDurationEdit(CameraPathClip clip, TimelineTrack ownerTrack, float candidateDuration) {
        if (clip == null || !Float.isFinite(candidateDuration)) {
            return false;
        }
        float oldStart = clip.getStartTime();
        float oldEnd = clip.getEndTime();
        float newEnd = oldStart + Math.max(0.1f, candidateDuration);
        if (Math.abs(newEnd - oldEnd) <= 1e-4f) {
            return false;
        }
        if (ownerTrack != null && clip.isEnabled()
                && ownerTrack.hasCameraPathOverlap(oldStart, newEnd, clip)) {
            return false;
        }
        clip.setEndTime(newEnd);
        if (clip instanceof CustomPathClip custom) {
            custom.remapKeyframes(oldStart, oldEnd, oldStart, newEnd);
        } else if (clip instanceof com.director.timeline.model.camera.path.OrthoPathClip ortho) {
            ortho.remapKeyframes(oldStart, oldEnd, oldStart, newEnd);
        }
        return true;
    }

    /**
     * Unified Basic & Timing card shared by all 6 {@link CameraPathClip} adapters:
     * editable Name, Start Time, Duration (with same-track overlap protection), and read-only End Time.
     */
    static FovEditResult renderPathClipBasicCard(
            CameraPathClip clip, TimelineTrack ownerTrack, String cardId, BasicCardState state) {
        if (clip == null || state == null) {
            return new FovEditResult(false, false);
        }
        if (state.lastClip != clip) {
            state.nameBuffer.set(clip.getName() != null ? clip.getName() : "");
            state.nameInputActive = false;
            state.lastClip = clip;
        } else if (!state.nameInputActive && clip.getName() != null
                && !state.nameBuffer.get().equals(clip.getName())) {
            state.nameBuffer.set(clip.getName());
        }

        boolean editing = false;
        boolean committed = false;
        state.nameInputActive = false;

        if (com.director.ui.properties.Card.begin(cardId,
                com.director.i18n.CameraPropertyAdapterI18n.tr(
                        com.director.i18n.DirectorLang.Properties.AdapterCamera.Custom.BASIC_SECTION), false)) {
            // 1. Name
            com.director.ui.properties.PropertyRow.field(
                    com.director.i18n.CameraPropertyAdapterI18n.tr(
                            com.director.i18n.DirectorLang.Properties.AdapterCamera.Custom.NAME));
            imgui.ImGui.inputText("##basic_name_" + cardId, state.nameBuffer);
            state.nameInputActive = imgui.ImGui.isItemActive();
            if (imgui.ImGui.isItemDeactivatedAfterEdit()) {
                String trimmed = state.nameBuffer.get().trim();
                if (!trimmed.isEmpty() && !trimmed.equals(clip.getName())) {
                    clip.setName(trimmed);
                    committed = true;
                } else {
                    state.nameBuffer.set(clip.getName() != null ? clip.getName() : "");
                }
            }

            // 2. Start Time
            float[] startArr = { clip.getStartTime() };
            com.director.ui.properties.PropertyRow.field(
                    com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.custom.start_time"));
            if (imgui.ImGui.dragFloat("##basic_start_" + cardId, startArr, 0.05f, 0f, 10000f, "%.2fs",
                    imgui.flag.ImGuiSliderFlags.AlwaysClamp)) {
                if (applyStartTimeEdit(clip, ownerTrack, startArr[0])) {
                    editing = true;
                }
            }
            if (imgui.ImGui.isItemDeactivatedAfterEdit()) {
                committed = true;
            }
            if (imgui.ImGui.isItemHovered()) {
                imgui.ImGui.setTooltip(com.director.i18n.CameraPropertyAdapterI18n.tr(
                        "gui.director.camera.custom.start_time_tooltip"));
            }

            // 3. Duration
            float[] durArr = { Math.max(0.1f, clip.getDuration()) };
            com.director.ui.properties.PropertyRow.field(
                    com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.custom.duration"));
            if (imgui.ImGui.dragFloat("##basic_dur_" + cardId, durArr, 0.05f, 0.1f, 10000f, "%.2fs",
                    imgui.flag.ImGuiSliderFlags.AlwaysClamp)) {
                if (applyDurationEdit(clip, ownerTrack, durArr[0])) {
                    editing = true;
                }
            }
            if (imgui.ImGui.isItemDeactivatedAfterEdit()) {
                committed = true;
            }
            if (imgui.ImGui.isItemHovered()) {
                imgui.ImGui.setTooltip(com.director.i18n.CameraPropertyAdapterI18n.tr(
                        "gui.director.camera.custom.duration_tooltip"));
            }

            // 4. End Time (read-only)
            com.director.ui.properties.PropertyRow.value(
                    com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.custom.end_time"),
                    String.format(java.util.Locale.ROOT, "%.2fs", clip.getEndTime()));
        }
        com.director.ui.properties.Card.end();
        return new FovEditResult(editing, committed);
    }

    /**
     * Phase 2.9-B.3 (B.3.2 / B.3.4): Renders a compact, low-saturation track context badge
     * showing owning camera track name, active output vs inactive status, editability, and mute state.
     */
    static void renderTrackContextBadge(TimelineTrack ownerTrack) {
        if (ownerTrack == null || ownerTrack.getType() != TrackType.CAMERA) {
            return;
        }
        boolean isActive = TimelineCameraController.getInstance().getActiveCameraTrack() == ownerTrack;
        boolean locked = ownerTrack.isLocked();
        boolean muted = ownerTrack.isMuted();
        String trackName = ownerTrack.getName() != null ? ownerTrack.getName() : "Camera";
        String activeText = com.director.i18n.CameraPropertyAdapterI18n.tr(
                isActive ? "gui.director.camera.badge.active" : "gui.director.camera.badge.inactive");
        String editText = com.director.i18n.CameraPropertyAdapterI18n.tr(
                locked ? "gui.director.camera.badge.locked" : "gui.director.camera.badge.editable");
        String status = activeText + " · " + editText;
        if (muted) {
            status += " · " + com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.badge.muted");
        }
        int accentColor = isActive && !muted
                ? com.director.ui.theme.UITheme.DarkTheme.TAB_ACTIVE
                : com.director.ui.theme.UITheme.DarkTheme.TEXT_DISABLED;
        com.director.ui.theme.UITheme.label(
                com.director.ui.theme.Icons.CAMERA + " " + trackName + "  |  " + status,
                accentColor);
    }

    /**
     * Unified 2-line header shared by all 6 {@link CameraPathClip} adapters:
     * clip title on line 1, type label and concise subtitle on line 2.
     */
    static void renderPathClipHeader(CameraPathClip clip, String typeLabel, String subtitle) {
        if (clip == null) return;
        String title = (clip.getName() != null && !clip.getName().isBlank()) ? clip.getName() : typeLabel;
        com.director.ui.theme.UITheme.title(com.director.ui.theme.Icons.CAMERA + " " + title);
        String line2 = (subtitle != null && !subtitle.isBlank()) ? (typeLabel + " · " + subtitle) : typeLabel;
        imgui.ImGui.textDisabled(line2);
    }

    /**
     * Renders a unified 2-column quick action bar for any {@link CameraPathClip}:
     * "Preview Clip" (jumps into the clip and previews its shot without changing active output track)
     * and "Free Look" (seamlessly hands camera control back to the player at the current viewpoint).
     */
    static void renderPathClipPreviewBar(CameraPathClip clip, TimelineTrack ownerTrack, String idSuffix) {
        if (clip == null) return;
        renderTrackContextBadge(ownerTrack);
        com.director.ui.theme.UITheme.spacingSmall();
        float spx = imgui.ImGui.getStyle().getItemSpacing().x;
        float halfW = Math.max(com.director.ui.theme.UITheme.scaled(60f),
                (imgui.ImGui.getContentRegionAvailX() - spx) * 0.5f);
        float btnH = com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT;

        TimelineModel model = findModel();
        boolean previewBlocked = VideoExportManager.getInstance().isExporting()
                || (model != null && (model.isPlaying() || model.isScrubbing()))
                || (ownerTrack != null && ownerTrack.isMuted());
        imgui.ImGui.beginDisabled(previewBlocked);
        try {
            if (imgui.ImGui.button(com.director.ui.theme.Icons.PREVIEW + " "
                    + com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.preview_clip")
                    + "##previewClip_" + idSuffix, halfW, btnH)) {
                TimelineCameraController controller = TimelineCameraController.getInstance();
                float previewTime = clip.getStartTime();
                if (model != null) {
                    float cur = model.getCurrentTime();
                    if (cur >= clip.getStartTime() && cur < clip.getEndTime()) {
                        previewTime = cur;
                    } else {
                        model.setCurrentTime(previewTime);
                    }
                }
                // Phase 2.9-B.3 (B.3.4): Temporary preview of an inactive track must NOT switch active output track.
                controller.previewTrackAt(ownerTrack, previewTime);
            }
        } finally {
            imgui.ImGui.endDisabled();
        }
        if (imgui.ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
            imgui.ImGui.setTooltip(com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.preview_clip_tooltip"));
        }

        imgui.ImGui.sameLine();
        boolean isTimelineControlled = !com.director.timeline.playback.camera.CameraRuntime.getInstance().isPlayerOwner();
        imgui.ImGui.beginDisabled(!isTimelineControlled);
        try {
            if (imgui.ImGui.button(com.director.ui.theme.Icons.UNLOCK + " "
                    + com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.release_to_free")
                    + "##releaseClip_" + idSuffix, halfW, btnH)) {
                com.director.client.camera.CameraRenderOverride.releaseToPlayerOnUserInput();
            }
        } finally {
            imgui.ImGui.endDisabled();
        }
        if (imgui.ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
            imgui.ImGui.setTooltip(com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.release_to_free_tooltip"));
        }
        com.director.ui.theme.UITheme.spacingSmall();
    }

    /**
     * Renders an equal-width 5-column focal length preset row ({@code 35° 50° 70° 90° 110°})
     * using standard {@code UITheme.Spacing.BUTTON_HEIGHT}. Returns the chosen FOV or {@code Float.NaN}.
     */
    static float renderFovPresetRow(String idPrefix) {
        float[] presets = {35f, 50f, 70f, 90f, 110f};
        float spx = imgui.ImGui.getStyle().getItemSpacing().x;
        float btnW = Math.max(com.director.ui.theme.UITheme.scaled(32f),
                (imgui.ImGui.getContentRegionAvailX() - spx * (presets.length - 1)) / presets.length);
        float btnH = com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT;
        float picked = Float.NaN;
        for (int i = 0; i < presets.length; i++) {
            if (i > 0) imgui.ImGui.sameLine();
            if (imgui.ImGui.button(String.format(java.util.Locale.ROOT, "%.0f°##%s_%d",
                    presets[i], idPrefix, i), btnW, btnH)) {
                picked = presets[i];
            }
        }
        return picked;
    }

    /**
     * Renders a unified FOV override card for any {@link CameraPathClip}
     * (Orbit / Dolly / Crane / Follow / Recorded / Custom).
     * Dragging updates {@link CameraPathClip#setFovOverride(Float)} immediately so the
     * 3D camera frustum wireframe and static camera preview respond in real time.
     * Right-clicking the FOV drag field resets it to 70.0°.
     */
    static FovEditResult renderPathClipFovCard(CameraPathClip clip, String cardId) {
        boolean editing = false;
        boolean committed = false;
        if (clip == null) {
            return new FovEditResult(false, false);
        }
        if (com.director.ui.properties.Card.begin(cardId,
                com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.projection_section"), true)) {
            // 1. 投影类型切换（透视 / 正交），互不破坏各自参数
            var projIdx = new imgui.type.ImInt(clip.isOrthographicProjection() ? 1 : 0);
            String[] projLabels = {
                    com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.projection.perspective"),
                    com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.projection.orthographic")
            };
            com.director.ui.properties.PropertyRow.field(
                    com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.projection.type"));
            if (imgui.ImGui.combo("##clip_proj_" + cardId, projIdx, projLabels)) {
                var nextMode = projIdx.get() == 1
                        ? com.director.timeline.model.camera.CameraProjectionMode.TRUE_ORTHO
                        : com.director.timeline.model.camera.CameraProjectionMode.PERSPECTIVE;
                if (nextMode != clip.getProjectionMode()) {
                    clip.setProjectionMode(nextMode);
                    editing = true;
                    committed = true;
                }
            }

            if (clip.isOrthographicProjection()) {
                // 2A. 正交模式：显示垂直视野高度 H (blocks) + 当前画幅世界范围 + 视角预设 + 适配对象
                float[] vertH = { clip.getOrthoVerticalHeight() };
                float speed = Math.max(0.5f, vertH[0] * 0.02f);
                com.director.ui.properties.PropertyRow.field(
                        com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.ortho.vertical_height"));
                if (imgui.ImGui.dragFloat("##clip_ortho_h_" + cardId, vertH, speed,
                        com.director.client.camera.CameraProjectionMath.MIN_ORTHO_HALF_HEIGHT * 2.0f,
                        com.director.client.camera.CameraProjectionMath.MAX_ORTHO_HALF_HEIGHT * 2.0f,
                        "%.2f blocks", imgui.flag.ImGuiSliderFlags.AlwaysClamp)) {
                    clip.setOrthoVerticalHeight(vertH[0]);
                    editing = true;
                }
                if (imgui.ImGui.isItemDeactivatedAfterEdit()) {
                    committed = true;
                }
                if (com.director.ui.properties.NumericFieldReset.apply(
                        vertH, com.director.client.camera.CameraProjectionMath.DEFAULT_ORTHO_VERTICAL_HEIGHT)) {
                    clip.setOrthoVerticalHeight(vertH[0]);
                    editing = true;
                    committed = true;
                }
                com.director.ui.properties.NumericFieldReset.tip("32.0 blocks");

                TimelineTrack ownerTrack = findOwnerTrack(clip);
                float aspect = (ownerTrack != null && ownerTrack.getCameraViewportProfile() != null)
                        ? ownerTrack.getCameraViewportProfile().getAspectRatio()
                        : (16.0f / 9.0f);
                float worldH = clip.getOrthoVerticalHeight();
                float worldW = worldH * com.director.client.camera.CameraProjectionMath.sanitizeAspect(aspect);
                imgui.ImGui.textDisabled(String.format("%s: %.2f x %.2f blocks",
                        com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.ortho.world_extent"),
                        worldW, worldH));

                // 紧凑视角预设（仅修改朝向，不改位置/尺寸/路径；动态朝向模式下明确提示）
                com.director.ui.theme.UITheme.spacingSmall();
                String orientDisabledReason = orthoOrientationPresetDisabledReason(clip);
                if (orientDisabledReason != null) {
                    imgui.ImGui.textDisabled(orientDisabledReason);
                } else {
                    float avail = imgui.ImGui.getContentRegionAvailX();
                    float sp = imgui.ImGui.getStyle().getItemSpacingX();
                    float w3 = Math.max(44f, (avail - sp * 2f) / 3.0f);
                    float w4 = Math.max(34f, (avail - sp * 3f) / 4.0f);
                    com.director.timeline.model.camera.path.OrthoViewPreset picked = null;
                    if (imgui.ImGui.button(com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.ortho.preset.axonometric_sw") + "##p_iso_" + cardId, w3, 0))
                        picked = com.director.timeline.model.camera.path.OrthoViewPreset.AXONOMETRIC_SW;
                    imgui.ImGui.sameLine();
                    if (imgui.ImGui.button(com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.ortho.preset.top_45") + "##p_t45_" + cardId, w3, 0))
                        picked = com.director.timeline.model.camera.path.OrthoViewPreset.TOP_45;
                    imgui.ImGui.sameLine();
                    if (imgui.ImGui.button(com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.ortho.preset.plan") + "##p_top_" + cardId, w3, 0))
                        picked = com.director.timeline.model.camera.path.OrthoViewPreset.PLAN_TOP;

                    if (imgui.ImGui.button(com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.ortho.preset.front") + "##p_f_" + cardId, w4, 0))
                        picked = com.director.timeline.model.camera.path.OrthoViewPreset.ELEVATION_SOUTH;
                    imgui.ImGui.sameLine();
                    if (imgui.ImGui.button(com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.ortho.preset.back") + "##p_b_" + cardId, w4, 0))
                        picked = com.director.timeline.model.camera.path.OrthoViewPreset.ELEVATION_NORTH;
                    imgui.ImGui.sameLine();
                    if (imgui.ImGui.button(com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.ortho.preset.left") + "##p_l_" + cardId, w4, 0))
                        picked = com.director.timeline.model.camera.path.OrthoViewPreset.ELEVATION_WEST;
                    imgui.ImGui.sameLine();
                    if (imgui.ImGui.button(com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.ortho.preset.right") + "##p_r_" + cardId, w4, 0))
                        picked = com.director.timeline.model.camera.path.OrthoViewPreset.ELEVATION_EAST;

                    if (picked != null && applyOrientationPresetToClip(clip, picked)) {
                        editing = true;
                        committed = true;
                    }
                }

                // 隐藏云层开关（正俯视平面图避免云层遮挡）
                var hideCloudsCheck = new imgui.type.ImBoolean(clip.isHideClouds());
                if (imgui.ImGui.checkbox(
                        com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.ortho.hide_clouds") + "##hc_" + cardId,
                        hideCloudsCheck)) {
                    clip.setHideClouds(hideCloudsCheck.get());
                    editing = true;
                    committed = true;
                }

                // 自动构图：适配当前选中对象（容器 / 体素图形 / 演员 / 演员组 / 选区）
                com.director.ui.theme.UITheme.spacingSmall();
                var targetBoxOpt = resolveAutoFramingTargetBounds();
                imgui.ImGui.beginDisabled(targetBoxOpt.isEmpty());
                try {
                    if (imgui.ImGui.button(
                            com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.ortho.fit_object") + "##fit_" + cardId,
                            -1f, 0) && targetBoxOpt.isPresent()) {
                        var sample = TimelineCameraController.getInstance().getCurrentSample();
                        float yaw = sample != null ? sample.yaw() : 45.0f;
                        float pitch = sample != null ? sample.pitch() : 35.26439f;
                        float roll = sample != null ? sample.roll() : 0.0f;
                        var fitOpt = com.director.client.camera.OrthoAutoFraming.computeFit(
                                targetBoxOpt.get(), yaw, pitch, roll, aspect,
                                com.director.client.camera.OrthoAutoFraming.DEFAULT_MARGIN_RATIO);
                        if (fitOpt.isPresent()) {
                            var fit = fitOpt.get();
                            clip.setOrthoVerticalHeight(fit.orthoVerticalHeight());
                            if (clip instanceof OrbitPathClip orbit) {
                                orbit.setCenter(fit.targetCenter());
                                orbit.setLookAt(fit.targetCenter());
                            }
                            editing = true;
                            committed = true;
                        }
                    }
                } finally {
                    imgui.ImGui.endDisabled();
                }
            } else {
                // 2B. 透视模式：仅显示原有 FOV 控制
                boolean customEnabled = clip.hasFovOverride();
                var enabledBox = new imgui.type.ImBoolean(customEnabled);
                com.director.ui.properties.PropertyRow.label(
                        com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.fov_override"));
                if (imgui.ImGui.checkbox("##clip_fov_en_" + cardId, enabledBox)) {
                    if (enabledBox.get()) {
                        float initial = 70.0f;
                        var cur = TimelineCameraController.getInstance().getCurrentSample();
                        if (cur != null && cur != com.director.timeline.playback.camera.CameraSample.EMPTY
                                && Float.isFinite(cur.fov())) {
                            initial = Math.clamp(cur.fov(), 5.0f, 170.0f);
                        }
                        clip.setFovOverride(initial);
                    } else {
                        clip.setFovOverride(null);
                    }
                    editing = true;
                    committed = true;
                }

                if (clip.hasFovOverride()) {
                    float[] fovVal = {clip.getFovOverride()};
                    com.director.ui.properties.PropertyRow.field("FOV");
                    if (imgui.ImGui.dragFloat("##clip_fov_val_" + cardId, fovVal, 0.25f, 5.0f, 170.0f,
                            "%.1f°", imgui.flag.ImGuiSliderFlags.AlwaysClamp)) {
                        clip.setFovOverride(fovVal[0]);
                        editing = true;
                    }
                    if (imgui.ImGui.isItemDeactivatedAfterEdit()) {
                        committed = true;
                    }
                    if (com.director.ui.properties.NumericFieldReset.apply(fovVal, 70.0f)) {
                        clip.setFovOverride(fovVal[0]);
                        editing = true;
                        committed = true;
                    }
                    com.director.ui.properties.NumericFieldReset.tip("70.0°");

                    com.director.ui.theme.UITheme.spacingSmall();
                    float pickedPreset = renderFovPresetRow("clip_fov_p_" + cardId);
                    if (Float.isFinite(pickedPreset)) {
                        clip.setFovOverride(pickedPreset);
                        editing = true;
                        committed = true;
                    }
                } else {
                    imgui.ImGui.textDisabled(
                            com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.fov_inherit_hint"));
                }
            }
        }
        com.director.ui.properties.Card.end();
        if (editing && !committed) {
            TimelineCameraController.getInstance().onKeyframePreviewMoved();
        }
        return new FovEditResult(editing, committed);
    }

    /** 检查当前片段是否允许应用仅朝向视角预设（动态朝向模式明确给出禁用提示）。 */
    static String orthoOrientationPresetDisabledReason(CameraPathClip clip) {
        if (clip == null) return "";
        if (clip.hasLookAtTarget()) {
            return com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.ortho.preset_disabled_dynamic");
        }
        if (clip instanceof CustomPathClip custom) {
            if (custom.getOrientationMode() != CustomPathClip.OrientationMode.KEYFRAMED) {
                return com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.ortho.preset_disabled_dynamic");
            }
            if (custom.getKeyframes().isEmpty()) {
                return com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.ortho.preset_disabled_no_kf");
            }
            return null;
        }
        if (clip instanceof DollyPathClip || clip instanceof CranePathClip) {
            return null;
        }
        return com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.ortho.preset_disabled_dynamic");
    }

    /** 仅修改朝向数据（不改位置、正交尺寸、运动路径或片段时长）。 */
    static boolean applyOrientationPresetToClip(CameraPathClip clip,
                                                com.director.timeline.model.camera.path.OrthoViewPreset preset) {
        if (clip == null || preset == null || orthoOrientationPresetDisabledReason(clip) != null) {
            return false;
        }
        if (clip instanceof DollyPathClip dolly) {
            dolly.setEntryYaw(preset.defaultYaw());
            dolly.setEntryPitch(preset.defaultPitch());
            return true;
        }
        if (clip instanceof CranePathClip crane) {
            crane.setEntryYaw(preset.defaultYaw());
            crane.setEntryPitch(preset.defaultPitch());
            return true;
        }
        if (clip instanceof CustomPathClip custom && !custom.getKeyframes().isEmpty()) {
            TimelineModel model = findModel();
            float t = model != null ? model.getCurrentTime() : custom.getStartTime();
            CameraKeyframe nearest = null;
            float bestDiff = Float.MAX_VALUE;
            for (CameraKeyframe kf : custom.getKeyframes()) {
                if (kf == null) continue;
                float d = Math.abs(kf.getTime() - t);
                if (d < bestDiff) {
                    bestDiff = d;
                    nearest = kf;
                }
            }
            if (nearest != null) {
                var rot = nearest.getRotation();
                float roll = rot != null ? rot.z : 0.0f;
                nearest.setRotation(new org.joml.Vector3f(preset.defaultPitch(), preset.defaultYaw(), roll));
                custom.onKeyframeChanged();
                return true;
            }
        }
        return false;
    }

    /** 复用已有对象包围盒（容器 / 体素图形 / 选区），禁止全场景方块扫描。 */
    static java.util.Optional<net.minecraft.util.math.Box> resolveAutoFramingTargetBounds() {
        java.util.List<net.minecraft.util.math.Box> boxes = new java.util.ArrayList<>();
        try {
            var container = DirectorServices.get().containers().getSelectedContainer();
            if (container != null && container.getTotalBlockCount() > 0) {
                var blocks = container.getBlocksView();
                int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
                int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
                for (var p : blocks) {
                    if (p == null) continue;
                    if (p.getX() < minX) minX = p.getX();
                    if (p.getY() < minY) minY = p.getY();
                    if (p.getZ() < minZ) minZ = p.getZ();
                    if (p.getX() > maxX) maxX = p.getX();
                    if (p.getY() > maxY) maxY = p.getY();
                    if (p.getZ() > maxZ) maxZ = p.getZ();
                }
                if (minX <= maxX) {
                    boxes.add(new net.minecraft.util.math.Box(minX, minY, minZ, maxX + 1.0, maxY + 1.0, maxZ + 1.0));
                }
            }
        } catch (Exception ignored) {
        }
        try {
            var sel = DirectorServices.get().selection().getSelectionSet().asUnmodifiableSet();
            if (sel != null && !sel.isEmpty()) {
                int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
                int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
                for (var p : sel) {
                    if (p == null) continue;
                    if (p.getX() < minX) minX = p.getX();
                    if (p.getY() < minY) minY = p.getY();
                    if (p.getZ() < minZ) minZ = p.getZ();
                    if (p.getX() > maxX) maxX = p.getX();
                    if (p.getY() > maxY) maxY = p.getY();
                    if (p.getZ() > maxZ) maxZ = p.getZ();
                }
                if (minX <= maxX) {
                    boxes.add(new net.minecraft.util.math.Box(minX, minY, minZ, maxX + 1.0, maxY + 1.0, maxZ + 1.0));
                }
            }
        } catch (Exception ignored) {
        }
        return com.director.client.camera.OrthoAutoFraming.mergeBounds(boxes);
    }

    /**
     * Computes focus distance from the active game camera's center crosshair ray
     * (covering both blocks and visible entities/actors up to {@code maxDistance}).
     * Returns Float.NaN if the center ray hits nothing (e.g. open sky).
     */
    static float pickFocusDistanceFromCrosshair(float minDistance, float maxDistance) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.gameRenderer == null
                || client.gameRenderer.getCamera() == null) {
            return Float.NaN;
        }
        var camera = client.gameRenderer.getCamera();
        Vec3d camPos = camera.getPos();
        Vec3d camDir = Vec3d.fromPolar(camera.getPitch(), camera.getYaw()).normalize();
        double maxReach = Math.min(Math.max(16.0, maxDistance), 512.0);
        Vec3d rayEnd = camPos.add(camDir.multiply(maxReach));

        double bestDist = Double.POSITIVE_INFINITY;

        // 1. Block raycast along active camera center ray (works for both player and timeline cameras)
        var shapeEntity = client.getCameraEntity() != null ? client.getCameraEntity() : client.player;
        if (shapeEntity != null) {
            var blockHit = client.world.raycast(new net.minecraft.world.RaycastContext(
                    camPos, rayEnd,
                    net.minecraft.world.RaycastContext.ShapeType.VISUAL,
                    net.minecraft.world.RaycastContext.FluidHandling.NONE,
                    shapeEntity));
            if (blockHit != null && blockHit.getType() != HitResult.Type.MISS && blockHit.getPos() != null) {
                double d = camPos.distanceTo(blockHit.getPos());
                if (Double.isFinite(d) && d < bestDist) {
                    bestDist = d;
                }
            }
        }

        // 2. Entity / Actor preview raycast along the same center ray (capped to block hit distance)
        double entityReach = Double.isFinite(bestDist) ? bestDist : maxReach;
        Vec3d entityEnd = camPos.add(camDir.multiply(entityReach));
        var searchBox = new net.minecraft.util.math.Box(camPos, entityEnd).expand(1.0);
        var entityHit = net.minecraft.entity.projectile.ProjectileUtil.raycast(
                shapeEntity,
                camPos,
                entityEnd,
                searchBox,
                e -> e != null && e != shapeEntity && !e.isSpectator() && !e.isInvisible(),
                entityReach * entityReach);
        if (entityHit != null && entityHit.getPos() != null) {
            double d = camPos.distanceTo(entityHit.getPos());
            if (Double.isFinite(d) && d < bestDist) {
                bestDist = d;
            }
        }

        if (!Double.isFinite(bestDist)) {
            return Float.NaN;
        }
        return Math.clamp((float) bestDist, minDistance, maxDistance);
    }

    /**
     * Captures and restores mutable fields of any {@link CameraPathClip} for Undo/Redo.
     */
    /**
     * Phase 2.9-C.4: 程序化摄像机共享的运动缓动与水平地平线控制（不重复建设）。
     */
    static boolean renderProceduralMotionOptions(CameraPathClip clip, String idPrefix) {
        if (clip == null) return false;
        boolean modified = false;
        CameraKeyframe.TimeEasing curEasing = clip.getMotionEasing();
        String[] easingLabels = {
                com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.time_easing.linear"),
                com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.time_easing.ease_in"),
                com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.time_easing.ease_out"),
                com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.keyframe.time_easing.ease_in_out")
        };
        com.director.ui.properties.PropertyRow.field(
                com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.procedural.motion_easing"));
        if (imgui.ImGui.beginCombo("##" + idPrefix + "_motion_easing", easingLabels[curEasing.ordinal()])) {
            try {
                for (var e : CameraKeyframe.TimeEasing.values()) {
                    if (imgui.ImGui.selectable(easingLabels[e.ordinal()], curEasing == e) && curEasing != e) {
                        clip.setMotionEasing(e);
                        modified = true;
                    }
                }
            } finally {
                imgui.ImGui.endCombo();
            }
        }
        var levelBuf = new imgui.type.ImBoolean(clip.isKeepLevelHorizon());
        com.director.ui.properties.PropertyRow.label(
                com.director.i18n.CameraPropertyAdapterI18n.tr("gui.director.camera.custom.horizon.level"));
        if (imgui.ImGui.checkbox("##" + idPrefix + "_level_horizon", levelBuf)) {
            clip.setKeepLevelHorizon(levelBuf.get());
            modified = true;
        }
        return modified;
    }

    /** Public snapshot restore lambda for menu-driven property paste commands. */
    public static Runnable capturePathClipSnapshot(CameraPathClip clip) {
        var snap = PathClipSnapshot.capture(clip);
        return () -> snap.restoreTo(clip);
    }

    static final class PathClipSnapshot {
        private final String name;
        private final boolean enabled;
        private final float startTime;
        private final float endTime;
        private final UUID lookAtActorId;
        private final UUID lookAtGroupId;
        private final boolean followActorMovement;
        private final Float fovOverride;
        private final com.director.timeline.model.camera.CameraProjectionMode projectionMode;
        private final float orthoHalfHeight;
        private final boolean hideClouds;
        private final CameraKeyframe.TimeEasing motionEasing;
        private final boolean keepLevelHorizon;

        // Custom
        private Map<UUID, Float> customKeyframeTimes;
        private Map<UUID, float[]> customKeyframeRotations;
        private CustomPathClip.SpeedMode customSpeedMode;
        private CustomPathClip.OrientationMode customOrientationMode;
        private CustomPathClip.HorizonMode customHorizonMode;
        private float customPathLookAhead;
        private Vec3d customLookAtPosition;
        private float customLookAtTargetHeightOffset;

        // Orbit
        private Vec3d orbitCenter;
        private Vec3d orbitLookAt;
        private float orbitRadius;
        private OrbitPathClip.RadiusMode orbitRadiusMode;
        private OrbitPathClip.HeightMode orbitHeightMode;
        private float orbitHeight;
        private Float orbitCachedHeight;
        private OrbitPathClip.StartAngleMode orbitStartAngleMode;
        private float orbitStartAngle;
        private float orbitEndAngle;
        private boolean orbitClockwise;
        private OrbitPathClip.Drive orbitDrive;
        private boolean orbitCenterOnActor;
        private Float orbitEndRadius;
        private float orbitHeightDelta;
        private float orbitTurns;
        private float orbitDegreesPerSecond;

        // Dolly
        private float dollyDistance;
        private DollyPathClip.DirectionMode dollyDirectionMode;
        private Vec3d dollyFixedDirection;
        private boolean dollyAlignStart;
        private Vec3d dollyStartPosition;
        private Vec3d dollyDirection;
        private Float dollyEntryYaw;
        private Float dollyEntryPitch;

        // Crane
        private float craneHeightDelta;
        private boolean craneAlignStart;
        private Vec3d craneStartPosition;
        private Float craneEntryYaw;
        private Float craneEntryPitch;

        // Follow
        private FollowPathClip.Anchor followAnchor;
        private FollowPathClip.Anchor followAim;
        private String followPositionBone;
        private String followAimBone;
        private UUID followAimActorId;
        private float followSmoothing;
        private FollowPathClip.Easing followEasing;
        private boolean followLocal;
        private Vec3d followOffset;
        private Vec3d followFallback;
        private UUID followEntityId;
        private NavigableMap<Float, Vec3d> followKeys;

        // Recorded
        private float recordedIn;
        private float recordedOut;
        private float recordedSmoothing;
        private boolean recordedReverse;
        private boolean recordedDynamicFov;

        private PathClipSnapshot(CameraPathClip clip) {
            this.name = clip.getName();
            this.enabled = clip.isEnabled();
            this.startTime = clip.getStartTime();
            this.endTime = clip.getEndTime();
            this.lookAtActorId = clip.getLookAtActorId();
            this.lookAtGroupId = clip.getLookAtGroupId();
            this.followActorMovement = clip.isFollowActorMovement();
            this.fovOverride = clip.getFovOverride();
            this.projectionMode = clip.getProjectionMode();
            this.orthoHalfHeight = clip.getOrthoHalfHeight();
            this.hideClouds = clip.isHideClouds();
            this.motionEasing = clip.getMotionEasing();
            this.keepLevelHorizon = clip.isKeepLevelHorizon();

            if (clip instanceof CustomPathClip custom) {
                this.customSpeedMode = custom.getSpeedMode();
                this.customOrientationMode = custom.getOrientationMode();
                this.customHorizonMode = custom.getHorizonMode();
                this.customPathLookAhead = custom.getPathLookAheadSeconds();
                this.customLookAtPosition = custom.getLookAtPosition();
                this.customLookAtTargetHeightOffset = custom.getLookAtTargetHeightOffset();
                this.customKeyframeTimes = new HashMap<>();
                this.customKeyframeRotations = new HashMap<>();
                for (CameraKeyframe kf : custom.getKeyframes()) {
                    if (kf != null && kf.getId() != null) {
                        this.customKeyframeTimes.put(kf.getId(), kf.getTime());
                        var rot = kf.getRotation();
                        this.customKeyframeRotations.put(kf.getId(),
                                rot != null ? new float[] { rot.x, rot.y, rot.z } : new float[] { 0f, 0f, 0f });
                    }
                }
            } else if (clip instanceof OrbitPathClip o) {
                this.orbitCenter = o.getCenter();
                this.orbitLookAt = o.getLookAt();
                this.orbitRadius = o.getRadius();
                this.orbitRadiusMode = o.getRadiusMode();
                this.orbitHeightMode = o.getHeightMode();
                this.orbitHeight = o.getHeight();
                this.orbitCachedHeight = o.getCachedHeight();
                this.orbitStartAngleMode = o.getStartAngleMode();
                this.orbitStartAngle = o.getStartAngle();
                this.orbitEndAngle = o.getEndAngle();
                this.orbitClockwise = o.isClockwise();
                this.orbitDrive = o.drive;
                this.orbitCenterOnActor = o.centerOnActor;
                this.orbitEndRadius = o.endRadius;
                this.orbitHeightDelta = o.heightDelta;
                this.orbitTurns = o.turns;
                this.orbitDegreesPerSecond = o.degreesPerSecond;
            } else if (clip instanceof DollyPathClip d) {
                this.dollyDistance = d.getDistance();
                this.dollyDirectionMode = d.getDirectionMode();
                this.dollyFixedDirection = d.getFixedDirection();
                this.dollyAlignStart = d.isAlignStartToCurrentPosition();
                this.dollyStartPosition = d.getStartPosition();
                this.dollyDirection = d.getDollyDirection();
                this.dollyEntryYaw = d.getEntryYaw();
                this.dollyEntryPitch = d.getEntryPitch();
            } else if (clip instanceof CranePathClip c) {
                this.craneHeightDelta = c.getHeightDelta();
                this.craneAlignStart = c.isAlignStartToCurrentPosition();
                this.craneStartPosition = c.getStartPosition();
                this.craneEntryYaw = c.getEntryYaw();
                this.craneEntryPitch = c.getEntryPitch();
            } else if (clip instanceof FollowPathClip f) {
                this.followAnchor = f.anchor;
                this.followAim = f.aim;
                this.followPositionBone = f.positionBone;
                this.followAimBone = f.aimBone;
                this.followAimActorId = f.aimActorId();
                this.followSmoothing = f.smoothing();
                this.followEasing = f.easing;
                this.followLocal = f.local;
                this.followOffset = f.offset;
                this.followFallback = f.fallback;
                this.followEntityId = f.entityId();
                this.followKeys = new TreeMap<>(f.keys());
            } else if (clip instanceof RecordedPathClip r) {
                this.recordedIn = r.inPoint();
                this.recordedOut = r.outPoint();
                this.recordedSmoothing = r.smoothing();
                this.recordedReverse = r.reverse;
                this.recordedDynamicFov = r.dynamicFov;
            }
        }

        static PathClipSnapshot capture(CameraPathClip clip) {
            return new PathClipSnapshot(clip);
        }

        void restoreTo(CameraPathClip clip) {
            clip.setName(name);
            clip.setEnabled(enabled);
            clip.setStartTime(startTime);
            clip.setEndTime(endTime);
            clip.setLookAtActorId(lookAtActorId);
            if (lookAtGroupId != null) clip.setLookAtGroupId(lookAtGroupId);
            else if (lookAtActorId == null) clip.setLookAtGroupId(null);
            clip.setFollowActorMovement(followActorMovement);
            clip.setFovOverride(fovOverride);
            clip.setProjectionMode(projectionMode);
            clip.setOrthoHalfHeight(orthoHalfHeight);
            clip.setHideClouds(hideClouds);
            clip.setMotionEasing(motionEasing);
            clip.setKeepLevelHorizon(keepLevelHorizon);

            if (clip instanceof CustomPathClip custom) {
                if (customSpeedMode != null) {
                    custom.setSpeedMode(customSpeedMode);
                }
                if (customOrientationMode != null) {
                    custom.setOrientationMode(customOrientationMode);
                }
                if (customHorizonMode != null) {
                    custom.setHorizonMode(customHorizonMode);
                }
                custom.setPathLookAheadSeconds(customPathLookAhead);
                custom.setLookAtPosition(customLookAtPosition);
                custom.setLookAtTargetHeightOffset(customLookAtTargetHeightOffset);
                if (customKeyframeTimes != null) {
                    for (CameraKeyframe kf : custom.getKeyframes()) {
                        if (kf != null && kf.getId() != null && customKeyframeTimes.containsKey(kf.getId())) {
                            kf.setTime(customKeyframeTimes.get(kf.getId()));
                        }
                        if (kf != null && kf.getId() != null && customKeyframeRotations != null
                                && customKeyframeRotations.containsKey(kf.getId())) {
                            float[] rot = customKeyframeRotations.get(kf.getId());
                            kf.setRotation(new org.joml.Vector3f(rot[0], rot[1], rot[2]));
                        }
                    }
                }
                custom.onKeyframeChanged();
            } else if (clip instanceof OrbitPathClip o) {
                o.setCenter(orbitCenter);
                o.setLookAt(orbitLookAt);
                o.setRadiusMode(orbitRadiusMode);
                o.setRadius(orbitRadius);
                o.setHeightMode(orbitHeightMode);
                o.setHeight(orbitHeight);
                o.setCachedHeight(orbitCachedHeight);
                o.setStartAngleMode(orbitStartAngleMode);
                o.setStartAngle(orbitStartAngle);
                o.setEndAngle(orbitEndAngle);
                o.setClockwise(orbitClockwise);
                o.drive = orbitDrive;
                o.centerOnActor = orbitCenterOnActor;
                o.endRadius = orbitEndRadius;
                o.heightDelta = orbitHeightDelta;
                o.turns = orbitTurns;
                o.degreesPerSecond = orbitDegreesPerSecond;
            } else if (clip instanceof DollyPathClip d) {
                d.setDistance(dollyDistance);
                d.setDirectionMode(dollyDirectionMode);
                d.setFixedDirection(dollyFixedDirection);
                d.setStartPosition(dollyStartPosition);
                d.setDollyDirection(dollyDirection);
                d.setEntryYaw(dollyEntryYaw);
                d.setEntryPitch(dollyEntryPitch);
                d.setAlignStartToCurrentPosition(dollyAlignStart);
            } else if (clip instanceof CranePathClip c) {
                c.setHeightDelta(craneHeightDelta);
                c.setStartPosition(craneStartPosition);
                c.setEntryYaw(craneEntryYaw);
                c.setEntryPitch(craneEntryPitch);
                c.setAlignStartToCurrentPosition(craneAlignStart);
            } else if (clip instanceof FollowPathClip f) {
                f.anchor = followAnchor;
                f.aim = followAim;
                f.positionBone = followPositionBone;
                f.aimBone = followAimBone;
                f.setAimActorId(followAimActorId);
                f.setSmoothing(followSmoothing);
                f.easing = followEasing;
                f.local = followLocal;
                f.offset = followOffset;
                f.fallback = followFallback;
                f.bindEntity(followEntityId);
                for (Float key : java.util.List.copyOf(f.keys().keySet())) {
                    f.remove(key);
                }
                if (followKeys != null) {
                    followKeys.forEach(f::put);
                }
            } else if (clip instanceof RecordedPathClip r) {
                r.trim(recordedIn, recordedOut);
                r.smooth(recordedSmoothing);
                r.reverse = recordedReverse;
                r.dynamicFov = recordedDynamicFov;
            }
            refreshCameraAfterEdit();
        }
    }
}
