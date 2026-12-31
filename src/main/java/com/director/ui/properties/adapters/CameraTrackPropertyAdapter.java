package com.director.ui.properties.adapters;

import com.director.i18n.CameraPropertyAdapterI18n;
import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineModel;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import com.director.i18n.DirectorLang;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.Card;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.camera.CameraViewportProfile;
import com.director.timeline.model.camera.CameraKeyframe.SegmentPathType;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.type.ImBoolean;
import imgui.type.ImInt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 摄像机轨道属性适配器 - Director Properties System
 */
public class CameraTrackPropertyAdapter implements IPropertyAdapter<TimelineTrack> {
    private static final Logger LOGGER = LoggerFactory.getLogger(CameraTrackPropertyAdapter.class);

    private TimelineTrack undoTargetTrack;
    private CameraViewportProfile undoBeforeProfile;
    private SegmentPathType undoBeforeInterpolation;
    private boolean editingThisFrame;

    @Override
    public Class<TimelineTrack> getTargetType() {
        return TimelineTrack.class;
    }

    @Override
    public int getPriority() {
        return 60;
    }

    @Override
    public boolean supports(Object target) {
        if (target instanceof TimelineTrack track) {
            return track.getType() == TrackType.CAMERA;
        }
        return false;
    }

    private void revertPendingDragIfNeeded() {
        if (undoTargetTrack != null) {
            if (undoBeforeProfile != null) {
                undoTargetTrack.getCameraViewportProfile().copyFrom(undoBeforeProfile);
            }
            if (undoBeforeInterpolation != null) {
                undoTargetTrack.setCameraDefaultInterpolation(undoBeforeInterpolation);
            }
        }
        undoBeforeProfile = null;
        undoBeforeInterpolation = null;
    }

