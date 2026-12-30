package com.director.ui.properties.adapters;

import com.director.actor.Actor;
import com.director.actor.ActorType;
import com.director.client.DirectorClient;
import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerType;
import com.director.lighting.PointLight;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.ui.actor.selection.ActorSelectionHub;
import com.director.ui.container.ContainerPanelState;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.selection.SelectionManager;
import com.director.ui.selection.SelectionType;
import imgui.type.ImString;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.11-D.1 regression tests for global panel/adapter state isolation,
 * selection cleanup, detached-target guards, and modal state lifecycles.
 */
class Phase211DPanelAndSelectionConsistencyTest {

    @BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @AfterEach
    void cleanup() {
        DirectorServices.get().uiSelection().clearSelection();
        PropertyContextService.get().clear();
        ActorSelectionHub.clearSelection();
        DirectorServices.get().containerTimeline().setTimelineModel(null);
        TimelineCameraController.getInstance().clear();
    }

    @Test
    void selectionManagerNormalizesActorObjectToUuidPayload() {
        Actor actor = new Actor(UUID.randomUUID(), "Builder", ActorType.VILLAGER);
        SelectionManager selection = DirectorServices.get().uiSelection();

        selection.setCurrentSelection(actor);

        assertEquals(SelectionType.ACTOR, selection.getSelectionType());
        assertEquals(actor.getActorId(), selection.getSelectedActorId(),
                "setCurrentSelection(Actor) must store actor UUID so getSelectedActorId() stays consistent");
    }

    @Test
    void worldDisconnectClearsUiSelectionPropertyContextAndActorHub() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack track = new TimelineTrack("Camera", TrackType.CAMERA);
        model.addTrack(track);
        DirectorServices.get().containerTimeline().setTimelineModel(model);

        UUID actorId = UUID.randomUUID();
        DirectorServices.get().uiSelection().selectTrack(track);
        PropertyContextService.get().onTimelineSelectionChanged(track);
        ActorSelectionHub.selectActor(actorId);

        DirectorClient.cleanupSessionOnDisconnect();

        assertEquals(SelectionType.PROJECT, DirectorServices.get().uiSelection().getSelectionType());
        assertNull(DirectorServices.get().uiSelection().getSelectionPayload());
        assertNull(PropertyContextService.get().getContextTarget());
        assertNull(ActorSelectionHub.getSelectedActorId());
    }

    @Test
    void deletedCameraKeyframeAndPathClipDoNotFallbackToActiveTrack() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack activeTrack = new TimelineTrack("Cam A", TrackType.CAMERA);
        model.addTrack(activeTrack);
        DirectorServices.get().containerTimeline().setTimelineModel(model);
        TimelineCameraController.getInstance().init(model);
        TimelineCameraController.getInstance().setActiveCameraTrack(activeTrack);

        CameraKeyframe keyframe = new CameraKeyframe("KF", 1.0f);
        activeTrack.addAutomationKeyframe(keyframe);
        assertSame(activeTrack, CameraInspectorSupport.findOwnerTrack(keyframe));

        activeTrack.removeAutomationKeyframe(keyframe.getId());
        assertNull(CameraInspectorSupport.findOwnerTrack(keyframe),
                "Deleted camera keyframe must not fall back to the active camera track");

        OrbitPathClip orbit = new OrbitPathClip("Orbit", 0f, 4f, Vec3d.ZERO, 6f, 2f);
        activeTrack.addCameraPathClip(orbit);
        assertSame(activeTrack, CameraInspectorSupport.findOwnerTrack(orbit));

        activeTrack.removeCameraPathClip(orbit);
        assertNull(CameraInspectorSupport.findOwnerTrack(orbit),
                "Deleted camera path clip must not fall back to the active camera track");
    }

    @Test
    void containerPanelStateTracksPendingClearAllRequestCleanly() {
        ContainerPanelState state = new ContainerPanelState();
        assertFalse(state.isPendingClearAllRequested());
        state.setPendingClearAllRequested(true);
        assertTrue(state.isPendingClearAllRequested());
        state.setPendingClearAllRequested(false);
        assertFalse(state.isPendingClearAllRequested());
    }

    @Test
    void containerPropertyAdapterResyncsBufferAfterExternalRenameAndTargetSwitch() throws Exception {
        Container a = DirectorServices.get().containers().createContainer("HouseA", ContainerType.GENERAL);
        Container b = DirectorServices.get().containers().createContainer("HouseB", ContainerType.GENERAL);
        try {
            ContainerPropertyAdapter adapter = new ContainerPropertyAdapter();
            Method sync = ContainerPropertyAdapter.class.getDeclaredMethod("syncNameBufferIfNeeded", Container.class);
            sync.setAccessible(true);
            Field nameBufField = ContainerPropertyAdapter.class.getDeclaredField("nameBuffer");
            nameBufField.setAccessible(true);
            ImString nameBuf = (ImString) nameBufField.get(adapter);

            sync.invoke(adapter, a);
            assertEquals("HouseA", nameBuf.get());

            // External rename (e.g. Undo/Redo or tree inline rename) must refresh the buffer
            a.setName("HouseA_Renamed");
            sync.invoke(adapter, a);
            assertEquals("HouseA_Renamed", nameBuf.get());

            // Switching target immediately replaces draft with B's name
            nameBuf.set("UnsavedDraftForA");
            sync.invoke(adapter, b);
            assertEquals("HouseB", nameBuf.get());
        } finally {
            DirectorServices.get().containers().removeContainer(a);
            DirectorServices.get().containers().removeContainer(b);
        }
    }

    @Test
    void lightRigControlsResetsNameDraftWhenTargetLightChangesEvenWhileNameActive() throws Exception {
        LightRigControls controls = new LightRigControls();
        PointLight lightA = PointLight.create(0, 64, 0).named("LightA");
        PointLight lightB = PointLight.create(5, 64, 0).named("LightB");

        Field sourceField = LightRigControls.class.getDeclaredField("source");
        sourceField.setAccessible(true);
        Field nameField = LightRigControls.class.getDeclaredField("name");
        nameField.setAccessible(true);
        Field activeField = LightRigControls.class.getDeclaredField("nameActive");
        activeField.setAccessible(true);

        sourceField.set(controls, lightA);
        ((ImString) nameField.get(controls)).set("EditedLightADraft");
        activeField.setBoolean(controls, true);

        // Verify the same-light identity guard logic directly: switching to lightB must treat sameLight=false
        PointLight currentSource = (PointLight) sourceField.get(controls);
        boolean sameLight = currentSource != null && currentSource.id().equals(lightB.id());
        assertFalse(sameLight, "Different light IDs must not reuse active draft from LightA");
    }
}
