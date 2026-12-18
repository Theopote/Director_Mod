package com.director.ui.properties.adapters;

import com.director.i18n.CameraPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import imgui.ImGui;
import imgui.type.ImBoolean;
import imgui.type.ImString;

/**
 * CustomPathClipPropertyAdapter - 自定义路径片段属性适配器。
 */
public class CustomPathClipPropertyAdapter implements IPropertyAdapter<CustomPathClip> {

    private final ImString nameBuffer = new ImString("", 256);
    private final ImBoolean enabled = new ImBoolean(true);
    private boolean nameInputActive = false;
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
            return false;
        }

        if (clip != lastClip) {
            nameBuffer.set(clip.getName());
            enabled.set(clip.isEnabled());
            nameInputActive = false;
            lastClip = clip;
        }

        var ownerTrack = CameraInspectorSupport.findOwnerTrack(clip);
        boolean disabled = CameraInspectorSupport.isEditingDisabled(ownerTrack);
        var frameBefore = CameraInspectorSupport.PathClipSnapshot.capture(clip);

        nameInputActive = false;
        boolean modified = false;

        renderHeader(clip);
        CameraInspectorSupport.renderDisabledReason(ownerTrack);
        ImGui.separator();

        ImGui.beginDisabled(disabled);
        try {
            modified |= renderBasicSection(clip);
            ImGui.separator();

            renderTimingSection(clip);
            ImGui.separator();

            renderKeyframeSection(clip);

            if (Card.begin("camera.custom.target_section",
                    CameraPropertyAdapterI18n.tr("gui.director.camera.look_at_actor"), false)) {
                modified |= CameraLookAtActorProperty.render(clip);
            }
            Card.end();
        } finally {
            ImGui.endDisabled();
        }

        if (modified) {
            var after = CameraInspectorSupport.PathClipSnapshot.capture(clip);
            CameraInspectorSupport.recordStateChange("Edit custom camera path",
                    () -> frameBefore.restoreTo(clip), () -> after.restoreTo(clip));
            TimelineCameraController.getInstance().onKeyframeChanged();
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

    private boolean renderBasicSection(CustomPathClip clip) {
        boolean modified = false;
        if (Card.begin("camera.custom.basic_section", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.BASIC_SECTION))) {
            ImGui.indent();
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
                clip.setEnabled(enabled.get());
                modified = true;
            }
            ImGui.unindent();
        }
        Card.end();
        return modified;
    }

    private void renderTimingSection(CustomPathClip clip) {
        if (Card.begin("camera.custom.timing_section", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.TIMING_SECTION))) {
            ImGui.indent();
            ImGui.beginDisabled();
            ImGui.text(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.TIMING_START, clip.getStartTime()));
            ImGui.text(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.TIMING_END, clip.getEndTime()));
            ImGui.text(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.TIMING_DURATION, clip.getDuration()));
            ImGui.endDisabled();
            ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Common.TIMING_HINT));
            ImGui.unindent();
        }
        Card.end();
    }

    private void renderKeyframeSection(CustomPathClip clip) {
        if (Card.begin("camera.custom.keyframes_section", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.KEYFRAMES_SECTION))) {
            ImGui.indent();
            var keyframes = clip.getKeyframes();
            int count = keyframes.size();
            ImGui.text(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.KEYFRAME_COUNT, count));
            if (count == 0) {
                ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.KEYFRAME_EMPTY_HINT));
            } else {
                ImGui.textDisabled(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.KEYFRAME_SELECT_HINT));
                var model = CameraInspectorSupport.findModel();
                for (int i = 0; i < count; i++) {
                    CameraKeyframe kf = keyframes.get(i);
                    String rowLabel = String.format(java.util.Locale.ROOT, "#%d · %.2fs · %s##kf_jump_%s",
                            i + 1, kf.getTime(), kf.getName(), kf.getId());
                    if (ImGui.smallButton(rowLabel) && model != null) {
                        model.setCurrentTime(kf.getTime());
                        model.selectItem(kf, false);
                        TimelineCameraController.getInstance().jumpToTimeAsPlayer(kf.getTime());
                    }
                }
            }
            ImGui.unindent();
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
