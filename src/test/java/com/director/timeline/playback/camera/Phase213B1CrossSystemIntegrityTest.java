package com.director.timeline.playback.camera;

import com.director.actor.runtime.ActorCameraShakeSampler;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.WholeContainerAnimationConfig;
import com.director.core.animation.WholeContainerCameraShake;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.CameraProjectionMode;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.13-B.1: Cross-System Integrity Tests for {@link CameraSample} field-preserving
 * derivations across actor shake, container impact shake, combined shakes, custom orientation
 * overrides, and repeated derivations.
 */
class Phase213B1CrossSystemIntegrityTest {

    private static TimelineModel modelWithActorShake(float start, float duration, float intensity) {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack actorTrack = new TimelineTrack("Actor", TrackType.ACTOR);
        var payload = actorTrack.getOrCreateActorTrackPayload();
        payload.addClip(new EntitySpawnClip("Spawn", 0f, 20f));
        EntityActionClip shake = new EntityActionClip("Shake", start, start + Math.max(0.05f, duration));
        shake.setActionType(EntityActionClip.ActionType.CAMERA_SHAKE);
        shake.setParams(Map.of("duration", duration, "intensity", intensity, "frequency", 14f));
        payload.addClip(shake);
        model.addTrack(actorTrack);
        return model;
    }

    private static UUID addContainerShake(TimelineModel model, float start, float duration, float intensity) {
        TimelineTrack containerTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        TimelineClip clip = new TimelineClip("Tower", start, start + 8f, 0xFF4A90E2);
        ClipAnimationConfig cfg = clip.getAnimationConfigForEditing();
        cfg.setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        cfg.setDuration(2.0f);
        WholeContainerAnimationConfig whole = cfg.getWholeContainer();
        whole.setEffectTrigger(WholeContainerAnimationConfig.EffectTrigger.START);
        whole.setCameraShakeEnabled(true);
        whole.setCameraShakeIntensity(intensity);
        whole.setCameraShakeDuration(duration);
        model.addTrack(containerTrack);
        UUID id = UUID.randomUUID();
        clip.bindToContainer(id, "Tower");
        containerTrack.addClip(clip);
        return id;
    }

    private static void assertNonPoseFieldsPreserved(CameraSample expected, CameraSample actual) {
        assertEquals(expected.fov(), actual.fov(), 1e-6f);
        assertEquals(expected.nearPlane(), actual.nearPlane(), 1e-6f);
        assertEquals(expected.farPlane(), actual.farPlane(), 1e-6f);
        assertEquals(expected.depthOfFieldEnabled(), actual.depthOfFieldEnabled());
        assertEquals(expected.focusDistance(), actual.focusDistance(), 1e-6f);
        assertEquals(expected.aperture(), actual.aperture(), 1e-6f);
        assertEquals(expected.projectionMode(), actual.projectionMode());
        assertEquals(expected.orthoHalfHeight(), actual.orthoHalfHeight(), 1e-6f);
    }

    @Test
    void perspectiveSamplePreservesProjectionAndOpticalFieldsUnderActorAndContainerShake() {
        TimelineModel model = modelWithActorShake(1.0f, 2.0f, 1.0f);
        UUID boundId = addContainerShake(model, 1.0f, 1.0f, 1.2f);
        CameraSample base = new CameraSample(
                new Vec3d(10, 72, 20), 45f, 12f, 1f, 55f,
                0.2f, 800f, true, 18f, 2.4f,
                CameraProjectionMode.PERSPECTIVE, 0f);

        CameraSample afterActor = ActorCameraShakeSampler.sample(model, base, 1.25f);
        CameraSample shaken = WholeContainerCameraShake.apply(model, afterActor, 1.25f, boundId::equals);
        assertNotEquals(base.yaw(), shaken.yaw());
        assertNotEquals(base.position(), shaken.position());
        assertNonPoseFieldsPreserved(base, shaken);
        assertTrue(shaken.hasValidDepthOfField());
        assertFalse(shaken.isTrueOrthographic());
    }

