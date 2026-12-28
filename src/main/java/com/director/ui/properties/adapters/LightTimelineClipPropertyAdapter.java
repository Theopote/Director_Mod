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
    private LightEffect effectDragBefore;
    private LightTimelineClip resizeOwner;
    private LightTimelineClip.State resizeBefore;
    private LightTimelineClip fadeOwner;
    private float fadeInBefore = Float.NaN;
    private float fadeOutBefore = Float.NaN;
    private final LightRigControls rigControls=new LightRigControls();

    @Override public String getAdapterName() {return LightsPanel.tr("clip_properties");}
    @Override public Class<LightTimelineClip> getTargetType() {return LightTimelineClip.class;}
    @Override public boolean renderProperties(LightTimelineClip clip) {
        var model=PointLightEditor.model();if(model==null) return false;
        var track=model.findTrackForClip(clip);if(track==null || !LightLifecycle.containsClip(model,clip)) return false;
        var base=model.getPointLight(clip.lightId());if(base==null) return false;
        if (resizeOwner != clip) { resizeOwner = clip; resizeBefore = null; }
        if (fadeOwner != clip) { fadeOwner = clip; fadeInBefore = Float.NaN; fadeOutBefore = Float.NaN; }
        if (effectOwner != clip) { effectOwner = clip; effects = new LightEffectControls(); effectDragBefore = null; }
        boolean exporting = com.director.export.video.VideoExportManager.getInstance().isExporting();
        boolean locked=track.isLocked() || exporting;
        UITheme.title(Icons.LIGHTBULB + " " + base.name());
        if (locked) {
            com.director.ui.feedback.InlineNotice.drawReason(track.isLocked() ? "灯光轨道已锁定，当前不可编辑" : "视频导出进行中，当前不可编辑");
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
                PointLightParameterEditing.finish();
                if (resizeBefore == null) {
                    resizeBefore = clip.captureState();
                }
                clip.setTimeRange(start[0], end[0]);
                PointLightRuntime.invalidateLogicCache();
                PointLightRuntime.update(model);
            }
            if (rangeDeactivated && resizeBefore != null) {
                var before = resizeBefore;
                var after = clip.captureState();
                resizeBefore = null;
                TimelineCommandBridge.execute(new StateChangeCommand(model,"Resize light clip",
                    () -> {clip.restoreState(before);PointLightRuntime.invalidateLogicCache();PointLightRuntime.update(model);},
                    () -> {clip.restoreState(after);PointLightRuntime.invalidateLogicCache();PointLightRuntime.update(model);}));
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
                PointLightParameterEditing.finish();
                if (!Float.isFinite(fadeInBefore)) {
                    fadeInBefore = clip.fadeIn();
                    fadeOutBefore = clip.fadeOut();
                }
                clip.setFadeIn(Math.max(0f, Math.min(maxFade, fadeInArr[0])));
                clip.setFadeOut(Math.max(0f, Math.min(maxFade, fadeOutArr[0])));
                PointLightRuntime.invalidateLogicCache();
                PointLightRuntime.update(model);
            }
            if (fadeCommit && Float.isFinite(fadeInBefore)) {
                float bIn = fadeInBefore, bOut = fadeOutBefore;
                float aIn = clip.fadeIn(), aOut = clip.fadeOut();
                fadeInBefore = Float.NaN; fadeOutBefore = Float.NaN;
                if (Math.abs(aIn - bIn) > 1e-5f || Math.abs(aOut - bOut) > 1e-5f) {
                    TimelineCommandBridge.execute(new StateChangeCommand(model, "Edit light fade",
                            () -> { clip.setFadeIn(bIn); clip.setFadeOut(bOut); PointLightRuntime.invalidateLogicCache(); PointLightRuntime.update(model); },
                            () -> { clip.setFadeIn(aIn); clip.setFadeOut(aOut); PointLightRuntime.invalidateLogicCache(); PointLightRuntime.update(model); }));
                }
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

        boolean hasEffect = clip.effect().mode() != LightEffect.Mode.NONE;
        if (Card.begin("light.clip.effect", LightsPanel.tr("effect_mode"), hasEffect)) {
            ImGui.beginDisabled(locked);
            ImGui.pushID(System.identityHashCode(clip));
            effects.renderLive(clip.effect(), locked,
                    nextEffect -> {
                        PointLightParameterEditing.finish();
                        if (effectDragBefore == null) effectDragBefore = clip.effect();
                        if (!nextEffect.equals(clip.effect())) {
                            clip.setEffect(nextEffect);
                            PointLightRuntime.invalidateLogicCache();
                            PointLightRuntime.update(model);
                        }
                    },
                    () -> {
                        if (effectDragBefore != null) {
                            var beforeEffect = effectDragBefore;
                            var afterEffect = clip.effect();
                            effectDragBefore = null;
                            if (!beforeEffect.equals(afterEffect)) {
                                TimelineCommandBridge.execute(new StateChangeCommand(model, "Edit light effect",
                                        () -> { clip.setEffect(beforeEffect); PointLightRuntime.invalidateLogicCache(); PointLightRuntime.update(model); },
                                        () -> { clip.setEffect(afterEffect); PointLightRuntime.invalidateLogicCache(); PointLightRuntime.update(model); }));
                            }
                        }
                    });
            ImGui.popID();
            ImGui.endDisabled();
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
                    PointLight liveSample = clip.sample(base, curTime).withRig(base.rig()).inGroup(base.group());
                    animatedControls.render(liveSample, locked,
                            val -> PointLightParameterEditing.previewAutoKey(model, track, clip, curTime, val),
                            PointLightParameterEditing::finish);
                } else {
                    ImGui.textDisabled("将播放头移入片段范围内即可直接调参并自动打帧");
                }
            }
            Card.end();
            if (Card.begin("light.clip.keys", "关键帧 (" + keys.size() + ")")) {
                ImGui.textWrapped(LightsPanel.tr("animation_hint"));
                boolean scrollKeys = keys.size() > 5;
                if (!scrollKeys || ImGui.beginChild("##light_clip_keys_scroll", 0f, UITheme.scaled(160f), true)) {
                    for(var item:keys) {
                        var key=(LightKeyframe)item;
                        ImGui.pushID(key.getId().toString());
                        String label=String.format(java.util.Locale.ROOT,"%.3f s · %s %.2f",key.getTime(),LightsPanel.tr("brightness"),key.value().brightness());
                        if(ImGui.selectable(label, model.isSelected(key))) {
                            PointLightParameterEditing.finish();model.setPlaying(false);model.setCurrentTime(key.getTime());model.selectItem(key,false);
                            com.director.core.DirectorServices.get().uiSelection().setSelection(SelectionType.KEYFRAME,key);
                            PointLightRuntime.update(model);
                        }
                        ImGui.popID();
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
}
