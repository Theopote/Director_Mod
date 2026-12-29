package com.director.ui.properties.adapters;
import com.director.lighting.*;
import com.director.ui.lighting.*;
import com.director.ui.panels.LightsPanel;
import com.director.ui.properties.Card;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.commands.*;
import com.director.ui.selection.SelectionType;
import imgui.ImGui;
/** Clip interval, fade-in/out, live effect preview, and keyframe controls. */
public final class LightTimelineClipPropertyAdapter implements IPropertyAdapter<LightTimelineClip> {
    private final PointLightPropertyAdapter baseProperties=new PointLightPropertyAdapter();
    private final LightParameterControls animatedControls=new LightParameterControls();
    private LightEffectControls effects=new LightEffectControls();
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
    private final LightRigControls rigControls=new LightRigControls();
    // Phase 2.10-D.2: Compact animation presets UI state (editor-only, zero Dirty until applied)
    private LightTimelineClip presetOwner;
    private LightAnimationPresets.Preset selectedPreset = LightAnimationPresets.Preset.FADE_IN;
    private final float[] presetMagnitude = { 60f };
    private final imgui.type.ImBoolean presetReverse = new imgui.type.ImBoolean(false);
    private final imgui.type.ImInt presetInterp = new imgui.type.ImInt(com.director.timeline.model.TimelineInterpolation.SMOOTH.ordinal());
    private boolean confirmPresetReplace;

    public LightTimelineClipPropertyAdapter() {
        PointLightParameterEditing.registerTransactionHook(this::flushPendingTransactions);
    }

