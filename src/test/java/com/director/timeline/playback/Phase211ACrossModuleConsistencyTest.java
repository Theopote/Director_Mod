package com.director.timeline.playback;

import com.director.client.camera.CameraDepthOfField;
import com.director.client.camera.IrisDepthOfFieldCompat;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.WholeContainerAnimationConfig;
import com.director.core.animation.WholeContainerCameraShake;
import com.director.core.animation.effect.BlockParticleBudget;
import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelGraphic;
import com.director.core.voxel.VoxelKeyframe;
import com.director.export.video.VideoExportSettings;
import com.director.lighting.LightKeyframe;
import com.director.lighting.LightTimelineClip;
import com.director.lighting.LightTimelineSampler;
import com.director.lighting.PointLight;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.FollowPathClip;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.CameraTrackSampler;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.11-A cross-module creation workflow &amp; timeline consistency regression suite.
 * <p>
 * Exercises multi-track simultaneous sampling (Container + Camera + Voxel + Light + DoF),
 * forward/reverse/random determinism, actor-camera &amp; container-camera dependency consistency,
 * half-open clip boundaries, mute/unmute isolation, project switching isolation, zero-mutation sampling,
 * 30/60 FPS export time stepping parity, and export cancel/restore lifecycle cleanliness.
 */
class Phase211ACrossModuleConsistencyTest {

    private record MultiSystemScene(
            TimelineModel model,
            TimelineTrack containerTrack,
            TimelineTrack voxelTrack,
            TimelineTrack lightTrack,
            TimelineTrack cameraTrack,
            PointLight light,
            VoxelClip voxelClip
    ) {}

    private com.director.core.container.Container registeredContainer;

    private MultiSystemScene buildCrossModuleScene() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(10.0f);

        // 1. Container track with whole-container impact shake
        TimelineTrack containerTrack = new TimelineTrack("Build_A", TrackType.CONTAINER);
        model.addTrack(containerTrack);
        TimelineClip buildClip = new TimelineClip("TowerBuild", 1.0f, 5.0f, 0xFF4CAF50);
        UUID containerId = UUID.randomUUID();
        if (com.director.core.DirectorServices.isInitialized()
                && com.director.core.DirectorServices.get().containers() != null) {
            registeredContainer = com.director.core.DirectorServices.get().containers()
                    .createContainer("Phase211A_Tower_" + containerId.toString().substring(0, 6),
                            com.director.core.container.ContainerType.values()[0]);
            containerId = registeredContainer.getId();
        }
        buildClip.setBoundContainerId(containerId);
        ClipAnimationConfig anim = ClipAnimationConfig.defaultConfig();
        anim.setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        WholeContainerAnimationConfig whole = anim.getWholeContainer();
        whole.setCameraShakeEnabled(true);
        whole.setCameraShakeIntensity(1.0f);
        whole.setCameraShakeDuration(0.8f);
        buildClip.setAnimationConfig(anim);
        containerTrack.addClip(buildClip);

        // 2. Voxel graphic track [2.0, 6.0)
        TimelineTrack voxelTrack = new TimelineTrack("Voxel_Overlay", TrackType.VOXEL);
        VoxelGraphic.Pose p0 = new VoxelGraphic.Pose(0, 70, 0, 0f, 1f);
        VoxelGraphic.Pose p1 = new VoxelGraphic.Pose(12, 74, 0, 90f, 2f);
        VoxelGraphic graphic = VoxelGraphic.create("A", 12, 1, VoxelGraphic.Material.GOLD_BLOCK, p0, p1);
        VoxelClip voxelClip = new VoxelClip("MarkerClip", 2.0f, 6.0f, graphic);
        voxelClip.addKeyframe(new VoxelKeyframe(2.0f, p0));
        voxelClip.addKeyframe(new VoxelKeyframe(6.0f, p1));
        voxelTrack.addClip(voxelClip);
        model.addTrack(voxelTrack);

        // 3. Light track [1.0, 7.0) with keyframed brightness & position
        TimelineTrack lightTrack = new TimelineTrack("Stage_Light", TrackType.LIGHT);
        PointLight light = new PointLight(UUID.randomUUID(), "KeyLight", 0, 68, 0, 10f, 12f, 1.5f, true);
        model.replacePointLight(light.id(), light);
        LightTimelineClip lightClip = new LightTimelineClip("KeyLightClip", 1.0f, 7.0f, light.id());
        lightClip.addKeyframe(new LightKeyframe(1.0f, light));
        PointLight peakLight = new PointLight(light.id(), "KeyLight", 12, 72, 4, 15f, 20f, 1.5f, true);
        lightClip.addKeyframe(new LightKeyframe(7.0f, peakLight));
        lightTrack.addClip(lightClip);
        model.addTrack(lightTrack);

