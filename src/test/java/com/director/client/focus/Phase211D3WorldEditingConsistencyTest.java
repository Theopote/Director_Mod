package com.director.client.focus;

import com.director.client.DirectorClient;
import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.ui.actor.placement.ActorPlacementController;
import com.director.ui.actor.pose.ActorAnimationAssetPanel;
import com.director.ui.camera.path.CameraLookAtTargetPicker;
import com.director.ui.container.ContainerPanelController;
import com.director.ui.container.ContainerPanelState;
import com.director.ui.tools.ToolRegistry;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.11-D.3 regression tests for world focus container resolution, filtered Shift range-select,
 * pending modal callback cleanup, tool/disconnect lifecycle reset, and zero-dirty world focus guards.
 */
class Phase211D3WorldEditingConsistencyTest {

    private final List<Container> createdContainers = new ArrayList<>();

    @BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @AfterEach
    void cleanup() {
        ActorPlacementController.getInstance().cancelPlacement();
        CameraLookAtTargetPicker.getInstance().cancel();
        ActorAnimationAssetPanel.clearPendingModals();
        DirectorServices.get().containerTimeline().setTimelineModel(null);
        for (Container c : createdContainers) {
            DirectorServices.get().containers().removeContainer(c);
        }
        createdContainers.clear();
    }

    private Container createContainer(String name, BlockPos... blocks) {
        Container c = DirectorServices.get().containers().createContainer(name, ContainerType.GENERAL);
        if (blocks.length > 0) {
            c.addBlocks(List.of(blocks));
        }
        createdContainers.add(c);
        return c;
    }

    @Test
    void worldFocusTargetResolverResolvesContainerDirectlyAndRejectsEmptyContainer() {
        Container empty = createContainer("EmptyBox");
        var emptyRes = WorldFocusTargetResolver.resolveContainer(empty, 0f);
        assertFalse(emptyRes.isSuccess(), "Empty container must fail world focus resolution cleanly");

        Container house = createContainer("House", new BlockPos(10, 64, 20), new BlockPos(14, 68, 24));
        var okRes = WorldFocusTargetResolver.resolveContainer(house, 1.5f);
        assertTrue(okRes.isSuccess(), "Non-empty container must resolve to a valid world focus target");
        assertEquals(WorldFocusTarget.ObjectType.CONTAINER, okRes.target().objectType());
        assertEquals(house.getId(), okRes.target().targetId());
        assertEquals(12.5, okRes.target().center().x, 1e-4);
        assertEquals(66.5, okRes.target().center().y, 1e-4);
        assertEquals(22.5, okRes.target().center().z, 1e-4);
    }

    @Test
    void focusContainerRejectsPlaybackAndNeverMutatesTimelineRevision() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        DirectorServices.get().containerTimeline().setTimelineModel(model);

        Container house = createContainer("FocusHouse", new BlockPos(0, 64, 0));
        long revBefore = model.getEditRevision();

        model.setPlaying(true);
        var result = WorldFocusService.getInstance().focusContainer(model, house);
        assertFalse(result.isAccepted(), "World focus must be blocked during active timeline playback");
        assertEquals(revBefore, model.getEditRevision(), "World focus attempt must never mutate project revision");
        model.setPlaying(false);
    }

    @Test
    void containerTreeShiftRangeSelectRespectsFilteredVisibleOrder() {
        ContainerManager manager = DirectorServices.get().containers();
        Container a = createContainer("Alpha");
        Container b = createContainer("HiddenMiddle");
        Container c = createContainer("AlphaTwo");

        ContainerPanelState state = new ContainerPanelState();
        ContainerPanelController controller = new ContainerPanelController(
                manager, new com.director.ui.timeline.commands.TimelineCommandHistory(), state);
        // Simulate active search filter showing only [Alpha, AlphaTwo] while HiddenMiddle is hidden
        controller.setFilteredVisibleOrder(List.of(a, c));

        controller.selectContainer(a.getId(), false, false);
        controller.selectContainer(c.getId(), false, true);

        var selected = manager.getSelectedContainersView();
        assertTrue(selected.contains(a), "Anchor container must be selected");
        assertTrue(selected.contains(c), "Endpoint container must be selected");
        assertFalse(selected.contains(b), "Search-hidden container between endpoints must NOT be selected by Shift range-select");
    }

    @Test
    void actorAnimationAssetPanelClearPendingModalsDropsStaleCallbacks() throws Exception {
        AtomicBoolean invoked = new AtomicBoolean(false);
        Field actionField = ActorAnimationAssetPanel.class.getDeclaredField("pendingConfirmAction");
        actionField.setAccessible(true);
        Field openConfirmField = ActorAnimationAssetPanel.class.getDeclaredField("openConfirmModal");
        openConfirmField.setAccessible(true);
        Field openSavePackField = ActorAnimationAssetPanel.class.getDeclaredField("openSavePackModal");
        openSavePackField.setAccessible(true);

        actionField.set(null, (Runnable) () -> invoked.set(true));
        openConfirmField.setBoolean(null, true);
        openSavePackField.setBoolean(null, true);

        ActorAnimationAssetPanel.clearPendingModals();

        assertNull(actionField.get(null), "Pending confirmation callback must be cleared");
        assertFalse(openConfirmField.getBoolean(null));
        assertFalse(openSavePackField.getBoolean(null));
        assertFalse(invoked.get(), "Cleared callback must never execute");
    }

    @Test
    void disconnectClearsWorldPickersPlacementAndNonSelectionTool() throws Exception {
        // Seed a draft pick in CameraLookAtTargetPicker
        CameraLookAtTargetPicker picker = CameraLookAtTargetPicker.getInstance();
        picker.beginDraftPick("test", () -> true, p -> {});
        assertTrue(picker.isPicking());

        DirectorClient.cleanupSessionOnDisconnect();

        assertFalse(picker.isPicking(), "World disconnect must cancel active CameraLookAtTargetPicker");
        assertFalse(ActorPlacementController.getInstance().isPlacing(),
                "World disconnect must cancel active ActorPlacementController");
        assertNull(ToolRegistry.get().getActiveNonSelectionToolId(),
                "World disconnect must clear active non-selection world tool");
    }
}
