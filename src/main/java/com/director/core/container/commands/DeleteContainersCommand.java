package com.director.core.container.commands;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerState;
import com.director.timeline.container.ContainerTimelineService;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * 批量删除容器的命令。
 */
public class DeleteContainersCommand implements ContainerCommand {
    private static final Logger LOGGER = LoggerFactory.getLogger(DeleteContainersCommand.class);

    private final ContainerManager manager;
    private final List<Container> targets;

    private final List<Container> deletedTree = new ArrayList<>();
    private final List<Container> parents = new ArrayList<>();
    private final List<Integer> indices = new ArrayList<>();
    private final List<ContainerStateSnapshot> states = new ArrayList<>();
    private final List<ClipSnapshot> removedClips = new ArrayList<>();
    private final List<Container> selectionSnapshot = new ArrayList<>();
    private Container primarySelection;
    private Container lastSelection;
    private UUID previousActiveId;
    private TimelineClip previousSelectedClip;
    private boolean captured;
    private boolean executed;

    public DeleteContainersCommand(ContainerManager manager, Collection<Container> containers) {
        this.manager = manager;
        this.targets = manager.getTopLevelSelection(containers);
    }

    @Override
    public void execute() {
        if (targets.isEmpty()) {
            return;
        }
        for (Container target : targets) {
            if (!manager.requireEditableTree(target, "删除")) {
                return;
            }
        }
        captureSnapshot();
        manager.removeContainers(targets);
        executed = targets.stream().noneMatch(manager::isRegistered);
    }

    @Override
    public Result executeResult() {
        execute();
        return executed ? Result.APPLIED : Result.REJECTED;
    }

    boolean replaceWith(Container merged, Container parent, int index) {
        var service = DirectorServices.get().containerTimeline();
        var attempted = new ArrayList<ClipSnapshot>();
        try {
            captureSnapshot();
            for (var snapshot : removedClips) {
                attempted.add(snapshot);
                service.removeClipsForContainer(snapshot.clip.getBoundContainerId());
            }
            executed = manager.replaceLeaves(targets, List.of(new ContainerManager.LeafPlacement(merged, parent, index)));
        } catch (RuntimeException failure) {
            LOGGER.error("合并前移除关联片段失败", failure);
        }
        if (!executed) {
            for (var snapshot : attempted.reversed()) {
                try {
                    if (!snapshot.track.getClips().contains(snapshot.clip) && !snapshot.track.addClip(snapshot.clip)) {
                        throw new IllegalStateException("Original track rejected clip");
                    }
                    snapshot.audioRestore.run();
                } catch (RuntimeException failure) {
                    LOGGER.error("合并失败后恢复原片段失败", failure);
                }
            }
            if (!attempted.isEmpty()) {
                service.invalidateAfterClipRestore();
                service.getTimelineModel().setSelectedClip(previousSelectedClip);
            }
        }
        return executed;
    }

    boolean restoreReplacing(Container merged) {
        if (!executed || !canRestore()) return false;
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        for (var snapshot : removedClips) {
            if (model == null || model.getAllTracks().stream().noneMatch(track -> track == snapshot.track)
                    || model.findTrackForClip(snapshot.clip) != null || !snapshot.track.canAddClip(snapshot.state)) {
                return false;
            }
        }
        var placements = new ArrayList<ContainerManager.LeafPlacement>();
        for (int i = 0; i < deletedTree.size(); i++) {
            placements.add(new ContainerManager.LeafPlacement(deletedTree.get(i), parents.get(i), indices.get(i)));
        }
        var service = DirectorServices.get().containerTimeline();
        var added = new ArrayList<ClipSnapshot>();
        try {
            for (var snapshot : removedClips) {
                snapshot.clip.restoreStateFrom(snapshot.state);
                if (!snapshot.track.addClip(snapshot.clip)) return false;
                added.add(snapshot);
                snapshot.audioRestore.run();
            }
            if (!manager.replaceLeaves(List.of(merged), placements)) return false;
        } catch (RuntimeException failure) {
            LOGGER.error("撤销合并失败，保留合并结果", failure);
            return false;
        } finally {
            if (manager.isRegistered(merged)) {
                for (var snapshot : added.reversed()) {
                    try {
                        service.removeClipsForContainer(snapshot.clip.getBoundContainerId());
                    } catch (RuntimeException failure) {
                        snapshot.track.removeClip(snapshot.clip);
                        LOGGER.error("清理未提交的音频关联失败", failure);
                    }
                }
            }
        }
        if (!added.isEmpty()) service.invalidateAfterClipRestore();
        if (previousSelectedClip != null && model != null && model.getSelectedClip() == null
                && model.findTrackForClip(previousSelectedClip) != null) model.setSelectedClip(previousSelectedClip);
        restoreContainerStates();
        restoreSelectionAndActive();
        return true;
    }

