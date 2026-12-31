package com.director.ui;

import com.director.client.gizmo.GizmoRenderEvents;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.snapping.TimelineSnapping;
import com.director.ui.camera.path.CameraLookAtTargetPicker;
import com.director.ui.container.ContainerPanelController;
import com.director.ui.container.ContainerPanelState;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.11-D.4 全局视觉、交互一致性与综合创作收口回归测试。
 */
class Phase211D4GlobalConsistencyTest {

    @Test
    void multiSelectSnappingExcludesAllSelectedClipsAndSnapsToExternalClips() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setZoom(100.0f);
        model.getSnapSettings().setEnabled(true);
        model.getSnapSettings().setSnapToGrid(false);
        model.getSnapSettings().setSnapToClipEdges(true);
        model.getSnapSettings().setSnapToKeyframes(false);
        model.getSnapSettings().setPixelThreshold(10.0f); // 0.1s threshold

        TimelineTrack track = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(track);
        TimelineClip clipA = new TimelineClip("A", 1.0f, 2.0f, 0xFF4A90D9);
        TimelineClip clipB = new TimelineClip("B", 2.0f, 3.0f, 0xFF4A90D9);
        TimelineClip clipC = new TimelineClip("C", 5.0f, 6.0f, 0xFF4A90D9);
        track.addClip(clipA);
        track.addClip(clipB);
        track.addClip(clipC);

        Set<Object> excluded = Collections.newSetFromMap(new IdentityHashMap<>());
        excluded.add(clipA);
        excluded.add(clipB);

        // Direct snapTime: must NOT snap to clipB (2.0s / 3.0s), MUST snap to clipC (5.0s)
        TimelineSnapping.Result directNearB = TimelineSnapping.snapTime(model, 2.02f, track, clipA, 10.0f, excluded);
        assertFalse(directNearB.snappedToClipEdge, "Multi-select drag must not snap to another selected clip");
        assertEquals(2.02f, directNearB.snappedTime, 1e-4f);

        TimelineSnapping.Result directNearC = TimelineSnapping.snapTime(model, 5.02f, track, clipA, 10.0f, excluded);
        assertTrue(directNearC.snappedToClipEdge, "Multi-select drag must still snap to external clips");
        assertEquals(5.0f, directNearC.snappedTime, 1e-4f);

        // Cached snapTimeCached: same guarantees
        TimelineSnapping.Cache cache = TimelineSnapping.createCache(model, excluded);
        TimelineSnapping.Result cachedNearB = TimelineSnapping.snapTimeCached(model, 2.98f, track, cache, 10.0f);
        assertFalse(cachedNearB.snappedToClipEdge, "Cached snap must exclude all selected clips");
        assertEquals(2.98f, cachedNearB.snappedTime, 1e-4f);

