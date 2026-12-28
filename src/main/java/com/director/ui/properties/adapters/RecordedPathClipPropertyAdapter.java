package com.director.ui.properties.adapters;

import com.director.i18n.CameraPropertyAdapterI18n;
import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.timeline.model.camera.path.RecordedPathClip;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiSliderFlags;
import imgui.type.ImBoolean;

public final class RecordedPathClipPropertyAdapter implements IPropertyAdapter<RecordedPathClip> {
    private RecordedPathClip undoTarget;
    private CameraInspectorSupport.PathClipSnapshot undoBefore;
    private final CameraInspectorSupport.BasicCardState basicState = new CameraInspectorSupport.BasicCardState();
    private final float[] simplifyTolerance = { (float) com.director.timeline.playback.camera.RecordedPathClipSimplifier.DEFAULT_POSITION_TOLERANCE };
    private String simplifyNotice;
    private long simplifyNoticeUntilNanos;

    public Class<RecordedPathClip> getTargetType() { return RecordedPathClip.class; }
    public int getPriority() { return 80; }
    public boolean supports(Object target) { return target instanceof RecordedPathClip; }
    private static String label(String id) { return DirectorI18n.translate("gui.director.take." + id); }

    public boolean renderProperties(RecordedPathClip take) {
        if (take == null) {
            UITheme.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Custom.NO_CLIP),
                    UITheme.DarkTheme.TEXT_DISABLED);
            undoTarget = null;
            undoBefore = null;
            simplifyNotice = null;
            simplifyNoticeUntilNanos = 0L;
            basicState.reset();
            return false;
        }
        if (undoTarget != take) {
            undoTarget = take;
            undoBefore = null;
            simplifyNotice = null;
            simplifyNoticeUntilNanos = 0L;
        }
        var ownerTrack = CameraInspectorSupport.findOwnerTrack(take);
        boolean disabled = CameraInspectorSupport.isEditingDisabled(ownerTrack);
        var frameBefore = CameraInspectorSupport.PathClipSnapshot.capture(take);

        float speedRatio = (take.outPoint() - take.inPoint()) / Math.max(0.001f, take.getDuration());
        CameraInspectorSupport.renderPathClipHeader(take,
                label("name"),
                CameraPropertyAdapterI18n.tr("gui.director.camera.recorded.summary_fmt",
                        take.sourceDuration(), take.size(), speedRatio));
        CameraInspectorSupport.renderDisabledReason(ownerTrack);
        CameraInspectorSupport.renderPathClipPreviewBar(take, ownerTrack, "recorded");

        boolean editing = false;
        boolean committed = false;

        ImGui.beginDisabled(disabled);
        try {
            var basicRes = CameraInspectorSupport.renderPathClipBasicCard(
                    take, ownerTrack, "camera.recorded.basic_section", basicState);
            editing |= basicRes.editing();
            committed |= basicRes.committed();

            if (Card.begin("camera.recorded.playback", label("in") + " / " + label("out"))) {
                var reverse = new ImBoolean(take.reverse);
                PropertyRow.label(label("reverse"));
                if (ImGui.checkbox("##take_reverse", reverse)) {
                    take.reverse = reverse.get();
                    committed = true;
                }

                boolean fovOverridden = take.getFovOverride() != null;
                ImGui.beginDisabled(fovOverridden);
                try {
                    var fov = new ImBoolean(take.dynamicFov);
                    PropertyRow.label(label("fov"));
                    if (ImGui.checkbox("##take_fov", fov)) {
                        take.dynamicFov = fov.get();
                        committed = true;
                    }
                } finally {
                    ImGui.endDisabled();
                }
                if (fovOverridden) {
                    ImGui.textDisabled(CameraPropertyAdapterI18n.tr("gui.director.camera.recorded.dynamic_fov_overridden"));
                }

                float minSpan = Math.min(0.01f, take.sourceDuration() * 0.5f);
                float maxIn = Math.max(0f, take.outPoint() - minSpan);
                float[] start = {take.inPoint()};
                PropertyRow.field(label("in"));
                if (ImGui.dragFloat("##take_in", start, 0.01f, 0f, maxIn, "%.3f s", ImGuiSliderFlags.AlwaysClamp)) {
                    float prev = take.inPoint();
                    take.trim(Math.clamp(start[0], 0f, maxIn), take.outPoint());
                    if (Float.compare(prev, take.inPoint()) != 0) editing = true;
                }
                if (ImGui.isItemDeactivatedAfterEdit()) committed = true;
                if (com.director.ui.properties.NumericFieldReset.apply(start, 0f)) {
                    take.trim(0f, take.outPoint());
                    committed = true;
                }
                com.director.ui.properties.NumericFieldReset.tip("0.000 s");

                float minOut = Math.min(take.sourceDuration(), take.inPoint() + minSpan);
                float[] end = {take.outPoint()};
                PropertyRow.field(label("out"));
                if (ImGui.dragFloat("##take_out", end, 0.01f, minOut, take.sourceDuration(), "%.3f s", ImGuiSliderFlags.AlwaysClamp)) {
                    float prev = take.outPoint();
                    take.trim(take.inPoint(), Math.clamp(end[0], minOut, take.sourceDuration()));
                    if (Float.compare(prev, take.outPoint()) != 0) editing = true;
                }
                if (ImGui.isItemDeactivatedAfterEdit()) committed = true;
                if (com.director.ui.properties.NumericFieldReset.apply(end, take.sourceDuration())) {
                    take.trim(take.inPoint(), take.sourceDuration());
                    committed = true;
                }
                com.director.ui.properties.NumericFieldReset.tip(
                        String.format(java.util.Locale.ROOT, "%.3f s", take.sourceDuration()));

                float[] smooth = {take.smoothing()};
                PropertyRow.field(label("smooth"));
                if (ImGui.dragFloat("##take_smooth", smooth, 0.01f, 0f, 1f, "%.2f", ImGuiSliderFlags.AlwaysClamp)) {
                    float prev = take.smoothing();
                    take.smooth(smooth[0]);
                    if (Float.compare(prev, take.smoothing()) != 0) editing = true;
                }
                if (ImGui.isItemDeactivatedAfterEdit()) committed = true;
                if (com.director.ui.properties.NumericFieldReset.apply(smooth, 0f)) {
                    take.smooth(0f);
                    committed = true;
                }
                com.director.ui.properties.NumericFieldReset.tip("0.00");

                UITheme.spacingSmall();
                if (ImGui.button(label("reset"), -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                    take.trim(0, take.sourceDuration());
                    take.smooth(0);
                    take.dynamicFov = true;
                    take.reverse = false;
                    committed = true;
                }
            }
            Card.end();

            if (Card.begin("camera.recorded.target",
                    CameraPropertyAdapterI18n.tr("gui.director.camera.look_at_actor"), false)) {
                if (CameraLookAtActorProperty.render(take)) {
                    committed = true;
                }
            }
            Card.end();

            var fovRes = CameraInspectorSupport.renderPathClipFovCard(take, "camera.recorded.fov_section");
            editing |= fovRes.editing();
            committed |= fovRes.committed();

            if (Card.begin("camera.recorded.simplify",
                    CameraPropertyAdapterI18n.tr("gui.director.camera.recorded.simplify_section"), false)) {
                PropertyRow.field(CameraPropertyAdapterI18n.tr("gui.director.camera.recorded.simplify_tolerance"));
                ImGui.sliderFloat("##take_simplify_tol", simplifyTolerance, 0.05f, 1.50f, "%.2f");
                float defTol = (float) com.director.timeline.playback.camera.RecordedPathClipSimplifier.DEFAULT_POSITION_TOLERANCE;
                com.director.ui.properties.NumericFieldReset.apply(simplifyTolerance, defTol);
                com.director.ui.properties.NumericFieldReset.tip(String.format(java.util.Locale.ROOT, "%.2f", defTol));
                if (ImGui.button(Icons.KEYFRAME + " "
                        + CameraPropertyAdapterI18n.tr("gui.director.camera.recorded.simplify_btn")
                        + "##takeSimplifyBtn", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                    var model = CameraInspectorSupport.findModel();
                    if (model != null) {
                        String newName = take.getName() + " · "
                                + CameraPropertyAdapterI18n.tr("gui.director.camera.recorded.simplified_suffix");
                        var bakedTrack = com.director.timeline.playback.camera.RecordedPathClipSimplifier
                                .simplifyToTrack(ownerTrack, take, simplifyTolerance[0],
                                        com.director.timeline.playback.camera.RecordedPathClipSimplifier.DEFAULT_ANGLE_TOLERANCE_DEG,
                                        newName);
                        if (bakedTrack.isPresent()) {
                            com.director.ui.timeline.commands.TimelineCommandBridge.execute(
                                    new com.director.ui.timeline.commands.AddTrackCommand(model, bakedTrack.get()));
                            simplifyNotice = CameraPropertyAdapterI18n.tr("gui.director.camera.recorded.simplify_created", newName);
                            simplifyNoticeUntilNanos = System.nanoTime() + 3_500_000_000L;
                        }
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(CameraPropertyAdapterI18n.tr("gui.director.camera.recorded.simplify_tooltip"));
                }
                if (simplifyNotice != null && System.nanoTime() < simplifyNoticeUntilNanos) {
                    com.director.ui.feedback.InlineNotice.draw(
                            com.director.ui.feedback.InlineNotice.Level.INFO, simplifyNotice);
                }
            }
            Card.end();
        } finally {
            ImGui.endDisabled();
        }

        if (editing && undoBefore == null) {
            undoBefore = frameBefore;
        }
        if (committed) {
            var before = undoBefore != null ? undoBefore : frameBefore;
            var after = CameraInspectorSupport.PathClipSnapshot.capture(take);
            undoBefore = null;
            CameraInspectorSupport.recordStateChange(
                    CameraPropertyAdapterI18n.tr("gui.director.camera.undo.edit_recorded"),
                    () -> before.restoreTo(take), () -> after.restoreTo(take));
            TimelineCameraController.getInstance().onKeyframeChanged();
        } else if (editing) {
            TimelineCameraController.getInstance().onKeyframePreviewMoved();
        }
        if ((committed || editing) && ownerTrack != null) {
            var model = CameraInspectorSupport.findModel();
            if (model != null && !model.isPlaying() && !model.isScrubbing()) {
                float time = model.getCurrentTime();
                if (time >= take.getStartTime() && time <= take.getEndTime()) {
                    TimelineCameraController.getInstance().previewTrackAt(ownerTrack, time);
                }
            }
        }
        return committed;
    }
}
