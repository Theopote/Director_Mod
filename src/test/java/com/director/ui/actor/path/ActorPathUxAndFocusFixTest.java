package com.director.ui.actor.path;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorType;
import com.director.actor.path.ActorPathDefinition;
import com.director.client.focus.WorldFocusCameraFraming;
import com.director.client.focus.WorldFocusService;
import com.director.client.focus.WorldFocusTarget;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import net.minecraft.registry.RegistryKey;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 演员路径交互、世界定位与零长度朝向修复回归测试。
 */
class ActorPathUxAndFocusFixTest {

    @org.junit.jupiter.api.BeforeAll
    static void init() {
        com.director.core.DirectorServices.initialize();
    }

    @Test
    void startNewPathResetsControllerToFreshDraft() {
        ActorPathController controller = ActorPathController.getInstance();
        controller.activate();
        try {
            controller.startNewPath();
            assertEquals(0, controller.getAnchorCount());
            assertFalse(controller.isLibraryEditing());
            assertFalse(controller.isRouteEditing());
            assertFalse(controller.isDrawing());
            assertEquals("", controller.getLastError());
        } finally {
            controller.deactivate();
        }
    }

    @Test
    void worldFocusServiceResolvesAndFocusesActorPath() {
        ActorPathDefinition empty = new ActorPathDefinition("Empty");
        assertNull(WorldFocusService.resolvePathTarget(empty, null));
        assertNull(WorldFocusService.resolvePathTarget(null, null));

        ActorPathDefinition path = new ActorPathDefinition("PlazaWalk");
        path.setWaypoints(List.of(
                new Vector3f(10f, 64f, 20f),
                new Vector3f(20f, 64f, 20f),
                new Vector3f(20f, 68f, 30f)));
        WorldFocusTarget target = WorldFocusService.resolvePathTarget(path, null);
        assertNotNull(target);
        assertEquals("PlazaWalk", target.displayName());
        assertEquals(path.getId(), target.targetId());
        assertEquals(15.0, target.center().x, 1e-4);
        assertEquals(66.0, target.center().y, 1e-4);
        assertEquals(25.0, target.center().z, 1e-4);
        assertTrue(target.bounds().getLengthX() >= 10.0);
        assertTrue(target.bounds().getLengthY() >= 4.0);
        assertTrue(target.bounds().getLengthZ() >= 10.0);

        boolean[] highlighted = {false};
        WorldFocusService service = new WorldFocusService(new WorldFocusService.FocusEnvironment() {
            @Override public boolean isExporting() { return false; }
            @Override public boolean isDirectorActive() { return true; }
            @Override public boolean isShootingCameraPreviewActive() { return false; }
            @Override public boolean isWorldAvailable() { return true; }
            @Override public boolean isPlayerInVehicle() { return false; }
            @Override public boolean canPlayerSafelyHover() { return true; }
            @Override public RegistryKey<World> currentDimension() { return null; }
            @Override public float currentEditorYawDeg() { return 0f; }
            @Override public double verticalFovDeg() { return 70.0; }
            @Override public double viewportAspectRatio() { return 16.0 / 9.0; }
            @Override public double maxFocusDistanceBlocks() { return 128.0; }
            @Override public boolean isTargetChunkLoaded(Vec3d targetCenter) { return true; }
            @Override public boolean isCandidatePoseSafe(WorldFocusCameraFraming.CameraPose pose) { return true; }
            @Override public double measureTargetVisibility(WorldFocusCameraFraming.CameraPose pose, WorldFocusTarget t) { return 1.0; }
            @Override public void submitEditorCameraPose(long reqId, long epoch, WorldFocusCameraFraming.CameraPose pose,
                                                         RegistryKey<World> dim, BooleanSupplier valid,
                                                         Consumer<WorldFocusService.TeleportOutcome> onComplete) {
                onComplete.accept(WorldFocusService.TeleportOutcome.submitted());
            }
            @Override public void showHighlight(WorldFocusTarget t, long epoch) { highlighted[0] = true; }
            @Override public void clearHighlight() { highlighted[0] = false; }
            @Override public void notifyFeedback(String message) {}
        });

        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        var res = service.focusPath(model, path);
        assertTrue(res.success(), "focusPath must succeed on valid path: " + res.message());
        assertTrue(highlighted[0], "focusPath must highlight target path bounds");
        assertNotNull(res.appliedPose());
        assertTrue(res.appliedPose().isFinite());

        // Playing blocks focus
        model.setPlaying(true);
        var blocked = service.focusPath(model, path);
        assertFalse(blocked.isAccepted(), "focusPath must reject while timeline is playing");
    }

    @Test
    void zeroLengthRoutePreservesSpawnFacingInsteadOfSnappingToSouth() {
        Actor actor = new Actor("StandStill", ActorType.PLAYER);
        ActorTrack actorTrack = new ActorTrack("StandStill");
        actorTrack.setActorRef(new ActorRef(actor.getActorId()));

        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", 0f, 10f);
        spawn.setPosition(5f, 64f, 5f);
        spawn.setYawDeg(135f);
        actorTrack.addClip(spawn);

        ActorRouteClip zeroRoute = new ActorRouteClip("ZeroLen", 0f, 10f);
        zeroRoute.setWaypoints(List.of(new Vector3f(5f, 64f, 5f), new Vector3f(5f, 64f, 5f)));
        zeroRoute.setAlignRotationToRoute(true);
        zeroRoute.setLoopMode(ActorRouteClip.LoopMode.ONCE);
        actorTrack.addClip(zeroRoute);

        EntitySample sample = new EntityClipSampler(actorTrack).sampleSnapshot(5.0f);
        assertTrue(sample.active);
        assertEquals(135f, sample.rotation.x, 1e-4f,
                "Zero-length route must preserve spawn yaw (135 deg) instead of snapping to 0 deg");
    }
}
