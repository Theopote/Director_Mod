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
import imgui.type.ImString;

/**
 * CustomPathClipPropertyAdapter - 自定义路径片段属性适配器。
 */
public class CustomPathClipPropertyAdapter implements IPropertyAdapter<CustomPathClip> {

    private final CameraInspectorSupport.BasicCardState basicState = new CameraInspectorSupport.BasicCardState();
    private boolean editingThisFrame = false;
    private CameraInspectorSupport.PathClipSnapshot undoBefore = null;
    private CustomPathClip lastClip = null;
    private String redistributeErrorKey = null;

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
            com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().cancel();
            lastClip = null;
            basicState.reset();
            undoBefore = null;
            return false;
        }

        if (clip != lastClip) {
            if (com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().isPicking()) {
                com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().cancel();
            }
            basicState.reset();
            undoBefore = null;
            redistributeErrorKey = null;
            lastClip = clip;
        }

        var ownerTrack = CameraInspectorSupport.findOwnerTrack(clip);
        boolean disabled = CameraInspectorSupport.isEditingDisabled(ownerTrack);
        if (disabled && com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().isPickingFor(clip)) {
            com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().cancel();
        }
        var frameBefore = CameraInspectorSupport.PathClipSnapshot.capture(clip);

        editingThisFrame = false;
        boolean modified = false;

        renderHeader(clip);
        CameraInspectorSupport.renderDisabledReason(ownerTrack);
        CameraInspectorSupport.renderPathClipPreviewBar(clip, ownerTrack, "custom");
        UITheme.spacingSmall();

        ImGui.beginDisabled(disabled);
        try {
            var basicRes = CameraInspectorSupport.renderPathClipBasicCard(
                    clip, ownerTrack, "camera.custom.basic_section", basicState);
            editingThisFrame |= basicRes.editing();
            modified |= basicRes.committed();

            modified |= renderMotionControlSection(clip, ownerTrack);
            modified |= renderOrientationSection(clip);
            modified |= renderLookAtTargetSection(clip, ownerTrack);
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
            CameraInspectorSupport.recordStateChange(
                    CameraPropertyAdapterI18n.tr("gui.director.camera.undo.edit_custom"),
                    () -> before.restoreTo(clip), () -> after.restoreTo(clip));
            TimelineCameraController.getInstance().onKeyframeChanged();
        } else if (editingThisFrame) {
            TimelineCameraController.getInstance().onKeyframePreviewMoved();
        }

        return modified;
    }

    private void renderHeader(CustomPathClip clip) {
        CameraInspectorSupport.renderPathClipHeader(clip,
                CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.TYPE_LABEL),
                CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.SUBTITLE));
    }

    private boolean renderMotionControlSection(CustomPathClip clip, com.director.timeline.model.TimelineTrack ownerTrack) {
        boolean modified = false;
        if (Card.begin("camera.custom.motion_section",
                CameraPropertyAdapterI18n.tr("gui.director.camera.custom.motion_section"), true)) {
            CustomPathClip.SpeedMode curMode = clip.getSpeedMode();
            String[] modeLabels = {
                    CameraPropertyAdapterI18n.tr("gui.director.camera.custom.speed_mode_original"),
                    CameraPropertyAdapterI18n.tr("gui.director.camera.custom.speed_mode_uniform")
            };
            PropertyRow.field(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.speed_mode"));
            if (ImGui.beginCombo("##custom_speed_mode", modeLabels[curMode.ordinal()])) {
                try {
                    for (var mode : CustomPathClip.SpeedMode.values()) {
                        if (ImGui.selectable(modeLabels[mode.ordinal()], curMode == mode) && curMode != mode) {
                            clip.setSpeedMode(mode);
                            modified = true;
                        }
                    }
                } finally {
                    ImGui.endCombo();
                }
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.speed_mode_tooltip"));
            }

            UITheme.spacingSmall();
            boolean canRedistribute = clip.getKeyframes().size() >= 3;
            ImGui.beginDisabled(!canRedistribute);
            try {
                if (ImGui.button(Icons.KEYFRAME + " "
                        + CameraPropertyAdapterI18n.tr("gui.director.camera.custom.redistribute_btn")
                        + "##custom_redistribute_by_dist", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                    var model = CameraInspectorSupport.findModel();
                    if (model != null) {
                        var cmd = new com.director.ui.timeline.commands.RedistributeCameraKeyframesByDistanceCommand(
                                model, ownerTrack, clip);
                        var res = com.director.ui.timeline.commands.TimelineCommandBridge.execute(cmd);
                        redistributeErrorKey = (res == com.director.ui.timeline.commands.TimelineCommand.Result.REJECTED)
                                ? cmd.getRejectReason() : null;
                    }
                }
            } finally {
                ImGui.endDisabled();
            }
            if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.redistribute_tooltip"));
            }
            if (redistributeErrorKey != null) {
                InlineNotice.draw(InlineNotice.Level.WARNING, CameraPropertyAdapterI18n.tr(redistributeErrorKey));
            }
        }
        Card.end();
        return modified;
    }

    private boolean renderOrientationSection(CustomPathClip clip) {
        boolean modified = false;
        if (Card.begin("camera.custom.orientation_section",
                CameraPropertyAdapterI18n.tr("gui.director.camera.custom.orientation_section"), true)) {
            CustomPathClip.OrientationMode curMode = clip.getOrientationMode();
            String[] modeLabels = {
                    CameraPropertyAdapterI18n.tr("gui.director.camera.custom.orientation.keyframed"),
                    CameraPropertyAdapterI18n.tr("gui.director.camera.custom.orientation.along_path"),
                    CameraPropertyAdapterI18n.tr("gui.director.camera.custom.orientation.look_at_position"),
                    CameraPropertyAdapterI18n.tr("gui.director.camera.custom.orientation.look_at_actor")
            };
            PropertyRow.field(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.orientation_mode"));
            if (ImGui.beginCombo("##custom_orientation_mode", modeLabels[curMode.ordinal()])) {
                try {
                    for (var mode : CustomPathClip.OrientationMode.values()) {
                        if (ImGui.selectable(modeLabels[mode.ordinal()], curMode == mode) && curMode != mode) {
                            if (mode != CustomPathClip.OrientationMode.LOOK_AT_POSITION
                                    && com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().isPickingFor(clip)) {
                                com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().cancel();
                            }
                            clip.setOrientationMode(mode);
                            modified = true;
                        }
                    }
                } finally {
                    ImGui.endCombo();
                }
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.orientation_mode_tooltip"));
            }

            if (curMode == CustomPathClip.OrientationMode.ALONG_PATH) {
                float[] lookAhead = { clip.getPathLookAheadSeconds() };
                PropertyRow.field(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.look_ahead"));
                if (ImGui.sliderFloat("##custom_look_ahead", lookAhead, 0.0f, 3.0f, "%.2f s")) {
                    clip.setPathLookAheadSeconds(lookAhead[0]);
                    editingThisFrame = true;
                }
                if (ImGui.isItemDeactivatedAfterEdit()) {
                    modified = true;
                }
                if (ImGui.isItemClicked(1)) {
                    if (Math.abs(clip.getPathLookAheadSeconds()) > 1e-5f) {
                        clip.setPathLookAheadSeconds(0.0f);
                        modified = true;
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.look_ahead_tooltip"));
                }
            }

            CustomPathClip.HorizonMode curHorizon = clip.getHorizonMode();
            String[] horizonLabels = {
                    CameraPropertyAdapterI18n.tr("gui.director.camera.custom.horizon.keyframed_roll"),
                    CameraPropertyAdapterI18n.tr("gui.director.camera.custom.horizon.level")
            };
            PropertyRow.field(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.horizon_mode"));
            if (ImGui.beginCombo("##custom_horizon_mode", horizonLabels[curHorizon.ordinal()])) {
                try {
                    for (var h : CustomPathClip.HorizonMode.values()) {
                        if (ImGui.selectable(horizonLabels[h.ordinal()], curHorizon == h) && curHorizon != h) {
                            clip.setHorizonMode(h);
                            modified = true;
                        }
                    }
                } finally {
                    ImGui.endCombo();
                }
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.horizon_mode_tooltip"));
            }
        }
        Card.end();
        return modified;
    }

    private boolean renderLookAtTargetSection(CustomPathClip clip, com.director.timeline.model.TimelineTrack ownerTrack) {
        var mode = clip.getOrientationMode();
        if (mode != CustomPathClip.OrientationMode.LOOK_AT_POSITION
                && mode != CustomPathClip.OrientationMode.LOOK_AT_ACTOR) {
            return false;
        }
        boolean modified = false;
        if (Card.begin("camera.custom.target_section",
                CameraPropertyAdapterI18n.tr("gui.director.camera.custom.target_section"), true)) {
            if (mode == CustomPathClip.OrientationMode.LOOK_AT_POSITION) {
                net.minecraft.util.math.Vec3d pos = clip.getLookAtPosition();
                float[] coords = pos != null
                        ? new float[]{ (float) pos.x, (float) pos.y, (float) pos.z }
                        : new float[]{ 0f, 64f, 0f };
                PropertyRow.field(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.target_position"));
                if (ImGui.dragFloat3("##custom_look_at_pos", coords, 0.1f, -30000000f, 30000000f, "%.2f")) {
                    clip.setLookAtPosition(new net.minecraft.util.math.Vec3d(coords[0], coords[1], coords[2]));
                    editingThisFrame = true;
                }
                if (ImGui.isItemDeactivatedAfterEdit()) {
                    modified = true;
                }

                var picker = com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance();
                boolean picking = picker.isPickingFor(clip);
                UITheme.spacingSmall();
                float halfW = Math.max(60f, (ImGui.getContentRegionAvailX() - ImGui.getStyle().getItemSpacingX()) * 0.5f);
                if (picking) {
                    float[] activeCol = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
                    ImGui.pushStyleColor(ImGuiCol.Button, activeCol[0], activeCol[1], activeCol[2], 0.85f);
                    ImGui.pushStyleColor(ImGuiCol.ButtonHovered, activeCol[0], activeCol[1], activeCol[2], 1.0f);
                }
                try {
                    String pickLabel = CameraPropertyAdapterI18n.tr(picking
                            ? "gui.director.camera.custom.pick_target_cancel"
                            : "gui.director.camera.custom.pick_target_btn") + "##custom_pick_target";
                    if (ImGui.button(pickLabel, halfW, UITheme.Spacing.BUTTON_HEIGHT)) {
                        if (picking) {
                            picker.cancel();
                        } else {
                            picker.beginPick(clip, ownerTrack, picked -> {
                                net.minecraft.util.math.Vec3d prev = clip.getLookAtPosition();
                                if (prev != null && prev.squaredDistanceTo(picked) < 1e-8) {
                                    return;
                                }
                                var beforeSnap = CameraInspectorSupport.PathClipSnapshot.capture(clip);
                                clip.setLookAtPosition(picked);
                                var afterSnap = CameraInspectorSupport.PathClipSnapshot.capture(clip);
                                CameraInspectorSupport.recordStateChange(
                                        CameraPropertyAdapterI18n.tr("gui.director.camera.undo.edit_custom"),
                                        () -> beforeSnap.restoreTo(clip),
                                        () -> afterSnap.restoreTo(clip));
                                TimelineCameraController.getInstance().onKeyframeChanged();
                            });
                        }
                    }
                } finally {
                    if (picking) {
                        ImGui.popStyleColor(2);
                    }
                }

                ImGui.sameLine();
                ImGui.beginDisabled(pos == null);
                try {
                    if (ImGui.button(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.clear_target_btn")
                            + "##custom_clear_target", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                        clip.setLookAtPosition(null);
                        modified = true;
                    }
                } finally {
                    ImGui.endDisabled();
                }

                if (picking) {
                    InlineNotice.draw(InlineNotice.Level.INFO,
                            CameraPropertyAdapterI18n.tr("gui.director.camera.custom.pick_target_hint"));
                } else if (pos == null) {
                    InlineNotice.draw(InlineNotice.Level.INFO,
                            CameraPropertyAdapterI18n.tr("gui.director.camera.custom.target_unset_hint"));
                }
            } else {
                // LOOK_AT_ACTOR: 复用现有稳定 Actor/Group 绑定与缺失提示，不改变摄像机路径
                modified |= CameraLookAtActorProperty.render(clip);

                float[] yOff = { clip.getLookAtTargetHeightOffset() };
                PropertyRow.field(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.target_height_offset"));
                if (ImGui.sliderFloat("##custom_target_y_offset", yOff, -2.0f, 3.0f, "%.2f m")) {
                    clip.setLookAtTargetHeightOffset(yOff[0]);
                    editingThisFrame = true;
                }
                if (ImGui.isItemDeactivatedAfterEdit()) {
                    modified = true;
                }
                if (ImGui.isItemClicked(1)) {
                    if (Math.abs(clip.getLookAtTargetHeightOffset()) > 1e-5f) {
                        clip.setLookAtTargetHeightOffset(0.0f);
                        modified = true;
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(CameraPropertyAdapterI18n.tr("gui.director.camera.custom.target_height_offset_tooltip"));
                }
            }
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
}