    @Test
    void trueOrthoSamplePreservesProjectionHalfHeightAndDofSafetyUnderActorShake() {
        TimelineModel model = modelWithActorShake(1.0f, 2.0f, 1.0f);
        CameraSample base = new CameraSample(
                new Vec3d(100, 140, 100), 45f, 35.264f, 0f, 70f,
                0.5f, 2048f, false, 10f, 2.8f,
                CameraProjectionMode.TRUE_ORTHO, 36.0f);

        CameraSample shaken = ActorCameraShakeSampler.sample(model, base, 1.35f);
        assertNotEquals(base.yaw(), shaken.yaw(), "Actor shake must offset orientation");
        assertNonPoseFieldsPreserved(base, shaken);
        assertTrue(shaken.isTrueOrthographic());
        assertTrue(shaken.hasValidOrthographic());
        assertFalse(shaken.hasValidDepthOfField(), "TRUE_ORTHO must keep built-in DoF safely disabled");
    }

    @Test
    void trueOrthoSamplePreservesProjectionAndHalfHeightUnderContainerShake() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        UUID boundId = addContainerShake(model, 2.0f, 0.8f, 1.5f);

        CameraSample base = new CameraSample(
                new Vec3d(200, 180, -80), 180f, 89.9f, 0f, 70f,
                1.0f, 1500f, false, 10f, 2.8f,
                CameraProjectionMode.TRUE_ORTHO, 48.0f);