    @Override
    public void undo() {
        if (!captured || !executed) {
            return;
        }
        if (!canRestore()) {
            return;
        }

        List<Container> items = new ArrayList<>();
        List<Container> restoreParents = new ArrayList<>();
        List<Integer> restoreIndices = new ArrayList<>();
        for (int i = 0; i < deletedTree.size(); i++) {
            Container item = deletedTree.get(i);
            if (manager.isRegistered(item)) {
                continue;
            }
            Container parent = parents.get(i);
            if (parent != null && !manager.isRegistered(parent) && !deletedTree.contains(parent)) {
                parent = null;
            }
            items.add(item);
            restoreParents.add(parent);
            restoreIndices.add(indices.get(i));
        }
        manager.restoreContainersAtPositions(items, restoreParents, restoreIndices);
        restoreAfterAttach();
    }

    private void restoreAfterAttach() {
        restoreContainerStates();
        restoreTimelineClips();
        restoreSelectionAndActive();
    }

    private void restoreSelectionAndActive() {
        manager.restoreSelection(selectionSnapshot, primarySelection, lastSelection);
        if (previousActiveId != null && manager.getActive() == null
                && manager.getContainer(previousActiveId) != null) {
            manager.setActive(previousActiveId);
        }
        executed = false;
    }

    @Override
    public Result undoResult() {
        if (!executed) {
            return Result.NO_CHANGE;
        }
        undo();
        return executed ? Result.REJECTED : Result.APPLIED;
    }

    @Override
    public String getDescription() {
        return "删除容器 (" + targets.size() + ")";
    }

    boolean canRestore() {
        for (int i = 0; i < deletedTree.size(); i++) {
            Container container = deletedTree.get(i);
            Container parent = parents.get(i);
            if (container.isLocked()
                    || (parent != null && manager.isRegistered(parent) && !manager.isEditable(parent))) {
                LOGGER.warn("[DeleteContainersCommand] 撤销删除失败：容器 {} 或其父容器已被锁定",
                    container.getName());
                return false;
            }
        }
        return true;
    }

    void captureSnapshot() {
        if (captured) {
            return;
        }
        Container active = manager.getActive();
        previousActiveId = active != null ? active.getId() : null;
        primarySelection = manager.getSelectedContainer();
        lastSelection = manager.getLastSelectedContainer();
        selectionSnapshot.clear();
        selectionSnapshot.addAll(manager.getSelectedContainers());

        deletedTree.clear();
        parents.clear();
        indices.clear();
        states.clear();
        removedClips.clear();
        targets.stream().sorted(Comparator.comparingInt(this::indexInParent)).forEach(this::collectTree);
        captureTimelineClips();
        captured = true;
    }

    private void collectTree(Container container) {
        Container parent = container.getParent();
        deletedTree.add(container);
        parents.add(parent);
        indices.add(indexInParent(container));
        states.add(new ContainerStateSnapshot(container, container.getState()));
        for (Container child : container.getChildrenView()) {
            collectTree(child);
        }
    }

    private int indexInParent(Container container) {
        Container parent = container.getParent();
        return parent == null ? manager.getRootContainersView().indexOf(container) : parent.indexOfChild(container);
    }

    private void captureTimelineClips() {
        ContainerTimelineService service = DirectorServices.get().containerTimeline();
        TimelineModel model = service.getTimelineModel();
        if (model == null) {
            return;
        }
        previousSelectedClip = model.getSelectedClip();
        for (Container container : deletedTree) {
            for (TimelineClip clip : service.findClipsForContainer(container.getId())) {
                TimelineTrack track = model.findTrackForClip(clip);
                if (track != null) {
                    removedClips.add(new ClipSnapshot(
                        track, clip, clip.snapshot(), service.captureAudioRemovalState(clip)));
                }
            }
        }
    }

    private void restoreContainerStates() {
        for (ContainerStateSnapshot snapshot : states) {
            if (manager.isRegistered(snapshot.container)) {
                snapshot.container.setState(snapshot.state);
            }
        }
    }

    private void restoreTimelineClips() {
        ContainerTimelineService service = DirectorServices.get().containerTimeline();
        TimelineModel model = service.getTimelineModel();
        if (model == null) {
            return;
        }
        boolean restored = false;
        for (ClipSnapshot snapshot : removedClips) {
            if (model.findTrackForClip(snapshot.clip) != null
                    || model.getAllTracks().stream().noneMatch(track -> track == snapshot.track)) {
                continue;
            }
            snapshot.clip.restoreStateFrom(snapshot.state);
            if (!snapshot.track.addClip(snapshot.clip)) {
                LOGGER.warn("[DeleteContainersCommand] 片段 {} 恢复被轨道拒绝", snapshot.clip.getLabel());
                continue;
            }
            try {
                snapshot.audioRestore.run();
                restored = true;
            } catch (Exception ex) {
                snapshot.track.removeClip(snapshot.clip);
                LOGGER.warn("[DeleteContainersCommand] 恢复片段 {} 的音频失败: {}",
                    snapshot.clip.getLabel(), ex.getMessage());
            }
        }
        if (restored) {
            service.invalidateAfterClipRestore();
        }
        if (previousSelectedClip != null && model.getSelectedClip() == null
                && model.findTrackForClip(previousSelectedClip) != null) {
            model.setSelectedClip(previousSelectedClip);
        }
    }

    private record ContainerStateSnapshot(Container container, ContainerState state) {}

    private record ClipSnapshot(TimelineTrack track, TimelineClip clip,
                                TimelineClip state, Runnable audioRestore) {}
}