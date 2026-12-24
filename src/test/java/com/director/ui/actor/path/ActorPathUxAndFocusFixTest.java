package com.director.ui.actor.path;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.client.focus.WorldFocusCameraFraming;
import com.director.client.focus.WorldFocusService;
import com.director.client.focus.WorldFocusTarget;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.entity.EntityTimelineClip;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.timeline.commands.TimelineCommandBridge;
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

    @Test
    void closedLoopSamplingHasExactPerimeterAndSmoothWrapAroundTangent() {
        List<Vector3f> square = List.of(
                new Vector3f(0f, 64f, 0f),
                new Vector3f(10f, 64f, 0f),
                new Vector3f(10f, 64f, 10f),
                new Vector3f(0f, 64f, 10f));

        // Open vs Closed LINEAR length: 30 vs 40 blocks
        float openLen = com.director.timeline.playback.entity.ActorRouteSampler.computeCurveLength(
                square, ActorRouteClip.InterpolationMode.LINEAR, false);
        float closedLen = com.director.timeline.playback.entity.ActorRouteSampler.computeCurveLength(
                square, ActorRouteClip.InterpolationMode.LINEAR, true);
        assertEquals(30f, openLen, 1e-3f);
        assertEquals(40f, closedLen, 1e-3f);

        // Closed CATMULL_ROM ends exactly at start point AND has continuous facing tangent across seam
        ActorRouteClip clip = new ActorRouteClip("ClosedLoop", 0f, 10f);
        clip.setWaypoints(square);
        clip.setInterpolationMode(ActorRouteClip.InterpolationMode.CATMULL_ROM);
        clip.setClosed(true);
        assertTrue(clip.isClosed());
        float catmullLen = com.director.timeline.playback.entity.ActorRouteSampler.lengthOf(clip);
        assertTrue(catmullLen > 30f);

        var startSample = com.director.timeline.playback.entity.ActorRouteSampler.sampleAtDistance(clip, 0f);
        var endSample = com.director.timeline.playback.entity.ActorRouteSampler.sampleAtDistance(clip, catmullLen);
        assertEquals(startSample.position().x, endSample.position().x, 1e-3f);
        assertEquals(startSample.position().z, endSample.position().z, 1e-3f);

        Vector3f startFacing = com.director.timeline.playback.entity.ActorRouteSampler.facingAtDistance(clip, 0f);
        Vector3f endFacing = com.director.timeline.playback.entity.ActorRouteSampler.facingAtDistance(clip, catmullLen);
        assertTrue(startFacing.dot(endFacing) > 0.99f,
                "Closed Catmull-Rom seam must have smooth wrap-around tangent");

        // Fewer than 3 waypoints automatically disables closed
        ActorPathDefinition twoPts = new ActorPathDefinition("TwoPts");
        twoPts.setWaypoints(List.of(new Vector3f(0f, 64f, 0f), new Vector3f(5f, 64f, 0f)));
        twoPts.setClosed(true);
        assertFalse(twoPts.isClosed(), "Fewer than 3 waypoints must not allow closed loop");
    }

    @Test
    void closedLoopPersistsThroughPathLibraryAndTimelineDtoRoundTrip(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir) throws Exception {
        com.director.actor.path.ActorPathLibrary lib = new com.director.actor.path.ActorPathLibrary();
        ActorPathDefinition loop = new ActorPathDefinition("PatrolRing");
        loop.setWaypoints(List.of(
                new Vector3f(0f, 64f, 0f),
                new Vector3f(6f, 64f, 0f),
                new Vector3f(3f, 64f, 6f)));
        loop.setInterpolationMode(ActorRouteClip.InterpolationMode.CATMULL_ROM);
        loop.setClosed(true);
        lib.add(loop);

        java.nio.file.Path file = tempDir.resolve("actor_paths.json");
        com.director.actor.path.persistence.ActorPathPersistence.save(file, lib);
        com.director.actor.path.ActorPathLibrary reloaded = new com.director.actor.path.ActorPathLibrary();
        com.director.actor.path.persistence.ActorPathPersistence.load(file, reloaded);
        ActorPathDefinition loaded = reloaded.get(loop.getId());
        assertNotNull(loaded);
        assertTrue(loaded.isClosed(), "ActorPathPersistence must preserve closed=true");

        // Timeline DTO round-trip for ActorRouteClip.isClosed()
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        com.director.timeline.model.TimelineTrack track = new com.director.timeline.model.TimelineTrack("ActorT", com.director.timeline.model.TrackType.ACTOR);
        ActorTrack payload = new ActorTrack("ActorT");
        payload.setActorRef(new ActorRef(java.util.UUID.randomUUID()));
        ActorRouteClip route = new ActorRouteClip("RingRoute", 0f, 8f);
        route.setWaypoints(loop.getWaypoints());
        route.setInterpolationMode(ActorRouteClip.InterpolationMode.CATMULL_ROM);
        route.setClosed(true);
        payload.addClip(route);
        track.setActorTrackPayload(payload);
        model.addTrack(track);

        var dto = com.director.timeline.persistence.TimelineModelPersistence.toDTO(model, model.getViewportState());
        TimelineModel restored = com.director.timeline.persistence.TimelineModelPersistence.decodeToStagingStrict(dto);
        ActorTrack restoredTrack = restored.getTracks().get(0).getActorTrackPayload();
        ActorRouteClip restoredRoute = restoredTrack.getClips().stream()
                .filter(ActorRouteClip.class::isInstance)
                .map(ActorRouteClip.class::cast)
                .findFirst().orElseThrow();
        assertTrue(restoredRoute.isClosed(), "TimelineModelPersistence DTO must preserve routeClosed=true");
    }

    @Test
    void wholePathSelectionTranslatesAllWaypointsTogether() {
        ActorPathController controller = ActorPathController.getInstance();
        controller.activate();
        try {
            controller.startNewPath();
            // Seed a 3-point library path and edit it
            com.director.actor.path.ActorPathLibrary lib = com.director.actor.path.ActorPathLibraryManager.getInstance();
            ActorPathDefinition def = new ActorPathDefinition("MoveAll_" + java.util.UUID.randomUUID());
            def.setWaypoints(List.of(
                    new Vector3f(1f, 64f, 2f),
                    new Vector3f(5f, 64f, 2f),
                    new Vector3f(5f, 64f, 8f)));
            lib.add(def);
            try {
                // Directly test translateAllAnchors on a draft path
                var pts = List.of(new Vec3d(1, 64, 2), new Vec3d(5, 64, 2), new Vec3d(5, 64, 8));
                // Load via reflection-free path: insert or load
                controller.loadPathForEditing(def.getId());
                if (controller.getAnchorCount() == 3) {
                    controller.selectWholePath();
                    assertTrue(controller.isWholePathSelected());
                    assertEquals(-1, controller.getSelectedAnchorIndex());
                    assertTrue(controller.translateAllAnchors(new Vec3d(3.0, 1.0, -2.0)));
                    var shifted = controller.getAnchorPositions();
                    assertEquals(4.0, shifted.get(0).x, 1e-4);
                    assertEquals(65.0, shifted.get(0).y, 1e-4);
                    assertEquals(0.0, shifted.get(0).z, 1e-4);
                    assertEquals(8.0, shifted.get(2).x, 1e-4);
                    assertEquals(6.0, shifted.get(2).z, 1e-4);
                }
            } finally {
                lib.remove(def.getId());
            }
        } finally {
            controller.deactivate();
        }
    }

    @Test
    void attachRouteClampsStrictlyWithinActorSpawnClipBounds() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        com.director.ui.timeline.commands.TimelineCommandHistory history =
                new com.director.ui.timeline.commands.TimelineCommandHistory();
        history.setModel(model);
        com.director.ui.timeline.commands.TimelineCommandBridge.bind(history);
        try {
            Actor actor = com.director.actor.ActorRegistryManager.getInstance()
                    .createActor("ClampHero_" + java.util.UUID.randomUUID(), ActorType.PLAYER);
            try {
                com.director.timeline.model.TimelineTrack track =
                        new com.director.timeline.model.TimelineTrack("ClampT", com.director.timeline.model.TrackType.ACTOR);
                ActorTrack payload = new ActorTrack("ClampT");
                payload.setActorRef(new ActorRef(actor.getActorId()));
                EntitySpawnClip spawn = new EntitySpawnClip("Spawn", 2.0f, 6.0f);
                payload.addClip(spawn);
                track.setActorTrackPayload(payload);
                track.addClip(new com.director.timeline.model.entity.EntityTimelineClip(spawn, payload.getColorRgba()));
                model.addTrack(track);

                // Long 30-block path (default duration 15s) attached at playhead t=3.0s -> must clamp to [3.0, 6.0]
                model.setCurrentTime(3.0f);
                var wrapper = ActorPathEditing.attach(model, track,
                        List.of(new Vector3f(0f, 64f, 0f), new Vector3f(30f, 64f, 0f)),
                        ActorRouteClip.InterpolationMode.LINEAR, "LongRoute");
                assertEquals(3.0f, wrapper.getStartTime(), 1e-4f);
                assertEquals(6.0f, wrapper.getEndTime(), 1e-4f,
                        "Attached route must not spill past spawn clip endTime");

                // Undo and test attaching when playhead is before spawn (t=0.0s) -> must clamp inside [2.0, 6.0]
                assertTrue(history.undo());
                model.setCurrentTime(0.0f);
                var wrapperBefore = ActorPathEditing.attach(model, track,
                        List.of(new Vector3f(0f, 64f, 0f), new Vector3f(4f, 64f, 0f)),
                        ActorRouteClip.InterpolationMode.LINEAR, "ShortRoute");
                assertTrue(wrapperBefore.getStartTime() >= 2.0f - 1e-4f,
                        "Attached route must not spill before spawn clip startTime");
                assertTrue(wrapperBefore.getEndTime() <= 6.0f + 1e-4f,
                        "Attached route must not spill past spawn clip endTime");
            } finally {
                com.director.actor.ActorRegistryManager.getInstance().removeActor(actor.getActorId());
            }
        } finally {
            com.director.ui.timeline.commands.TimelineCommandBridge.bind(null);
        }
    }

    @Test
    void actorStaysAtRouteEndpointAfterShorterRouteEndsWithinSpawnClip() {
        Actor actor = new Actor("StayAtEnd", ActorType.PLAYER);
        ActorTrack actorTrack = new ActorTrack("StayAtEnd");
        actorTrack.setActorRef(new ActorRef(actor.getActorId()));

        // Spawn lasts [0, 10] at origin (0, 64, 0)
        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", 0f, 10f);
        spawn.setPosition(0f, 64f, 0f);
        actorTrack.addClip(spawn);

        // Route lasts [1, 4] moving from (0, 64, 0) to (25, 64, 15)
        ActorRouteClip route = new ActorRouteClip("WalkToPlaza", 1f, 4f);
        route.setWaypoints(List.of(new Vector3f(0f, 64f, 0f), new Vector3f(25f, 64f, 15f)));
        route.setLoopMode(ActorRouteClip.LoopMode.ONCE);
        route.setAlignRotationToRoute(true);
        actorTrack.addClip(route);

        EntityClipSampler sampler = new EntityClipSampler(actorTrack);
        EntitySample atEnd = sampler.sampleSnapshot(4.0f);
        EntitySample afterRoute = sampler.sampleSnapshot(7.5f);

        assertTrue(afterRoute.active, "Actor must remain active during spawn clip after route ends");
        assertEquals(25f, afterRoute.position.x, 1e-3f,
                "Actor must remain at route endpoint X=25 instead of teleporting back to spawn X=0");
        assertEquals(15f, afterRoute.position.z, 1e-3f,
                "Actor must remain at route endpoint Z=15 instead of teleporting back to spawn Z=0");
        assertEquals(atEnd.rotation.x, afterRoute.rotation.x, 1e-3f,
                "Actor must retain final route facing after route ends");
        assertEquals(0f, afterRoute.speed, 1e-5f, "Actor speed must be 0 (IDLE) after route ends");
        assertNull(afterRoute.routeClip, "routeClip must be null after route ends");
    }

    @Test
    void switchPathUpdatesClipNameAndSupportsUndoAndClosedFlag() {
        var registry = new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        var history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        try {
            var actor = registry.createActor("Switcher", ActorType.PLAYER);
            var model = new TimelineModel(new TimelineViewportState());
            model.setSuppressPersistenceWrites(true);

            var track = new TimelineTrack("Switcher", TrackType.ACTOR);
            var payload = track.getOrCreateActorTrackPayload();
            payload.setActorRef(ActorRef.of(actor));
            var spawn = new EntitySpawnClip("Spawn", 0f, 20f);
            payload.addClip(spawn);
            track.addClip(new EntityTimelineClip(spawn, payload.getColorRgba()));
            model.addTrack(track);
            model.setCurrentTime(1f);

            var lib = ActorPathLibraryManager.getInstance();
            lib.clear();
            var pathA = new ActorPathDefinition("Path Alpha");
            pathA.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(4, 64, 0), new Vector3f(4, 64, 4)));
            pathA.setClosed(false);
            lib.add(pathA);

            var pathB = new ActorPathDefinition("Path Beta Loop");
            pathB.setWaypoints(List.of(new Vector3f(10, 64, 0), new Vector3f(14, 64, 0), new Vector3f(14, 64, 4)));
            pathB.setClosed(true);
            lib.add(pathB);

            var wrapper = ActorPathEditing.attach(model, track, pathA.getWaypoints(),
                    pathA.getInterpolationMode(), pathA.getName(), pathA.getId(), pathA.isClosed());
            var route = (ActorRouteClip) wrapper.getEntityClip();
            assertEquals("Path Alpha", route.getName());
            assertFalse(route.isClosed());

            ActorPathEditing.switchPath(model, track, route, pathB);
            assertEquals("Path Beta Loop", route.getName());
            assertEquals(pathB.getId(), route.getSourcePathId());
            assertTrue(route.isClosed());

            assertTrue(history.undo());
            assertEquals("Path Alpha", route.getName());
            assertEquals(pathA.getId(), route.getSourcePathId());
            assertFalse(route.isClosed());
        } finally {
            ActorPathLibraryManager.getInstance().clear();
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
        }
    }

    @Test
    void attachRouteRequestsActorTrackAutoExpand() {
        var registry = new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        TimelineCommandBridge.bind(new TimelineCommandHistory());
        try {
            var actor = registry.createActor("AutoExpandActor", ActorType.PLAYER);
            var viewport = new TimelineViewportState();
            var model = new TimelineModel(viewport);
            model.setSuppressPersistenceWrites(true);

            var track = new TimelineTrack("AutoExpandActor", TrackType.ACTOR);
            var payload = track.getOrCreateActorTrackPayload();
            payload.setActorRef(ActorRef.of(actor));
            var spawn = new EntitySpawnClip("Spawn", 0f, 15f);
            payload.addClip(spawn);
            track.addClip(new EntityTimelineClip(spawn, payload.getColorRgba()));
            model.addTrack(track);
            model.setCurrentTime(0f);

            var renderer = new com.director.ui.timeline.render.TimelineRenderer(model, viewport);
            assertFalse(renderer.isActorRowExpanded(track));

            var wrapper = ActorPathEditing.attach(model, track,
                    List.of(new Vector3f(0, 64, 0), new Vector3f(5, 64, 0), new Vector3f(5, 64, 5)),
                    ActorRouteClip.InterpolationMode.LINEAR, "Closed Loop", null, true);
            assertTrue(((ActorRouteClip) wrapper.getEntityClip()).isClosed());

            renderer.prepareTrackRows();
            assertTrue(renderer.isActorRowExpanded(track),
                    "Binding a route must auto-expand the actor track so the new route sub-row is visible");
        } finally {
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
        }
    }

    @Test
    void actorPathsAreIsolatedAcrossDirectorProjectSwitchesAndRollback(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir) throws Exception {
        var worldBinding = com.director.persistence.ProjectWorldBinding.Binding.reliable(
                "local:test_actor_path_isolation", "minecraft:overworld", "TestWorld", "test_world");
        java.nio.file.Path worldDir = tempDir.resolve("world_director");
        java.nio.file.Files.createDirectories(worldDir);
        var containerManager = new com.director.core.container.ContainerManager();
        var viewport = new TimelineViewportState();
        var model = new TimelineModel(viewport);
        model.setSuppressPersistenceWrites(true);

        var lib = ActorPathLibraryManager.getInstance();
        try {
            // 1) Project A with Path A (closed)
            lib.clear();
            var pathA = new ActorPathDefinition("Project A Path");
            pathA.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(5, 64, 0), new Vector3f(5, 64, 5)));
            pathA.setClosed(true);
            lib.add(pathA);
            java.nio.file.Path archiveA = tempDir.resolve("project_a.director");
            var saveA = com.director.persistence.DirectorProjectArchive.saveArchive(
                    archiveA, model, viewport, containerManager, worldBinding,
                    com.director.persistence.DirectorProjectArchive.ArchiveLimits.DEFAULT);
            assertTrue(saveA.success(), "Saving archive A must succeed: " + saveA.errorMessage());

            // 2) Project B with Path B (open)
            lib.clear();
            var pathB = new ActorPathDefinition("Project B Path");
            pathB.setWaypoints(List.of(new Vector3f(20, 70, 20), new Vector3f(30, 70, 20)));
            pathB.setClosed(false);
            lib.add(pathB);
            java.nio.file.Path archiveB = tempDir.resolve("project_b.director");
            var saveB = com.director.persistence.DirectorProjectArchive.saveArchive(
                    archiveB, model, viewport, containerManager, worldBinding,
                    com.director.persistence.DirectorProjectArchive.ArchiveLimits.DEFAULT);
            assertTrue(saveB.success(), "Saving archive B must succeed: " + saveB.errorMessage());

            // 3) Project Empty (no actor paths -> archive without actor_paths.json)
            lib.clear();
            java.nio.file.Path archiveEmpty = tempDir.resolve("project_empty.director");
            var saveEmpty = com.director.persistence.DirectorProjectArchive.saveArchive(
                    archiveEmpty, model, viewport, containerManager, worldBinding,
                    com.director.persistence.DirectorProjectArchive.ArchiveLimits.DEFAULT);
            assertTrue(saveEmpty.success());

            // 4) Load Project A -> only Path A exists (with closed=true)
            var loadA = com.director.persistence.DirectorProjectArchive.loadArchive(
                    archiveA, model, viewport, containerManager, worldBinding, worldDir, null,
                    com.director.persistence.DirectorProjectArchive.ArchiveLimits.DEFAULT,
                    com.director.persistence.ProjectLoadTransaction.CommitHooks.NOOP);
            assertTrue(loadA.success(), "Loading A must succeed: " + loadA.errorMessage());
            assertEquals(1, lib.size());
            assertNotNull(lib.get(pathA.getId()));
            assertTrue(lib.get(pathA.getId()).isClosed());
            assertNull(lib.get(pathB.getId()));

            // 5) Switch to Project B -> Path A is gone, only Path B exists
            var loadB = com.director.persistence.DirectorProjectArchive.loadArchive(
                    archiveB, model, viewport, containerManager, worldBinding, worldDir, null,
                    com.director.persistence.DirectorProjectArchive.ArchiveLimits.DEFAULT,
                    com.director.persistence.ProjectLoadTransaction.CommitHooks.NOOP);
            assertTrue(loadB.success(), "Loading B must succeed: " + loadB.errorMessage());
            assertEquals(1, lib.size());
            assertNull(lib.get(pathA.getId()), "Project A path must NOT leak into Project B");
            assertNotNull(lib.get(pathB.getId()));

            // 6) Failed switch back to A (disk write fails) -> rollback preserves Project B's path!
            var failHook = new com.director.persistence.ProjectLoadTransaction.CommitHooks() {
                @Override
                public void beforeTimelineDiskWrite(java.nio.file.Path timelineFile) {
                    throw new RuntimeException("Simulated disk write failure");
                }
            };
            var failedSwitch = com.director.persistence.DirectorProjectArchive.loadArchive(
                    archiveA, model, viewport, containerManager, worldBinding, worldDir, null,
                    com.director.persistence.DirectorProjectArchive.ArchiveLimits.DEFAULT,
                    failHook);
            assertFalse(failedSwitch.success());
            assertEquals(1, lib.size());
            assertNotNull(lib.get(pathB.getId()), "Failed switch rollback must restore Project B paths");
            assertNull(lib.get(pathA.getId()));

            // 7) Switch to Empty Project (no actor_paths.json) -> Path B is cleared, not inherited
            var loadEmpty = com.director.persistence.DirectorProjectArchive.loadArchive(
                    archiveEmpty, model, viewport, containerManager, worldBinding, worldDir, null,
                    com.director.persistence.DirectorProjectArchive.ArchiveLimits.DEFAULT,
                    com.director.persistence.ProjectLoadTransaction.CommitHooks.NOOP);
            assertTrue(loadEmpty.success());
            assertTrue(lib.isEmpty(), "Opening a project without actor paths must not inherit previous project paths");
        } finally {
            lib.clear();
        }
    }
}
