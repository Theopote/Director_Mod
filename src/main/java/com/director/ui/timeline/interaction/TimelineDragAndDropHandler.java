package com.director.ui.timeline.interaction;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerType;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.ui.timeline.commands.ContainerDropCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 处理时间轴上的拖放逻辑：容器拖入轨道、时间吸附、初始时长估算。
 */
public class TimelineDragAndDropHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(TimelineDragAndDropHandler.class);

    private final TimelineModel model;
    private final Runnable onDataChangedCallback;

    public TimelineDragAndDropHandler(TimelineModel model, Runnable onDataChangedCallback) {
        this.model = model;
        this.onDataChangedCallback = onDataChangedCallback;
    }

    /**
     * 处理拖放目标区域。
     *
     * @return 目标轨道索引（用于高亮显示）-1 表示无有效目标。
     */
    public int handleDragDropTarget(float trackRegionTop, float scrollY, float contentX,
                                   com.director.ui.timeline.render.TimelineRenderMath math) {
        int dropTargetIndex = -1;

        if (ImGui.beginDragDropTarget()) {
            try {
                float mouseX = ImGui.getMousePosX();
                int targetTrackIndex = math.headerAtContentY(ImGui.getMousePosY() - trackRegionTop + scrollY);
                boolean isValidTrack = checkTrackValidity(targetTrackIndex);
                boolean canAutoCreateTrack = !isValidTrack && shouldAutoCreateContainerTrack(model);
                dropTargetIndex = isValidTrack ? targetTrackIndex : -1;

                if (ImGui.getDragDropPayload(com.director.ui.actor.pose.ActorMotionDrop.TYPE)
                        instanceof com.director.ui.actor.pose.ActorMotionDrop motion) {
                    var rows=math.getRowLayout();
                    int actorRow=rows==null ? targetTrackIndex : rows.ownerAt(ImGui.getMousePosY()-trackRegionTop+scrollY);
                    var track=model.getTrackAt(actorRow);
                    float start=model.screenToTime(mouseX,contentX);
                    float end=start+motion.span();
                    String problem=null;
                    try {
                        if (mouseX<contentX) throw new IllegalArgumentException("请拖到时间线内容区域");
                        end=motion.previewEnd(model,track,start);
                    } catch (IllegalArgumentException failure) { problem=failure.getMessage(); }
                    if (track!=null && mouseX>=contentX && Float.isFinite(end)) {
                        var draw=ImGui.getWindowDrawList();
                        float top=trackRegionTop+math.trackContentY(actorRow)-scrollY+1;
                        float bottom=top+Math.max(4,math.trackHeaderHeight(actorRow)-2);
                        float right=Math.max(mouseX+3,math.timeToX(end));
                        int fill=problem==null ? ImGui.getColorU32(.15f,.8f,.56f,.45f) : ImGui.getColorU32(1,.27f,.3f,.45f);
                        draw.addRectFilled(mouseX,top,right,bottom,fill,3);
                        draw.addRect(mouseX,top,right,bottom,ImGui.getColorU32(1,1,1,.75f),3);
                    }
                    if (problem!=null) ImGui.setTooltip(problem);
                    if (ImGui.acceptDragDropPayload(com.director.ui.actor.pose.ActorMotionDrop.TYPE)==null) return -1;
                    try {
                        if (problem!=null) throw new IllegalArgumentException(problem);
                        motion.insert(model,track,start);
                        if (onDataChangedCallback!=null) onDataChangedCallback.run();
                    } catch (IllegalArgumentException failure) {
                        var client=net.minecraft.client.MinecraftClient.getInstance();
                        if (client.inGameHud!=null) client.inGameHud.setOverlayMessage(
                                net.minecraft.text.Text.literal(failure.getMessage()),false);
                    }
                    return -1;
                }
                if (ImGui.acceptDragDropPayload(com.director.ui.voxel.VoxelAssetDrop.TYPE)
                        instanceof com.director.ui.voxel.VoxelAssetDrop drop) {
                    var target = model.getTrackAt(targetTrackIndex);
                    if (model.isPlaying() || target==null || target.getType()!=TrackType.VOXEL || target.isLocked()
                            || !drop.insert(model,target,model.screenToTime(mouseX,contentX),false)) {
                        var client = net.minecraft.client.MinecraftClient.getInstance();
                        if (client.inGameHud!=null) client.inGameHud.setOverlayMessage(
                                net.minecraft.text.Text.translatable("gui.director.graphics.noSpace"),false);
                    } else if (onDataChangedCallback!=null) onDataChangedCallback.run();
                    return -1;
                }
                Object payload = ImGui.acceptDragDropPayload("DIRECTOR_CONTAINER");
                if (payload != null) {
                    String containerId = (String) payload;
                    dropTargetIndex = -1;
                    if (isValidTrack) {
                        handleContainerDropToTrack(containerId, targetTrackIndex, mouseX, contentX);
                    } else if (canAutoCreateTrack) {
                        handleContainerDropWithNewTrack(containerId, mouseX, contentX);
                    } else {
                        LOGGER.warn("[DragDrop] Reject drop: target track is unavailable for containers");
                        notifyRejected();
                    }
                }

                ImGui.acceptDragDropPayload("DIRECTOR_ITEM");
            } finally {
                ImGui.endDragDropTarget();
            }
        }

        return dropTargetIndex;
    }

    public static boolean hasAnyContainerTrack(TimelineModel model) {
        if (model == null) return false;
        for (TimelineTrack track : model.getAllTracks()) {
            if (track != null && track.getType() == TrackType.CONTAINER) {
                return true;
            }
        }
        return false;
    }

    public static boolean shouldAutoCreateContainerTrack(TimelineModel model) {
        return model != null
                && !model.isPlaying()
                && !model.isScrubbing()
                && !hasAnyContainerTrack(model);
    }

    private boolean checkTrackValidity(int index) {
        if (model.isPlaying() || model.isScrubbing() || index < 0 || index >= model.getTrackCount()) {
            return false;
        }
        TimelineTrack track = model.getTrackAt(index);
        return track != null
                && track.getType() == TrackType.CONTAINER
                && !track.isLocked();
    }

    private void handleContainerDropToTrack(String payload, int trackIndex, float mouseX, float contentX) {
        try {
            TimelineTrack targetTrack = model.getTrackAt(trackIndex);
            if (targetTrack == null || targetTrack.getType() != TrackType.CONTAINER
                    || targetTrack.isLocked() || model.isPlaying() || model.isScrubbing()) {
                notifyRejected();
                return;
            }
            List<Container> containers = resolveDropContainers(payload);
            if (containers == null) {
                notifyRejected();
                return;
            }

            float dropTime = model.screenToTime(mouseX, contentX);
            var result = TimelineCommandBridge.execute(new ContainerDropCommand(
                    model, targetTrack, containers, dropTime, onDataChangedCallback));
            if (result != com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED) notifyRejected();
        } catch (IllegalArgumentException | IllegalStateException e) {
            LOGGER.warn("[DragDrop] Reject container drop: {}", e.getMessage());
            notifyRejected();
        } catch (Exception e) {
            LOGGER.error("[DragDrop] Failed to drop containers", e);
            notifyRejected();
        }
    }

    private void handleContainerDropWithNewTrack(String payload, float mouseX, float contentX) {
        try {
            if (!shouldAutoCreateContainerTrack(model)) {
                notifyRejected();
                return;
            }
            List<Container> containers = resolveDropContainers(payload);
            if (containers == null) {
                notifyRejected();
                return;
            }

            float dropTime = model.screenToTime(mouseX, contentX);
            var result = TimelineCommandBridge.execute(ContainerDropCommand.createWithNewTrack(
                    model, containers, dropTime, onDataChangedCallback));
            if (result != com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED) notifyRejected();
        } catch (IllegalArgumentException | IllegalStateException e) {
            LOGGER.warn("[DragDrop] Reject container auto-track drop: {}", e.getMessage());
            notifyRejected();
        } catch (Exception e) {
            LOGGER.error("[DragDrop] Failed to drop containers onto auto-created track", e);
            notifyRejected();
        }
    }

    private List<Container> resolveDropContainers(String payload) {
        List<UUID> ids = parsePayload(payload);
        if (ids.isEmpty()) {
            return null;
        }
        var containerTimeline = DirectorServices.get().containerTimeline();
        List<Container> containers = new ArrayList<>(ids.size());
        for (UUID id : ids) {
            Container container = DirectorServices.get().containers().getContainer(id);
            if (container == null || container.getType() == ContainerType.GROUP || container.isLocked()) {
                LOGGER.warn("[DragDrop] Reject drop: container is missing, grouped or locked: {}", id);
                return null;
            }
            if (containerTimeline.isContainerOnTimeline(id)) {
                LOGGER.warn("[DragDrop] Reject duplicate drop: container {} ({}) is already on the timeline",
                        container.getName(), id);
                com.director.core.container.ContainerStatusFeedback.show(
                        "容器「" + container.getName() + "」已在时间线上，请在时间线中直接移动或使用定位功能");
                return null;
            }
            containers.add(container);
        }
        return containers;
    }

    private static void notifyRejected() {
        var client = net.minecraft.client.MinecraftClient.getInstance();
        if (client != null && client.player != null) client.player.sendMessage(net.minecraft.text.Text.translatable("gui.director.timeline.container_drop_rejected"), true);
    }

    private static List<UUID> parsePayload(String payload) {
        if (payload == null || payload.isBlank()) {
            return List.of();
        }
        List<UUID> ids = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        for (String value : payload.split(",")) {
            UUID id = UUID.fromString(value.trim());
            if (!seen.add(id)) {
                throw new IllegalArgumentException("Duplicate container in drop payload");
            }
            ids.add(id);
        }
        return ids;
    }
}
