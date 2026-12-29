package com.director.core.animation;

import com.director.timeline.actor.ActorTimelineSource;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TrackType;
import com.director.timeline.playback.camera.CameraSample;
import net.minecraft.util.math.Vec3d;

/**
 * Pure, deterministic camera-shake impulse sampler linked to whole-container impact events (Plan C).
 * <p>
 * Triggered at the exact {@link WholeContainerDust#eventTime} of each visible, unmuted whole-container
 * clip with {@link WholeContainerAnimationConfig#isCameraShakeEnabled()}, producing both rotational
 * jolt (yaw/pitch/roll) and a subtle vertical/lateral ground-thump offset with quadratic decay.
 * Stateless by design: identical across live preview, scrubbing, rewinding, and offline video export.
 */
public final class WholeContainerCameraShake {

    private static final float BASE_FREQUENCY_HZ = 18.0f;

    private WholeContainerCameraShake() {}

    public static CameraSample apply(ActorTimelineSource source, CameraSample base, float time) {
        return apply(source, base, time, id -> {
            if (!com.director.core.DirectorServices.isInitialized()) return true;
            var mgr = com.director.core.DirectorServices.get().containers();
            return mgr == null || mgr.getContainer(id) != null;
        });
    }

    static CameraSample apply(
            ActorTimelineSource source,
            CameraSample base,
            float time,
            java.util.function.Predicate<java.util.UUID> validContainer) {
        if (source == null || base == null || !Float.isFinite(time)) {
            return base;
        }
        double posX = 0.0, posY = 0.0, posZ = 0.0;
        float yaw = 0f, pitch = 0f, roll = 0f;
        int activeCount = 0;

        for (var track : source.getTracks()) {
            if (track == null || track.isMuted() || !track.isVisible() || track.getType() != TrackType.CONTAINER) {
                continue;
            }
            for (TimelineClip clip : track.getClips()) {
                if (clip == null || clip.getBoundContainerId() == null) continue;
                if (validContainer != null && !validContainer.test(clip.getBoundContainerId())) continue;
                ClipAnimationConfig config = clip.getAnimationConfig();
                if (config == null || !config.isWholeContainer()) continue;
                WholeContainerAnimationConfig whole = config.getWholeContainer();
                if (!whole.isCameraShakeEnabled()) continue;
                float intensity = whole.getCameraShakeIntensity();
                if (intensity <= 0.001f) continue;

                boolean exit = config.getPhase() == ClipAnimationConfig.AnimationPhase.EXIT;
                float eventTime = WholeContainerDust.eventTime(config, clip.getStartTime(), clip.getEndTime(), exit);
                float duration = whole.getCameraShakeDuration();
                float age = time - eventTime;
                if (age < 0f || age > duration) continue;

                float fade = 1.0f - (age / duration);
                float envelope = intensity * fade * fade;

                // Deterministic per-clip phase offset so simultaneous impacts feel organic
                int seedHash = clip.getBoundContainerId() != null
                        ? clip.getBoundContainerId().hashCode()
                        : (clip.getLabel() != null ? clip.getLabel().hashCode() : 0);
                double clipPhase = (seedHash & 0xFF) * 0.0245;
                double w = age * BASE_FREQUENCY_HZ * Math.PI * 2.0 + clipPhase;

                // Rotational jolt (degrees): punchy pitch dip + yaw/roll tremor
                yaw += (float) Math.sin(w * 0.93) * envelope * 1.45f;
                pitch += (float) (Math.sin(w * 1.27 + 0.4) * 1.25 + Math.exp(-age * 14.0) * 0.85) * envelope;
                roll += (float) Math.cos(w * 0.79 + 0.9) * envelope * 0.95f;

                // Subtle world-space ground thump (blocks)
                posX += Math.sin(w * 1.11 + 1.2) * envelope * 0.045;
                posY += (-Math.sin(Math.min(Math.PI, age * Math.PI * 6.0)) * 0.10
                        + Math.sin(w * 1.43) * 0.04) * envelope;
                posZ += Math.cos(w * 0.87 + 0.5) * envelope * 0.045;
                activeCount++;
            }
        }

        if (activeCount == 0) {
            return base;
        }
        float norm = (float) (1.0 / Math.sqrt(activeCount));
        Vec3d basePos = base.position();
        Vec3d shakenPos = basePos != null
                ? new Vec3d(basePos.x + posX * norm, basePos.y + posY * norm, basePos.z + posZ * norm)
                : null;
        return new CameraSample(
                shakenPos,
                base.yaw() + yaw * norm,
                Math.clamp(base.pitch() + pitch * norm, -90f, 90f),
                base.roll() + roll * norm,
                base.fov(),
                base.nearPlane(),
                base.farPlane(),
                base.depthOfFieldEnabled(),
                base.focusDistance(),
                base.aperture());
    }
}
