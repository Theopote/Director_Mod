package com.director.ui.commands.impl;

import com.director.ui.commands.TimelineCommands;
import com.director.ui.dialogs.DialogManager;
import com.director.ui.panels.TimelinePanel;
import com.director.timeline.navigation.TimelineNavigationPoints;
import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.timeline.commands.AddMarkerCommand;
import com.director.ui.timeline.commands.AddTrackCommand;
import com.director.ui.timeline.commands.MoveTrackCommand;
import com.director.ui.timeline.commands.SplitClipCommand;
import com.director.timeline.model.TimelineMarker;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioTrack;
import com.director.timeline.model.camera.path.CameraPathType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

public final class TimelineCommandsImpl implements TimelineCommands {

    private static final Logger LOGGER = LoggerFactory.getLogger(TimelineCommandsImpl.class);

    private final TimelinePanel timelinePanel;
    private final TimelineModel timelineModel;
    private final DialogManager dialogManager;

    public TimelineCommandsImpl(TimelinePanel timelinePanel, TimelineModel timelineModel, DialogManager dialogManager) {
        this.timelinePanel = timelinePanel;
        this.timelineModel = timelineModel;
        this.dialogManager = dialogManager;
    }

    @Override
    public void openTimelineSettings() {
        dialogManager.showTimelineSettingsDialog();
    }

    @Override
    public void keyActorPose() {
        com.director.ui.actor.pose.ActorPoseKeyActions.keySelected(timelineModel);
    }

    @Override
    public void seekActorKey(boolean forward) {
        com.director.ui.actor.pose.ActorPoseKeyActions.seekSelected(timelineModel, forward);
    }

    @Override
    public void zoomToFit() {
        if (timelinePanel != null) {
            timelinePanel.zoomToFit();
        }
    }

    @Override
    public void zoomBy(float wheel) {
        if (timelinePanel != null) timelinePanel.zoomBySteps(wheel);
    }

    @Override
    public void scrollToPlayhead() {
        if (timelinePanel != null) {
            timelinePanel.scrollToPlayhead();
        }
    }

    @Override
    public void addCameraTrack(CameraPathType type) {
        if (timelineModel == null) {
            LOGGER.warn("[Commands] TimelineModel 不可用，无法添加摄像机轨道");
            return;
        }

        try {
            long sameTypeCount = timelineModel.getTracks().stream()
                    .filter(t -> t.getType() == TrackType.CAMERA)
                    .count();

            String trackName = "摄像机轨道 " + (sameTypeCount + 1);
            TimelineTrack newTrack = new TimelineTrack(trackName, TrackType.CAMERA);

            addTrackViaCommand(newTrack);
            LOGGER.info("[Commands] 已添加摄像机轨道: {}", trackName);
        } catch (Exception e) {
            LOGGER.error("[Commands] 添加摄像机轨道失败: {}", e.getMessage(), e);
        }
    }

    @Override
    public void addActorTrack() {
        if (timelineModel == null) {
            LOGGER.warn("[Commands] TimelineModel 不可用，无法添加演员轨道");
            return;
        }

        try {
            long sameTypeCount = timelineModel.getTracks().stream()
                    .filter(t -> t.getType() == TrackType.ACTOR)
                    .count();

            String trackName = "演员轨道 " + (sameTypeCount + 1);
            TimelineTrack newTrack = new TimelineTrack(trackName, TrackType.ACTOR);

            addTrackViaCommand(newTrack);
            LOGGER.info("[Commands] 已添加演员轨道: {}", trackName);
        } catch (Exception e) {
            LOGGER.error("[Commands] 添加演员轨道失败: {}", e.getMessage(), e);
        }
    }

    @Override
    public void addWeatherTrack() {
        if (timelineModel == null) {
            LOGGER.warn("[Commands] TimelineModel 不可用，无法添加天气轨道");
            return;
        }

        try {
            long sameTypeCount = timelineModel.getTracks().stream()
                    .filter(t -> t.getType() == TrackType.WEATHER)
                    .count();

            String trackName = "天气轨道 " + (sameTypeCount + 1);
            TimelineTrack newTrack = new TimelineTrack(trackName, TrackType.WEATHER);

            addTrackViaCommand(newTrack);
            LOGGER.info("[Commands] 已添加天气轨道: {}", trackName);
        } catch (Exception e) {
            LOGGER.error("[Commands] 添加天气轨道失败: {}", e.getMessage(), e);
        }
    }

