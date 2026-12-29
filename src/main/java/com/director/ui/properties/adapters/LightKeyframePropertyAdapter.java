package com.director.ui.properties.adapters;

import com.director.lighting.*;
import com.director.timeline.model.TimelineInterpolation;
import com.director.ui.lighting.*;
import com.director.ui.panels.LightsPanel;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.selection.SelectionType;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.commands.*;
import imgui.ImGui;
import imgui.type.ImInt;

import java.util.Comparator;
import java.util.List;

public final class LightKeyframePropertyAdapter implements IPropertyAdapter<LightKeyframe> {
    private final LightParameterControls controls = new LightParameterControls();
    private LightKeyframe dragKey;
    private LightTimelineClip dragClip;
    private com.director.timeline.model.TimelineTrack dragTrack;
    private com.director.timeline.model.TimelineModel dragModel;
    private float dragStartTime = Float.NaN;

    public LightKeyframePropertyAdapter() {
        PointLightParameterEditing.registerTransactionHook(this::flushPendingTimeDrag);
    }

    /** D-06: Deterministically commits or reverts an in-flight keyframe time drag. */
    public void flushPendingTimeDrag(boolean revertOnly) {
        if (!Float.isFinite(dragStartTime) || dragKey == null) return;
        LightKeyframe key = dragKey;
        LightTimelineClip clip = dragClip;
        var track = dragTrack;
        var model = dragModel;
        float fromTime = dragStartTime;
        dragStartTime = Float.NaN;
        dragClip = null; dragTrack = null; dragModel = null;
        float toTime = key.getTime();
        boolean valid = !revertOnly && model != null && model == PointLightEditor.model()
                && clip != null && LightLifecycle.containsClip(model, clip)
                && clip.getClipKeyframes().contains(key)
                && !LightEditContext.isClipEditLocked(model, track, clip)
                && !com.director.export.video.VideoExportManager.getInstance().isExporting();
        if (valid && Math.abs(toTime - fromTime) > 1e-5f) {
            key.setTime(fromTime);
            TimelineCommandBridge.execute(new MoveClipKeyframeCommand(model, track, clip, key, fromTime, toTime));
            PointLightRuntime.invalidateLogicCache();
            PointLightRuntime.update(model);
        } else {
            key.setTime(fromTime);
            PointLightRuntime.invalidateLogicCache();
            if (model != null) PointLightRuntime.update(model);
        }
    }

    @Override public String getAdapterName() { return LightsPanel.tr("key_properties"); }
    @Override public Class<LightKeyframe> getTargetType() { return LightKeyframe.class; }

