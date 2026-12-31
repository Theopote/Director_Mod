package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerType;
import com.director.export.video.VideoExportManager;
import com.director.i18n.ClipPropertyUiI18n;
import com.director.i18n.DirectorI18n;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioClipKeyframe;
import com.director.timeline.model.audio.AudioTimelineClip;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.selection.SelectionType;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.audio.TimelineAudioService;
import com.director.ui.timeline.commands.AddClipKeyframeCommand;
import com.director.ui.timeline.commands.MoveClipCommand;
import com.director.ui.timeline.commands.SetClipLengthCommand;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.util.ParseUtils;
import imgui.ImGui;
import imgui.flag.ImGuiHoveredFlags;
import imgui.type.ImInt;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 音频片段属性适配器
 *
 * <p>用于 AUDIO 轨道上的 {@link AudioTimelineClip}。</p>
 */
public class AudioTimelineClipPropertyAdapter implements IPropertyAdapter<AudioTimelineClip> {

    private AudioTimelineClip editingClip;
    private float dragStartDraft = Float.NaN;
    private float dragLengthDraft = Float.NaN;
    private float syncOffsetDragOrigin = Float.NaN;
    private String syncOffsetDragKey = null;
    private TimelineClip syncOffsetDragContainerClip = null;
    private Map<String, Object> syncOffsetDragParams = null;