        TimelineSnapping.Result cachedNearC = TimelineSnapping.snapTimeCached(model, 4.98f, track, cache, 10.0f);
        assertTrue(cachedNearC.snappedToClipEdge, "Cached snap must still snap to external clip edges");
        assertEquals(5.0f, cachedNearC.snappedTime, 1e-4f);
    }

    @Test
    void containerSearchHiddenSelectionIsProtectedFromBatchOperations() {
        if (!com.director.core.DirectorServices.isInitialized()) {
            com.director.core.DirectorServices.initialize();
        }
        ContainerManager manager = new ContainerManager();
        TimelineCommandHistory history = new TimelineCommandHistory();
        ContainerPanelState state = new ContainerPanelState();
        ContainerPanelController controller = new ContainerPanelController(manager, history, state);

        Container alpha = manager.createContainer("AlphaTower", ContainerType.GENERAL);
        Container beta = manager.createContainer("BetaBridge", ContainerType.GENERAL);
        manager.selectContainers(List.of(alpha, beta), false);
        assertEquals(2, controller.getSelectedContainers().size());

        // Simulate search filter "Alpha" -> only alpha is visible
        controller.setFilteredVisibleOrder(List.of(alpha));
        assertEquals(1, controller.getActionableSelectedContainers().size());
        assertTrue(controller.getActionableSelectedContainers().contains(alpha));
        assertEquals(1, controller.getHiddenSelectedCount());

        // Batch lock must only affect visible selected container (alpha), never hidden (beta)
        controller.batchSetContainerLocked(true);
        assertTrue(alpha.isLocked());
        assertFalse(beta.isLocked(), "Hidden selected container must not be modified by batch lock");

        // Unlock alpha and test delete: only alpha should be deleted, beta must survive
        controller.batchSetContainerLocked(false);
        assertFalse(alpha.isLocked());

        controller.deleteSelectedContainers();
        assertNull(manager.getContainer(alpha.getId()), "Visible selected container should be deleted");
        assertNotNull(manager.getContainer(beta.getId()), "Search-hidden selected container must NOT be deleted");

        // Clearing search filter restores zero hidden count
        controller.setFilteredVisibleOrder(null);
        assertEquals(0, controller.getHiddenSelectedCount());
    }

    @Test
    void cameraLookAtTargetPickerCancelResetsStateCleanly() {
        CameraLookAtTargetPicker picker = CameraLookAtTargetPicker.getInstance();
        picker.cancel();
        boolean[] confirmed = { false };
        assertTrue(picker.beginDraftPick("d4-test", () -> true, p -> confirmed[0] = true));
        assertTrue(picker.isPicking());
        picker.cancel();
        assertFalse(picker.isPicking());
        assertFalse(confirmed[0], "Cancelling pick must not trigger confirmation callback");
        assertNull(picker.getHoverPreviewPoint());
    }

    @Test
    void gizmoCancelActiveWorldDragHandlesNullSafely() {
        assertDoesNotThrow(() -> GizmoRenderEvents.cancelActiveWorldGizmoDrag(null));
    }

    @Test
    void d4AddedI18nKeysArePresentInBothEnAndZh() throws Exception {
        Path enPath = Path.of("src/main/resources/assets/director/lang/en_us.json");
        Path zhPath = Path.of("src/main/resources/assets/director/lang/zh_cn.json");
        JsonObject en = JsonParser.parseString(Files.readString(enPath, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject zh = JsonParser.parseString(Files.readString(zhPath, StandardCharsets.UTF_8)).getAsJsonObject();

        List<String> requiredKeys = List.of(
                "gui.director.container.search_hidden_excluded",
                "gui.director.properties.lock.playing",
                "gui.director.properties.lock.scrubbing",
                "gui.director.properties.lock.audio_track",
                "gui.director.properties.lock.weather_track",
                "gui.director.properties.lock.season_track",
                "gui.director.properties.lock.time_track",
                "gui.director.properties.audio.clip.title",
                "gui.director.properties.audio.clip.none",
                "gui.director.properties.audio.clip.detached",
                "gui.director.properties.audio.event.title",
                "gui.director.properties.audio.event.none",
                "gui.director.properties.audio.keyframe.title",
                "gui.director.properties.audio.keyframe.none",
                "gui.director.properties.weather.keyframe.title",
                "gui.director.properties.weather.keyframe.none",
                "gui.director.properties.weather.keyframe.inactive",
                "gui.director.properties.season.keyframe.title",
                "gui.director.properties.season.keyframe.none",
                "gui.director.properties.season.keyframe.inactive",
                "gui.director.properties.time.keyframe.title",
                "gui.director.properties.time.keyframe.none",
                "gui.director.properties.time.keyframe.inactive"
        );

        for (String key : requiredKeys) {
            assertTrue(en.has(key) && !en.get(key).getAsString().isBlank(), "Missing EN key: " + key);
            assertTrue(zh.has(key) && !zh.get(key).getAsString().isBlank(), "Missing ZH key: " + key);
        }
        assertEquals(en.size(), zh.size(), "EN and ZH lang files should maintain symmetric key counts");
    }
}
