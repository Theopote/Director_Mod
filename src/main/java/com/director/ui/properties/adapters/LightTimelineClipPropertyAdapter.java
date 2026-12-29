package com.director.ui.properties.adapters;

import com.director.lighting.*;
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

/** Clip interval, fade-in/out, live effect preview, animation presets, and keyframe controls. */
public final class LightTimelineClipPropertyAdapter implements IPropertyAdapter<LightTimelineClip> {
    private final PointLightPropertyAdapter baseProperties = new PointLightPropertyAdapter();
    private final LightParameterControls animatedControls = new LightParameterControls();
    private LightEffectControls effects = new LightEffectControls();
    private LightTimelineClip effectOwner;
    private com.director.timeline.model.TimelineModel effectModel;
    private LightEffect effectDragBefore;
    private LightTimelineClip resizeOwner;
    private com.director.timeline.model.TimelineModel resizeModel;
    private LightTimelineClip.State resizeBefore;
    private LightTimelineClip fadeOwner;
    private com.director.timeline.model.TimelineModel fadeModel;
    private float fadeInBefore = Float.NaN;
    private float fadeOutBefore = Float.NaN;
    private final LightRigControls rigControls = new LightRigControls();

    // Phase 2.10-D.2 / E.1 (E1-05): Scoped animation presets UI state (editor-only, zero Dirty until applied)
    private LightTimelineClip presetOwner;
    private LightAnimationPresets.Preset selectedPreset = LightAnimationPresets.Preset.FADE_IN;
    private final float[] presetMagnitude = { 60f };
    private final imgui.type.ImBoolean presetReverse = new imgui.type.ImBoolean(false);
    private final imgui.type.ImInt presetInterp = new imgui.type.ImInt(com.director.timeline.model.TimelineInterpolation.SMOOTH.ordinal());
    private final LightPresetConfirmation presetConfirmation = new LightPresetConfirmation();

    public LightTimelineClipPropertyAdapter() {
        PointLightParameterEditing.registerTransactionHook(this::flushPendingTransactions);
    }