        CameraSample shaken = WholeContainerCameraShake.apply(model, base, 2.15f, boundId::equals);
        assertNotEquals(base.position(), shaken.position(), "Container shake must offset position");
        assertNonPoseFieldsPreserved(base, shaken);
        assertTrue(shaken.isTrueOrthographic());
        assertEquals(48.0f, shaken.orthoHalfHeight(), 1e-6f);
    }

    @Test
    void shaderCompatTelephotoPreservesProjectionModeAndFovUnderCombinedShakes() {
        TimelineModel model = modelWithActorShake(1.0f, 2.0f, 0.9f);
        UUID boundId = addContainerShake(model, 1.0f, 1.0f, 1.1f);

        CameraSample base = new CameraSample(
                new Vec3d(50, 220, 50), 135f, 35.264f, 0f, 6.5f,
                2.0f, 2500f, true, 240f, 4.0f,
                CameraProjectionMode.SHADER_COMPAT_TELEPHOTO, 0f);

        CameraSample afterActor = ActorCameraShakeSampler.sample(model, base, 1.20f);
        CameraSample shaken = WholeContainerCameraShake.apply(model, afterActor, 1.20f, boundId::equals);
        assertNotEquals(base.yaw(), shaken.yaw());
        assertNotEquals(base.position(), shaken.position());
        assertNonPoseFieldsPreserved(base, shaken);
        assertEquals(CameraProjectionMode.SHADER_COMPAT_TELEPHOTO, shaken.projectionMode());
        assertTrue(shaken.hasValidDepthOfField());
    }

    @Test
    void zeroIntensityAndOutsideWindowReturnUnchangedSampleWithoutMutatingOriginal() {
        TimelineModel zeroModel = modelWithActorShake(1.0f, 1.0f, 0.0f);
        UUID zeroContainerId = addContainerShake(zeroModel, 1.0f, 1.0f, 0.0f);
        CameraSample base = new CameraSample(
                new Vec3d(12, 80, -34), 30f, 20f, 0f, 70f,
                0.5f, 1024f, false, 10f, 2.8f,
                CameraProjectionMode.TRUE_ORTHO, 28.0f);

        CameraSample atZeroActor = ActorCameraShakeSampler.sample(zeroModel, base, 1.3f);
        CameraSample atZeroCombined = WholeContainerCameraShake.apply(zeroModel, atZeroActor, 1.3f, zeroContainerId::equals);
        assertEquals(base.position(), atZeroCombined.position());
        assertEquals(base.yaw(), atZeroCombined.yaw(), 1e-6f);
        assertEquals(base.pitch(), atZeroCombined.pitch(), 1e-6f);
        assertEquals(base.roll(), atZeroCombined.roll(), 1e-6f);
        assertNonPoseFieldsPreserved(base, atZeroCombined);

        TimelineModel activeModel = modelWithActorShake(5.0f, 1.0f, 1.5f);
        CameraSample beforeWindow = ActorCameraShakeSampler.sample(activeModel, base, 4.5f);
        CameraSample afterWindow = ActorCameraShakeSampler.sample(activeModel, base, 6.5f);
        assertSame(base, beforeWindow);
        assertSame(base, afterWindow);
    }

    @Test
    void cameraRuntimeLerpSamplesPreservesSameModeOrthoAndSwitchesCrossModeSafely() {
        CameraRuntime runtime = CameraRuntime.getInstance();
        CameraSample orthoA = new CameraSample(
                new Vec3d(0, 100, 0), 45f, 35f, 0f, 70f,
                0.5f, 1000f, false, 10f, 2.8f,
                CameraProjectionMode.TRUE_ORTHO, 20.0f);
        CameraSample orthoB = new CameraSample(
                new Vec3d(10, 110, 20), 45f, 35f, 0f, 70f,
                1.5f, 2000f, false, 10f, 2.8f,
                CameraProjectionMode.TRUE_ORTHO, 40.0f);

        CameraSample midOrtho = runtime.lerpSamples(orthoA, orthoB, 0.5f);
        assertEquals(CameraProjectionMode.TRUE_ORTHO, midOrtho.projectionMode());
        assertEquals(30.0f, midOrtho.orthoHalfHeight(), 1e-5f);
        assertFalse(midOrtho.hasValidDepthOfField());

        CameraSample persp = new CameraSample(
                new Vec3d(5, 70, 5), 0f, 0f, 0f, 60f,
                0.1f, 500f, true, 12f, 2.0f,
                CameraProjectionMode.PERSPECTIVE, 0.0f);
        CameraSample earlyCross = runtime.lerpSamples(orthoA, persp, 0.25f);
        assertEquals(CameraProjectionMode.TRUE_ORTHO, earlyCross.projectionMode());
        assertEquals(20.0f, earlyCross.orthoHalfHeight(), 1e-5f);

        CameraSample lateCross = runtime.lerpSamples(orthoA, persp, 0.75f);
        assertEquals(CameraProjectionMode.PERSPECTIVE, lateCross.projectionMode());
        assertEquals(0.0f, lateCross.orthoHalfHeight(), 1e-5f);
    }

    @Test
    void repeatedDerivationsAndCustomOrientationOverridePreserveAllExtendedFields() {
        CameraSample ortho = new CameraSample(
                new Vec3d(0, 100, 0), 45f, 35f, 0f, 70f,
                0.5f, 1600f, false, 15f, 2.8f,
                CameraProjectionMode.TRUE_ORTHO, 32.0f);

        CameraSample derived = ortho
                .withRotation(50f, 36f, 1f)
                .withPose(new Vec3d(1, 101, 2), 55f, 37f, 2f)
                .withRotation(60f, 38f, 0f);
        assertEquals(new Vec3d(1, 101, 2), derived.position());
        assertEquals(60f, derived.yaw(), 1e-6f);
        assertNonPoseFieldsPreserved(ortho, derived);

        // End-to-end CameraTrackSampler on CustomPathClip (TRUE_ORTHO + LOOK_AT_ACTOR) followed by shake
        TimelineTrack camTrack = new TimelineTrack("CustomOrthoTrack", TrackType.CAMERA);
        CustomPathClip custom = new CustomPathClip("CustomOrtho", 0f, 10f);
        custom.setProjectionMode(CameraProjectionMode.TRUE_ORTHO);
        custom.setOrthoHalfHeight(24f);
        custom.setOrientationMode(CustomPathClip.OrientationMode.LOOK_AT_ACTOR);
        custom.setLookAtActorId(UUID.randomUUID());
        CameraKeyframe k0 = new CameraKeyframe("K0", 0f);
        k0.setPosition(new Vector3f(0, 70, 0));
        CameraKeyframe k1 = new CameraKeyframe("K1", 10f);
        k1.setPosition(new Vector3f(10, 70, 0));
        custom.addKeyframe(k0);
        custom.addKeyframe(k1);
        camTrack.addCameraPathClip(custom);

        CameraTrackSampler sampler = new CameraTrackSampler(() -> 70.0, (id, t) -> new Vec3d(50, 70, 50));
        CameraSample sampled = sampler.sampleSnapshot(camTrack, java.util.List.of(), 5f).orElseThrow();
        assertTrue(sampled.isTrueOrthographic());
        assertEquals(24f, sampled.orthoHalfHeight(), 1e-5f);

        TimelineModel shakeModel = modelWithActorShake(4.0f, 2.0f, 1.0f);
        CameraSample afterShake = ActorCameraShakeSampler.sample(shakeModel, sampled, 5.0f);
        assertTrue(afterShake.isTrueOrthographic());
        assertEquals(24f, afterShake.orthoHalfHeight(), 1e-5f);
        assertFalse(afterShake.hasValidDepthOfField());
    }
}
