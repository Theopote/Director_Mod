package com.director.ui.properties.adapters;

import com.director.atmosphere.ParticleClipKeyframe;
import com.director.atmosphere.ParticleEmitterClip;
import com.director.core.DirectorServices;
import com.director.export.video.VideoExportManager;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.type.ImInt;

/**
 * 粒子发生器强度关键帧属性编辑器（点击轨道关键帧菱形时显示）。
 */
public final class ParticleClipKeyframePropertyAdapter implements IPropertyAdapter<ParticleClipKeyframe> {

    private static final TimelineInterpolation[] INTERPS = TimelineInterpolation.values();
    private static final String[] INTERP_LABELS;

    static {
        INTERP_LABELS = new String[INTERPS.length];
        for (int i = 0; i < INTERPS.length; i++) {
            INTERP_LABELS[i] = INTERPS[i].getDisplayName();
        }
    }

    private ParticleClipKeyframe activeKey;
    private final float[] intensityBuf = new float[1];
    private final ImInt interpIndex = new ImInt(0);
    private Float dragBeforeIntensity;

    @Override
    public Class<ParticleClipKeyframe> getTargetType() {
        return ParticleClipKeyframe.class;
    }

    @Override
    public String getAdapterName() {
        return "粒子强度关键帧";
    }

    @Override
    public int getPriority() {
        return 120;
    }

    @Override
    public boolean renderProperties(ParticleClipKeyframe keyframe) {
        if (keyframe == null) return false;
        TimelineModel model = DirectorServices.isInitialized()
                ? DirectorServices.get().containerTimeline().getTimelineModel()
                : null;
        ParticleEmitterClip owner = findOwnerClip(model, keyframe);
        boolean locked = owner != null && owner.getParentTrack() != null && owner.getParentTrack().isLocked();
        boolean readOnly = VideoExportManager.getInstance().isExporting()
                || (model != null && model.isPlaying())
                || locked;

        if (activeKey != keyframe) {
            activeKey = keyframe;
            dragBeforeIntensity = null;
        }
        if (!ImGui.isAnyItemActive()) {
            intensityBuf[0] = keyframe.getIntensity();
            TimelineInterpolation curInterp = keyframe.getInterpolation() != null
                    ? keyframe.getInterpolation()
                    : TimelineInterpolation.LINEAR;
            interpIndex.set(curInterp.ordinal());
        }

        UITheme.title(Icons.ANIMATION + " 粒子强度关键帧");
        if (owner != null) {
            if (ImGui.button("← 返回粒子发生器##particle_kf_back", -1, 0)) {
                DirectorServices.get().uiSelection().setSelection(
                        com.director.ui.selection.SelectionType.CLIP, owner);
            }
            ImGui.spacing();
        }
        boolean modified = false;
        if (readOnly) {
            ImGui.beginDisabled(true);
        }

        boolean open = Card.begin("particle.keyframe.props", Icons.ANIMATION + " 关键帧参数");
        try {
            if (open) {
                PropertyRow.field("时间点");
                ImGui.textDisabled(String.format("%.3fs", keyframe.getTime()));

                PropertyRow.field("粒子强度");
                ImGui.setNextItemWidth(-1);
                if (ImGui.sliderFloat("##particle_kf_intensity", intensityBuf,
                        ParticleClipKeyframe.MIN_INTENSITY, ParticleClipKeyframe.MAX_INTENSITY, "%.2fx")) {
                    if (dragBeforeIntensity == null) {
                        dragBeforeIntensity = keyframe.getIntensity();
                    }
                    keyframe.setIntensity(intensityBuf[0]);
                    modified = true;
                }
                if (ImGui.isItemDeactivatedAfterEdit() && dragBeforeIntensity != null) {
                    float before = dragBeforeIntensity;
                    float after = keyframe.getIntensity();
                    dragBeforeIntensity = null;
                    if (Math.abs(before - after) > 1e-5f && model != null) {
                        TimelineCommandBridge.execute(new StateChangeCommand(
                                model,
                                "调整粒子关键帧强度",
                                () -> keyframe.setIntensity(before),
                                () -> keyframe.setIntensity(after)));
                    }
                }

                PropertyRow.field("插值曲线");
                ImGui.setNextItemWidth(-1);
                if (ImGui.combo("##particle_kf_interp", interpIndex, INTERP_LABELS)) {
                    int idx = Math.clamp(interpIndex.get(), 0, INTERPS.length - 1);
                    TimelineInterpolation before = keyframe.getInterpolation();
                    TimelineInterpolation after = INTERPS[idx];
                    if (before != after) {
                        if (model != null) {
                            TimelineCommandBridge.execute(new StateChangeCommand(
                                    model,
                                    "修改粒子关键帧插值",
                                    () -> keyframe.setInterpolation(before),
                                    () -> keyframe.setInterpolation(after)));
                        } else {
                            keyframe.setInterpolation(after);
                        }
                        modified = true;
                    }
                }

                if (owner != null) {
                    ImGui.spacing();
                    if (ImGui.button("删除此关键帧##particle_kf_delete", -1, 0)) {
                        if (model != null) {
                            TimelineCommandBridge.execute(new StateChangeCommand(
                                    model,
                                    "删除粒子强度关键帧",
                                    () -> owner.addKeyframe(keyframe),
                                    () -> owner.removeKeyframe(keyframe.getId())));
                        } else {
                            owner.removeKeyframe(keyframe.getId());
                        }
                        DirectorServices.get().uiSelection().setSelection(
                                com.director.ui.selection.SelectionType.CLIP, owner);
                        modified = true;
                    }
                }
            }
        } finally {
            Card.end();
        }

        if (readOnly) {
            ImGui.endDisabled();
            ImGui.textColored(ImGui.getColorU32(ImGuiCol.TextDisabled), "播放、导出或轨道锁定时不可编辑");
        }
        return modified;
    }

    private static ParticleEmitterClip findOwnerClip(TimelineModel model, ParticleClipKeyframe key) {
        if (model == null || key == null) return null;
        for (TimelineTrack track : model.getTracks()) {
            if (track == null) continue;
            for (TimelineClip clip : track.getClips()) {
                if (clip instanceof ParticleEmitterClip emitter && emitter.getClipKeyframes().contains(key)) {
                    return emitter;
                }
            }
        }
        return null;
    }
}
