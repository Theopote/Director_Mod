package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.export.video.VideoExportManager;
import com.director.i18n.DirectorI18n;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTrack;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.selection.SelectionType;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.audio.TimelineAudioService;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.type.ImBoolean;
import imgui.type.ImString;

import java.util.Locale;
import java.util.Objects;

/**
 * 音频事件属性适配器
 *
 * <p>用于编辑音频轨道上的 {@link AudioEvent}（点事件）。</p>
 */
public class AudioEventPropertyAdapter implements IPropertyAdapter<AudioEvent> {

    private AudioEvent editingEvent;
    private final ImString labelBuf = new ImString(256);
    private final ImString soundIdBuf = new ImString(256);
    private boolean labelActive;
    private boolean soundIdActive;
    private float dragStartTime = Float.NaN;
    private float dragStartVolume = Float.NaN;
    private float dragStartPitch = Float.NaN;

    @Override
    public boolean renderProperties(AudioEvent event) {
        if (event == null) {
            resetTransientState(null);
            UITheme.label(DirectorI18n.translate("gui.director.properties.audio.event.none"), UITheme.DarkTheme.TEXT_DISABLED);
            return false;
        }

        if (editingEvent != event) {
            resetTransientState(event);
        }

        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        AudioTrack ownerTrack = findOwnerTrack(model, event);
        boolean trackLocked = ownerTrack != null && ownerTrack.isLocked();
        boolean playing = model != null && model.isPlaying();
        boolean scrubbing = model != null && model.isScrubbing();
        boolean exporting = VideoExportManager.getInstance().isExporting();
        boolean locked = trackLocked || playing || scrubbing || exporting;

        boolean modified = false;

        UITheme.title(TrackType.AUDIO.getIcon() + " " + DirectorI18n.translate("gui.director.properties.audio.event.title"));

        if (!exporting && (trackLocked || playing || scrubbing)) {
            InlineNotice.drawReason(DirectorI18n.translate(trackLocked
                    ? "gui.director.properties.lock.audio_track"
                    : playing ? "gui.director.properties.lock.playing"
                    : "gui.director.properties.lock.scrubbing"));
        }

        if (Card.begin("audio.event.basic", "基础")) {
            ImGui.beginDisabled(locked);
            try {
                String currentLabel = event.getLabel() != null ? event.getLabel() : "";
                if (!labelActive) {
                    labelBuf.set(currentLabel);
                }
                PropertyRow.field("标签");
                ImGui.inputText("##标签", labelBuf);
                labelActive = ImGui.isItemActive();
                if (ImGui.isItemDeactivatedAfterEdit()) {
                    String nextLabel = labelBuf.get();
                    if (!Objects.equals(nextLabel, currentLabel)) {
                        String beforeLabel = event.getLabel();
                        commitChange(model, "修改音频事件标签",
                                () -> event.setLabel(beforeLabel),
                                () -> event.setLabel(nextLabel));
                        modified = true;
                    }
                }

                String currentSoundId = event.getSoundId() != null ? event.getSoundId() : "";
                if (!soundIdActive) {
                    soundIdBuf.set(currentSoundId);
                }
                PropertyRow.field("声音ID");
                ImGui.inputText("##声音ID", soundIdBuf);
                soundIdActive = ImGui.isItemActive();
                if (ImGui.isItemDeactivatedAfterEdit()) {
                    String nextSoundId = soundIdBuf.get();
                    if (!Objects.equals(nextSoundId, currentSoundId)) {
                        String beforeSoundId = event.getSoundId();
                        commitChange(model, "修改音频事件声音ID",
                                () -> event.setSoundId(beforeSoundId),
                                () -> event.setSoundId(nextSoundId));
                        modified = true;
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("例如：minecraft:block.stone.place");
                }

                float[] time = { event.getTime() };
                boolean isLinked = TimelineAudioService.getInstance().isEventLinked(event);

                if (isLinked) {
                    PropertyRow.value("时间", String.format(Locale.ROOT, "%.2f s", time[0]));
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("该事件已与容器片段链接，时间由方块序列决定，不能手动修改。");
                    }
                } else {
                    PropertyRow.field("时间");
                    if (ImGui.dragFloat("##时间(秒)", time, 0.01f, 0.0f, 100000f, "%.2fs") && Float.isFinite(time[0])) {
                        if (!Float.isFinite(dragStartTime)) {
                            dragStartTime = event.getTime();
                        }
                        event.setTime(Math.max(0.0f, time[0]));
                        if (model != null) {
                            model.markDirty();
                        }
                        modified = true;
                    }
                    if (ImGui.isItemDeactivatedAfterEdit() && Float.isFinite(dragStartTime)) {
                        float from = dragStartTime;
                        float to = event.getTime();
                        dragStartTime = Float.NaN;
                        if (Math.abs(to - from) > 1e-5f) {
                            event.setTime(from);
                            commitChange(model, "调整音频事件时间",
                                    () -> event.setTime(from),
                                    () -> event.setTime(to));
                        }
                    } else if (!ImGui.isItemActive() && Float.isFinite(dragStartTime)) {
                        dragStartTime = Float.NaN;
                    }
                }

                float[] volume = { event.getVolume() };
                PropertyRow.field("音量");
                if (ImGui.sliderFloat("##音量", volume, 0.0f, 1.0f, "%.2f") && Float.isFinite(volume[0])) {
                    if (!Float.isFinite(dragStartVolume)) {
                        dragStartVolume = event.getVolume();
                    }
                    event.setVolume(volume[0]);
                    if (model != null) {
                        model.markDirty();
                    }
                    modified = true;
                }
                if (ImGui.isItemDeactivatedAfterEdit() && Float.isFinite(dragStartVolume)) {
                    float from = dragStartVolume;
                    float to = event.getVolume();
                    dragStartVolume = Float.NaN;
                    if (Math.abs(to - from) > 1e-5f) {
                        event.setVolume(from);
                        commitChange(model, "调整音频事件音量",
                                () -> event.setVolume(from),
                                () -> event.setVolume(to));
                    }
                } else if (!ImGui.isItemActive() && Float.isFinite(dragStartVolume)) {
                    dragStartVolume = Float.NaN;
                }

                float[] pitch = { event.getPitch() };
                PropertyRow.field("音调");
                if (ImGui.sliderFloat("##音调", pitch, 0.1f, 3.0f, "%.2f") && Float.isFinite(pitch[0])) {
                    if (!Float.isFinite(dragStartPitch)) {
                        dragStartPitch = event.getPitch();
                    }
                    event.setPitch(pitch[0]);
                    if (model != null) {
                        model.markDirty();
                    }
                    modified = true;
                }
                if (ImGui.isItemDeactivatedAfterEdit() && Float.isFinite(dragStartPitch)) {
                    float from = dragStartPitch;
                    float to = event.getPitch();
                    dragStartPitch = Float.NaN;
                    if (Math.abs(to - from) > 1e-5f) {
                        event.setPitch(from);
                        commitChange(model, "调整音频事件音调",
                                () -> event.setPitch(from),
                                () -> event.setPitch(to));
                    }
                } else if (!ImGui.isItemActive() && Float.isFinite(dragStartPitch)) {
                    dragStartPitch = Float.NaN;
                }

                ImBoolean enabled = new ImBoolean(event.isEnabled());
                PropertyRow.label("启用");
                if (ImGui.checkbox("##启用", enabled)) {
                    boolean before = event.isEnabled();
                    boolean after = enabled.get();
                    commitChange(model, "切换音频事件启用状态",
                            () -> event.setEnabled(before),
                            () -> event.setEnabled(after));
                    modified = true;
                }
            } finally {
                ImGui.endDisabled();
            }
        }
        Card.end();

        // 链接信息（可选）
        var linkedClip = TimelineAudioService.getInstance().getLinkedClip(event);
        if (linkedClip.isPresent()) {
            TimelineClip clip = linkedClip.get();
            if (Card.begin("audio.event.link", "链接")) {
                String clipLabel = clip.getLabel() != null && !clip.getLabel().isBlank() ? clip.getLabel() : "（未命名片段）";
                PropertyRow.value("跟随片段", clipLabel);
                PropertyRow.value("时间范围", String.format(Locale.ROOT, "%.2fs – %.2fs", clip.getStartTime(), clip.getEndTime()));

                if (model != null && ImGui.button("定位到关联片段", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                    model.setPlaying(false);
                    model.setCurrentTime(clip.getStartTime());
                    model.selectItem(clip, false);
                    DirectorServices.get().uiSelection().setSelection(SelectionType.CLIP, clip);
                }

                ImGui.beginDisabled(locked);
                try {
                    if (ImGui.button("取消与片段链接", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                        TimelineAudioService.getInstance().unlinkEvent(event);
                        if (model != null) {
                            model.markDirty();
                        }
                        modified = true;
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("取消后：移动/缩放容器片段不会再自动平移该事件");
                    }
                } finally {
                    ImGui.endDisabled();
                }
            }
            Card.end();
        }

        return modified;
    }

    @Override
    public Class<AudioEvent> getTargetType() {
        return AudioEvent.class;
    }

    @Override
    public String getAdapterName() {
        return "音频事件";
    }

    private void resetTransientState(AudioEvent next) {
        editingEvent = next;
        labelActive = false;
        soundIdActive = false;
        dragStartTime = Float.NaN;
        dragStartVolume = Float.NaN;
        dragStartPitch = Float.NaN;
        if (next != null) {
            labelBuf.set(next.getLabel() != null ? next.getLabel() : "");
            soundIdBuf.set(next.getSoundId() != null ? next.getSoundId() : "");
        } else {
            labelBuf.set("");
            soundIdBuf.set("");
        }
    }

    private static void commitChange(TimelineModel model, String description, Runnable undo, Runnable redo) {
        if (model != null) {
            TimelineCommandBridge.execute(new StateChangeCommand(model, description, undo, redo));
        } else {
            redo.run();
        }
    }

    private static AudioTrack findOwnerTrack(TimelineModel model, AudioEvent event) {
        if (model == null || event == null || event.getId() == null) {
            return null;
        }
        for (TimelineTrack track : model.getAllTracks()) {
            if (track instanceof AudioTrack audioTrack && audioTrack.getEventById(event.getId()) != null) {
                return audioTrack;
            }
        }
        return null;
    }
}
