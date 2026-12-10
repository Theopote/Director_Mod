package com.director.ui.timeline.interaction;

import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.i18n.TrackI18n;
import com.director.ui.timeline.commands.DeleteTrackCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioTrack;
import imgui.ImGui;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.List;

/**
 * 处理轨道相关的 CRUD 和菜单渲染。
 */
public class TimelineTrackController {
    private static final Logger LOGGER = LoggerFactory.getLogger(TimelineTrackController.class);

    private final TimelineModel model;
    private final TimelineCommandHistory commandHistory;
    private final Runnable onDataChangedCallback;

    public TimelineTrackController(TimelineModel model, TimelineCommandHistory history, Runnable callback) {
        this.model = model;
        this.commandHistory = history;
        this.onDataChangedCallback = callback;
    }

    /**
     * 打开新建轨道菜单。
     */
    public void openMenu() {
        ImGui.openPopup(DirectorI18n.translate(DirectorLang.Timeline.Dialog.ADD_TRACK_TITLE) + "##AddTrackMenu");
    }

    /**
     * 渲染新建轨道弹出菜单。
     */
    public void renderAddTrackMenu() {
        String popupId = DirectorI18n.translate(DirectorLang.Timeline.Dialog.ADD_TRACK_TITLE) + "##AddTrackMenu";
        if (ImGui.beginPopup(popupId)) {
            ImGui.text(DirectorI18n.translate(DirectorLang.Timeline.Dialog.ADD_TRACK_CHOOSE_TYPE));
            ImGui.separator();

            for (TrackType type : TrackType.values()) {
                if (ImGui.menuItem(TrackI18n.iconAndName(type))) {
                    createNewTrack(type);
                }

                // 显示轨道类型说明
                if (ImGui.isItemHovered()) {
                    ImGui.beginTooltip();
                    ImGui.text(TrackI18n.description(type));
                    ImGui.endTooltip();
                }
            }

            ImGui.endPopup();
        }
    }

    /**
     * 创建新轨道。
     * 
     * <p>通过 AddTrackCommand 创建，并统一处理首条控制轨道激活与撤销。
     * <p>⭐ v1.0：如果是音频轨道，使用 AudioTrack 类
     */
    void createNewTrack(TrackType type) {
        long sameTypeCount = model.getTracks().stream()
                .filter(t -> t.getType() == type)
                .count();

        String trackName = type.getDisplayName() + " " + (sameTypeCount + 1);
        TimelineTrack newTrack;
        
        // 如果是音频轨道，使用 AudioTrack 类
        if (type == TrackType.AUDIO) {
            newTrack = new AudioTrack(trackName);
        } else {
            newTrack = new TimelineTrack(trackName, type);
            if (type == TrackType.ACTOR) {
                newTrack.setActorTrackPayload(new com.director.timeline.model.entity.ActorTrack(trackName));
            }
        }
        
        commandHistory.executeCommand(new com.director.ui.timeline.commands.AddTrackCommand(model, newTrack));
        if (!model.getTracks().contains(newTrack)) return;

        onDataChangedCallback.run();
        LOGGER.info("[TrackController] 创建新轨道 {} (类型: {}, 同类型第 {} 个)",
                trackName, type.getDisplayName(), sameTypeCount + 1);
    }

    /**
    * 删除轨道（支持撤销）。
    */
    public void deleteTrack(TimelineTrack track) {
        if (track == null) {
            return;
        }

        if (!track.getClips().isEmpty()) {
            LOGGER.warn("[TrackController] 轨道 '{}' 包含 {} 个片段，执行可撤销删除",
                    track.getName(), track.getClips().size());
        }

        DeleteTrackCommand cmd = new DeleteTrackCommand(model, track, model.getTracks());
        commandHistory.executeCommand(cmd);

        onDataChangedCallback.run();
        LOGGER.info("[TrackController] 已删除轨道 {} (类型: {})",
                track.getName(), track.getType().getDisplayName());
    }

    /**
     * 上移轨道（交换索引）。
     */
    public void moveTrackUp(TimelineTrack track) {
        if (track == null) {
            return;
        }

        List<TimelineTrack> tracks = model.getTracks();
        int index = tracks.indexOf(track);

        if (index > 0) {
            Collections.swap(tracks, index, index - 1);
            onDataChangedCallback.run();

            LOGGER.info("[TrackController] 上移轨道: {} (索引 {} -> {})",
                    track.getName(), index, index - 1);
        }
    }

    /**
     * 下移轨道（交换索引）。
     */
    public void moveTrackDown(TimelineTrack track) {
        if (track == null) {
            return;
        }

        List<TimelineTrack> tracks = model.getTracks();
        int index = tracks.indexOf(track);

        if (index >= 0 && index < tracks.size() - 1) {
            Collections.swap(tracks, index, index + 1);
            onDataChangedCallback.run();

            LOGGER.info("[TrackController] 下移轨道: {} (索引 {} -> {})",
                    track.getName(), index, index + 1);
        }
    }

    /**
     * 复制轨道（包括所有片段）。
     */
    public void duplicateTrack(TimelineTrack track) {
        if (track == null) {
            return;
        }

        long sameTypeCount = model.getTracks().stream()
                .filter(t -> t.getType() == track.getType())
                .count();
        String newName = track.getType().getDisplayName() + " " + (sameTypeCount + 1);

        TimelineTrack newTrack = new TimelineTrack(newName, track.getType());

        for (TimelineClip clip : track.getClips()) {
            if (clip.getBoundContainerId() != null
                && !(clip instanceof com.director.timeline.model.audio.AudioTimelineClip)) {
                LOGGER.info("[TrackController] 复制轨道时跳过容器片段: {}", clip.getLabel());
                continue;
            }
            TimelineClip newClip = new TimelineClip(clip);
            newClip.setLabel(clip.getLabel() + " (副本)");
            newClip.offsetTime(0.5f);
            newTrack.addClip(newClip);
        }

        model.addTrack(newTrack);
        onDataChangedCallback.run();

        LOGGER.info("[TrackController] 已复制轨道 {} -> {}", track.getName(), newName);
    }
}