    @Override
    public boolean renderProperties(LightKeyframe key) {
        var model = PointLightEditor.model();
        if (model == null) { flushPendingTimeDrag(true); return false; }
        LightTimelineClip owner = null;
        for (var track : model.getTracks()) {
            for (var clip : track.getClips()) {
                if (clip instanceof LightTimelineClip light && light.getClipKeyframes().contains(key)) {
                    owner = light;
                }
            }
        }
        if (owner == null) { PointLightParameterEditing.finish(); flushPendingTimeDrag(true); dragKey = null; return false; }
        var clip = owner;
        var track = model.findTrackForClip(clip);
        if (track == null) { PointLightParameterEditing.finish(); flushPendingTimeDrag(true); return false; }
        if (dragKey != key) {
            PointLightParameterEditing.finishParameterEdits();
            flushPendingTimeDrag(false);
            dragKey = key;
        }
        var sceneLight = model.getPointLight(key.value().id());
        boolean exporting = com.director.export.video.VideoExportManager.getInstance().isExporting();
        boolean gizmoDragging = com.director.client.gizmo.GizmoManager.get().isDraggingHandle();
        boolean groupLocked = sceneLight != null && LightEditContext.isLightGroupLocked(model, sceneLight);
        boolean locked = track.isLocked() || groupLocked || exporting || gizmoDragging;
        if (locked) flushPendingTimeDrag(true);

        var editCtx = LightEditContext.resolveEditContext(model, key.value().id(), key, model.getCurrentTime(), 1);
        UITheme.title(Icons.LIGHTBULB + " " + getAdapterName());
        LightParameterControls.renderEditContextLine(editCtx);
        if (locked) {
            com.director.ui.feedback.InlineNotice.drawReason(track.isLocked() ? LightsPanel.tr("track_locked_reason")
                    : groupLocked ? LightsPanel.tr("group_locked_reason")
                    : exporting ? LightsPanel.tr("exporting_locked")
                    : LightsPanel.tr("gizmo_dragging_reason"));
        }

        boolean deleted = false;
        boolean timingOpen = Card.begin("light.keyframe.timing", LightsPanel.tr("key_properties"));
        try {
            if (timingOpen) {
                ImGui.textWrapped(LightsPanel.tr("key_hint"));

                // Prev / Next keyframe navigation + Delete keyframe
                List<LightKeyframe> sortedKeys = clip.getClipKeyframes().stream()
                        .filter(k -> k instanceof LightKeyframe)
                        .map(k -> (LightKeyframe) k)
                        .sorted(Comparator.comparing(LightKeyframe::getTime))
                        .toList();
                int curIdx = sortedKeys.indexOf(key);
                float spx = ImGui.getStyle().getItemSpacing().x;
                float btnW = Math.max(UITheme.scaled(48f), (ImGui.getContentRegionAvailX() - spx * 2f) / 3f);
                float btnH = UITheme.Spacing.BUTTON_HEIGHT;

                ImGui.beginDisabled(curIdx <= 0);
                try {
                    if (ImGui.button(LightsPanel.tr("prev_keyframe") + "##light_kf_prev", btnW, btnH) && curIdx > 0) {
                        selectKeyframe(model, sortedKeys.get(curIdx - 1));
                    }
                } finally {
                    ImGui.endDisabled();
                }
                ImGui.sameLine();
                ImGui.beginDisabled(curIdx < 0 || curIdx >= sortedKeys.size() - 1);
                try {
                    if (ImGui.button(LightsPanel.tr("next_keyframe") + "##light_kf_next", btnW, btnH) && curIdx >= 0 && curIdx < sortedKeys.size() - 1) {
                        selectKeyframe(model, sortedKeys.get(curIdx + 1));
                    }
                } finally {
                    ImGui.endDisabled();
                }
                ImGui.sameLine();
                ImGui.beginDisabled(locked);
                try {
                    if (ImGui.button(LightsPanel.tr("delete_keyframe") + "##light_kf_del", btnW, btnH)) {
                        PointLightParameterEditing.finish();
                        TimelineCommandBridge.execute(new RemoveClipKeyframeCommand(model, track, clip, key));
                        PointLightRuntime.invalidateLogicCache();
                        PointLightRuntime.update(model);
                        model.selectItem(clip, false);
                        com.director.core.DirectorServices.get().uiSelection().setSelection(SelectionType.CLIP, clip);
                        deleted = true;
                    }
                } finally {
                    ImGui.endDisabled();
                }

                if (!deleted) {
                    ImGui.beginDisabled(locked);
                    try {
                        float[] time = {key.getTime()};
                        PropertyRow.field(LightsPanel.tr("time"));
                        if (ImGui.dragFloat("##light_time", time, .01f, clip.getStartTime(), clip.getEndTime(), "%.2fs") && Float.isFinite(time[0])) {
                            PointLightParameterEditing.finishParameterEdits();
                            if (!Float.isFinite(dragStartTime)) {
                                dragStartTime = key.getTime();
                                dragClip = clip;
                                dragTrack = track;
                                dragModel = model;
                            }
                            float clamped = Math.max(clip.getStartTime(), Math.min(clip.getEndTime(), time[0]));
                            key.setTime(clamped);
                            PointLightRuntime.invalidateLogicCache();
                            PointLightRuntime.update(model);
                        }
                        if (ImGui.isItemDeactivatedAfterEdit() && Float.isFinite(dragStartTime)) {
                            flushPendingTimeDrag(false);
                        }
                        var modes = TimelineInterpolation.values();
                        String[] labels = java.util.Arrays.stream(modes).map(TimelineInterpolation::getDisplayName).toArray(String[]::new);
                        var mode = new ImInt(key.getInterpolation().ordinal());
                        PropertyRow.field(LightsPanel.tr("interpolation"));
                        if (ImGui.combo("##light_interpolation", mode, labels)) {
                            PointLightParameterEditing.finish();
                            TimelineCommandBridge.execute(new ChangeClipKeyframeInterpolationCommand(model, track, clip, key, modes[mode.get()]));
                            PointLightRuntime.invalidateLogicCache();
                            PointLightRuntime.update(model);
                        }
                        ImGui.textWrapped(LightsPanel.tr("transition_hint"));
                    } finally {
                        ImGui.endDisabled();
                    }
                }
            }
        } finally {
            Card.end();
        }
        if (deleted) return false;

        var editable = sceneLight == null
                ? key.value()
                : key.value()
                        .withRig(sceneLight.rig().withCone(key.value().rig().angle(), key.value().rig().softness()))
                        .inGroup(sceneLight.group());
        boolean paramsOpen = Card.begin("light.keyframe.params", LightsPanel.tr("properties"));
        try {
            if (paramsOpen) {
                controls.render(editable, locked,
                        value -> PointLightParameterEditing.previewKey(model, clip, key, value),
                        PointLightParameterEditing::finishParameterEdits);
            }
        } finally {
            Card.end();
        }
        return false;
    }

    private static void selectKeyframe(com.director.timeline.model.TimelineModel model, LightKeyframe target) {
        PointLightParameterEditing.finish();
        model.setPlaying(false);
        model.setCurrentTime(target.getTime());
        model.selectItem(target, false);
        com.director.core.DirectorServices.get().uiSelection().setSelection(SelectionType.KEYFRAME, target);
        PointLightRuntime.update(model);
    }
}