        // 4. Camera track with DoF fade-in/out [0.0, 8.0)
        TimelineTrack cameraTrack = new TimelineTrack("MainCam", TrackType.CAMERA);
        CustomPathClip camClip = new CustomPathClip("HeroShot", 0.0f, 8.0f);
        CameraKeyframe k0 = new CameraKeyframe("C0", 0.0f);
        k0.setPosition(new Vector3f(0f, 66f, -10f));
        k0.setFov(70f);
        k0.setDepthOfFieldEnabled(false);
        CameraKeyframe k1 = new CameraKeyframe("C1", 4.0f);
        k1.setPosition(new Vector3f(10f, 68f, -10f));
        k1.setFov(50f);
        k1.setDepthOfFieldEnabled(true);
        k1.setFocusDistance(12f);
        k1.setAperture(2.0f);
        CameraKeyframe k2 = new CameraKeyframe("C2", 8.0f);
        k2.setPosition(new Vector3f(20f, 66f, -10f));
        k2.setFov(70f);
        k2.setDepthOfFieldEnabled(false);
        camClip.addKeyframe(k0);
        camClip.addKeyframe(k1);
        camClip.addKeyframe(k2);
        cameraTrack.addCameraPathClip(camClip);
        model.addTrack(cameraTrack);

        return new MultiSystemScene(model, containerTrack, voxelTrack, lightTrack, cameraTrack, light, voxelClip);
    }

    @AfterEach
    void cleanup() {
        if (registeredContainer != null
                && com.director.core.DirectorServices.isInitialized()
                && com.director.core.DirectorServices.get().containers() != null) {
            com.director.core.DirectorServices.get().containers().removeContainer(registeredContainer);
            registeredContainer = null;
        }
        PlaybackOrchestrator.get().bindModel(null);
        IrisDepthOfFieldCompat.resetExportFallbackNotice();
        CameraDepthOfField.close();
    }

    // 1 & 2. Multi-track simultaneous sampling + forward / reverse / random determinism
    @Test
    void multiTrackForwardReverseAndRandomSamplingProduceIdenticalStates() {
        MultiSystemScene scene = buildCrossModuleScene();
        CameraTrackSampler camSampler = new CameraTrackSampler();

        float[] times = {0.0f, 1.2f, 2.5f, 4.0f, 5.5f, 6.0f, 7.5f};
        CameraSample[] camForward = new CameraSample[times.length];
        VoxelGraphic.Pose[] voxelForward = new VoxelGraphic.Pose[times.length];
        List<PointLight>[] lightForward = new List[times.length];

        for (int i = 0; i < times.length; i++) {
            float t = times[i];
            CameraSample rawCam = camSampler.sampleSnapshot(scene.cameraTrack(), List.of(), t).orElseThrow();
            camForward[i] = WholeContainerCameraShake.apply(scene.model(), rawCam, t);
            voxelForward[i] = scene.voxelClip().sample(t);
            lightForward[i] = LightTimelineSampler.sample(scene.model(), t);
        }

        // Reverse order must match forward bit-for-bit
        for (int i = times.length - 1; i >= 0; i--) {
            float t = times[i];
            CameraSample rawCam = camSampler.sampleSnapshot(scene.cameraTrack(), List.of(), t).orElseThrow();
            CameraSample shaken = WholeContainerCameraShake.apply(scene.model(), rawCam, t);
            assertEquals(camForward[i], shaken, "Camera+shake mismatch in reverse at t=" + t);
            assertEquals(voxelForward[i], scene.voxelClip().sample(t), "Voxel mismatch in reverse at t=" + t);
            assertEquals(lightForward[i], LightTimelineSampler.sample(scene.model(), t),
                    "Light mismatch in reverse at t=" + t);
        }

        // Random jump order
        for (int idx : new int[]{3, 1, 0, 5, 2}) {
            float t = times[idx];
            CameraSample rawCam = camSampler.sampleSnapshot(scene.cameraTrack(), List.of(), t).orElseThrow();
            CameraSample shaken = WholeContainerCameraShake.apply(scene.model(), rawCam, t);
            assertEquals(camForward[idx], shaken, "Random jump mismatch at t=" + t);
            assertEquals(voxelForward[idx], scene.voxelClip().sample(t));
            assertEquals(lightForward[idx], LightTimelineSampler.sample(scene.model(), t));
        }
    }

    // 3. Actor -> FollowPathClip camera dependency reads exact same-time actor pose (zero 1-frame lag)
    @Test
    void followCameraReadsExactSameTimeActorPoseWithoutOneFrameLag() {
        UUID actorId = UUID.randomUUID();
        FollowPathClip follow = new FollowPathClip("FollowActor", 0f, 5f);
        follow.setLookAtActorId(actorId);
        follow.anchor = FollowPathClip.Anchor.FEET;
        follow.offset = new Vec3d(0, 2, -5);
        follow.setSmoothing(0f); // zero smoothing -> exact same-frame lock

        for (float t : new float[]{0.0f, 1.0f, 2.5f, 4.0f, 1.0f}) {
            Vec3d expectedFeet = new Vec3d(t * 4.0, 64.0, t * 2.0);
            var sample = follow.sample(t, (id, queryTime) -> {
                assertEquals(t, queryTime, 1e-6f, "Follow camera must query actor at exact same timestamp");
                return new FollowPathClip.Target(
                        new Vec3d(queryTime * 4.0, 64.0, queryTime * 2.0),
                        new Vec3d(queryTime * 4.0, 65.62, queryTime * 2.0),
                        0f);
            });
            assertNotNull(sample);
            assertEquals(expectedFeet.x, sample.getPosition().x, 1e-5);
            assertEquals(expectedFeet.y + 2.0, sample.getPosition().y, 1e-5);
            assertEquals(expectedFeet.z - 5.0, sample.getPosition().z, 1e-5);
        }
    }

    // 4. Half-open [start, end) clip boundary cleanup across tracks
    @Test
    void halfOpenClipBoundariesDeactivateCleanlyAtEndTime() {
        MultiSystemScene scene = buildCrossModuleScene();
        CameraTrackSampler camSampler = new CameraTrackSampler();

        // Camera clip is [0, 8): active at 7.99, absent at 8.0
        assertTrue(camSampler.sampleSnapshot(scene.cameraTrack(), List.of(), 7.99f).isPresent());
        assertTrue(camSampler.sampleSnapshot(scene.cameraTrack(), List.of(), 8.0f).isEmpty());

        // Light clip is [1, 7): active at 6.99, empty at 7.0
        assertEquals(1, LightTimelineSampler.sample(scene.model(), 6.99f).size());
        assertTrue(LightTimelineSampler.sample(scene.model(), 7.0f).isEmpty());
    }

    // 5. Mute & unmute isolation across tracks
    @Test
    void mutingOneTrackDoesNotDisruptOtherTracksAndUnmutingRestoresCleanly() {
        MultiSystemScene scene = buildCrossModuleScene();
        CameraTrackSampler camSampler = new CameraTrackSampler();

        // Sample inside the container's impact camera-shake window
        TimelineClip buildClip = scene.containerTrack().getClips().get(0);
        float shakeTime = com.director.core.animation.WholeContainerDust.eventTime(
                buildClip.getAnimationConfig(), buildClip.getStartTime(), buildClip.getEndTime(), false) + 0.10f;
        CameraSample base = camSampler.sampleSnapshot(scene.cameraTrack(), List.of(), shakeTime).orElseThrow();
        CameraSample shakenBefore = WholeContainerCameraShake.apply(scene.model(), base, shakeTime);
        assertNotEquals(base.pitch(), shakenBefore.pitch(), "Expected container shake before mute");

        // Mute container track: shake disables, light & voxel & camera stay intact
        scene.containerTrack().setMuted(true);
        CameraSample unshaken = WholeContainerCameraShake.apply(scene.model(), base, shakeTime);
        assertEquals(base, unshaken, "Muted container track must not apply camera shake");
        assertEquals(1, LightTimelineSampler.sample(scene.model(), shakeTime).size());

        // Mute light track: lights deactivate cleanly without affecting voxel/camera
        scene.lightTrack().setMuted(true);
        assertTrue(LightTimelineSampler.sample(scene.model(), shakeTime).isEmpty());
        assertNotNull(scene.voxelClip().sample(2.5f));

        // Unmute restores exact states
        scene.containerTrack().setMuted(false);
        scene.lightTrack().setMuted(false);
        assertEquals(shakenBefore, WholeContainerCameraShake.apply(scene.model(), base, shakeTime));
        assertEquals(1, LightTimelineSampler.sample(scene.model(), shakeTime).size());
    }

    // 6. Project switching isolation between two independent TimelineModels
    @Test
    void switchingProjectsIsolatesTracksAndPlaybackState() {
        MultiSystemScene projectA = buildCrossModuleScene();
        TimelineModel projectB = new TimelineModel(new TimelineViewportState(), false);
        projectB.setDuration(5.0f);

        PlaybackOrchestrator orchestrator = PlaybackOrchestrator.get();
        orchestrator.bindModel(projectA.model());
        projectA.model().setCurrentTime(4.0f);
        projectA.model().setPlaying(true);

        // Switch to projectB: projectA playback state must not bleed into projectB
        orchestrator.bindModel(projectB);
        assertSame(projectB, orchestrator.getBoundModel());
        assertFalse(projectB.isPlaying());
        assertEquals(0.0f, projectB.getCurrentTime(), 1e-6f);
        assertTrue(projectB.getTracks().isEmpty());
        assertEquals(4, projectA.model().getTracks().size());
    }

    // 7. Runtime sampling never mutates persisted clips/keyframes or bumps editRevision
    @Test
    void crossModuleSamplingNeverMutatesPersistedDataOrEditRevision() {
        MultiSystemScene scene = buildCrossModuleScene();
        long revBefore = scene.model().getEditRevision();
        CameraTrackSampler camSampler = new CameraTrackSampler();

        for (float t : new float[]{0f, 1.2f, 2.5f, 4.0f, 6.5f, 0.5f}) {
            CameraSample cam = camSampler.sampleSnapshot(scene.cameraTrack(), List.of(), t).orElseThrow();
            WholeContainerCameraShake.apply(scene.model(), cam, t);
            scene.voxelClip().sample(t);
            LightTimelineSampler.sample(scene.model(), t);
        }

        assertEquals(revBefore, scene.model().getEditRevision(),
                "Cross-module sampling must not mark TimelineModel dirty");
    }

    // 8. Export frame stepping parity across 30 FPS and 60 FPS
    @Test
    void exportFrameSteppingAt30And60FpsPreservesExactDurationAndSharedTimestampParity() {
        MultiSystemScene scene = buildCrossModuleScene();
        int frames30 = VideoExportSettings.frameCount(0.0f, 4.0f, 30);
        int frames60 = VideoExportSettings.frameCount(0.0f, 4.0f, 60);
        assertEquals(120, frames30);
        assertEquals(240, frames60);

        // Shared timestamps: frame 60 @ 30fps == frame 120 @ 60fps == exactly 2.0s
        float t30 = (float) (0.0 + 60 / 30.0);
        float t60 = (float) (0.0 + 120 / 60.0);
        assertEquals(t30, t60, 0f);

        CameraTrackSampler camSampler = new CameraTrackSampler();
        CameraSample s30 = WholeContainerCameraShake.apply(
                scene.model(), camSampler.sampleSnapshot(scene.cameraTrack(), List.of(), t30).orElseThrow(), t30);
        CameraSample s60 = WholeContainerCameraShake.apply(
                scene.model(), camSampler.sampleSnapshot(scene.cameraTrack(), List.of(), t60).orElseThrow(), t60);
        assertEquals(s30, s60);
        assertEquals(scene.voxelClip().sample(t30), scene.voxelClip().sample(t60));
        assertEquals(LightTimelineSampler.sample(scene.model(), t30),
                LightTimelineSampler.sample(scene.model(), t60));
    }

    // 9. Export start/cancel/finish lifecycle leaves no stale state
    @Test
    void exportStartAndFinishLifecycleRestoresCleanState() {
        MultiSystemScene scene = buildCrossModuleScene();
        PlaybackOrchestrator orchestrator = PlaybackOrchestrator.get();
        orchestrator.bindModel(scene.model());

        orchestrator.onExportStarted();
        long exportSession = BlockParticleBudget.beginExportSession();
        BlockParticleBudget.setExportFrame(1.5f, false);
        IrisDepthOfFieldCompat.recordExportFallbackNotice(IrisDepthOfFieldCompat.FallbackReason.DIMENSION_MISMATCH);
        assertTrue(BlockParticleBudget.isExportSessionActive());

        // Simulate export end or cancellation cleanup
        BlockParticleBudget.endExportSession(exportSession);
        IrisDepthOfFieldCompat.resetExportFallbackNotice();
        CameraDepthOfField.close();
        orchestrator.onExportFinished();

        assertFalse(BlockParticleBudget.isExportSessionActive());
        assertEquals(IrisDepthOfFieldCompat.FallbackReason.NONE, IrisDepthOfFieldCompat.lastExportFallbackReason());
        assertFalse(CameraDepthOfField.diagnostics().allocated());
    }
}
