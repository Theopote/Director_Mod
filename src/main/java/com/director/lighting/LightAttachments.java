package com.director.lighting;

import com.director.actor.preview.ActorPreviewManager;
import com.director.actor.runtime.ActorRuntimeController;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.playback.TimelineSamplingContext;
import com.director.timeline.playback.camera.TimelineCameraController;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class LightAttachments {
    public static final UUID CAMERA = new UUID(0,0);

    /**
     * Exact snapshot of a resolved attachment target's world-space pose (Phase 2.10-G.2).
     * Compared bit-for-bit without rounding or epsilon so micro-movements never get masked.
     */
    public record ResolvedPose(boolean present, double x, double y, double z, float yaw, float pitch) {
        public static final ResolvedPose ABSENT = new ResolvedPose(false, 0.0, 0.0, 0.0, 0.0f, 0.0f);

        public boolean sameExact(ResolvedPose other) {
            if (this == other) return true;
            if (other == null || present != other.present) return false;
            if (!present) return true;
            return Double.doubleToLongBits(x) == Double.doubleToLongBits(other.x)
                    && Double.doubleToLongBits(y) == Double.doubleToLongBits(other.y)
                    && Double.doubleToLongBits(z) == Double.doubleToLongBits(other.z)
                    && Float.floatToIntBits(yaw) == Float.floatToIntBits(other.yaw)
                    && Float.floatToIntBits(pitch) == Float.floatToIntBits(other.pitch);
        }
    }

    @FunctionalInterface
    interface PoseResolver {
        ResolvedPose resolve(TimelineModel model, UUID target, boolean useExportCoverage);
    }

    static final PoseResolver LIVE_POSE_RESOLVER = LightAttachments::resolvePoseLive;

    private LightAttachments() {}

    static boolean isExportCoverageActive() {
        return TimelineSamplingContext.current().mode() == TimelineSamplingContext.Mode.EXPORT
                || TimelineCameraController.getInstance().isProgramPreviewMode();
    }

    static ResolvedPose resolvePoseLive(TimelineModel model, UUID target, boolean useExportCoverage) {
        if (target == null || model == null) {
            return ResolvedPose.ABSENT;
        }
        if (target.equals(CAMERA)) {
            var cameraController = TimelineCameraController.getInstance();
            var sample = (useExportCoverage
                    ? cameraController.resolveExportSample(model.getCurrentTime())
                    : cameraController.sampleSnapshot(model.getCurrentTime())).orElse(null);
            if (sample == null) return ResolvedPose.ABSENT;
            var pos = sample.position();
            return new ResolvedPose(true, pos.x, pos.y, pos.z, -sample.yaw(), sample.pitch());
        }
        if (ActorRuntimeController.getInstance().poseFeedback(model, target) == null) {
            return ResolvedPose.ABSENT;
        }
        var entity = ActorPreviewManager.getInstance().getPreview(target);
        if (entity == null || entity.isRemoved() || entity.isInvisible()) {
            return ResolvedPose.ABSENT;
        }
        var pos = entity.getEntityPos();
        return new ResolvedPose(true, pos.x, pos.y, pos.z, -entity.getYaw(), entity.getPitch());
    }

    /** Returns null when the attachment has no current sample. x/y/z are local offsets. */
    public static PointLight resolve(TimelineModel model, PointLight light) {
        UUID target = light.rig().actorId();
        if (target == null) return light;
        ResolvedPose pose = resolvePoseLive(model, target, isExportCoverageActive());
        if (!pose.present()) return null;
        return transform(light, pose.x(), pose.y(), pose.z(), pose.yaw(), pose.pitch());
    }

    public static PointLight transform(PointLight light, Vec3d position, float yaw, float pitch) {
        return transform(light, position.x, position.y, position.z, yaw, pitch);
    }

    /**
     * Transforms a local-space light into world space using hoisted trig and O(A) anchor construction
     * (eliminating redundant per-anchor trig and O(A^2) PointLight copies on LINE lights).
     */
    public static PointLight transform(PointLight light, double px, double py, double pz, float yaw, float pitch) {
        double yRad = Math.toRadians(yaw);
        double pRad = Math.toRadians(pitch);
        double cosY = Math.cos(yRad), sinY = Math.sin(yRad);
        double cosP = Math.cos(pRad), sinP = Math.sin(pRad);

        double ly = light.y() * cosP - light.z() * sinP;
        double lz = light.y() * sinP + light.z() * cosP;
        double worldX = px + light.x() * cosY + lz * sinY;
        double worldY = py + ly;
        double worldZ = pz - light.x() * sinY + lz * cosY;
        float worldYaw = light.yaw() + yaw;
        float worldPitch = light.pitch() + pitch;

        if (light.type() != LightType.LINE) {
            return new PointLight(light.id(), light.name(), worldX, worldY, worldZ,
                    light.brightness(), light.range(), light.falloff(), light.enabled(),
                    light.type(), light.anchors(), light.width(), light.height(),
                    worldYaw, worldPitch, light.group(), light.rig());
        }

        List<LightPoint> srcAnchors = light.anchors();
        int count = srcAnchors.size();
        List<LightPoint> rotatedAnchors = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            LightPoint anchor = srcAnchors.get(i);
            double ay = anchor.y() * cosP - anchor.z() * sinP;
            double az = anchor.y() * sinP + anchor.z() * cosP;
            // Preserves exact local offset relative to (worldX, worldY, worldZ):
            // worldAnchor - worldOrigin == (anchor.x*cosY + az*sinY, ay, -anchor.x*sinY + az*cosY).
            rotatedAnchors.add(new LightPoint(
                    anchor.x() * cosY + az * sinY,
                    ay,
                    -anchor.x() * sinY + az * cosY));
        }
        return new PointLight(light.id(), light.name(), worldX, worldY, worldZ,
                light.brightness(), light.range(), light.falloff(), light.enabled(),
                light.type(), rotatedAnchors, light.width(), light.height(),
                worldYaw, worldPitch, light.group(), light.rig());
    }
}
