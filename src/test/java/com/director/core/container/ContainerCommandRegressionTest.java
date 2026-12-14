package com.director.core.container;

import com.director.core.DirectorServices;
import com.director.core.container.commands.ContainerCommand;
import com.director.core.container.commands.DeleteContainerCommand;
import com.director.core.container.commands.DeleteContainersCommand;
import com.director.core.container.commands.RenameContainerCommand;
import com.director.core.container.commands.MergeContainersCommand;
import com.director.core.container.commands.GroupContainersCommand;
import com.director.core.container.commands.MoveContainersCommand;
import com.director.core.container.visibility.ContainerVisibilityService;
import com.director.timeline.container.ContainerTimelineService;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.ui.container.ContainerTimelineCommandAdapter;
import com.director.ui.container.ContainerCommandService;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ContainerCommandRegressionTest {
    private ContainerManager manager;
    private ContainerTimelineService timelineService;
    private TimelineModel previousModel;
    private final List<Container> created = new ArrayList<>();

    @Test void headlessDeleteAndUndoKeepUnownedAudioEventsAndOtherClips() {
        var owner = register("silent panel", ContainerType.GENERAL);
        var clip = boundClip(owner);
        var track = new TimelineTrack("container", TrackType.CONTAINER);
        assertTrue(track.addClip(clip));
        var model = timelineService.getTimelineModel();
        model.addTrack(track);
        var audio = new com.director.timeline.model.audio.AudioTrack("sounds");
        var linked = new com.director.timeline.model.audio.AudioTimelineClip("linked", 0, 1, 0);
        linked.setBoundContainerId(owner.getId());
        var unrelated = new com.director.timeline.model.audio.AudioTimelineClip("manual", 0, 1, 0);
        var event = new com.director.timeline.model.audio.AudioEvent("manual", "minecraft:test", .5f);
        assertTrue(audio.addClip(linked));
        assertTrue(audio.addClip(unrelated));
        audio.addEvent(event);
        model.addTrack(audio);
        timelineService.setAudioSync(null);
        var command = new DeleteContainersCommand(manager, List.of(owner));
        for (int i = 0; i < 2; i++) {
            assertEquals(ContainerCommand.Result.APPLIED, command.executeResult());
            assertNull(linked.getParentTrack());
            assertSame(audio, unrelated.getParentTrack());
            assertSame(event, audio.getEventById(event.getId()));
            assertEquals(ContainerCommand.Result.APPLIED, command.undoResult());
            assertSame(track, clip.getParentTrack());
            assertSame(audio, linked.getParentTrack());
            assertEquals(2, audio.getClips().size());
            assertEquals(1, audio.getEvents().size());
        }
    }

    @Test
    void rejectCyclesBeforeDetachingAndAllowSiblingReordering() {
        var root = new Container("root");
        var child = new Container("child");
        var other = new Container("other");
        var leaf = new Container("leaf");
        root.addChild(child);
        root.addChild(other);
        child.addChild(leaf);
        root.addChildAt(child, 1);
        assertEquals(List.of(other, child), root.getChildren());
        assertThrows(IllegalArgumentException.class, () -> leaf.addChild(root));
        assertNull(root.getParent());
        assertSame(child, leaf.getParent());
        root.addChild(leaf);
        assertFalse(child.hasChildren());
    }

    @Test
    void ignoreNullAndFreezeMutableBlockCoordinates() {
        var c = new Container("blocks");
        var pos = new BlockPos.Mutable(1, 2, 3);
        c.addBlocks(java.util.Arrays.asList(null, pos, pos));
        pos.set(4, 5, 6);
        assertEquals(Set.of(new BlockPos(1, 2, 3)), c.getBlocks());
    }

    @Test
    void duplicateUndoCanRetryAfterUnlock() {
        var source = register("source", ContainerType.GENERAL);
        var command = new com.director.core.container.commands.DuplicateContainersCommand(manager, List.of(source));
        assertEquals(ContainerCommand.Result.APPLIED, command.executeResult());
        var duplicate = manager.getSelectedContainers().iterator().next();
        assertNotSame(source, duplicate);
        created.add(duplicate);
        duplicate.setLocked(true);
        try {
            assertEquals(ContainerCommand.Result.REJECTED, command.undoResult());
            assertTrue(manager.isRegistered(duplicate));
        } finally {
            duplicate.setLocked(false);
        }
        assertEquals(ContainerCommand.Result.APPLIED, command.undoResult());
        assertFalse(manager.isRegistered(duplicate));
        assertEquals(ContainerCommand.Result.NO_CHANGE, command.undoResult());
    }

    @BeforeEach
    void setUp() {
        DirectorServices.initialize();
        manager = DirectorServices.get().containers();
        timelineService = DirectorServices.get().containerTimeline();
        previousModel = timelineService.getTimelineModel();
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        timelineService.setTimelineModel(model);
    }

    @AfterEach
    void tearDown() {
        for (Container container : created.reversed()) {
            if (manager.isRegistered(container)) {
                manager.removeContainer(container);
            }
        }
        timelineService.setTimelineModel(previousModel);
    }

    @Test
    void ownershipFilteringPreservesOrderAndWorldRules() {
        Container first = register("ownership first", ContainerType.GENERAL);
        Container second = register("ownership second", ContainerType.GENERAL);
        RegistryKey<net.minecraft.world.World> firstWorld =
                RegistryKey.of(RegistryKeys.WORLD, Identifier.of("test", "first"));
        RegistryKey<net.minecraft.world.World> secondWorld =
                RegistryKey.of(RegistryKeys.WORLD, Identifier.of("test", "second"));
        first.setLevelKey(firstWorld);
        second.setLevelKey(secondWorld);
        BlockPos firstBlock = new BlockPos(1, 2, 3);
        BlockPos otherDimensionBlock = new BlockPos(4, 5, 6);
        BlockPos free = new BlockPos(7, 8, 9);
        first.addBlocks(List.of(firstBlock));
        second.addBlocks(List.of(otherDimensionBlock));

        var candidates = java.util.Arrays.asList(free, firstBlock, null, otherDimensionBlock, free);
        assertEquals(List.of(free, otherDimensionBlock),
                new ArrayList<>(manager.filterUnownedBlocks(candidates, firstWorld, null)));
        assertEquals(List.of(free, firstBlock, otherDimensionBlock),
                new ArrayList<>(manager.filterUnownedBlocks(candidates, firstWorld, first.getId())));
        assertEquals(List.of(free),
                new ArrayList<>(manager.filterUnownedBlocks(candidates, null, null)));
    }

    @Test
    void smallSelectionDoesNotTraverseLargeContainerGeometry() {
        class CountingContainer extends Container {
            int geometryReads;
            CountingContainer() { super("ownership-count-" + System.nanoTime()); }
            @Override
            public Set<BlockPos> getBlocksView() {
                geometryReads++;
                return super.getBlocksView();
            }
        }
        CountingContainer large = new CountingContainer();
        large.addBlocks(java.util.stream.IntStream.range(0, 1000)
                .mapToObj(x -> new BlockPos(x, 0, 0)).toList());
        manager.addContainer(large);
        created.add(large);
        large.geometryReads = 0;

        BlockPos free = new BlockPos(2000, 0, 0);
        assertEquals(Set.of(free), manager.filterUnownedBlocks(
                List.of(BlockPos.ORIGIN, free), null, null));
        assertEquals(0, large.geometryReads);
    }

    @Test
    void mergePublishesOnlyCompleteReplacementAndRejectsRepeatedExecution() {
        var a = register("atomic first", ContainerType.GENERAL);
        var b = register("atomic second", ContainerType.GENERAL);
        var world = RegistryKey.of(RegistryKeys.WORLD, Identifier.of("test", "atomic"));
        a.setLevelKey(world);
        b.setLevelKey(world);
        a.addBlocks(List.of(BlockPos.ORIGIN));
        b.addBlocks(List.of(BlockPos.ORIGIN.up()));
        var command = new MergeContainersCommand(manager, List.of(a, b), "atomic result");
        var observations = new ArrayList<Integer>();
        var listener = new ContainerManager.ContainerListener() {
            @Override public void onContainerAdded(Container c) {
                observations.add(c.getBlockCount());
                assertEquals(c == a || c == b, manager.isRegistered(a));
                assertEquals(manager.isRegistered(a), manager.isRegistered(b));
            }
        };
        var failing = new ContainerManager.ContainerListener() {
            @Override public void onContainerAdded(Container c) {
                throw new IllegalStateException("simulated observer failure");
            }
        };
        manager.addListener(failing);
        manager.addListener(listener);
        var perf = com.director.config.DirectorConfig.getConfig().performance;
        int old = perf.maxBlocksPerContainer;
        try {
            perf.maxBlocksPerContainer = 1;
            assertEquals(ContainerCommand.Result.REJECTED, command.executeResult());
            assertNull(command.getMergedContainer());
            assertTrue(observations.isEmpty());
            assertTrue(manager.isRegistered(a) && manager.isRegistered(b));
            perf.maxBlocksPerContainer = 2;
            assertEquals(ContainerCommand.Result.APPLIED, command.executeResult());
            created.add(command.getMergedContainer());
            assertEquals(ContainerCommand.Result.NO_CHANGE, command.executeResult());
            assertEquals(List.of(2), observations);
            assertEquals(ContainerCommand.Result.APPLIED, command.undoResult());
            assertEquals(List.of(2, 1, 1), observations);
        } finally {
            manager.removeListener(failing);
            perf.maxBlocksPerContainer = old;
            manager.removeListener(listener);
        }
    }

    @Test
    void mergeRejectsDuplicateAndNonLeafSources() {
        var a = register("duplicate source", ContainerType.GENERAL);
        var b = register("other source", ContainerType.GENERAL);
        var child = register("nested", ContainerType.GENERAL);
        assertEquals(ContainerCommand.Result.REJECTED,
                new MergeContainersCommand(manager, List.of(a, a), "duplicate").executeResult());
        manager.moveContainerToParent(child, a);
        assertSame(a, child.getParent());
        assertEquals(ContainerCommand.Result.REJECTED,
                new MergeContainersCommand(manager, List.of(a, b), "nested").executeResult());
        assertSame(a, child.getParent());
    }

    @Test
    void mergeRejectsAudioFailuresAndCanRetryBothDirections() {
        var first = register("audio first", ContainerType.GENERAL);
        var second = register("audio second", ContainerType.GENERAL);
        var clip = boundClip(first);
        var track = new TimelineTrack("source", TrackType.CONTAINER);
        assertTrue(track.addClip(clip));
        var model = timelineService.getTimelineModel();
        model.addTrack(track);
        model.setSelectedClip(clip);
        class Audio implements com.director.timeline.container.ContainerClipAudioSync {
            boolean linked = true, failRemove = true, failRestore;
            public void updateLinkedAudioClipLabel(java.util.UUID id, String name) {}
            public void onClipRemoved(TimelineClip owner) {
                linked = false;
                if (failRemove) throw new IllegalStateException("remove");
            }
            public Runnable captureRemovalState(TimelineClip owner) {
                return () -> {
                    linked = true;
                    if (failRestore) throw new IllegalStateException("restore");
                };
            }
        }
        var audio = new Audio();
        timelineService.setAudioSync(audio);
        var command = new MergeContainersCommand(manager, List.of(first, second), "audio merged");
        try {
            assertEquals(ContainerCommand.Result.REJECTED, command.executeResult());
            assertSame(track, clip.getParentTrack());
            assertSame(clip, model.getSelectedClip());
            assertTrue(audio.linked && manager.isRegistered(first));
            audio.failRemove = false;
            assertEquals(ContainerCommand.Result.APPLIED, command.executeResult());
            created.add(command.getMergedContainer());
            audio.failRestore = true;
            assertEquals(ContainerCommand.Result.REJECTED, command.undoResult());
            assertTrue(manager.isRegistered(command.getMergedContainer()));
            assertFalse(audio.linked);
            assertNull(clip.getParentTrack());
            audio.failRestore = false;
            assertEquals(ContainerCommand.Result.APPLIED, command.undoResult());
            assertTrue(audio.linked);
            assertSame(track, clip.getParentTrack());
        } finally {
            timelineService.setAudioSync(null);
        }
    }

    @Test
    void rejectedVisibilitySubmissionRestoresTimelineWithoutPublishingMerge() {
        var a = register("visibility first", ContainerType.GENERAL);
        var b = register("visibility second", ContainerType.GENERAL);
        a.setLevelKey(RegistryKey.of(RegistryKeys.WORLD, Identifier.of("test", "visibility")));
        a.addBlocks(List.of(BlockPos.ORIGIN));
        a.setState(ContainerState.HIDDEN, false);
        var clip = boundClip(a);
        var track = new TimelineTrack("source", TrackType.CONTAINER);
        assertTrue(track.addClip(clip));
        timelineService.getTimelineModel().addTrack(track);
        var previous = DirectorServices.get().visibilityOrNull();
        var hidden = new ArrayList<Container>();
        DirectorServices.bindVisibilityService(new ContainerVisibilityService(null) {
            @Override public void showContainer(Container c) {}
            @Override public void hideContainer(Container c) {
                if (c != a && c != b) throw new IllegalStateException("visibility");
                hidden.add(c);
            }
        });
        try {
            var command = new MergeContainersCommand(manager, List.of(a, b), "rejected");
            assertEquals(ContainerCommand.Result.REJECTED, command.executeResult());
            assertTrue(manager.isRegistered(a) && manager.isRegistered(b));
            assertNull(command.getMergedContainer());
            assertSame(track, clip.getParentTrack());
            assertTrue(hidden.contains(a));
        } finally {
            DirectorServices.bindVisibilityService(previous);
        }
    }

    @Test
    void mergeRejectsGroupsWithoutRemovingTheirSubtree() {
        Container group = register("merge group", ContainerType.GROUP);
        Container child = register("merge child", ContainerType.GENERAL);
        Container sibling = register("merge sibling", ContainerType.GENERAL);
        manager.moveContainerToParent(child, group, -1);

        MergeContainersCommand command = new MergeContainersCommand(
            manager, List.of(group, sibling), "merged");

        assertEquals(com.director.core.container.commands.ContainerCommand.Result.REJECTED,
            command.executeResult());
        assertTrue(manager.isRegistered(group));
        assertTrue(manager.isRegistered(sibling));
        assertTrue(manager.isRegistered(child));
        assertSame(group, child.getParent());
    }

    @Test
    void mergeBindsWorldBeforeHidingAndPreservesBlocks() {
        Container first = register("merge first", ContainerType.GENERAL);
        Container second = register("merge second", ContainerType.GENERAL);
        Container group = register("merge hidden group", ContainerType.GROUP);
        var world = RegistryKey.of(RegistryKeys.WORLD, Identifier.of("test", "merge"));
        first.setLevelKey(world);
        second.setLevelKey(world);
        first.addBlocks(List.of(BlockPos.ORIGIN));
        second.addBlocks(List.of(new BlockPos(1, 0, 0)));
        manager.moveContainerToParent(first, group);
        manager.moveContainerToParent(second, group);
        MergeContainersCommand command = new MergeContainersCommand(manager, List.of(first, second), "merged");
        var previousVisibility = DirectorServices.get().visibilityOrNull();
        record HideRequest(Container container, RegistryKey<net.minecraft.world.World> world, int blocks) {}
        List<HideRequest> hidden = new ArrayList<>();
        DirectorServices.bindVisibilityService(new ContainerVisibilityService(null) {
            @Override
            public void hideContainer(Container container) {
                hidden.add(new HideRequest(container, container.getLevelKey(), container.getBlockCount()));
            }

            @Override
            public void showContainer(Container container) {}
        });
        try {
            assertEquals(com.director.core.container.commands.ContainerCommand.Result.APPLIED, command.executeResult());
            Container merged = command.getMergedContainer();
            created.add(merged);
            assertEquals(world, merged.getLevelKey());
            assertTrue(merged.isHidden());
            assertSame(group, merged.getParent());
            assertEquals(Set.of(BlockPos.ORIGIN, new BlockPos(1, 0, 0)), merged.getBlocksView());
            assertEquals(List.of(new HideRequest(merged, world, 2)), hidden);
            command.undo();
            assertTrue(manager.isRegistered(first));
            assertTrue(manager.isRegistered(second));
            assertSame(group, first.getParent());
            assertSame(group, second.getParent());
        } finally {
            DirectorServices.bindVisibilityService(previousVisibility);
        }
    }

    @Test
    void mergeRejectsMixedOrUnboundWorldsWithoutChangingSources() {
        Container first = register("merge dimension first", ContainerType.GENERAL);
        Container second = register("merge dimension second", ContainerType.GENERAL);
        first.setLevelKey(RegistryKey.of(RegistryKeys.WORLD, Identifier.of("test", "first")));
        second.setLevelKey(RegistryKey.of(RegistryKeys.WORLD, Identifier.of("test", "second")));
        first.addBlocks(List.of(BlockPos.ORIGIN));
        second.addBlocks(List.of(new BlockPos(1, 0, 0)));

        assertEquals(com.director.core.container.commands.ContainerCommand.Result.REJECTED,
                new MergeContainersCommand(manager, List.of(first, second), "merged").executeResult());
        second.setLevelKey(null);
        assertEquals(com.director.core.container.commands.ContainerCommand.Result.REJECTED,
                new MergeContainersCommand(manager, List.of(first, second), "merged").executeResult());
        assertTrue(manager.isRegistered(first));
        assertTrue(manager.isRegistered(second));
    }

    @Test
    void mergeEmptyContainersPreservesAvailableWorldBinding() {
        Container first = register("merge empty first", ContainerType.GENERAL);
        Container second = register("merge empty second", ContainerType.GENERAL);
        var world = RegistryKey.of(RegistryKeys.WORLD, Identifier.of("test", "empty_merge"));
        second.setLevelKey(world);
        MergeContainersCommand command = new MergeContainersCommand(manager, List.of(first, second), "merged empty");

        assertEquals(com.director.core.container.commands.ContainerCommand.Result.APPLIED, command.executeResult());
        created.add(command.getMergedContainer());
        assertEquals(world, command.getMergedContainer().getLevelKey());
    }

    @Test
    void rejectedMoveIsNotAddedToCommandHistory() {
        Container group = register("history group", ContainerType.GROUP);
        MoveContainersCommand command = new MoveContainersCommand(
            manager,
            group.getId(),
            -1,
            List.of(new MoveContainersCommand.Item(
                group.getId(),
                group.getParent() != null ? group.getParent().getId() : null,
                manager.getRootContainersView().indexOf(group)
            )));
        TimelineCommandHistory history = new TimelineCommandHistory();

        history.executeCommand(new ContainerTimelineCommandAdapter(command));

        assertEquals(0, history.getUndoSize());
    }

    @Test
    void batchMoveRejectsAnyTimelineControlledContainer() {
        Container moving = register("timeline moving", ContainerType.GENERAL);
        Container target = register("timeline target group", ContainerType.GROUP);
        Container sourceParent = register("timeline source group", ContainerType.GROUP);
        manager.moveContainerToParent(moving, sourceParent, -1);
        TimelineTrack track = new TimelineTrack("move timeline", TrackType.CONTAINER);
        assertTrue(track.addClip(boundClip(moving)));
        timelineService.getTimelineModel().addTrack(track);
        ContainerCommandService service = new ContainerCommandService(manager, new TimelineCommandHistory());

        service.moveContainers(List.of(moving.getId()), target.getId(), -1);

        assertSame(sourceParent, moving.getParent());
        assertEquals(1, sourceParent.getChildCount());
        assertEquals(0, target.getChildCount());
    }

    @Test
    void marqueeSelectionReplacesAndExtendsRegisteredContainers() {
        Container first = register("marquee first", ContainerType.GENERAL);
        Container second = register("marquee second", ContainerType.GENERAL);
        manager.selectContainers(List.of(first), false);
        assertEquals(Set.of(first), manager.getSelectedContainersView());

        manager.selectContainers(List.of(second), true);
        assertEquals(Set.of(first, second), manager.getSelectedContainersView());

        manager.selectContainers(List.of(second), false);
        assertEquals(Set.of(second), manager.getSelectedContainersView());
        assertSame(second, manager.getSelectedContainer());

        manager.selectContainers(List.of(first, new Container("stale")), false);
        assertEquals(Set.of(first), manager.getSelectedContainersView());
    }

    @Test
    void deleteUndoRestoresHierarchySelectionAndTimelineClip() {
        Container root = register("delete root", ContainerType.GROUP);
        Container child = register("delete child", ContainerType.GENERAL);
        manager.moveContainerToParent(child, root, -1);
        manager.selectContainer(child);
        TimelineClip clip = boundClip(child);
        TimelineTrack track = new TimelineTrack("delete timeline", TrackType.CONTAINER);
        assertTrue(track.addClip(clip));
        timelineService.getTimelineModel().addTrack(track);

        DeleteContainersCommand command = new DeleteContainersCommand(manager, List.of(root));
        assertEquals(com.director.core.container.commands.ContainerCommand.Result.APPLIED,
            command.executeResult());
        assertFalse(manager.isRegistered(root));
        assertFalse(manager.isRegistered(child));
        assertNull(clip.getParentTrack());

        assertEquals(com.director.core.container.commands.ContainerCommand.Result.APPLIED,
            command.undoResult());
        assertTrue(manager.isRegistered(root));
        assertTrue(manager.isRegistered(child));
        assertSame(root, child.getParent());
        assertSame(child, manager.getSelectedContainer());
        assertSame(track, clip.getParentTrack());
        assertTrue(timelineService.isContainerOnTimeline(child.getId()));
    }

    @Test
    void singleDeleteUndoRestoresActiveContainerAndSelectedTimelineClip() {
        Container container = register("single delete", ContainerType.GENERAL);
        manager.selectContainer(container);
        manager.setActive(container);
        TimelineModel model = timelineService.getTimelineModel();
        TimelineTrack track = new TimelineTrack("single delete timeline", TrackType.CONTAINER);
        TimelineClip clip = boundClip(container);
        assertTrue(track.addClip(clip));
        model.addTrack(track);
        model.setSelectedClip(clip);

        DeleteContainerCommand command = new DeleteContainerCommand(manager, container);
        assertEquals(ContainerCommand.Result.APPLIED, command.executeResult());
        assertNull(clip.getParentTrack());
        assertEquals(ContainerCommand.Result.APPLIED, command.undoResult());

        assertSame(container, manager.getActive());
        assertSame(container, manager.getSelectedContainer());
        assertSame(clip, model.getSelectedClip());
        assertSame(track, clip.getParentTrack());
    }

    @Test
    void mergeUndoRestoresSourceOrderAndTimelineClipsAfterRedo() {
        Container group = register("merge parent", ContainerType.GROUP);
        Container first = register("merge source first", ContainerType.GENERAL);
        Container second = register("merge source second", ContainerType.GENERAL);
        Container third = register("merge source third", ContainerType.GENERAL);
        for (Container item : List.of(first, second, third)) {
            manager.moveContainerToParent(item, group, -1);
        }
        manager.selectContainer(first);
        manager.setActive(second);
        TimelineModel model = timelineService.getTimelineModel();
        TimelineTrack track = new TimelineTrack("merge timeline", TrackType.CONTAINER);
        TimelineClip firstClip = boundClip(first);
        TimelineClip thirdClip = new TimelineClip("third bound", 2, 3, 0);
        thirdClip.bindToContainer(third.getId(), third.getName());
        assertTrue(track.addClip(firstClip));
        assertTrue(track.addClip(thirdClip));
        model.addTrack(track);
        model.setSelectedClip(firstClip);

        MergeContainersCommand command = new MergeContainersCommand(manager, List.of(third, first, second), "merged");
        for (int cycle = 0; cycle < 2; cycle++) {
            assertEquals(ContainerCommand.Result.APPLIED, command.executeResult());
            created.add(command.getMergedContainer());
            assertNull(firstClip.getParentTrack());
            assertNull(thirdClip.getParentTrack());
            if (cycle == 0) {
                model.removeTrack(track);
                assertEquals(ContainerCommand.Result.REJECTED, command.undoResult());
                assertTrue(manager.isRegistered(command.getMergedContainer()));
                assertFalse(manager.isRegistered(first));
                model.addTrack(track);
            }

            assertEquals(ContainerCommand.Result.APPLIED, command.undoResult());
            assertEquals(List.of(first, second, third), group.getChildrenView());
            assertSame(track, firstClip.getParentTrack());
            assertSame(track, thirdClip.getParentTrack());
            assertSame(firstClip, model.getSelectedClip());
            assertSame(first, manager.getSelectedContainer());
            assertSame(second, manager.getActive());
        }
    }

    @Test
    void rejectedAndUnchangedRenamePreserveRedo() {
        Container container = register("rename original", ContainerType.GENERAL);
        String originalName = container.getName();
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.executeCommand(new ContainerTimelineCommandAdapter(
                new RenameContainerCommand(manager, container, originalName + " updated")));
        assertTrue(history.undo());

        history.executeCommand(new ContainerTimelineCommandAdapter(
                new RenameContainerCommand(manager, container, originalName)));
        container.setLocked(true);
        try {
            history.executeCommand(new ContainerTimelineCommandAdapter(
                    new RenameContainerCommand(manager, container, originalName + " rejected")));
            assertEquals(originalName, container.getName());
        } finally {
            container.setLocked(false);
        }
        assertTrue(history.redo());
        assertEquals(originalName + " updated", container.getName());
    }

    @Test
    void rejectedGroupDoesNotClearRedo() {
        Container container = register("locked group target", ContainerType.GENERAL);
        TimelineCommandHistory history = new TimelineCommandHistory();
        String name = container.getName();
        history.executeCommand(new ContainerTimelineCommandAdapter(
                new RenameContainerCommand(manager, container, name + " renamed")));
        assertTrue(history.undo());
        container.setLocked(true);
        try {
            history.executeCommand(new ContainerTimelineCommandAdapter(
                    new GroupContainersCommand(manager, List.of(container), "rejected group")));
            assertEquals(0, history.getUndoSize());
        } finally {
            container.setLocked(false);
        }
        assertTrue(history.redo());
        assertEquals(name + " renamed", container.getName());
    }

    @Test
    void swapRejectedAfterExecutionKeepsUndoAvailable() {
        Container first = register("first swap", ContainerType.GENERAL);
        Container second = register("second swap", ContainerType.GENERAL);
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.executeCommand(new ContainerTimelineCommandAdapter(
                new com.director.core.container.commands.SwapContainersCommand(manager, first.getId(), second.getId())));
        second.setLocked(true);
        try {
            assertFalse(history.undo());
            assertEquals(1, history.getUndoSize());
        } finally {
            second.setLocked(false);
        }
        assertTrue(history.undo());
    }

    @Test
    void removeAndUndoBlockWithoutSnapshot() {
        Container container = register("without snapshot", ContainerType.GENERAL);
        container.addBlocks(List.of(BlockPos.ORIGIN));
        var command = new com.director.core.container.commands.RemoveBlocksFromContainerCommand(
                container, List.of(BlockPos.ORIGIN));
        assertEquals(ContainerCommand.Result.APPLIED, command.executeResult());
        assertFalse(container.containsBlock(BlockPos.ORIGIN));
        assertEquals(ContainerCommand.Result.APPLIED, command.undoResult());
        assertTrue(container.containsBlock(BlockPos.ORIGIN));
        assertNull(container.getBlockStore().get(BlockPos.ORIGIN));
    }

    @Test
    void sameCoordinatesInDifferentWorldsStayIndependent() {
        Container first = register("shared first", ContainerType.GENERAL);
        Container second = register("shared second", ContainerType.GENERAL);
        Container unbound = register("shared unbound", ContainerType.GENERAL);
        RegistryKey<net.minecraft.world.World> firstWorld =
                RegistryKey.of(RegistryKeys.WORLD, Identifier.of("test", "shared-first"));
        RegistryKey<net.minecraft.world.World> secondWorld =
                RegistryKey.of(RegistryKeys.WORLD, Identifier.of("test", "shared-second"));
        first.setLevelKey(firstWorld);
        second.setLevelKey(secondWorld);
        BlockPos shared = new BlockPos(3, 3, 3);
        BlockPos nullWorldBlock = new BlockPos(9, 9, 9);
        first.addBlocks(List.of(shared));
        second.addBlocks(List.of(shared));
        unbound.addBlocks(List.of(nullWorldBlock));

        assertEquals(List.of(), new ArrayList<>(manager.filterUnownedBlocks(List.of(shared), firstWorld, null)));
        assertEquals(List.of(), new ArrayList<>(manager.filterUnownedBlocks(List.of(shared), secondWorld, null)));
        assertEquals(List.of(), new ArrayList<>(manager.filterUnownedBlocks(List.of(shared), null, null)));
        assertEquals(List.of(shared), new ArrayList<>(manager.filterUnownedBlocks(List.of(shared), firstWorld, first.getId())));
        assertEquals(List.of(), new ArrayList<>(manager.filterUnownedBlocks(List.of(nullWorldBlock), firstWorld, null)));
        assertEquals(List.of(nullWorldBlock),
                new ArrayList<>(manager.filterUnownedBlocks(List.of(nullWorldBlock), firstWorld, unbound.getId())));

        manager.removeContainer(first);
        created.remove(first);
        assertEquals(List.of(shared), new ArrayList<>(manager.filterUnownedBlocks(List.of(shared), firstWorld, null)));
        assertEquals(List.of(), new ArrayList<>(manager.filterUnownedBlocks(List.of(shared), secondWorld, null)));
    }

    @Test
    void centerIsTheIntegerAverageAndIsStableUntilGeometryChanges() {
        Container container = new Container("center");
        assertNull(container.getCenter());
        container.addBlocks(List.of(new BlockPos(-5, 0, 0), new BlockPos(0, 0, 0)));
        container.addBlocks(List.of(new BlockPos(-1, 4, 8), new BlockPos(2, -2, -3)));
        BlockPos center = container.getCenter();
        assertEquals(new BlockPos(-1, 0, 1), center);
        assertSame(center, container.getCenter());
        container.removeBlock(new BlockPos(2, -2, -3));
        assertEquals(new BlockPos(-2, 1, 2), container.getCenter());
        container.clearBlocks();
        assertNull(container.getCenter());
    }

    private Container register(String name, ContainerType type) {
        Container container = manager.createContainer(name + "-" + System.nanoTime(), type);
        created.add(container);
        return container;
    }

    private static TimelineClip boundClip(Container container) {
        TimelineClip clip = new TimelineClip("bound", 0, 1, 0);
        clip.bindToContainer(container.getId(), container.getName());
        return clip;
    }
}