    @Override
    public boolean renderProperties(TimelineTrack track) {
        if (track == null) {
            revertPendingDragIfNeeded();
            undoTargetTrack = null;
            UITheme.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.NULL_TRACK),
                    UITheme.DarkTheme.TEXT_DISABLED);
            return false;
        }

        if (track.getType() != TrackType.CAMERA) {
            revertPendingDragIfNeeded();
            undoTargetTrack = null;
            UITheme.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.NOT_CAMERA_TRACK),
                    UITheme.DarkTheme.TEXT_DISABLED);
            return false;
        }

        TimelineModel activeModel = CameraInspectorSupport.findModel();
        if (activeModel != null && !activeModel.getAllTracks().contains(track)) {
            revertPendingDragIfNeeded();
            undoTargetTrack = null;
            UITheme.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.NULL_TRACK),
                    UITheme.DarkTheme.TEXT_DISABLED);
            return false;
        }

        if (undoTargetTrack != track) {
            revertPendingDragIfNeeded();
            undoTargetTrack = track;
        }

        final boolean[] modifiedRef = {false};
        editingThisFrame = false;
        CameraViewportProfile profile = track.getCameraViewportProfile();
        CameraViewportProfile beforeProfile = profile.copy();
        SegmentPathType beforeInterpolation = track.getCameraDefaultInterpolation();
        boolean disabled = CameraInspectorSupport.isEditingDisabled(track);
        if (disabled) {
            revertPendingDragIfNeeded();
        }

        UITheme.title(Icons.CAMERA + " "
                + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.TITLE));
        CameraInspectorSupport.renderTrackContextBadge(track);
        CameraInspectorSupport.renderDisabledReason(track);
        UITheme.spacingSmall();

        ImGui.beginDisabled(disabled);
        try {
            if (Card.begin("camera.track.section_interpolation",
                    CameraPropertyAdapterI18n.tr("gui.director.camera.default_interpolation"))) {
                var choices = new SegmentPathType[]{SegmentPathType.LINEAR, SegmentPathType.CATMULL_ROM,
                        SegmentPathType.BEZIER, SegmentPathType.STEP};
                int idx = java.util.Arrays.asList(choices).indexOf(track.getCameraDefaultInterpolation());
                var currentInterpolation = new ImInt(Math.max(0, idx));
                String[] labels = java.util.Arrays.copyOfRange(CameraPropertyAdapterI18n.segmentPathTypeLabels(), 1, 5);
                PropertyRow.field(CameraPropertyAdapterI18n.tr("gui.director.camera.default_interpolation"));
                if (ImGui.combo("##camera_default_interpolation", currentInterpolation, labels)) {
                    track.setCameraDefaultInterpolation(choices[currentInterpolation.get()]);
                    com.director.timeline.playback.camera.TimelineCameraController.getInstance().onKeyframeChanged();
                    modifiedRef[0] = true;
                }
            }
            Card.end();

            renderCuts(track);

            if (Card.begin("camera.track.section_aspect", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.SECTION_ASPECT))) {
                renderAspectRatioSection(profile, modifiedRef);
            }
            Card.end();

            if (Card.begin("camera.track.section_safe_area", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.SECTION_SAFE_AREA))) {
                renderSafeAreaSection(profile, modifiedRef);
            }
            Card.end();

            if (Card.begin("camera.track.section_preview_res", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.SECTION_PREVIEW_RES))) {
                renderPreviewResolutionSection(profile, modifiedRef);
            }
            Card.end();

            if (Card.begin("camera.track.section_preview_opts", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.SECTION_PREVIEW_OPTS), false)) {
                renderPreviewOptionsSection(profile, modifiedRef);
            }
            Card.end();

            if (Card.begin("camera.track.section_guides", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.SECTION_GUIDES), false)) {
                renderGuideLinesSection(profile, modifiedRef);
            }
            Card.end();
        } finally {
            ImGui.endDisabled();
        }

        if (editingThisFrame && undoBeforeProfile == null) {
            undoBeforeProfile = beforeProfile;
            undoBeforeInterpolation = beforeInterpolation;
        }

        if (modifiedRef[0]) {
            SegmentPathType resolvedBeforeInterp = undoBeforeInterpolation != null ? undoBeforeInterpolation : beforeInterpolation;
            CameraViewportProfile resolvedBeforeProfile = undoBeforeProfile != null ? undoBeforeProfile : beforeProfile;
            undoBeforeProfile = null;
            undoBeforeInterpolation = null;
            SegmentPathType afterInterpolation = track.getCameraDefaultInterpolation();
            CameraViewportProfile afterProfile = profile.copy();
            if (resolvedBeforeInterp != afterInterpolation || !resolvedBeforeProfile.equals(afterProfile)) {
                CameraInspectorSupport.recordStateChange("Edit camera track settings",
                        () -> {
                            track.setCameraDefaultInterpolation(resolvedBeforeInterp);
                            track.getCameraViewportProfile().copyFrom(resolvedBeforeProfile);
                            CameraInspectorSupport.refreshCameraAfterEdit();
                        },
                        () -> {
                            track.setCameraDefaultInterpolation(afterInterpolation);
                            track.getCameraViewportProfile().copyFrom(afterProfile);
                            CameraInspectorSupport.refreshCameraAfterEdit();
                        });
            }
        }

        return modifiedRef[0];
    }

    private void renderCuts(TimelineTrack track) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null || !model.getTracks().contains(track)) return;
        if (Card.begin("camera.track.cuts", CameraPropertyAdapterI18n.tr("gui.director.camera.cuts"))) {
            ImGui.beginDisabled(track.isLocked() || model.isPlaying() || model.isScrubbing());
            try {
                if (ImGui.button(CameraPropertyAdapterI18n.tr("gui.director.camera.cut_at_playhead"))) {
                    addCut(model, track, model.getCurrentTime());
                }
                float playhead = model.getCurrentTime();
                boolean destinationOccupied = model.getTracks().stream()
                        .anyMatch(candidate -> candidate.getType() == TrackType.CAMERA
                                && candidate.getCameraCutTimes().stream().anyMatch(t -> Math.abs(t - playhead) < 1e-3f));
                var cuts = track.getCameraCutTimes();
                boolean scrollableCuts = cuts.size() > 4;
                boolean openCuts = !scrollableCuts || ImGui.beginChild("##camera_cuts_list", 0f, UITheme.scaled(130f), true);
                if (openCuts) {
                    float spx = ImGui.getStyle().getItemSpacing().x;
                    float padX = ImGui.getStyle().getFramePadding().x * 2f;
                    String moveLabel = CameraPropertyAdapterI18n.tr("gui.director.camera.cut_move_to_playhead");
                    String removeLabel = CameraPropertyAdapterI18n.tr("gui.director.camera.cut_remove");
                    float actionsW = ImGui.calcTextSize(moveLabel).x + ImGui.calcTextSize(removeLabel).x + padX * 2f + spx;
                    for (float cut : cuts) {
                        float rowRightX = ImGui.getCursorPosX() + ImGui.getContentRegionAvailX();
                        ImGui.alignTextToFramePadding();
                        ImGui.text(String.format(java.util.Locale.ROOT, "%.3f s", cut));
                        ImGui.sameLine(Math.max(ImGui.getCursorPosX() + spx, rowRightX - actionsW));
                        ImGui.beginDisabled(destinationOccupied || !Float.isFinite(playhead) || playhead < 0f);
                        if (ImGui.smallButton(moveLabel + "##moveCut" + cut)) {
                            var before = track.getCameraCutTimes();
                            var after = before.stream().map(time -> time == cut ? playhead : time).toList();
                            TimelineCommandBridge.execute(new StateChangeCommand(model, "Move camera cut",
                                    () -> track.setCameraCutTimes(before), () -> track.setCameraCutTimes(after)));
                        }
                        ImGui.endDisabled();
                        if (destinationOccupied && playhead != cut && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                            ImGui.setTooltip(CameraPropertyAdapterI18n.tr("gui.director.camera.cut_destination_occupied"));
                        }
                        ImGui.sameLine();
                        if (ImGui.smallButton(removeLabel + "##cut" + cut)) {
                            var before = track.getCameraCutTimes();
                            var after = before.stream().filter(time -> time != cut).toList();
                            TimelineCommandBridge.execute(new StateChangeCommand(model, "Remove camera cut",
                                    () -> track.setCameraCutTimes(before), () -> track.setCameraCutTimes(after)));
                        }
                    }
                }
                if (scrollableCuts) {
                    ImGui.endChild();
                }
            } finally {
                ImGui.endDisabled();
            }
        }
        Card.end();
    }

    public static void addCut(TimelineModel model, TimelineTrack target, float time) {
        if (model == null || target == null || target.isLocked()
                || model.isPlaying() || model.isScrubbing()
                || !Float.isFinite(time) || time < 0
                || target.getCameraCutTimes().stream().anyMatch(t -> Math.abs(t - time) < 1e-3f)) return;
        var before = new LinkedHashMap<TimelineTrack, List<Float>>();
        var after = new LinkedHashMap<TimelineTrack, List<Float>>();
        for (var track : model.getTracks()) {
            if (track.getType() != TrackType.CAMERA) continue;
            var existing = track.getCameraCutTimes();
            if (track != target && !existing.contains(time)) continue;
            before.put(track, existing);
            if (track == target) {
                var next = new ArrayList<>(existing);
                next.add(time);
                after.put(track, List.copyOf(next));
            } else {
                after.put(track, existing.stream().filter(cut -> cut != time).toList());
            }
        }
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Set camera cut",
                () -> before.forEach(TimelineTrack::setCameraCutTimes),
                () -> after.forEach(TimelineTrack::setCameraCutTimes)));
    }

    private void renderAspectRatioSection(CameraViewportProfile profile, final boolean[] modifiedRef) {
        CameraViewportProfile.AspectRatioMode[] ratioModes = CameraViewportProfile.AspectRatioMode.values();
        String[] ratioLabels = CameraPropertyAdapterI18n.aspectRatioModeLabels();

        ImInt ratioIdx = new ImInt(profile.getAspectMode().ordinal());
        PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.ASPECT_RATIO));
        if (ImGui.combo("##aspect_ratio",
                ratioIdx, ratioLabels)) {
            profile.setAspectMode(ratioModes[ratioIdx.get()]);
            modifiedRef[0] = true;
            LOGGER.debug("[CameraTrackPropertyAdapter] 画幅比例已更新: {}", ratioLabels[ratioIdx.get()]);
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.ASPECT_RATIO_TOOLTIP));
        }

        UITheme.spacingSmall();
        String[] aspectPresetLabels = {
                CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.PRESET_16_9),
                CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.PRESET_9_16),
                CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.PRESET_1_1),
                "21:9"
        };
        CameraViewportProfile.AspectRatioMode[] aspectPresetModes = {
                CameraViewportProfile.AspectRatioMode.RATIO_16_9,
                CameraViewportProfile.AspectRatioMode.RATIO_9_16,
                CameraViewportProfile.AspectRatioMode.RATIO_1_1,
                CameraViewportProfile.AspectRatioMode.RATIO_21_9
        };
        int[][] aspectPresetRes = {{1920, 1080}, {1080, 1920}, {1080, 1080}, {2560, 1080}};
        int activeAspectIdx = -1;
        for (int i = 0; i < aspectPresetModes.length; i++) {
            if (profile.getAspectMode() == aspectPresetModes[i]) {
                activeAspectIdx = i;
                break;
            }
        }
        int clickedAspect = renderWrappingPresetButtons("aspect_preset", aspectPresetLabels, activeAspectIdx);
        if (clickedAspect >= 0) {
            profile.setAspectMode(aspectPresetModes[clickedAspect]);
            profile.setPreviewResolution(aspectPresetRes[clickedAspect][0], aspectPresetRes[clickedAspect][1]);
            modifiedRef[0] = true;
        }

        if (profile.getAspectMode() == CameraViewportProfile.AspectRatioMode.CUSTOM) {
            UITheme.spacingSmall();
            int[] customRatio = {profile.getCustomAspectW(), profile.getCustomAspectH()};
            PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.CUSTOM_RATIO));
            if (ImGui.inputInt2("##custom_ratio",
                    customRatio)) {
                profile.setCustomAspectW(customRatio[0]);
                profile.setCustomAspectH(customRatio[1]);
                modifiedRef[0] = true;
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.CUSTOM_RATIO_TOOLTIP));
            }
        }

        float ratio = profile.getAspectRatio();
        int w = profile.getEffectiveAspectW();
        int h = profile.getEffectiveAspectH();
        UITheme.spacingSmall();
        UITheme.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.CURRENT_RATIO_FMT, w, h, ratio),
                UITheme.DarkTheme.TEXT_SELECTED);
        UITheme.spacingSmall();
        UITheme.label(Icons.LIGHTBULB + " "
                        + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.EXPORT_NOTE),
                UITheme.DarkTheme.TEXT_DISABLED);
    }

    private void renderSafeAreaSection(CameraViewportProfile profile, final boolean[] modifiedRef) {
        ImBoolean showSafeAreas = new ImBoolean(profile.isShowSafeAreas());
        PropertyRow.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.SHOW_SAFE_AREAS));
        if (ImGui.checkbox("##show_safe_areas",
                showSafeAreas)) {
            profile.setShowSafeAreas(showSafeAreas.get());
            modifiedRef[0] = true;
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.SHOW_SAFE_AREAS_TOOLTIP));
        }

        if (profile.isShowSafeAreas()) {
            UITheme.spacingSmall();

            float[] actionSafe = {profile.getActionSafe() * 100.0f};
            PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.ACTION_SAFE));
            if (ImGui.dragFloat("##action_safe",
                    actionSafe, 0.5f, 50.0f, 100.0f, "%.1f%%")) {
                profile.setActionSafe(actionSafe[0] / 100.0f);
                editingThisFrame = true;
            }
            if (ImGui.isItemDeactivatedAfterEdit()) {
                modifiedRef[0] = true;
            }
            if (com.director.ui.properties.NumericFieldReset.apply(actionSafe, 90.0f)) {
                profile.setActionSafe(0.90f);
                modifiedRef[0] = true;
            }
            com.director.ui.properties.NumericFieldReset.hover(
                    CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.ACTION_SAFE_TOOLTIP), "90.0%");

            UITheme.spacingSmall();

            float[] titleSafe = {profile.getTitleSafe() * 100.0f};
            PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.TITLE_SAFE));
            if (ImGui.dragFloat("##title_safe",
                    titleSafe, 0.5f, 50.0f, 100.0f, "%.1f%%")) {
                profile.setTitleSafe(titleSafe[0] / 100.0f);
                editingThisFrame = true;
            }
            if (ImGui.isItemDeactivatedAfterEdit()) {
                modifiedRef[0] = true;
            }
            if (com.director.ui.properties.NumericFieldReset.apply(titleSafe, 80.0f)) {
                profile.setTitleSafe(0.80f);
                modifiedRef[0] = true;
            }
            com.director.ui.properties.NumericFieldReset.hover(
                    CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.TITLE_SAFE_TOOLTIP), "80.0%");
        }

        UITheme.spacingSmall();
        UITheme.label(Icons.LIGHTBULB + " "
                        + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.SAFE_AREA_NOTE),
                UITheme.DarkTheme.TEXT_DISABLED);
    }

    private void renderPreviewResolutionSection(CameraViewportProfile profile, final boolean[] modifiedRef) {
        int[] previewRes = {profile.getPreviewWidth(), profile.getPreviewHeight()};
        PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.PREVIEW_RES));
        if (ImGui.inputInt2("##preview_res",
                previewRes)) {
            profile.setPreviewResolution(previewRes[0], previewRes[1]);
            modifiedRef[0] = true;
            LOGGER.debug("[CameraTrackPropertyAdapter] 预览分辨率已更新: {}×{}", previewRes[0], previewRes[1]);
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.PREVIEW_RES_TOOLTIP));
        }

        UITheme.spacingSmall();
        String[] resLabels = {
                CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.PRESET_1080P),
                CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.PRESET_720P),
                CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.PRESET_4K)
        };
        int[][] resValues = {{1920, 1080}, {1280, 720}, {3840, 2160}};
        int activeResIdx = -1;
        for (int i = 0; i < resValues.length; i++) {
            if (profile.getPreviewWidth() == resValues[i][0] && profile.getPreviewHeight() == resValues[i][1]) {
                activeResIdx = i;
                break;
            }
        }
        int clickedRes = renderWrappingPresetButtons("res_preset", resLabels, activeResIdx);
        if (clickedRes >= 0) {
            profile.setPreviewResolution(resValues[clickedRes][0], resValues[clickedRes][1]);
            modifiedRef[0] = true;
        }
        if (profile.hasPreviewResolution()
                && Math.abs(profile.getPreviewResolutionAspectRatio() - profile.getAspectRatio()) > 0.02f) {
            UITheme.spacingSmall();
            UITheme.label(String.format(java.util.Locale.ROOT, "预览比例 %.2f 与目标画幅 %.2f 不一致",
                    profile.getPreviewResolutionAspectRatio(), profile.getAspectRatio()),
                    UITheme.DarkTheme.TEXT_WARNING);
        }

        UITheme.spacingSmall();
        String[] scalePolicyLabels = CameraPropertyAdapterI18n.previewScalePolicyLabels();
        ImInt scalePolicyIdx = new ImInt(profile.getPreviewScalePolicy().ordinal());
        PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.SCALE_POLICY));
        if (ImGui.combo("##scale_policy",
                scalePolicyIdx, scalePolicyLabels)) {
            profile.setPreviewScalePolicy(CameraViewportProfile.PreviewScalePolicy.values()[scalePolicyIdx.get()]);
            modifiedRef[0] = true;
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.SCALE_POLICY_TOOLTIP));
        }

        UITheme.spacingSmall();
        UITheme.label(Icons.LIGHTBULB + " "
                        + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.PREVIEW_RES_NOTE),
                UITheme.DarkTheme.TEXT_DISABLED);
    }

    private void renderPreviewOptionsSection(CameraViewportProfile profile, final boolean[] modifiedRef) {
        ImBoolean showLetterbox = new ImBoolean(profile.isShowLetterboxMask());
        PropertyRow.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.SHOW_LETTERBOX));
        if (ImGui.checkbox("##show_letterbox",
                showLetterbox)) {
            profile.setShowLetterboxMask(showLetterbox.get());
            modifiedRef[0] = true;
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.SHOW_LETTERBOX_TOOLTIP));
        }

        if (profile.isShowLetterboxMask()) {
            float[] alpha = {profile.getLetterboxAlpha()};
            PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.MASK_ALPHA));
            if (ImGui.sliderFloat("##mask_alpha",
                    alpha, 0.0f, 1.0f, "%.2f")) {
                profile.setLetterboxAlpha(alpha[0]);
                editingThisFrame = true;
            }
            if (ImGui.isItemDeactivatedAfterEdit()) {
                modifiedRef[0] = true;
            }
        }

        UITheme.spacingSmall();
        UITheme.label(Icons.LIGHTBULB + " "
                        + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.LETTERBOX_NOTE),
                UITheme.DarkTheme.TEXT_DISABLED);
    }

    private void renderGuideLinesSection(CameraViewportProfile profile, final boolean[] modifiedRef) {
        ImBoolean showCenterCross = new ImBoolean(profile.isShowCenterCross());
        PropertyRow.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.SHOW_CENTER_CROSS));
        if (ImGui.checkbox("##show_center_cross",
                showCenterCross)) {
            profile.setShowCenterCross(showCenterCross.get());
            modifiedRef[0] = true;
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.SHOW_CENTER_CROSS_TOOLTIP));
        }

        UITheme.spacingSmall();

        ImBoolean showRuleOfThirds = new ImBoolean(profile.isShowRuleOfThirds());
        PropertyRow.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.SHOW_RULE_OF_THIRDS));
        if (ImGui.checkbox("##show_rule_of_thirds",
                showRuleOfThirds)) {
            profile.setShowRuleOfThirds(showRuleOfThirds.get());
            modifiedRef[0] = true;
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.SHOW_RULE_OF_THIRDS_TOOLTIP));
        }

        UITheme.spacingSmall();
        UITheme.label(Icons.LIGHTBULB + " "
                        + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.GUIDES_NOTE),
                UITheme.DarkTheme.TEXT_DISABLED);
    }

    private static int renderWrappingPresetButtons(String idPrefix, String[] labels, int activeIndex) {
        int clicked = -1;
        float startX = ImGui.getCursorPosX();
        float padX = ImGui.getStyle().getFramePadding().x * 2f;
        float btnH = UITheme.Spacing.BUTTON_HEIGHT;
        float[] activeFill = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
        for (int i = 0; i < labels.length; i++) {
            float btnW = ImGui.calcTextSize(labels[i]).x + padX;
            if (i > 0) {
                ImGui.sameLine();
                if (btnW > ImGui.getContentRegionAvailX()) {
                    ImGui.newLine();
                    ImGui.setCursorPosX(startX);
                }
            }
            boolean active = i == activeIndex;
            if (active) {
                ImGui.pushStyleColor(ImGuiCol.Button, activeFill[0], activeFill[1], activeFill[2], activeFill[3]);
                ImGui.pushStyleColor(ImGuiCol.ButtonHovered, activeFill[0], activeFill[1], activeFill[2], activeFill[3]);
            }
            try {
                if (ImGui.button(labels[i] + "##" + idPrefix + "_" + i, 0f, btnH)) {
                    clicked = i;
                }
            } finally {
                if (active) {
                    ImGui.popStyleColor(2);
                }
            }
        }
        return clicked;
    }

    @Override
    public String getAdapterName() {
        return CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Track.ADAPTER_NAME);
    }
}
