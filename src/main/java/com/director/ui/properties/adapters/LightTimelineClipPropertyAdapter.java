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
/** Clip interval plus scene defaults; keyframes have their own property target. */
public final class LightTimelineClipPropertyAdapter implements IPropertyAdapter<LightTimelineClip> {
    private final PointLightPropertyAdapter baseProperties=new PointLightPropertyAdapter();
    private LightEffectControls effects=new LightEffectControls();
    private LightTimelineClip effectOwner;
    private LightTimelineClip resizeOwner;
    private LightTimelineClip.State resizeBefore;
    private final LightRigControls rigControls=new LightRigControls();
    @Override public String getAdapterName() {return LightsPanel.tr("clip_properties");}
    @Override public Class<LightTimelineClip> getTargetType() {return LightTimelineClip.class;}
    @Override public boolean renderProperties(LightTimelineClip clip) {
        var model=PointLightEditor.model();if(model==null) return false;
        var track=model.findTrackForClip(clip);if(track==null || !LightLifecycle.containsClip(model,clip)) return false;
        var base=model.getPointLight(clip.lightId());if(base==null) return false;
        if (resizeOwner != clip) { resizeOwner = clip; resizeBefore = null; }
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
                PointLightRuntime.update(model);
            }
            if (rangeDeactivated && resizeBefore != null) {
                var before = resizeBefore;
                var after = clip.captureState();
                resizeBefore = null;
                TimelineCommandBridge.execute(new StateChangeCommand(model,"Resize light clip",
                    () -> {clip.restoreState(before);PointLightRuntime.update(model);},
                    () -> {clip.restoreState(after);PointLightRuntime.update(model);}));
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
            ImGui.beginDisabled(locked || outsideClip);
            if(ImGui.button(LightsPanel.tr("add_key"), -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                PointLightParameterEditing.finish();
                var key=clip.findKeyframeAt(time,1e-4f);
                if(key==null) {key=new LightKeyframe(time,clip.sample(base,time));TimelineCommandBridge.execute(new AddClipKeyframeCommand(model,track,clip,key));}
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
            if(effectOwner!=clip) {effectOwner=clip;effects=new LightEffectControls();}
            ImGui.pushID(System.identityHashCode(clip));
            var nextEffect=effects.render(clip.effect());
            boolean hasPendingEffect = !nextEffect.equals(clip.effect());
            ImGui.beginDisabled(!hasPendingEffect);
            if (hasPendingEffect) {
                float[] accent = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
                ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, accent[0], accent[1], accent[2], accent[3]);
            }
            try {
                if(ImGui.button(LightsPanel.tr("apply_effect"), -1f, UITheme.Spacing.BUTTON_HEIGHT) && hasPendingEffect) {
                    PointLightParameterEditing.finish();
                    var beforeEffect=clip.effect();
                    TimelineCommandBridge.execute(new StateChangeCommand(model,"Edit light effect",
                            () -> {clip.setEffect(beforeEffect);PointLightRuntime.update(model);},
                            () -> {clip.setEffect(nextEffect);PointLightRuntime.update(model);}));
                }
            } finally {
                if (hasPendingEffect) ImGui.popStyleColor();
                ImGui.endDisabled();
            }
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