    @Override
    public boolean renderProperties(AudioTimelineClip clip) {
        if (clip == null) {
            resetTransientState(null);
            UITheme.label(DirectorI18n.translate("gui.director.properties.audio.clip.none"), UITheme.DarkTheme.TEXT_DISABLED);
            return false;
        }

        if (editingClip != clip) {
            resetTransientState(clip);
        }

        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        TimelineTrack track = model != null ? model.findTrackForClip(clip) : null;
        if (model != null && track == null) {
            resetTransientState(null);
            UITheme.label(DirectorI18n.translate("gui.director.properties.audio.clip.detached"), UITheme.DarkTheme.TEXT_DISABLED);
            return false;
        }
        boolean trackLocked = track != null && track.isLocked();
        boolean playing = model != null && model.isPlaying();
        boolean scrubbing = model != null && model.isScrubbing();
        boolean exporting = VideoExportManager.getInstance().isExporting();
        boolean locked = trackLocked || playing || scrubbing || exporting;
        if (locked) {
            revertPendingSyncOffsetDrag();
        }

        boolean modified = false;

        UITheme.title(TrackType.AUDIO.getIcon() + " " + DirectorI18n.translate("gui.director.properties.audio.clip.title"));

        if (!exporting && (trackLocked || playing || scrubbing)) {
            InlineNotice.drawReason(DirectorI18n.translate(trackLocked
                    ? "gui.director.properties.lock.audio_track"
                    : playing ? "gui.director.properties.lock.playing"
                    : "gui.director.properties.lock.scrubbing"));
        }

        if (Card.begin("audio.clip.basic", "基础")) {
            boolean isBound = clip.getBoundContainerId() != null;
            if (isBound) {
                InlineNotice.drawReason("该音频片段已绑定容器，时间范围自动与容器片段同步；如需手动移动请先取消绑定");
            }

            boolean timingDisabled = locked || isBound;
            ImGui.beginDisabled(timingDisabled);
            try {
                float[] start = { Float.isFinite(dragStartDraft) ? dragStartDraft : clip.getStartTime() };
                PropertyRow.field("开始时间");
                if (ImGui.dragFloat("##开始时间(秒)", start, 0.05f, 0.0f, 100000f, "%.2fs") && Float.isFinite(start[0])) {
                    dragStartDraft = Math.max(0.0f, start[0]);
                }
                if (ImGui.isItemDeactivatedAfterEdit()) {
                    float newStart = Float.isFinite(dragStartDraft) ? dragStartDraft : Math.max(0.0f, start[0]);
                    dragStartDraft = Float.NaN;
                    if (Math.abs(newStart - clip.getStartTime()) > 1e-5f && model != null && track != null) {
                        TimelineCommandBridge.execute(new MoveClipCommand(
                                model, clip, track, track,
                                clip.getStartTime(), clip.getEndTime(),
                                newStart, newStart + clip.getLength()));
                        modified = true;
                    }
                } else if (!ImGui.isItemActive() && Float.isFinite(dragStartDraft)) {
                    dragStartDraft = Float.NaN;
                }

                float[] len = { Float.isFinite(dragLengthDraft) ? dragLengthDraft : clip.getLength() };
                PropertyRow.field("时长");
                if (ImGui.dragFloat("##时长(秒)", len, 0.05f, 0.05f, 100000f, "%.2fs") && Float.isFinite(len[0])) {
                    dragLengthDraft = Math.max(0.05f, len[0]);
                }
                if (ImGui.isItemDeactivatedAfterEdit()) {
                    float newLen = Float.isFinite(dragLengthDraft) ? dragLengthDraft : Math.max(0.05f, len[0]);
                    dragLengthDraft = Float.NaN;
                    if (Math.abs(newLen - clip.getLength()) > 1e-5f && model != null) {
                        TimelineCommandBridge.execute(new SetClipLengthCommand(model, clip, newLen));
                        modified = true;
                    }
                } else if (!ImGui.isItemActive() && Float.isFinite(dragLengthDraft)) {
                    dragLengthDraft = Float.NaN;
                }
            } finally {
                ImGui.endDisabled();
            }
        }
        Card.end();

        TimelineAudioService audioService = TimelineAudioService.getInstance();
        TimelineClip boundContainerClip = clip.getBoundContainerId() != null
                ? audioService.getContainerClipForAudioClip(clip).orElse(null)
                : null;

        if (Card.begin("audio.clip.link", "链接")) {
            String boundName = clip.getBoundContainerName();
            if (boundName == null || boundName.isBlank()) {
                boundName = "（未绑定）";
            }
            PropertyRow.value("绑定容器", boundName);

            if (model != null) {
                float now = model.getCurrentTime();
                float volume = audioService.getVolumeAtTimeForClip(clip, now);
                PropertyRow.value("当前音量倍率", String.format(Locale.ROOT, "%.2f", volume));
            }

            if (boundContainerClip != null && model != null) {
                if (ImGui.button("定位到关联容器片段", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                    model.setPlaying(false);
                    model.setCurrentTime(boundContainerClip.getStartTime());
                    model.selectItem(boundContainerClip, false);
                    DirectorServices.get().uiSelection().setSelection(SelectionType.CLIP, boundContainerClip);
                }
            }
        }
        Card.end();

        if (Card.begin("audio.clip.sync", "音效同步")) {
            if (clip.getBoundContainerId() == null) {
                ImGui.textDisabled("未绑定容器：此处无自动放置/破坏音效可同步。");
            } else if (boundContainerClip == null) {
                InlineNotice.draw(
                        InlineNotice.Level.ERROR,
                        "未找到绑定的容器片段（可能需要先生成一次自动音效）。"
                );
            } else {
                TimelineClip containerClip = boundContainerClip;
                var cfg = containerClip.getAnimationConfigForEditing();
                if (cfg == null) {
                    ImGui.textDisabled("容器片段动画配置为空，无法同步音效。");
                } else if (cfg.isWholeContainer()) {
                    ImGui.textWrapped(ClipPropertyUiI18n.tr("gui.director.properties.clip_ui.whole_animation.sound_hint"));
                } else {
                    boolean isErase = isDemolitionContainer(containerClip.getBoundContainerId());
                    Map<String, Object> params = cfg.getParams();

                    ImGui.beginDisabled(locked);
                    try {
                        if (!isErase) {
                            // ===== 放置音效（ENTER）=====
                            String[] timingLabels = new String[] {
                                    "落地同步（推荐）",   // END
                                    "第一次到位（IMPACT）",
                                    "开始（START）",
                                    "归位前一帧（PRE_LAND）"
                            };
                            String timingKey = "enterSoundTiming";
                            String cur = paramString(params, timingKey, "END");
                            int idx = timingIndex(cur);
                            ImInt buf = new ImInt(idx);
                            PropertyRow.field("放置音效时机");
                            if (ImGui.combo("##放置音效时机", buf, timingLabels)) {
                                String newTiming = timingFromIndex(buf.get());
                                if (!newTiming.equalsIgnoreCase(cur)) {
                                    commitSyncParamChange(model, audioService, containerClip, params,
                                            timingKey, params.get(timingKey), newTiming, "修改放置音效时机");
                                    modified = true;
                                }
                            }
                            if (ImGui.isItemHovered()) {
                                ImGui.setTooltip(
                                        """
                                                落地同步：与真实方块在目标格出现的瞬间对齐（默认推荐）
                                                第一次到位：适合部分有弹性/回弹的动画，但可能偏早
                                                开始：动画一开始就播放
                                                归位前一帧：比落地同步略早（约 1/60s）"""
                                );
                            }

                            String offsetKey = "enterSoundOffsetSeconds";
                            float offset = ParseUtils.asFloat(params.get(offsetKey), 0.0f, offsetKey);
                            float[] offArr = { offset };
                            PropertyRow.field("放置音效偏移");
                            if (ImGui.dragFloat("##放置音效偏移(秒)", offArr, 0.01f, -2.0f, 2.0f, "%+.2fs") && Float.isFinite(offArr[0])) {
                                if (!Float.isFinite(syncOffsetDragOrigin) || !offsetKey.equals(syncOffsetDragKey)) {
                                    syncOffsetDragOrigin = offset;
                                    syncOffsetDragKey = offsetKey;
                                    syncOffsetDragContainerClip = containerClip;
                                    syncOffsetDragParams = params;
                                }
                                params.put(offsetKey, offArr[0]);
                            }
                            if (ImGui.isItemDeactivatedAfterEdit()) {
                                if (Float.isFinite(syncOffsetDragOrigin) && offsetKey.equals(syncOffsetDragKey)) {
                                    float from = syncOffsetDragOrigin;
                                    float to = offArr[0];
                                    clearSyncOffsetDragState();
                                    if (Math.abs(to - from) > 1e-5f) {
                                        commitSyncParamChange(model, audioService, containerClip, params,
                                                offsetKey, from, to, "修改放置音效偏移");
                                    } else {
                                        audioService.refreshAutoSoundEventsIfNeeded(containerClip);
                                    }
                                    modified = true;
                                }
                            } else if (!ImGui.isItemActive() && offsetKey.equals(syncOffsetDragKey)) {
                                revertPendingSyncOffsetDrag();
                            }
                            if (ImGui.isItemHovered()) {
                                ImGui.setTooltip("对所有自动“放置音效”整体做时间偏移（正值=更晚，负值=更早）。");
                            }
                        } else {
                            // ===== 破坏音效（EXIT）=====
                            String[] timingLabels = new String[] {
                                    "消失同步（推荐）",   // END
                                    "第一次到位（IMPACT）",
                                    "开始（START）",
                                    "消失前一帧（PRE_LAND）"
                            };
                            String timingKey = "exitSoundTiming";
                            String cur = paramString(params, timingKey, "END");
                            int idx = timingIndex(cur);
                            ImInt buf = new ImInt(idx);
                            PropertyRow.field("破坏音效时机");
                            if (ImGui.combo("##破坏音效时机", buf, timingLabels)) {
                                String newTiming = timingFromIndex(buf.get());
                                if (!newTiming.equalsIgnoreCase(cur)) {
                                    commitSyncParamChange(model, audioService, containerClip, params,
                                            timingKey, params.get(timingKey), newTiming, "修改破坏音效时机");
                                    modified = true;
                                }
                            }
                            if (ImGui.isItemHovered()) {
                                ImGui.setTooltip(
                                        """
                                                消失同步：与真实方块从世界中移除的瞬间对齐（默认推荐）
                                                第一次到位：对某些曲线可能偏早（通常等价于同步）
                                                开始：动画一开始就播放
                                                消失前一帧：比同步略早（约 1/60s）"""
                                );
                            }

                            String offsetKey = "exitSoundOffsetSeconds";
                            float offset = ParseUtils.asFloat(params.get(offsetKey), 0.0f, offsetKey);
                            float[] offArr = { offset };
                            PropertyRow.field("破坏音效偏移");
                            if (ImGui.dragFloat("##破坏音效偏移(秒)", offArr, 0.01f, -2.0f, 2.0f, "%+.2fs") && Float.isFinite(offArr[0])) {
                                if (!Float.isFinite(syncOffsetDragOrigin) || !offsetKey.equals(syncOffsetDragKey)) {
                                    syncOffsetDragOrigin = offset;
                                    syncOffsetDragKey = offsetKey;
                                    syncOffsetDragContainerClip = containerClip;
                                    syncOffsetDragParams = params;
                                }
                                params.put(offsetKey, offArr[0]);
                            }
                            if (ImGui.isItemDeactivatedAfterEdit()) {
                                if (Float.isFinite(syncOffsetDragOrigin) && offsetKey.equals(syncOffsetDragKey)) {
                                    float from = syncOffsetDragOrigin;
                                    float to = offArr[0];
                                    clearSyncOffsetDragState();
                                    if (Math.abs(to - from) > 1e-5f) {
                                        commitSyncParamChange(model, audioService, containerClip, params,
                                                offsetKey, from, to, "修改破坏音效偏移");
                                    } else {
                                        audioService.refreshAutoSoundEventsIfNeeded(containerClip);
                                    }
                                    modified = true;
                                }
                            } else if (!ImGui.isItemActive() && offsetKey.equals(syncOffsetDragKey)) {
                                revertPendingSyncOffsetDrag();
                            }
                            if (ImGui.isItemHovered()) {
                                ImGui.setTooltip("对所有自动“破坏音效”整体做时间偏移（正值=更晚，负值=更早）。");
                            }
                        }
                    } finally {
                        ImGui.endDisabled();
                    }
                }
            }
        }
        Card.end();

        List<AudioClipKeyframe> audioKeys = new ArrayList<>();
        for (var kf : clip.getClipKeyframes()) {
            if (kf instanceof AudioClipKeyframe audioKf) {
                audioKeys.add(audioKf);
            }
        }

        if (Card.begin("audio.clip.automation", "音量自动化 (" + audioKeys.size() + ")")) {
            float now = model != null ? model.getCurrentTime() : -1f;
            boolean outsideClip = model == null || now < clip.getStartTime() || now > clip.getEndTime();
            boolean addDisabled = locked || model == null || track == null || outsideClip;

            ImGui.beginDisabled(addDisabled);
            try {
                if (ImGui.button("在播放头添加音量关键帧", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                    var existing = clip.findKeyframeAt(now, 1e-4f);
                    AudioClipKeyframe target;
                    if (existing instanceof AudioClipKeyframe existingAudio) {
                        target = existingAudio;
                    } else {
                        float vol = audioService.getVolumeAtTimeForClip(clip, now);
                        target = new AudioClipKeyframe(now, TimelineInterpolation.LINEAR, vol);
                        TimelineCommandBridge.execute(new AddClipKeyframeCommand(model, track, clip, target));
                        modified = true;
                    }
                    model.setPlaying(false);
                    model.selectItem(target, false);
                    DirectorServices.get().uiSelection().setSelection(SelectionType.KEYFRAME, target);
                }
                if (outsideClip && !locked && model != null
                        && ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
                    ImGui.setTooltip(String.format(Locale.ROOT,
                            "请先将播放头移动到片段时间范围内 (%.2fs–%.2fs)",
                            clip.getStartTime(), clip.getEndTime()));
                }
            } finally {
                ImGui.endDisabled();
            }

            if (audioKeys.isEmpty()) {
                ImGui.textDisabled("暂无音量关键帧，可点击上方按钮或在时间轴双击添加。");
            } else {
                boolean scrollKeys = audioKeys.size() > 5;
                if (!scrollKeys || ImGui.beginChild("##audio_clip_keys_scroll", 0f, UITheme.scaled(160f), true)) {
                    for (AudioClipKeyframe kf : audioKeys) {
                        ImGui.pushID(kf.getId().toString());
                        String label = String.format(Locale.ROOT, "%.3f s · 音量 %d%% · %s",
                                kf.getTime(),
                                Math.round(kf.getVolume() * 100f),
                                kf.getInterpolation().getDisplayName());
                        if (ImGui.selectable(label, model != null && model.isSelected(kf)) && model != null) {
                            model.setPlaying(false);
                            model.setCurrentTime(kf.getTime());
                            model.selectItem(kf, false);
                            DirectorServices.get().uiSelection().setSelection(SelectionType.KEYFRAME, kf);
                        }
                        ImGui.popID();
                    }
                }
                if (scrollKeys) {
                    ImGui.endChild();
                }
            }
        }
        Card.end();

        return modified;
    }

    @Override
    public Class<AudioTimelineClip> getTargetType() {
        return AudioTimelineClip.class;
    }

    @Override
    public String getAdapterName() {
        return TrackType.AUDIO.getIcon() + " 音频片段";
    }

    private void resetTransientState(AudioTimelineClip next) {
        revertPendingSyncOffsetDrag();
        editingClip = next;
        dragStartDraft = Float.NaN;
        dragLengthDraft = Float.NaN;
    }

    private void clearSyncOffsetDragState() {
        syncOffsetDragOrigin = Float.NaN;
        syncOffsetDragKey = null;
        syncOffsetDragContainerClip = null;
        syncOffsetDragParams = null;
    }

    private void revertPendingSyncOffsetDrag() {
        if (Float.isFinite(syncOffsetDragOrigin) && syncOffsetDragKey != null && syncOffsetDragParams != null) {
            syncOffsetDragParams.put(syncOffsetDragKey, syncOffsetDragOrigin);
            if (syncOffsetDragContainerClip != null) {
                TimelineAudioService.getInstance().refreshAutoSoundEventsIfNeeded(syncOffsetDragContainerClip);
            }
        }
        clearSyncOffsetDragState();
    }

    private static void commitSyncParamChange(
            TimelineModel model,
            TimelineAudioService audioService,
            TimelineClip containerClip,
            Map<String, Object> params,
            String key,
            Object beforeVal,
            Object afterVal,
            String description) {
        Runnable undo = () -> {
            if (beforeVal == null) {
                params.remove(key);
            } else {
                params.put(key, beforeVal);
            }
            audioService.refreshAutoSoundEventsIfNeeded(containerClip);
        };
        Runnable redo = () -> {
            if (afterVal == null) {
                params.remove(key);
            } else {
                params.put(key, afterVal);
            }
            audioService.refreshAutoSoundEventsIfNeeded(containerClip);
        };
        if (model != null) {
            TimelineCommandBridge.execute(new StateChangeCommand(model, description, undo, redo));
        } else {
            redo.run();
        }
    }

    private static int timingIndex(String cur) {
        return switch (cur.toUpperCase()) {
            case "IMPACT" -> 1;
            case "START" -> 2;
            case "PRE_LAND" -> 3;
            default -> 0;
        };
    }

    private static String timingFromIndex(int idx) {
        return switch (idx) {
            case 1 -> "IMPACT";
            case 2 -> "START";
            case 3 -> "PRE_LAND";
            default -> "END";
        };
    }

    private static boolean isDemolitionContainer(UUID containerId) {
        if (containerId == null) {
            return false;
        }
        Container container = DirectorServices.get().containers().getContainer(containerId);
        return container != null && container.getType() == ContainerType.DEMOLITION;
    }

    private static String paramString(Map<String, Object> params, String key, String defaultValue) {
        if (params == null) {
            return defaultValue;
        }
        Object value = params.get(key);
        if (value == null) {
            return defaultValue;
        }
        String text = value.toString();
        return text.isBlank() ? defaultValue : text;
    }
}
