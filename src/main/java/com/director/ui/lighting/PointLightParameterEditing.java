package com.director.ui.lighting;

import com.director.core.DirectorServices;
import com.director.lighting.LightKeyframe;
import com.director.lighting.LightLifecycle;
import com.director.lighting.LightTimelineClip;
import com.director.lighting.PointLight;
import com.director.lighting.PointLightRuntime;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.ui.selection.SelectionType;

/** Shared gesture boundary for panel hiding, selection changes and Gizmo handoff. */
public final class PointLightParameterEditing {
    private static PointLightParameterEdit pending;
    private static java.util.function.BiConsumer<PointLight,PointLight> record;

    // Pending auto-keyed gesture (creates a new LightKeyframe at playhead on first drag, commits one atomic Undo on release)
    private static TimelineModel autoModel;
    private static TimelineTrack autoTrack;
    private static LightTimelineClip autoClip;
    private static LightKeyframe autoKey;
    private static float autoTime = Float.NaN;

    private PointLightParameterEditing() {}

    public static void previewKey(TimelineModel model, LightTimelineClip clip, LightKeyframe key, PointLight value) {
        if (autoKey != null && autoKey != key) finish();
        if (pending != null && !pending.belongsToKey(model, key)) finish();
        if (pending == null) {
            pending = new PointLightParameterEdit(model, clip, key);
            record = (before, after) -> com.director.ui.timeline.commands.TimelineCommandBridge.execute(
                new com.director.ui.timeline.commands.StateChangeCommand(model, "Edit light keyframe",
                    () -> { key.setValue(before); PointLightRuntime.invalidateLogicCache(); PointLightRuntime.update(model); },
                    () -> { key.setValue(after); PointLightRuntime.invalidateLogicCache(); PointLightRuntime.update(model); }));
        }
        if (pending.preview(value)) { PointLightRuntime.invalidateLogicCache(); PointLightRuntime.update(model); }
    }

    /**
     * Auto-keys an animated light clip at {@code time}:
     * - If a keyframe already exists at {@code time}, updates it via {@link #previewKey}.
     * - Otherwise inserts a new {@link LightKeyframe} at {@code time} and commits creation + final value as one atomic Undo.
     */
    public static void previewAutoKey(
            TimelineModel model, TimelineTrack track, LightTimelineClip clip, float time, PointLight value) {
        if (model == null || track == null || clip == null || value == null || track.isLocked()) return;
        if (!Float.isFinite(time) || time < clip.getStartTime() || time > clip.getEndTime()) return;
        if (autoKey != null && autoModel == model && autoClip == clip && Math.abs(autoTime - time) <= 1e-4f
                && clip.getClipKeyframes().contains(autoKey)) {
            autoKey.setValue(value);
            PointLightRuntime.invalidateLogicCache();
            PointLightRuntime.update(model);
            return;
        }
        finish();
        var existing = clip.findKeyframeAt(time, 1e-4f);
        if (existing instanceof LightKeyframe lk) {
            previewKey(model, clip, lk, value);
            return;
        }
        LightKeyframe created = new LightKeyframe(time, value);
        clip.addKeyframe(created);
        autoModel = model;
        autoTrack = track;
        autoClip = clip;
        autoKey = created;
        autoTime = time;
        PointLightRuntime.invalidateLogicCache();
        PointLightRuntime.update(model);
    }

    public static void preview(TimelineModel model, PointLight light) {
        if (autoKey != null) finish();
        if (pending != null && !pending.belongsTo(model, light.id())) finish();
        if (pending == null) {
            PointLight current = model.getPointLight(light.id());
            if (current == null) return;
            pending = new PointLightParameterEdit(model, current);
            record = (before, after) -> PointLightEditor.change(model, before, after);
        }
        if (pending.preview(light)) PointLightRuntime.update(model);
    }

    private static TimelineModel safeCurrentModel() {
        try {
            return PointLightEditor.model();
        } catch (IllegalStateException ignored) {
            return null;
        }
    }

    public static void finish() {
        TimelineModel activeModel = safeCurrentModel();
        if (autoKey != null) {
            TimelineModel m = autoModel;
            LightTimelineClip c = autoClip;
            LightKeyframe k = autoKey;
            autoModel = null; autoTrack = null; autoClip = null; autoKey = null; autoTime = Float.NaN;
            if (m != null && m == activeModel && LightLifecycle.containsClip(m, c)
                    && c.getClipKeyframes().contains(k)) {
                PointLight finalVal = k.value();
                // Remove transient key before executing atomic undoable command so Undo removes it cleanly
                c.removeKeyframe(k.getId());
                com.director.ui.timeline.commands.TimelineCommandBridge.execute(
                        new com.director.ui.timeline.commands.StateChangeCommand(m, "Auto-key light",
                                () -> {
                                    c.removeKeyframe(k.getId());
                                    clearStaleKeyframeSelection(k);
                                    PointLightRuntime.invalidateLogicCache();
                                    PointLightRuntime.update(m);
                                },
                                () -> {
                                    k.setValue(finalVal);
                                    c.addKeyframe(k);
                                    PointLightRuntime.invalidateLogicCache();
                                    PointLightRuntime.update(m);
                                }));
                m.selectItem(k, false);
                DirectorServices.get().uiSelection().setSelection(SelectionType.KEYFRAME, k);
            }
        }
        PointLightParameterEdit edit = pending;
        var recorder = record;
        pending = null; record = null;
        if (edit != null && edit.model() == activeModel)
            edit.commit(recorder);
    }

    static void clearStaleKeyframeSelection(LightKeyframe removedKey) {
        if (removedKey != null && DirectorServices.isInitialized()) {
            var uiSel = DirectorServices.get().uiSelection();
            if (uiSel.getSelectionPayload() == removedKey) {
                uiSel.clearSelection();
            }
        }
    }
}