    /**
     * D-06: Deterministically commits or reverts any in-flight clip drag transactions
     * on selection change, panel hide, lock, deletion, project switch, ESC cancel, or export.
     */
    public void flushPendingTransactions(boolean revertOnly) {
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

    @Override public String getAdapterName() {return LightsPanel.tr("clip_properties");}
    @Override public Class<LightTimelineClip> getTargetType() {return LightTimelineClip.class;}
    @Override public boolean renderProperties(LightTimelineClip clip) {
        var model=PointLightEditor.model();if(model==null) { flushPendingTransactions(true); return false; }
        var track=model.findTrackForClip(clip);if(track==null || !LightLifecycle.containsClip(model,clip)) { flushPendingTransactions(true); return false; }
        var base=model.getPointLight(clip.lightId());if(base==null) { flushPendingTransactions(true); return false; }
        if (resizeOwner != clip || fadeOwner != clip || effectOwner != clip) {
            flushPendingTransactions(false);
            resizeOwner = clip;
            fadeOwner = clip;
            effectOwner = clip;
            effects = new LightEffectControls();
        }
        if (presetOwner != clip) {
            presetOwner = clip;
            confirmPresetReplace = false;
        }
        boolean exporting = com.director.export.video.VideoExportManager.getInstance().isExporting();
        boolean groupLocked = LightEditContext.isLightGroupLocked(model, base);
        boolean locked = track.isLocked() || groupLocked || exporting;
        if (locked) {
            flushPendingTransactions(true);
            confirmPresetReplace = false;
        }
        UITheme.title(Icons.LIGHTBULB + " " + base.name());
        if (locked) {
            com.director.ui.feedback.InlineNotice.drawReason(track.isLocked() ? "灯光轨道已锁定，当前不可编辑"
                    : groupLocked ? "所属灯光分组已锁定，当前不可编辑"
                    : "视频导出进行中，当前不可编辑");
        }

        if (Card.begin("light.clip.timing", LightsPanel.tr("clip_properties"))) {
            ImGui.beginDisabled(locked);
            float[] start={clip.getStartTime()},end={clip.getEndTime()};
            PropertyRow.field(LightsPanel.tr("start"));
            boolean startChanged=ImGui.dragFloat("##light_start",start,.01f,0f,Math.max(0f,clip.getEndTime()-.05f),"%.2fs");
            boolean rangeDeactivated = ImGui.isItemDeactivatedAfterEdit();
            PropertyRow.field(LightsPanel.tr("end"));
            boolean endChanged=ImGui.dragFloat("##light_end",end,.01f,clip.getStartTime()+.05f,Math.max(clip.getStartTime()+1f,10000f),"%.2fs");
            rangeDeactivated |= ImGui.isItemDeactivatedAfterEdit();
            boolean changed = startChanged || endChanged;
            if(changed && Float.isFinite(start[0]) && Float.isFinite(end[0]) && start[0]>=0 && end[0]>=start[0]+.05f) {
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
            PropertyRow.field("淡入时长");
            fadeChanged |= ImGui.dragFloat("##light_fade_in", fadeInArr, 0.02f, 0f, maxFade, "%.2fs");
            fadeCommit |= ImGui.isItemDeactivatedAfterEdit();
            if (!locked && LightParameterControls.resetOnRightClick(fadeInArr, 0f)) { fadeChanged = true; fadeCommit = true; }
            PropertyRow.field("淡出时长");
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
                ImGui.textDisabled("提示：当前同时启用了错峰渐亮与淡入，两者亮度会叠加。");
            }

            if (clip.turnOn() != null) {
                ImGui.textWrapped(LightsPanel.tr("turn_on_time", clip.turnOn().start(), clip.turnOn().end()));
                if (ImGui.button(LightsPanel.tr("clear_clip_turn_on"))) {
                    PointLightParameterEditing.finish();
                    TimelineCommandBridge.execute(StaggerLightCommand.clear(model,
                            java.util.List.of(new StaggerLightCommand.Target(clip, base))));
                }
            }
            ImGui.endDisabled();
            float time=model.getCurrentTime();
            boolean outsideClip = time < clip.getStartTime() || time > clip.getEndTime();
            var existingKey = outsideClip ? null : clip.findKeyframeAt(time, 1e-4f);
            ImGui.beginDisabled(locked || outsideClip);
            String keyBtnLabel = existingKey != null ? "选中当前时间关键帧##light_add_key" : (LightsPanel.tr("add_key") + "##light_add_key");
            if(ImGui.button(keyBtnLabel, -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                PointLightParameterEditing.finish();
                var key = existingKey;
                if(key==null) {
                    key=new LightKeyframe(time,clip.sample(base,time));
                    TimelineCommandBridge.execute(new AddClipKeyframeCommand(model,track,clip,key));
                    PointLightRuntime.invalidateLogicCache();
                    PointLightRuntime.update(model);
                }
                model.setPlaying(false);model.selectItem(key,false);
                com.director.core.DirectorServices.get().uiSelection().setSelection(SelectionType.KEYFRAME,key);
            }
            if (outsideClip && !locked && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(String.format(java.util.Locale.ROOT, "请先将播放头移动到片段时间范围内 (%.2fs–%.2fs)", clip.getStartTime(), clip.getEndTime()));
            }
            ImGui.endDisabled();
        }
        Card.end();

        renderAnimationPresetsCard(model, track, clip, base, locked);

        boolean hasEffect = clip.effect().mode() != LightEffect.Mode.NONE;
        if (Card.begin("light.clip.effect", LightsPanel.tr("effect_mode"), hasEffect)) {
            ImGui.beginDisabled(locked);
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
                ImGui.endDisabled();
            }
        }
        Card.end();

        var keys=clip.getClipKeyframes();
        if(keys.isEmpty()) {
            ImGui.textWrapped(LightsPanel.tr("base_hint"));
            ImGui.beginDisabled(locked);
            baseProperties.renderProperties(base);
            ImGui.endDisabled();
        } else {
            float curTime = model.getCurrentTime();
            boolean insideClip = curTime >= clip.getStartTime() && curTime <= clip.getEndTime();
            if (Card.begin("light.clip.live_params", "当前时间参数（自动打帧）")) {
                if (insideClip) {
                    PointLight sampled = clip.sample(base, curTime);
                    PointLight liveSample = sampled
                            .withRig(base.rig().withCone(sampled.rig().angle(), sampled.rig().softness()))
                            .inGroup(base.group());
                    animatedControls.render(liveSample, locked,
                            val -> PointLightParameterEditing.previewAutoKey(model, track, clip, curTime, val),
                            PointLightParameterEditing::finishParameterEdits);
                } else {
                    ImGui.textDisabled("将播放头移入片段范围内即可直接调参并自动打帧");
                }
            }
            Card.end();
            if (Card.begin("light.clip.keys", "关键帧 (" + keys.size() + ")")) {
                ImGui.textWrapped(LightsPanel.tr("animation_hint"));
                // Snapshot keys before iterating so PointLightParameterEditing.finish() cannot trigger CME mid-loop
                var keySnapshot = java.util.List.copyOf(keys);
                boolean scrollKeys = keySnapshot.size() > 5;
                if (!scrollKeys || ImGui.beginChild("##light_clip_keys_scroll", 0f, UITheme.scaled(160f), true)) {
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
                if (scrollKeys) ImGui.endChild();
            }
            Card.end();
            if (Card.begin("light.clip.rig", "装备与绑定", false)) {
                rigControls.render(base,locked);
            }
            Card.end();
        }
        return false;
    }

    private void renderAnimationPresetsCard(
            com.director.timeline.model.TimelineModel model,
            com.director.timeline.model.TimelineTrack track,
            LightTimelineClip clip,
            PointLight base,
            boolean locked) {
        if (!Card.begin("light.clip.presets", LightsPanel.tr("presets"), false)) {
            Card.end();
            return;
        }
        ImGui.beginDisabled(locked);
        var applicable = LightAnimationPresets.applicablePresets(base);
        if (!applicable.contains(selectedPreset)) {
            selectedPreset = applicable.getFirst();
            presetMagnitude[0] = selectedPreset.defaultMagnitude();
            presetReverse.set(false);
            confirmPresetReplace = false;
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
                confirmPresetReplace = false;
            }
        }

        if (selectedPreset.modifiesKeyframes()) {
            PropertyRow.field(LightsPanel.tr("preset_magnitude"));
            ImGui.sliderFloat("##light_preset_mag", presetMagnitude,
                    selectedPreset.minMagnitude(), selectedPreset.maxMagnitude(), "%.0f°");
            LightParameterControls.resetOnRightClick(presetMagnitude, selectedPreset.defaultMagnitude());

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

        if (!confirmPresetReplace) {
            if (ImGui.button(LightsPanel.tr("preset_apply") + "##light_preset_apply", -1f, btnH)) {
                var res = LightAnimationPresets.apply(model, track, clip, selectedPreset, options, false);
                if (res == LightAnimationPresets.ApplyResult.REQUIRES_CONFIRMATION) {
                    confirmPresetReplace = true;
                }
            }
        } else {
            ImGui.textWrapped(LightsPanel.tr("preset_replace_warning", clip.getClipKeyframes().size()));
            float[] warn = UITheme.toFloatArrayPublic(UITheme.Semantic.WARNING);
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, warn[0], warn[1], warn[2], warn[3]);
            try {
                if (ImGui.button(LightsPanel.tr("preset_confirm_replace") + "##light_preset_ok", halfW, btnH)) {
                    LightAnimationPresets.apply(model, track, clip, selectedPreset, options, true);
                    confirmPresetReplace = false;
                }
            } finally {
                ImGui.popStyleColor();
            }
            ImGui.sameLine();
            if (ImGui.button(LightsPanel.tr("preset_cancel") + "##light_preset_cancel", halfW, btnH)) {
                confirmPresetReplace = false;
            }
        }
        ImGui.endDisabled();
        Card.end();
    }
}
