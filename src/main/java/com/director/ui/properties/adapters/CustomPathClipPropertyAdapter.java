package com.director.ui.properties.adapters;

import com.director.i18n.CameraPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiSliderFlags;
import imgui.type.ImBoolean;
import imgui.type.ImString;

/**
 * CustomPathClipPropertyAdapter - 自定义路径片段属性适配器。
 */
public class CustomPathClipPropertyAdapter implements IPropertyAdapter<CustomPathClip> {

    private final ImString nameBuffer = new ImString("", 256);
    private final ImBoolean enabled = new ImBoolean(true);
    private boolean nameInputActive = false;
    private boolean editingThisFrame = false;
    private CameraInspectorSupport.PathClipSnapshot undoBefore = null;
    private CustomPathClip lastClip = null;

    @Override
    public Class<CustomPathClip> getTargetType() {
        return CustomPathClip.class;
    }

    @Override
    public int getPriority() {
        return 80;
    }

    @Override
    public boolean supports(Object target) {
        return target instanceof CustomPathClip;
    }

    @Override
    public boolean renderProperties(CustomPathClip clip) {
        if (clip == null) {
            ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.NO_CLIP));
            lastClip = null;
            nameInputActive = false;
            undoBefore = null;
            return false;
        }

        if (clip != lastClip) {
            nameBuffer.set(clip.getName());
            enabled.set(clip.isEnabled());
            nameInputActive = false;
            undoBefore = null;
            lastClip = clip;
        }

        var ownerTrack = CameraInspectorSupport.findOwnerTrack(clip);
        boolean disabled = CameraInspectorSupport.isEditingDisabled(ownerTrack);
        var frameBefore = CameraInspectorSupport.PathClipSnapshot.capture(clip);

        nameInputActive = false;
        editingThisFrame = false;
        boolean modified = false;

        renderHeader(clip);
        CameraInspectorSupport.renderDisabledReason(ownerTrack);
        CameraInspectorSupport.renderPathClipPreviewBar(clip, ownerTrack, "custom");
        UITheme.spacingSmall();

        ImGui.beginDisabled(disabled);
        try {
            modified |= renderBasicSection(clip, ownerTrack);
            modified |= renderTimingSection(clip, ownerTrack);
        } finally {
            ImGui.endDisabled();
        }

        var timelineModel = CameraInspectorSupport.findModel();
        boolean jumpDisabled = com.director.export.video.VideoExportManager.getInstance().isExporting()
                || (timelineModel != null && (timelineModel.isPlaying() || timelineModel.isScrubbing()));
        ImGui.beginDisabled(jumpDisabled);
        try {
            renderKeyframeSection(clip);
        } finally {
            ImGui.endDisabled();
        }

        ImGui.beginDisabled(disabled);
        try {
            if (Card.begin("camera.custom.target_section",
                    CameraPropertyAdapterI18n.tr("gui.director.camera.look_at_actor"), false)) {
                modified |= CameraLookAtActorProperty.render(clip);
            }
            Card.end();

            var fovRes = CameraInspectorSupport.renderPathClipFovCard(clip, "camera.custom.fov_section");
            editingThisFrame |= fovRes.editing();
            modified |= fovRes.committed();
        } finally {
            ImGui.endDisabled();
        }

        if (editingThisFrame && undoBefore == null) {
            undoBefore = frameBefore;
        }

        if (modified) {
            var before = undoBefore != null ? undoBefore : frameBefore;
            var after = CameraInspectorSupport.PathClipSnapshot.capture(clip);
            undoBefore = null;
            CameraInspectorSupport.recordStateChange("Edit custom camera path",
                    () -> before.restoreTo(clip), () -> after.restoreTo(clip));
            TimelineCameraController.getInstance().onKeyframeChanged();
        } else if (editingThisFrame) {
            TimelineCameraController.getInstance().onKeyframePreviewMoved();
        } else {
            syncCacheFromClip(clip);
        }

        return modified;
    }

    private void renderHeader(CustomPathClip clip) {
        ImGui.text(Icons.CAMERA + " " + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.PATH_HEADER));
        ImGui.sameLine();
        ImGui.text("· " + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.TYPE_LABEL));
        ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.SUBTITLE));
    }

    private boolean renderBasicSection(CustomPathClip clip, com.director.timeline.model.TimelineTrack ownerTrack) {
        boolean modified = false;
        if (Card.begin("camera.custom.basic_section", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.BASIC_SECTION))) {
            PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.NAME));
            ImGui.inputText("##name", nameBuffer);
            nameInputActive = ImGui.isItemActive();
            if (ImGui.isItemDeactivatedAfterEdit()) {
                String trimmed = nameBuffer.get().trim();
                if (!trimmed.isEmpty() && !trimmed.equals(clip.getName())) {
                    clip.setName(trimmed);
                    modified = true;
                } else {
                    nameBuffer.set(clip.getName());
                }
            }
            PropertyRow.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.ENABLED));
            if (ImGui.checkbox("##enabled", enabled)) {
                boolean wantEnable = enabled.get();
                if (wantEnable && ownerTrack != null
                        && ownerTrack.hasCameraPathOverlap(clip.getStartTime(), clip.getEndTime(), clip)) {
                    enabled.set(false);
                } else {
                    clip.setEnabled(wantEnable);
                    modified = true;
                }
            }
        }
        Card.end();
        return modified;
    }

    private boolean renderTimingSection(CustomPathClip clip, com.director.timeline.model.TimelineTrack ownerTrack) {
        boolean modified = false;
        if (Card.begin("camera.custom.timing_section", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.TIMING_SECTION))) {
            float[] startArr = { clip.getStartTime() };
            PropertyRow.field(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.start_time"));
            if (ImGui.dragFloat("##custom_start_time", startArr, 0.05f, 0f, 10000f, "%.2fs", ImGuiSliderFlags.AlwaysClamp)) {
                float candidateStart = Math.max(0f, startArr[0]);
                float delta = candidateStart - clip.getStartTime();
                float candidateEnd = clip.getEndTime() + delta;
                if (Math.abs(delta) > 1e-4f
                        && (ownerTrack == null || !clip.isEnabled()
                        || !ownerTrack.hasCameraPathOverlap(candidateStart, candidateEnd, clip))) {
                    clip.offsetTime(delta);
                    editingThisFrame = true;
                }
            }
            if (ImGui.isItemDeactivatedAfterEdit()) {
                modified = true;
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.start_time_tooltip"));
            }

            float[] durArr = { Math.max(0.1f, clip.getDuration()) };
            PropertyRow.field(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.duration"));
            if (ImGui.dragFloat("##custom_duration", durArr, 0.05f, 0.1f, 10000f, "%.2fs", ImGuiSliderFlags.AlwaysClamp)) {
                float oldStart = clip.getStartTime();
                float oldEnd = clip.getEndTime();
                float newEnd = oldStart + Math.max(0.1f, durArr[0]);
                if (Math.abs(newEnd - oldEnd) > 1e-4f
                        && (ownerTrack == null || !clip.isEnabled()
                        || !ownerTrack.hasCameraPathOverlap(oldStart, newEnd, clip))) {
                    clip.setEndTime(newEnd);
                    clip.remapKeyframes(oldStart, oldEnd, oldStart, newEnd);
                    editingThisFrame = true;
                }
            }
            if (ImGui.isItemDeactivatedAfterEdit()) {
                modified = true;
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.duration_tooltip"));
            }

            PropertyRow.value(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.end_time"),
                    String.format(java.util.Locale.ROOT, "%.2fs", clip.getEndTime()));
        }
        Card.end();
        return modified;
    }

    private void renderKeyframeSection(CustomPathClip clip) {
        if (Card.begin("camera.custom.keyframes_section", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.KEYFRAMES_SECTION))) {
            var keyframes = clip.getKeyframes();
            int count = keyframes.size();
            ImGui.text(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.KEYFRAME_COUNT, count));
            if (count == 0) {
                ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.KEYFRAME_EMPTY_HINT));
            } else {
                if (count == 1) {
                    InlineNotice.draw(InlineNotice.Level.INFO,
                            CameraPropertyAdapterI18n.tr("gui.director.camera.custom.single_keyframe_hint"));
                }
                ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.KEYFRAME_SELECT_HINT));
                var model = CameraInspectorSupport.findModel();
                boolean scrollable = count > 5;
                boolean openList = !scrollable || ImGui.beginChild("##custom_kf_list", 0f, UITheme.scaled(160f), true);
                if (openList) {
                    float[] activeFill = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
                    for (int i = 0; i < count; i++) {
                        CameraKeyframe kf = keyframes.get(i);
                        boolean selected = model != null && model.isSelected(kf);
                        if (selected) {
                            ImGui.pushStyleColor(ImGuiCol.Button, activeFill[0], activeFill[1], activeFill[2], activeFill[3]);
                            ImGui.pushStyleColor(ImGuiCol.ButtonHovered, activeFill[0], activeFill[1], activeFill[2], activeFill[3]);
                        }
                        try {
                            String rowLabel = String.format(java.util.Locale.ROOT, "#%d · %.2fs · %s##kf_jump_%s",
                                    i + 1, kf.getTime(), kf.getName(), kf.getId());
                            if (ImGui.button(rowLabel, -1f, UITheme.Spacing.BUTTON_HEIGHT) && model != null) {
                                model.setCurrentTime(kf.getTime());
                                model.selectItem(kf, false);
                                TimelineCameraController.getInstance().jumpToTimeAsPlayer(kf.getTime());
                            }
                        } finally {
                            if (selected) {
                                ImGui.popStyleColor(2);
                            }
                        }
                    }
                }
                if (scrollable) {
                    ImGui.endChild();
                }
            }
        }
        Card.end();
    }

    private void syncCacheFromClip(CustomPathClip clip) {
        if (clip == null || clip != lastClip) {
            return;
        }
        if (!nameInputActive && !nameBuffer.get().equals(clip.getName())) {
            nameBuffer.set(clip.getName());
        }
        if (enabled.get() != clip.isEnabled()) {
            enabled.set(clip.isEnabled());
        }
    }
}