    /**
     * D-06 / E1-05: Deterministically commits or reverts any in-flight clip drag transactions
     * and clears stale preset confirmation on selection change, panel hide, lock, deletion,
     * project switch, ESC cancel, Director close, or export.
     */
    public void flushPendingTransactions(boolean revertOnly) {
        presetConfirmation.clear();
        if (resizeBefore != null && resizeOwner != null) {
            var clip = resizeOwner;
            var model = resizeModel;
            var before = resizeBefore;
            resizeBefore = null;
            resizeModel = null;
            boolean valid = !revertOnly && model != null && model == PointLightEditor.model()
                    && LightLifecycle.containsClip(model, clip)
                    && !LightEditContext.isClipEditLocked(model, null, clip)
                    && !com.director.export.video.VideoExportManager.getInstance().isExporting();
            if (valid) {
                var after = clip.captureState();
                if (!before.equals(after)) {
                    TimelineCommandBridge.execute(new StateChangeCommand(model, "Resize light clip",
                            () -> { clip.restoreState(before); PointLightRuntime.invalidateLogicCache(); PointLightRuntime.update(model); },
                            () -> { clip.restoreState(after); PointLightRuntime.invalidateLogicCache(); PointLightRuntime.update(model); }));
                }
            } else {
                clip.restoreState(before);
                PointLightRuntime.invalidateLogicCache();
                if (model != null) PointLightRuntime.update(model);
            }
        }
        if (Float.isFinite(fadeInBefore) && fadeOwner != null) {
            var clip = fadeOwner;
            var model = fadeModel;
            float bIn = fadeInBefore, bOut = fadeOutBefore;
            fadeInBefore = Float.NaN; fadeOutBefore = Float.NaN; fadeModel = null;
            boolean valid = !revertOnly && model != null && model == PointLightEditor.model()
                    && LightLifecycle.containsClip(model, clip)
                    && !LightEditContext.isClipEditLocked(model, null, clip)
                    && !com.director.export.video.VideoExportManager.getInstance().isExporting();
            if (valid) {
                float aIn = clip.fadeIn(), aOut = clip.fadeOut();
                if (Math.abs(aIn - bIn) > 1e-5f || Math.abs(aOut - bOut) > 1e-5f) {
                    TimelineCommandBridge.execute(new StateChangeCommand(model, "Edit light fade",
                            () -> { clip.setFadeIn(bIn); clip.setFadeOut(bOut); PointLightRuntime.invalidateLogicCache(); PointLightRuntime.update(model); },
                            () -> { clip.setFadeIn(aIn); clip.setFadeOut(aOut); PointLightRuntime.invalidateLogicCache(); PointLightRuntime.update(model); }));
                }
            } else {
                clip.setFadeIn(bIn);
                clip.setFadeOut(bOut);
                PointLightRuntime.invalidateLogicCache();
                if (model != null) PointLightRuntime.update(model);
            }
        }
        if (effectDragBefore != null && effectOwner != null) {
            var clip = effectOwner;
            var model = effectModel;
            var beforeEffect = effectDragBefore;
            effectDragBefore = null; effectModel = null;
            boolean valid = !revertOnly && model != null && model == PointLightEditor.model()
                    && LightLifecycle.containsClip(model, clip)
                    && !LightEditContext.isClipEditLocked(model, null, clip)
                    && !com.director.export.video.VideoExportManager.getInstance().isExporting();
            if (valid) {
                var afterEffect = clip.effect();
                if (!beforeEffect.equals(afterEffect)) {
                    TimelineCommandBridge.execute(new StateChangeCommand(model, "Edit light effect",
                            () -> { clip.setEffect(beforeEffect); PointLightRuntime.invalidateLogicCache(); PointLightRuntime.update(model); },
                            () -> { clip.setEffect(afterEffect); PointLightRuntime.invalidateLogicCache(); PointLightRuntime.update(model); }));
                }
            } else {
                clip.setEffect(beforeEffect);
                PointLightRuntime.invalidateLogicCache();
                if (model != null) PointLightRuntime.update(model);
            }
        }
    }

    @Override public String getAdapterName() { return LightsPanel.tr("clip_properties"); }
    @Override public Class<LightTimelineClip> getTargetType() { return LightTimelineClip.class; }

