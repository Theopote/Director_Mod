package com.director.core.container;

import com.director.core.DirectorServices;
import com.director.core.container.commands.DeleteContainersCommand;
import com.director.core.container.commands.MergeContainersCommand;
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