    @Override
    public void addAudioTrack() {
        if (timelineModel == null) {
            LOGGER.warn("[Commands] TimelineModel 不可用，无法添加音频轨道");
            return;
        }

        try {
            long sameTypeCount = timelineModel.getTracks().stream()
                    .filter(t -> t.getType() == TrackType.AUDIO)
                    .count();

            String trackName = "音频轨道 " + (sameTypeCount + 1);
            AudioTrack newTrack = new AudioTrack(trackName);

            addTrackViaCommand(newTrack);
            LOGGER.info("[Commands] 已添加音频轨道: {}", trackName);
        } catch (Exception e) {
            LOGGER.error("[Commands] 添加音频轨道失败: {}", e.getMessage(), e);
        }
    }

    private void addTrackViaCommand(TimelineTrack track) {
        AddTrackCommand command = new AddTrackCommand(timelineModel, track);
        if (timelinePanel != null) {
            timelinePanel.executeCommand(command);
        } else {
            command.execute();
        }
    }

    @Override
    public void undo() {
        if (timelinePanel != null) {
            timelinePanel.undo();
            LOGGER.debug("[TimelineCommands] 撤销操作");
        } else {
            LOGGER.warn("[TimelineCommands] TimelinePanel 不可用，无法撤销");
        }
    }

    @Override
    public void redo() {
        if (timelinePanel != null) {
            timelinePanel.redo();
            LOGGER.debug("[TimelineCommands] 重做操作");
        } else {
            LOGGER.warn("[TimelineCommands] TimelinePanel 不可用，无法重做");
        }
    }

    @Override
    public void deleteSelected() {
        if (timelinePanel != null) {
            timelinePanel.deleteSelected();
            LOGGER.debug("[TimelineCommands] 删除选中项");
        } else {
            LOGGER.warn("[TimelineCommands] TimelinePanel 不可用，无法删除");
        }
    }

    @Override
    public void cutSelected() {
        if (timelinePanel != null) {
            timelinePanel.cutSelected();
            LOGGER.debug("[TimelineCommands] 剪切选中片段");
        } else {
            LOGGER.warn("[TimelineCommands] TimelinePanel 不可用，无法剪切");
        }
    }

    @Override
    public void copySelected() {
        if (timelinePanel != null) {
            timelinePanel.copySelected();
            LOGGER.debug("[TimelineCommands] 复制选中片段");
        } else {
            LOGGER.warn("[TimelineCommands] TimelinePanel 不可用，无法复制");
        }
    }

    @Override
    public void paste() {
        if (timelinePanel != null) {
            timelinePanel.paste();
            LOGGER.debug("[TimelineCommands] 粘贴片段");
        } else {
            LOGGER.warn("[TimelineCommands] TimelinePanel 不可用，无法粘贴");
        }
    }

    @Override
    public void moveSelectedTrack(boolean up) {
        if (timelineModel == null) return;
        TimelineTrack track = TimelineNavigationPoints.trackForSelection(timelineModel);
        if (track == null) return;
        int index = timelineModel.getTracks().indexOf(track);
        int target = up ? index - 1 : index + 1;
        MoveTrackCommand command = new MoveTrackCommand(timelineModel, index, target);
        if (timelinePanel != null) timelinePanel.executeCommand(command);
        else command.execute();
    }

    @Override
    public void splitSelectedClip() {
        if (timelineModel == null) return;
        var clip = timelineModel.getSelectedClip();
        if (clip == null || !SplitClipCommand.canSplit(clip, timelineModel.getCurrentTime())) return;
        SplitClipCommand command = new SplitClipCommand(timelineModel, clip.getParentTrack(), clip, timelineModel.getCurrentTime());
        if (timelinePanel != null) timelinePanel.executeCommand(command);
        else command.execute();
    }

    @Override
    public void addMarkerAtPlayhead() {
        if (timelineModel == null) return;
        float time = timelineModel.getCurrentTime();
        String name = DirectorI18n.translate(DirectorLang.Timeline.DefaultNames.MARKER_AT,
                String.format(Locale.ROOT, "%.2f", time));
        AddMarkerCommand command = new AddMarkerCommand(timelineModel, new TimelineMarker(name, time));
        if (timelinePanel != null) timelinePanel.executeCommand(command);
        else command.execute();
    }

    @Override
    public void cancelInteraction() {
        if (timelinePanel != null) {
            timelinePanel.cancelInteraction();
            LOGGER.debug("[TimelineCommands] 取消时间线交互");
        } else {
            LOGGER.warn("[TimelineCommands] TimelinePanel 不可用，无法取消交互");
        }
    }
}
