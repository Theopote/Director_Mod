package com.director.client.focus;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerState;
import com.director.core.container.ContainerType;
import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelGraphic;
import com.director.lighting.LightKeyframe;
import com.director.lighting.LightPoint;
import com.director.lighting.LightTimelineClip;
import com.director.lighting.PointLight;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioTimelineClip;
import com.director.timeline.model.audio.AudioTrack;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityClipKeyframe;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.entity.EntityTimelineClip;
import com.director.timeline.model.entity.EntityTransformClip;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Base64;
import java.util.BitSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase UX.1 — World Object Focus automated test suite.
 */
class PhaseUx1WorldObjectFocusTest {

    private static final RegistryKey<World> OVERWORLD_KEY =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "overworld"));
    private static final RegistryKey<World> NETHER_KEY =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "the_nether"));

    private final List<Container> createdContainers = new ArrayList<>();

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @AfterEach
    void tearDown() {
        WorldFocusHighlightOverlay.getInstance().clear();
        ContainerManager mgr = DirectorServices.get().containers();
        for (Container c : createdContainers) {
            try {
                c.setLocked(false);
                mgr.removeContainer(c);
            } catch (Exception ignored) {
            }
        }
        createdContainers.clear();
    }

    private Container createContainer(String name, ContainerType type, RegistryKey<World> dim, BlockPos... positions) {
        Container c = new Container(name, type);
        c.setLevelKey(dim);
        c.addBlocks(List.of(positions));
        DirectorServices.get().containers().addContainer(c);
        createdContainers.add(c);
        return c;
    }

    private TimelineModel newModel() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        return model;
    }

    private static VoxelGraphic simpleVoxelGraphic(int w, int h, int d, VoxelGraphic.Pose from, VoxelGraphic.Pose to) {
        BitSet bits = new BitSet(w * h);
        bits.set(0, w * h);
        String mask = Base64.getEncoder().encodeToString(bits.toByteArray());
        return new VoxelGraphic("T", w, h, mask, d, VoxelGraphic.Material.STONE, from, to, VoxelGraphic.Anchor.CENTER);
    }

    // ==================== 1. Time Sampling Boundaries ====================

    @Test
    void timeSamplingClampsToClipIntervalWithoutTouchingPlayhead() {
        assertEquals(8.0f, WorldFocusCameraFraming.computeSampleTime(3.0f, 8.0f, 15.0f), 1e-5f);
        assertEquals(11.5f, WorldFocusCameraFraming.computeSampleTime(11.5f, 8.0f, 15.0f), 1e-5f);
        assertEquals(15.0f, WorldFocusCameraFraming.computeSampleTime(25.0f, 8.0f, 15.0f), 1e-5f);
        assertEquals(8.0f, WorldFocusCameraFraming.computeSampleTime(Float.NaN, 8.0f, 15.0f), 1e-5f);
        assertEquals(8.0f, WorldFocusCameraFraming.computeSampleTime(Float.POSITIVE_INFINITY, 8.0f, 15.0f), 1e-5f);
    }

    // ==================== 2. Container Bounds Resolution ====================

    @Test
    void containerResolutionUsesFullCachedBoundsRegardlessOfHiddenOrDemolitionState() {
        TimelineModel model = newModel();
        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(cTrack);

        // Large cross-chunk container, currently HIDDEN (build not started / demolished)
        Container castle = createContainer("Castle", ContainerType.DEMOLITION, OVERWORLD_KEY,
                new BlockPos(10, 64, 20), new BlockPos(50, 90, 60));
        castle.setState(ContainerState.HIDDEN, false);

        TimelineClip clip = new TimelineClip("Castle", 5f, 12f, 0);
        clip.bindToContainer(castle.getId(), castle.getName());
        assertTrue(cTrack.addClip(clip));

        // Playhead before clip (t=1.0) -> sampleTime clamped to 5.0, still resolves full bounds
        var res = WorldFocusTargetResolver.resolve(model, clip, cTrack, 1.0f);
        assertTrue(res.isSuccess());
        WorldFocusTarget target = res.target();
        assertEquals(WorldFocusTarget.ObjectType.CONTAINER, target.objectType());
        assertEquals(5.0f, target.sampleTime(), 1e-5f);
        assertEquals(OVERWORLD_KEY, target.dimension());
        assertEquals(new Box(10, 64, 20, 51, 91, 61), target.bounds());
        assertEquals(new Vec3d(30.5, 77.5, 40.5), target.center());
    }

    // ==================== 3. Voxel Dynamic Pose, Rotation & Scale ====================

    @Test
    void voxelResolutionTransformsBoundsWithInterpolatedPoseRotationAndScale() {
        TimelineModel model = newModel();
        TimelineTrack vTrack = new TimelineTrack("Voxel", TrackType.VOXEL);
        model.addTrack(vTrack);

        // 10x4x2 graphic centered at origin, moving from x=0 to x=20, yaw=90 deg, scale=2.0
        VoxelGraphic.Pose from = new VoxelGraphic.Pose(0, 70, 0, 90f, 2.0f, 0f, 0f);
        VoxelGraphic.Pose to = new VoxelGraphic.Pose(20, 70, 0, 90f, 2.0f, 0f, 0f);
        VoxelClip vClip = new VoxelClip("Logo", 2f, 6f, simpleVoxelGraphic(10, 4, 2, from, to));
        assertTrue(vTrack.addClip(vClip));

        // Playhead at midpoint t=4.0 -> x=10, yaw=90° swaps X(width=10*2=20) and Z(depth=2*2=4)
        var res = WorldFocusTargetResolver.resolve(model, vClip, vTrack, 4.0f);
        assertTrue(res.isSuccess());
        WorldFocusTarget target = res.target();
        assertEquals(WorldFocusTarget.ObjectType.VOXEL, target.objectType());
        assertEquals(4.0f, target.sampleTime(), 1e-5f);
        assertEquals(10.0, target.center().x, 1e-3);
        assertEquals(70.0, target.center().y, 1e-3);
        assertEquals(0.0, target.center().z, 1e-3);
        // After 90° Y rotation & scale=2: X extent = depth*2 = 4, Y extent = height*2 = 8, Z extent = width*2 = 20
        assertEquals(4.0, target.bounds().maxX - target.bounds().minX, 1e-3);
        assertEquals(8.0, target.bounds().maxY - target.bounds().minY, 1e-3);
        assertEquals(20.0, target.bounds().maxZ - target.bounds().minZ, 1e-3);
    }

    // ==================== 4. Light Resolution (Body Size, Not Illumination Range) ====================

    @Test
    void lightResolutionWorksWhenDisabledAndFramesByGizmoSizeNotLargeRange() {
        TimelineModel model = newModel();
        TimelineTrack lTrack = new TimelineTrack("Lights", TrackType.LIGHT);
        model.addTrack(lTrack);

        PointLight base = new PointLight(UUID.randomUUID(), "BigLamp", 10, 70, 20, 15f, 32f, 1f, false);
        model.replacePointLight(base.id(), base);

        LightTimelineClip lClip = new LightTimelineClip("BigLamp", 0f, 10f, base.id());
        lClip.addKeyframe(new LightKeyframe(0f, base.at(10, 70, 20)));
        lClip.addKeyframe(new LightKeyframe(10f, base.at(30, 70, 20)));
        assertTrue(lTrack.addClip(lClip));

        // Sample at t=5 -> x=20, disabled light still resolves, bounds are small gizmo (not range=32!)
        var res = WorldFocusTargetResolver.resolve(model, lClip, lTrack, 5.0f);
        assertTrue(res.isSuccess());
        assertEquals(20.0, res.target().center().x, 1e-3);
        assertFalse(base.enabled(), "Focus must NOT force disabled light on");
        double span = res.target().bounds().maxX - res.target().bounds().minX;
        assertTrue(span < 3.0, "Point light bounds must reflect gizmo body, not illumination range=32 (was " + span + ")");

        // Area light provides direction vector; Line light encompasses anchors
        PointLight area = PointLight.createArea(5, 65, 5, 90f, 30f);
        model.replacePointLight(area.id(), area);
        LightTimelineClip areaClip = new LightTimelineClip("Area", 0f, 4f, area.id());
        assertTrue(lTrack.addClip(areaClip));
        var areaRes = WorldFocusTargetResolver.resolve(model, areaClip, lTrack, 2.0f);
        assertTrue(areaRes.isSuccess());
        assertNotNull(areaRes.target().direction());

        PointLight line = PointLight.createLine(List.of(new LightPoint(0, 64, 0), new LightPoint(10, 64, 0)));
        model.replacePointLight(line.id(), line);
        LightTimelineClip lineClip = new LightTimelineClip("Line", 5f, 9f, line.id());
        assertTrue(lTrack.addClip(lineClip));
        var lineRes = WorldFocusTargetResolver.resolve(model, lineClip, lTrack, 6.0f);
        assertTrue(lineRes.isSuccess());
        assertEquals(5.0, lineRes.target().center().x, 1e-3);
    }

    // ==================== 5. Actor Read-Only Resolution ====================

    @Test
    void actorResolutionIsStrictlyReadOnlyAndHandlesDynamicAndPreSpawnStates() {
        TimelineModel model = newModel();
        TimelineTrack aTrack = new TimelineTrack("Actor 1", TrackType.ACTOR);
        ActorTrack payload = new ActorTrack("Steve");
        aTrack.setActorTrackPayload(payload);
        model.addTrack(aTrack);

        EntitySpawnClip spawn = new EntitySpawnClip("Spawn", 2f, 10f);
        spawn.setPosition(10f, 64f, 10f);
        payload.addClip(spawn);

        EntityTransformClip move = new EntityTransformClip("Walk", 2f, 10f);
        EntityClipKeyframe k0 = new EntityClipKeyframe(2f);
        k0.setPosition(10f, 64f, 10f);
        EntityClipKeyframe k1 = new EntityClipKeyframe(10f);
        k1.setPosition(26f, 64f, 10f);
        move.addKeyframe(k0);
        move.addKeyframe(k1);
        payload.addClip(move);

        EntityTimelineClip wrapper = new EntityTimelineClip(move, 0xFF8866CC);
        assertTrue(aTrack.addClip(wrapper));

        // Playhead at t=6.0 -> midpoint x=18.0
        var midRes = WorldFocusTargetResolver.resolve(model, wrapper, aTrack, 6.0f);
        assertTrue(midRes.isSuccess());
        assertEquals(WorldFocusTarget.ObjectType.ACTOR, midRes.target().objectType());
        assertEquals(18.0, midRes.target().center().x, 1e-2);
        assertEquals(64.95, midRes.target().center().y, 1e-2);

        // Playhead before clip (t=0.0) -> clamps to start (t=2.0 -> x=10.0)
        var preRes = WorldFocusTargetResolver.resolve(model, wrapper, aTrack, 0.0f);
        assertTrue(preRes.isSuccess());
        assertEquals(10.0, preRes.target().center().x, 1e-2);
    }

    // ==================== 6. Auto-Framing Math & Aspect Ratios ====================

    @Test
    void autoFramingScalesWithTargetSizeAspectRatioAndUses45DegreeOverlook() {
        Box smallBox = new Box(-0.5, 64, -0.5, 0.5, 65.9, 0.5);
        Box largeBox = new Box(0, 64, 0, 40, 84, 40);

        double smallDist = WorldFocusCameraFraming.computeFramingDistance(smallBox, 70.0, 16.0 / 9.0, 96.0);
        double largeDist = WorldFocusCameraFraming.computeFramingDistance(largeBox, 70.0, 16.0 / 9.0, 96.0);
        assertTrue(smallDist >= WorldFocusCameraFraming.MIN_FOCUS_DISTANCE);
        assertTrue(largeDist > smallDist * 3.0, "Large building must frame significantly farther than small actor");

        // Render-distance clamp caps huge buildings
        double clamped = WorldFocusCameraFraming.computeFramingDistance(
                new Box(0, 0, 0, 300, 100, 300), 70.0, 16.0 / 9.0, 64.0);
        assertEquals(64.0, clamped, 1e-5);

        // Narrow portrait aspect ratio needs greater distance than widescreen to fit horizontal span
        double wideDist = WorldFocusCameraFraming.computeFramingDistance(largeBox, 70.0, 16.0 / 9.0, 200.0);
        double portraitDist = WorldFocusCameraFraming.computeFramingDistance(largeBox, 70.0, 9.0 / 16.0, 200.0);
        assertTrue(portraitDist > wideDist, "Portrait aspect ratio must back up farther to fit target horizontally");

        // 45° overlook preserves current horizontal yaw and places eye above target
        Vec3d center = new Vec3d(10, 70, 20);
        var pose = WorldFocusCameraFraming.computePoseForDirection(center, 120f, 45f, 10.0);
        assertEquals(120f, pose.yawDeg(), 1e-4f);
        assertEquals(45f, pose.pitchDeg(), 1e-4f);
        assertTrue(pose.eyePosition().y > center.y + 6.5, "Camera eye must be elevated above target at +45° pitch");
        assertEquals(10.0, pose.eyePosition().distanceTo(center), 1e-4);
    }

    // ==================== 7. Invalid Inputs & Unsupported Clips ====================

    @Test
    void invalidTargetsAndAudioClipsFailSafelyWithoutMovingCamera() {
        assertThrows(IllegalArgumentException.class, () -> new WorldFocusTarget(
                WorldFocusTarget.ObjectType.CONTAINER, UUID.randomUUID(), "Bad", null,
                new Vec3d(Double.NaN, 0, 0), null, null, 0f));

        TimelineModel model = newModel();
        AudioTrack aTrack = new AudioTrack("Audio 1");
        AudioTimelineClip aClip = new AudioTimelineClip("BGM", 0f, 5f, 0);
        aTrack.addClip(aClip);
        model.addTrack(aTrack);
        assertFalse(WorldFocusTargetResolver.supportsClip(aClip, aTrack));

        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(cTrack);
        TimelineClip unbound = new TimelineClip("Unbound", 0f, 3f, 0);
        cTrack.addClip(unbound);
        assertFalse(WorldFocusTargetResolver.resolve(model, unbound, cTrack, 1f).isSuccess());
    }

    // ==================== 8. Service Guards, Candidate Fallback, Isolation & Lifecycle ====================

    @Test
    void serviceEnforcesGuardsCandidateFallbackPreservesProjectAndCleansHighlight() {
        TimelineModel model = newModel();
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.setModel(model);

        // Add a shooting camera track with a keyframe to verify it is NEVER modified
        TimelineTrack camTrack = new TimelineTrack("Camera", TrackType.CAMERA);
        CameraKeyframe camKf = new CameraKeyframe("Shot0", 0f);
        camKf.setPosition(new Vector3f(1f, 2f, 3f));
        camKf.setRotation(new Vector3f(15f, 10f, 0f));
        camTrack.addAutomationKeyframe(camKf);
        model.addTrack(camTrack);

        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(cTrack);
        Container house = createContainer("House", ContainerType.GENERAL, OVERWORLD_KEY,
                new BlockPos(20, 64, 20), new BlockPos(26, 70, 26));
        TimelineClip clip = new TimelineClip("House", 5f, 10f, 0);
        clip.bindToContainer(house.getId(), house.getName());
        cTrack.addClip(clip);

        model.setCurrentTime(2.5f);
        model.setSelectedClip(clip);
        var modelChangeCount = new java.util.concurrent.atomic.AtomicInteger();
        model.addModelChangeListener(ignored -> modelChangeCount.incrementAndGet());

        StubEnvironment env = new StubEnvironment();
        WorldFocusService service = new WorldFocusService(env);

        // 1) Blocked during export
        env.exporting = true;
        assertFalse(service.focusClip(model, clip, cTrack).success());
        assertNull(env.appliedPose);
        env.exporting = false;

        // 2) Blocked during playback
        model.setPlaying(true);
        assertFalse(service.focusClip(model, clip, cTrack).success());
        assertNull(env.appliedPose);
        model.setPlaying(false);

        // 3) Blocked while previewing shooting camera
        env.shootingPreview = true;
        assertFalse(service.focusClip(model, clip, cTrack).success());
        assertNull(env.appliedPose);
        env.shootingPreview = false;

        // 4) Blocked on dimension mismatch
        env.dimension = NETHER_KEY;
        assertFalse(service.focusClip(model, clip, cTrack).success());
        assertNull(env.appliedPose);
        env.dimension = OVERWORLD_KEY;

        // 5) Blocked when all candidate poses are obstructed (original view preserved)
        env.safePredicate = ignored -> false;
        assertFalse(service.focusClip(model, clip, cTrack).success());
        assertNull(env.appliedPose);

        // 6) Primary yaw obstructed -> falls back to alternate candidate yaw
        env.currentYaw = 0f;
        env.safePredicate = pose -> Math.abs(pose.yawDeg()) > 10f;
        var res = service.focusClip(model, clip, cTrack);
        assertTrue(res.success());
        assertNotNull(env.appliedPose);
        assertNotEquals(0f, env.appliedPose.yawDeg(), 1f);

        // Verify strict state isolation: playhead, shooting camera, dirty, undo, selection untouched!
        assertEquals(2.5f, model.getCurrentTime(), 1e-5f, "Playhead must remain unchanged");
        assertEquals(1f, camKf.getPosition().x, 1e-5f, "Shooting camera keyframe must remain unchanged");
        assertEquals(15f, camKf.getRotation().x, 1e-5f);
        assertEquals(0, modelChangeCount.get(), "Focus must NOT trigger any project model change or dirty state");
        assertEquals(0, history.getUndoSize(), "Focus must NOT record undo entry");
        assertSame(clip, model.getSelectedClip(), "Selected clip must remain selected");

        // 7) Consecutive focus updates highlight; world switch clears highlight; 3s expiry works
        var overlay = WorldFocusHighlightOverlay.getInstance();
        overlay.show(res.target(), 1000L, WorldFocusHighlightOverlay.DEFAULT_DURATION_NANOS);
        assertTrue(overlay.isActiveAt(1000L + 1_000_000_000L));
        assertFalse(overlay.isActiveAt(1000L + 3_100_000_000L));

        service.onWorldChangedOrDeactivated();
        assertNull(overlay.getActiveHighlight(), "World switch / deactivate must clear highlight");
    }

    private static final class StubEnvironment implements WorldFocusService.FocusEnvironment {
        boolean exporting = false;
        boolean directorActive = true;
        boolean shootingPreview = false;
        boolean worldAvailable = true;
        RegistryKey<World> dimension = OVERWORLD_KEY;
        float currentYaw = 30f;
        boolean chunkLoaded = true;
        Predicate<WorldFocusCameraFraming.CameraPose> safePredicate = ignored -> true;
        WorldFocusCameraFraming.CameraPose appliedPose;
        WorldFocusTarget lastHighlight;
        String lastFeedback;

        @Override public boolean isExporting() { return exporting; }
        @Override public boolean isDirectorActive() { return directorActive; }
        @Override public boolean isShootingCameraPreviewActive() { return shootingPreview; }
        @Override public boolean isWorldAvailable() { return worldAvailable; }
        @Override public RegistryKey<World> currentDimension() { return dimension; }
        @Override public float currentEditorYawDeg() { return currentYaw; }
        @Override public double verticalFovDeg() { return 70.0; }
        @Override public double viewportAspectRatio() { return 16.0 / 9.0; }
        @Override public double maxFocusDistanceBlocks() { return 96.0; }
        @Override public boolean isTargetChunkLoaded(Vec3d targetCenter) { return chunkLoaded; }
        @Override public boolean isCandidatePoseSafe(WorldFocusCameraFraming.CameraPose pose) { return safePredicate.test(pose); }
        @Override public boolean applyEditorCameraPose(WorldFocusCameraFraming.CameraPose pose, RegistryKey<World> dim) {
            this.appliedPose = pose;
            return true;
        }
        @Override public void showHighlight(WorldFocusTarget target) { this.lastHighlight = target; }
        @Override public void notifyFeedback(String message) { this.lastFeedback = message; }
    }
}
