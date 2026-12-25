package com.director.actor.runtime;

import com.director.actor.ActorRegistryManager;
import com.director.actor.preview.ActorPreviewManager;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.TimelineCameraController;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Shared gaze target policy.
 * CAMERA uses the formal performance camera sample only — never the free-look editor camera.
 */
public final class ActorLookAtTargetResolver {
    private ActorLookAtTargetResolver() {}

    public static Vec3d resolve(String mode, Vector3f point, UUID target, UUID source,
                               Supplier<Vec3d> camera, Function<UUID, Vec3d> entities) {
        Vec3d result = switch (mode) {
            case "WORLD_POINT" -> point == null ? null : new Vec3d(point.x, point.y, point.z);
            case "CAMERA" -> camera.get();
            case "ENTITY_UUID" -> target == null || target.equals(source) ? null : entities.apply(target);
            case null, default -> null;
        };
        return result != null && Double.isFinite(result.x) && Double.isFinite(result.y) && Double.isFinite(result.z) ? result : null;
    }

    /**
     * Client preview/export path. CAMERA resolves via timeline camera snapshot at {@code timeSeconds}.
     * Does not fall back to {@code gameRenderer.getCamera()} (editor free-look).
     */
    public static Vec3d resolveClient(String mode, Vector3f point, UUID target, UUID source, float timeSeconds) {
        return resolve(mode, point, target, source,
                () -> performanceCameraAt(timeSeconds),
                id -> resolveActorEye(id, source));
    }

    /** @deprecated use {@link #resolveClient(String, Vector3f, UUID, UUID, float)} with playhead time */
    @Deprecated
    public static Vec3d resolveClient(String mode, Vector3f point, UUID target, UUID source) {
        float time = 0f;
        try {
            var model = com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
            if (model != null) time = model.getCurrentTime();
        } catch (RuntimeException ignored) {
            // Services may be unavailable in pure unit tests — CAMERA then returns null.
        }
        return resolveClient(mode, point, target, source, time);
    }

    /** Formal performance camera at an absolute timeline time; empty when no valid camera cut. */
    public static Vec3d performanceCameraAt(float timeSeconds) {
        if (!Float.isFinite(timeSeconds) || timeSeconds < 0f) return null;
        return TimelineCameraController.getInstance().sampleSnapshot(timeSeconds)
                .map(CameraSample::position)
                .filter(p -> p != null && Double.isFinite(p.x) && Double.isFinite(p.y) && Double.isFinite(p.z))
                .orElse(null);
    }

    private static Vec3d resolveActorEye(UUID id, UUID source) {
        var previews = ActorPreviewManager.getInstance();
        var preview = previews.getPreview(id);
        if (preview != null) {
            if (preview.isInvisible() || preview.isRemoved()) return null;
            if (preview instanceof com.director.actor.preview.ActorPosePreview rigPreview) {
                var pose = rigPreview.getFinalRigPose();
                if (pose != null) {
                    boolean player = preview instanceof com.director.actor.preview.PreviewPlayerActorEntity;
                    var world = ActorWorldPoseEvaluator.resolve(pose, rigPreview);
                    var eye = ActorWorldPoseEvaluator.eyePosition(pose, world, player);
                    if (eye != null) return new Vec3d(eye.x, eye.y, eye.z);
                }
            }
            return preview.getEyePos();
        }
        if (ActorRegistryManager.getInstance().contains(id)) {
            return ActorRuntimeController.getInstance().sampleActorEyeAtCurrentTime(id);
        }
        var client = net.minecraft.client.MinecraftClient.getInstance();
        if (client == null || client.world == null) return null;
        for (var entity : client.world.getEntities()) {
            if (id.equals(entity.getUuid())) {
                if (source != null && source.equals(previews.getActorId(entity))) return null;
                return entity.isRemoved() || entity.isInvisible() ? null : entity.getEyePos();
            }
        }
        return null;
    }
}
