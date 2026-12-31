package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.export.video.VideoExportManager;
import com.director.i18n.DirectorI18n;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioClipKeyframe;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.selection.SelectionType;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.commands.ChangeClipKeyframeInterpolationCommand;
import com.director.ui.timeline.commands.MoveClipKeyframeCommand;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.type.ImInt;

import java.util.Locale;

/**
 * 音频片段音量关键帧属性适配器。
 */
public class AudioClipKeyframePropertyAdapter implements IPropertyAdapter<AudioClipKeyframe> {

    private AudioClipKeyframe dragKey;
    private float dragStartTime = Float.NaN;
    private float dragStartVolume = Float.NaN;

    @Override
    public boolean renderProperties(AudioClipKeyframe keyframe) {
        if (keyframe == null) {
            dragKey = null;
            dragStartTime = Float.NaN;
            dragStartVolume = Float.NaN;
            UITheme.label(DirectorI18n.translate("gui.director.properties.audio.keyframe.none"), UITheme.DarkTheme.TEXT_DISABLED);
            return false;
        }

        if (dragKey != keyframe) {
            dragKey = keyframe;
            dragStartTime = Float.NaN;
            dragStartVolume = Float.NaN;
        }

        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        TimelineClip owner = findOwnerClip(model, keyframe);
        TimelineTrack ownerTrack = (model != null && owner != null) ? model.findTrackForClip(owner) : null;

        boolean trackLocked = ownerTrack != null && ownerTrack.isLocked();
        boolean playing = model != null && model.isPlaying();
        boolean scrubbing = model != null && model.isScrubbing();
        boolean exporting = VideoExportManager.getInstance().isExporting();
        boolean locked = trackLocked || playing || scrubbing || exporting;

        boolean modified = false;
        UITheme.title(TrackType.AUDIO.getIcon() + " " + DirectorI18n.translate("gui.director.properties.audio.keyframe.title"));

        if (!exporting && (trackLocked || playing || scrubbing)) {
            InlineNotice.drawReason(DirectorI18n.translate(trackLocked
                    ? "gui.director.properties.lock.audio_track"
                    : playing ? "gui.director.properties.lock.playing"
                    : "gui.director.properties.lock.scrubbing"));
        }

        float minTime = owner != null ? owner.getStartTime() : 0.0f;
        float maxTime = owner != null ? Math.max(owner.getStartTime(), owner.getEndTime()) : 100000.0f;

        if (Card.begin("audio.keyframe.basic", "关键帧参数")) {
            ImGui.beginDisabled(locked);
            try {
                float[] time = { keyframe.getTime() };
                PropertyRow.field("时间");
                if (ImGui.dragFloat("##时间(秒)", time, 0.01f, minTime, maxTime, "%.3f s") && Float.isFinite(time[0])) {
                    if (!Float.isFinite(dragStartTime)) {
                        dragStartTime = keyframe.getTime();
                    }
                    float clamped = Math.max(minTime, Math.min(maxTime, time[0]));
                    if (owner != null) {
                        owner.moveKeyframe(keyframe, clamped);
                    } else {
                        keyframe.setTime(clamped);
                    }
                    if (model != null) {
                        model.markDirty();
                    }
                    modified = true;
                }
                if (ImGui.isItemDeactivatedAfterEdit() && Float.isFinite(dragStartTime)) {
                    float from = dragStartTime;
                    float to = keyframe.getTime();
                    dragStartTime = Float.NaN;
                    if (Math.abs(to - from) > 1e-5f && model != null && ownerTrack != null && owner != null) {
                        owner.moveKeyframe(keyframe, from);
                        TimelineCommandBridge.execute(
                                new MoveClipKeyframeCommand(model, ownerTrack, owner, keyframe, from, to));
                    }
                } else if (!ImGui.isItemActive() && Float.isFinite(dragStartTime)) {
                    dragStartTime = Float.NaN;
                }

                float[] volume = { keyframe.getVolume() };
                PropertyRow.field("音量");
                if (ImGui.sliderFloat("##音量", volume, 0.0f, 1.0f, "%.2f") && Float.isFinite(volume[0])) {
                    if (!Float.isFinite(dragStartVolume)) {
                        dragStartVolume = keyframe.getVolume();
                    }
                    keyframe.setVolume(volume[0]);
                    if (model != null) {
                        model.markDirty();
                    }
                    modified = true;
                }
                if (ImGui.isItemDeactivatedAfterEdit() && Float.isFinite(dragStartVolume)) {
                    float from = dragStartVolume;
                    float to = keyframe.getVolume();
                    dragStartVolume = Float.NaN;
                    if (Math.abs(to - from) > 1e-5f && model != null) {
                        keyframe.setVolume(from);
                        TimelineCommandBridge.execute(new StateChangeCommand(
                                model,
                                "修改音量关键帧",
                                () -> keyframe.setVolume(from),
                                () -> keyframe.setVolume(to)));
                    }
                } else if (!ImGui.isItemActive() && Float.isFinite(dragStartVolume)) {
                    dragStartVolume = Float.NaN;
                }

                TimelineInterpolation[] values = TimelineInterpolation.values();
                String[] labels = new String[values.length];
                int current = 0;
                for (int i = 0; i < values.length; i++) {
                    labels[i] = values[i].getDisplayName();
                    if (values[i] == keyframe.getInterpolation()) {
                        current = i;
                    }
                }
                ImInt selected = new ImInt(current);
                PropertyRow.field("插值");
                if (ImGui.combo("##插值模式", selected, labels)) {
                    TimelineInterpolation nextInterp = values[selected.get()];
                    if (nextInterp != keyframe.getInterpolation()) {
                        if (model != null && ownerTrack != null && owner != null) {
                            TimelineCommandBridge.execute(new ChangeClipKeyframeInterpolationCommand(
                                    model, ownerTrack, owner, keyframe, nextInterp));
                        } else {
                            keyframe.setInterpolation(nextInterp);
                            if (model != null) {
                                model.markDirty();
                            }
                        }
                        modified = true;
                    }
                }
            } finally {
                ImGui.endDisabled();
            }
        }
        Card.end();

        if (owner != null) {
            if (Card.begin("audio.keyframe.owner", "所属片段")) {
                String ownerLabel = owner.getLabel() != null && !owner.getLabel().isBlank()
                        ? owner.getLabel() : "（未命名音频片段）";
                PropertyRow.value("音频片段", ownerLabel);
                PropertyRow.value("有效范围", String.format(Locale.ROOT, "%.2fs – %.2fs", owner.getStartTime(), owner.getEndTime()));
                if (model != null && ImGui.button("返回所属音频片段", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                    model.setPlaying(false);
                    model.selectItem(owner, false);
                    DirectorServices.get().uiSelection().setSelection(SelectionType.CLIP, owner);
                }
            }
            Card.end();
        }

        return modified;
    }

    @Override
    public Class<AudioClipKeyframe> getTargetType() {
        return AudioClipKeyframe.class;
    }

    @Override
    public String getAdapterName() {
        return "音量关键帧";
    }

    private TimelineClip findOwnerClip(TimelineModel model, AudioClipKeyframe keyframe) {
        if (model == null || keyframe == null || keyframe.getId() == null) {
            return null;
        }
        for (TimelineTrack track : model.getAllTracks()) {
            if (track == null) {
                continue;
            }
            for (TimelineClip clip : track.getClips()) {
                if (clip == null) {
                    continue;
                }
                for (var kf : clip.getClipKeyframes()) {
                    if (kf != null && keyframe.getId().equals(kf.getId())) {
                        return clip;
                    }
                }
            }
        }
        return null;
    }
}