    @Override
    public boolean renderProperties(LightTimelineClip clip) {
        var model = PointLightEditor.model();
        if (model == null) { flushPendingTransactions(true); return false; }
        var track = model.findTrackForClip(clip);
        if (track == null || !LightLifecycle.containsClip(model, clip)) { flushPendingTransactions(true); return false; }
        var base = model.getPointLight(clip.lightId());
        if (base == null) { flushPendingTransactions(true); return false; }
        if (resizeOwner != clip || fadeOwner != clip || effectOwner != clip) {
            PointLightParameterEditing.finishParameterEdits();
            flushPendingTransactions(false);
            resizeOwner = clip;
            fadeOwner = clip;
            effectOwner = clip;
            effects = new LightEffectControls();
        }
        if (presetOwner != clip) {
            presetOwner = clip;
            presetConfirmation.clear();
        }
        boolean exporting = com.director.export.video.VideoExportManager.getInstance().isExporting();
        boolean gizmoDragging = com.director.client.gizmo.GizmoManager.get().isDraggingHandle();
        boolean groupLocked = LightEditContext.isLightGroupLocked(model, base);
        boolean locked = track.isLocked() || groupLocked || exporting || gizmoDragging;
        if (locked) {
            flushPendingTransactions(true);
        }

        float curTime = model.getCurrentTime();
        var editCtx = LightEditContext.resolveEditContext(model, clip.lightId(), clip, curTime, 1);

        UITheme.title(Icons.LIGHTBULB + " " + base.name());
        LightParameterControls.renderEditContextLine(editCtx);
        if (locked) {
            com.director.ui.feedback.InlineNotice.drawReason(track.isLocked() ? LightsPanel.tr("track_locked_reason")
                    : groupLocked ? LightsPanel.tr("group_locked_reason")
                    : exporting ? LightsPanel.tr("exporting_locked")
                    : LightsPanel.tr("gizmo_dragging_reason"));
        }

        boolean timingOpen = Card.begin("light.clip.timing", LightsPanel.tr("clip_properties"));
        try {
            if (timingOpen) {
                ImGui.beginDisabled(locked);
                try {
                    float[] start = {clip.getStartTime()}, end = {clip.getEndTime()};
                    PropertyRow.field(LightsPanel.tr("start"));
                    boolean startChanged = ImGui.dragFloat("##light_start", start, .01f, 0f, Math.max(0f, clip.getEndTime() - .05f), "%.2fs");
                    boolean rangeDeactivated = ImGui.isItemDeactivatedAfterEdit();
                    PropertyRow.field(LightsPanel.tr("end"));
                    boolean endChanged = ImGui.dragFloat("##light_end", end, .01f, clip.getStartTime() + .05f, Math.max(clip.getStartTime() + 1f, 10000f), "%.2fs");
                    rangeDeactivated |= ImGui.isItemDeactivatedAfterEdit();
                    boolean changed = startChanged || endChanged;
                    if (changed && Float.isFinite(start[0]) && Float.isFinite(end[0]) && start[0] >= 0 && end[0] >= start[0] + .05f) {
                        PointLightParameterEditing.finishParameterEdits();
                        if (resizeBefore == null) {
                            resizeBefore = clip.captureState();
                            resizeModel = model;
                        }
                        clip.setTimeRange(start[0], end[0]);
                        PointLightRuntime.invalidateLogicCache();
                        PointLightRuntime.update(model);
                    }
                    if (rangeDeactivated && resizeBefore != null) {
                        flushPendingTransactions(false);
                    }

                    // Fade In / Fade Out controls (live preview + single atomic Undo + right-click reset to 0s)
                    float maxFade = Math.max(0.1f, clip.getLength());
                    float[] fadeInArr = { clip.fadeIn() };
                    float[] fadeOutArr = { clip.fadeOut() };
                    boolean fadeChanged = false;
                    boolean fadeCommit = false;
                    PropertyRow.field(LightsPanel.tr("fade_in"));
                    fadeChanged |= ImGui.dragFloat("##light_fade_in", fadeInArr, 0.02f, 0f, maxFade, "%.2fs");
                    fadeCommit |= ImGui.isItemDeactivatedAfterEdit();
                    if (!locked && LightParameterControls.resetOnRightClick(fadeInArr, 0f)) { fadeChanged = true; fadeCommit = true; }
                    PropertyRow.field(LightsPanel.tr("fade_out"));
                    fadeChanged |= ImGui.dragFloat("##light_fade_out", fadeOutArr, 0.02f, 0f, maxFade, "%.2fs");
                    fadeCommit |= ImGui.isItemDeactivatedAfterEdit();
                    if (!locked && LightParameterControls.resetOnRightClick(fadeOutArr, 0f)) { fadeChanged = true; fadeCommit = true; }
                    if (fadeChanged && !locked && Float.isFinite(fadeInArr[0]) && Float.isFinite(fadeOutArr[0])) {
                        PointLightParameterEditing.finishParameterEdits();
                        if (!Float.isFinite(fadeInBefore)) {
                            fadeInBefore = clip.fadeIn();
                            fadeOutBefore = clip.fadeOut();
                            fadeModel = model;
                        }
                        clip.setFadeIn(Math.max(0f, Math.min(maxFade, fadeInArr[0])));
                        clip.setFadeOut(Math.max(0f, Math.min(maxFade, fadeOutArr[0])));
                        PointLightRuntime.invalidateLogicCache();
                        PointLightRuntime.update(model);
                    }
                    if (fadeCommit && Float.isFinite(fadeInBefore)) {
                        flushPendingTransactions(false);
                    }
                    if (clip.turnOn() != null && clip.fadeIn() > 1e-5f) {
                        ImGui.textDisabled(LightsPanel.tr("fade_stagger_stack_hint"));
                    }

                    if (clip.turnOn() != null) {
                        ImGui.textWrapped(LightsPanel.tr("turn_on_time", clip.turnOn().start(), clip.turnOn().end()));
                        if (ImGui.button(LightsPanel.tr("clear_clip_turn_on"))) {
                            PointLightParameterEditing.finish();
                            TimelineCommandBridge.execute(StaggerLightCommand.clear(model,
                                    java.util.List.of(new StaggerLightCommand.Target(clip, base))));
                        }
                    }
                } finally {
                    ImGui.endDisabled();
                }

                float time = model.getCurrentTime();
                boolean outsideClip = time < clip.getStartTime() || time > clip.getEndTime();
                var existingKey = outsideClip ? null : clip.findKeyframeAt(time, 1e-4f);
                ImGui.beginDisabled(locked || outsideClip);
                try {
                    String keyBtnLabel = existingKey != null
                            ? (LightsPanel.tr("select_current_key") + "##light_add_key")
                            : (LightsPanel.tr("add_key") + "##light_add_key");
                    if (ImGui.button(keyBtnLabel, -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                        PointLightParameterEditing.finish();
                        var key = existingKey;
                        if (key == null) {
                            key = new LightKeyframe(time, clip.sample(base, time));
                            TimelineCommandBridge.execute(new AddClipKeyframeCommand(model, track, clip, key));
                            PointLightRuntime.invalidateLogicCache();
                            PointLightRuntime.update(model);
                        }
                        model.setPlaying(false);
                        model.selectItem(key, false);
                        com.director.core.DirectorServices.get().uiSelection().setSelection(SelectionType.KEYFRAME, key);
                    }
                    if (outsideClip && !locked && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                        ImGui.setTooltip(LightsPanel.tr("move_playhead_into_clip", clip.getStartTime(), clip.getEndTime()));
                    }
                } finally {
                    ImGui.endDisabled();
                }
            }
        } finally {
            Card.end();
        }

        renderAnimationPresetsCard(model, track, clip, base, locked);

        boolean hasEffect = clip.effect().mode() != LightEffect.Mode.NONE;
        boolean effectOpen = Card.begin("light.clip.effect", LightsPanel.tr("effect_mode"), hasEffect);
        try {
            if (effectOpen) {
                ImGui.beginDisabled(locked);
                try {
                    ImGui.pushID(System.identityHashCode(clip));
                    try {
                        effects.renderLive(clip.effect(), locked,
                                nextEffect -> {
                                    PointLightParameterEditing.finishParameterEdits();
                                    if (effectDragBefore == null) {
                                        effectDragBefore = clip.effect();
                                        effectModel = model;
                                    }
                                    if (!nextEffect.equals(clip.effect())) {
                                        clip.setEffect(nextEffect);
                                        PointLightRuntime.invalidateLogicCache();
                                        PointLightRuntime.update(model);
                                    }
                                },
                                () -> flushPendingTransactions(false));
                    } finally {
                        ImGui.popID();
                    }
                } finally {
                    ImGui.endDisabled();
                }
            }
        } finally {
            Card.end();
        }

        if (editCtx.context() == LightEditContext.EditContext.UNKEYED_CLIP_BASE) {
            ImGui.textWrapped(LightsPanel.tr("base_hint"));
            baseProperties.renderBaseCards(model, base, locked);
        } else {
            boolean liveOpen = Card.begin("light.clip.live_params", LightsPanel.tr("live_params_auto_key"));
            try {
                if (liveOpen) {
                    if (editCtx.context() == LightEditContext.EditContext.ANIMATED_CLIP_AUTO_KEY) {
                        PointLight sampled = clip.sample(base, curTime);
                        PointLight liveSample = sampled
                                .withRig(base.rig().withCone(sampled.rig().angle(), sampled.rig().softness()))
                                .inGroup(base.group());
                        animatedControls.render(liveSample, locked,
                                val -> PointLightParameterEditing.previewAutoKey(model, track, clip, curTime, val),
                                PointLightParameterEditing::finishParameterEdits);
                    } else {
                        ImGui.textDisabled(LightsPanel.tr("move_playhead_auto_key_hint"));
                    }
                }
            } finally {
                Card.end();
            }

            var keys = clip.getClipKeyframes();
            boolean keysOpen = Card.begin("light.clip.keys", LightsPanel.tr("keyframes_count", keys.size()));
            try {
                if (keysOpen) {
                    ImGui.textWrapped(LightsPanel.tr("animation_hint"));
                    // Snapshot keys before iterating so PointLightParameterEditing.finish() cannot trigger CME mid-loop
                    var keySnapshot = java.util.List.copyOf(keys);
                    boolean scrollKeys = keySnapshot.size() > 5;
                    if (scrollKeys) {
                        boolean childOpen = ImGui.beginChild("##light_clip_keys_scroll", 0f, UITheme.scaled(160f), true);
                        try {
                            if (childOpen) {
                                renderKeyframeListRows(model, keySnapshot);
                            }
                        } finally {
                            ImGui.endChild();
                        }
                    } else {
                        renderKeyframeListRows(model, keySnapshot);
                    }
                }
            } finally {
                Card.end();
            }

            boolean rigOpen = Card.begin("light.clip.rig", LightsPanel.tr("rig_and_binding"), false);
            try {
                if (rigOpen) {
                    rigControls.render(base, locked);
                }
            } finally {
                Card.end();
            }
        }
        return false;
    }

    private static void renderKeyframeListRows(
            com.director.timeline.model.TimelineModel model,
            java.util.List<?> keySnapshot) {
        for (var item : keySnapshot) {
            if (!(item instanceof LightKeyframe key)) continue;
            ImGui.pushID(key.getId().toString());
            try {
                String label = String.format(java.util.Locale.ROOT, "%.3f s · %s %.2f",
                        key.getTime(), LightsPanel.tr("brightness"), key.value().brightness());
                if (ImGui.selectable(label, model.isSelected(key))) {
                    PointLightParameterEditing.finish();
                    model.setPlaying(false);
                    model.setCurrentTime(key.getTime());
                    model.selectItem(key, false);
                    com.director.core.DirectorServices.get().uiSelection().setSelection(SelectionType.KEYFRAME, key);
                    PointLightRuntime.update(model);
                }
            } finally {
                ImGui.popID();
            }
        }
    }

    private void renderAnimationPresetsCard(
            com.director.timeline.model.TimelineModel model,
            com.director.timeline.model.TimelineTrack track,
            LightTimelineClip clip,
            PointLight base,
            boolean locked) {
        boolean cardOpen = Card.begin("light.clip.presets", LightsPanel.tr("presets"), false);
        try {
            if (!cardOpen) return;
            ImGui.beginDisabled(locked);
            try {
                var applicable = LightAnimationPresets.applicablePresets(base);
                if (!applicable.contains(selectedPreset)) {
                    selectedPreset = applicable.getFirst();
                    presetMagnitude[0] = selectedPreset.defaultMagnitude();
                    presetReverse.set(false);
                    presetConfirmation.clear();
                }
                String[] presetLabels = applicable.stream()
                        .map(p -> LightsPanel.tr(p.langKey()))
                        .toArray(String[]::new);
                imgui.type.ImInt presetIdx = new imgui.type.ImInt(Math.max(0, applicable.indexOf(selectedPreset)));
                PropertyRow.field(LightsPanel.tr("preset_select"));
                if (ImGui.combo("##light_preset_select", presetIdx, presetLabels)) {
                    int picked = Math.max(0, Math.min(presetIdx.get(), applicable.size() - 1));
                    LightAnimationPresets.Preset nextPreset = applicable.get(picked);
                    if (nextPreset != selectedPreset) {
                        selectedPreset = nextPreset;
                        presetMagnitude[0] = selectedPreset.defaultMagnitude();
                        presetReverse.set(false);
                        presetConfirmation.clear();
                    }
                }

                if (selectedPreset.modifiesKeyframes()) {
                    PropertyRow.field(LightsPanel.tr("preset_magnitude"));
                    ImGui.sliderFloat("##light_preset_mag", presetMagnitude,
                            selectedPreset.minMagnitude(), selectedPreset.maxMagnitude(), "%.0f°");
                    if (!locked) {
                        LightParameterControls.resetOnRightClick(presetMagnitude, selectedPreset.defaultMagnitude());
                    }

                    if (selectedPreset.supportsReverse()) {
                        PropertyRow.label(LightsPanel.tr("preset_reverse"));
                        ImGui.checkbox("##light_preset_rev", presetReverse);
                    }

                    var modes = com.director.timeline.model.TimelineInterpolation.values();
                    String[] modeLabels = java.util.Arrays.stream(modes)
                            .map(com.director.timeline.model.TimelineInterpolation::getDisplayName)
                            .toArray(String[]::new);
                    PropertyRow.field(LightsPanel.tr("interpolation"));
                    ImGui.combo("##light_preset_interp", presetInterp, modeLabels);
                }

                float btnH = UITheme.Spacing.BUTTON_HEIGHT;
                float spx = ImGui.getStyle().getItemSpacing().x;
                float halfW = Math.max(UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
                var modes = com.director.timeline.model.TimelineInterpolation.values();
                var interp = modes[Math.max(0, Math.min(presetInterp.get(), modes.length - 1))];
                var options = new LightAnimationPresets.Options(presetMagnitude[0], presetReverse.get(), interp);

                boolean confirmValid = presetConfirmation.isValidFor(model, clip, selectedPreset, options);
                if (!confirmValid) {
                    if (ImGui.button(LightsPanel.tr("preset_apply") + "##light_preset_apply", -1f, btnH)) {
                        var res = LightAnimationPresets.apply(model, track, clip, selectedPreset, options, false);
                        if (res == LightAnimationPresets.ApplyResult.REQUIRES_CONFIRMATION) {
                            presetConfirmation.arm(model, clip, selectedPreset, options);
                        }
                    }
                } else {
                    ImGui.textWrapped(LightsPanel.tr("preset_replace_warning", clip.getClipKeyframes().size()));
                    float[] warn = UITheme.toFloatArrayPublic(UITheme.Semantic.WARNING);
                    ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, warn[0], warn[1], warn[2], warn[3]);
                    try {
                        if (ImGui.button(LightsPanel.tr("preset_confirm_replace") + "##light_preset_ok", halfW, btnH)) {
                            if (presetConfirmation.isValidFor(model, clip, selectedPreset, options)) {
                                LightAnimationPresets.apply(model, track, clip, selectedPreset, options, true);
                            }
                            presetConfirmation.clear();
                        }
                    } finally {
                        ImGui.popStyleColor();
                    }
                    ImGui.sameLine();
                    if (ImGui.button(LightsPanel.tr("preset_cancel") + "##light_preset_cancel", halfW, btnH)) {
                        presetConfirmation.clear();
                    }
                }
            } finally {
                ImGui.endDisabled();
            }
        } finally {
            Card.end();
        }
    }
}
