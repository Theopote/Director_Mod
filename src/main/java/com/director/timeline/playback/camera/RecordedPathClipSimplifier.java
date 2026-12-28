package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.RecordedPathClip;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Converts a dense {@link RecordedPathClip} into a clean, editable {@link CustomPathClip}
 * using Ramer-Douglas-Peucker simplification over position and look angles while respecting
 * the take's current smoothing, trim in/out, reverse, and dynamic FOV settings.
 */
public final class RecordedPathClipSimplifier {
    public static final int DEFAULT_SAMPLE_FPS = 20;
    public static final double DEFAULT_POSITION_TOLERANCE = 0.15;
    public static final double DEFAULT_ANGLE_TOLERANCE_DEG = 3.0;
    private static final int MAX_SAMPLES = 3600;

    private record DenseSample(float time, CameraSample camera) {}

    private RecordedPathClipSimplifier() {}

    /**
     * Simplifies {@code take} into a standalone {@link CustomPathClip} (non-destructive).
     */
    public static Optional<CustomPathClip> simplify(
            RecordedPathClip take,
            double positionTolerance,
            double angleToleranceDeg,
            String name) {
        if (take == null || !Float.isFinite(take.getDuration()) || take.getDuration() <= 1e-4f) {
            return Optional.empty();
        }
        double posTol = Double.isFinite(positionTolerance) ? Math.clamp(positionTolerance, 0.01, 5.0) : DEFAULT_POSITION_TOLERANCE;
        double angTol = Double.isFinite(angleToleranceDeg) ? Math.clamp(angleToleranceDeg, 0.25, 45.0) : DEFAULT_ANGLE_TOLERANCE_DEG;

        int steps = Math.max(2, Math.min(MAX_SAMPLES, (int) Math.ceil(take.getDuration() * DEFAULT_SAMPLE_FPS)));
        List<DenseSample> dense = new ArrayList<>(steps + 1);
        float start = take.getStartTime();
        float end = take.getEndTime();
        for (int i = 0; i <= steps; i++) {
            float t = (i == steps) ? end : start + (end - start) * (i / (float) steps);
            CameraSample sample = take.sampleCamera(t);
            if (sample != null && Double.isFinite(sample.position().lengthSquared())) {
                dense.add(new DenseSample(t, sample));
            }
        }
        if (dense.size() < 2) return Optional.empty();

        boolean[] keep = new boolean[dense.size()];
        keep[0] = true;
        keep[dense.size() - 1] = true;
        rdp(dense, 0, dense.size() - 1, posTol, angTol, keep);

        String clipName = (name != null && !name.isBlank()) ? name : (take.getName() + " (Simplified)");
        CustomPathClip out = new CustomPathClip(clipName, start, end);
        out.setEnabled(take.isEnabled());
        out.setSpeedMode(CustomPathClip.SpeedMode.ORIGINAL);
        out.setOrientationMode(take.hasLookAtTarget()
                ? CustomPathClip.OrientationMode.LOOK_AT_ACTOR
                : CustomPathClip.OrientationMode.KEYFRAMED);
        out.setHorizonMode(take.isKeepLevelHorizon()
                ? CustomPathClip.HorizonMode.LEVEL_HORIZON
                : CustomPathClip.HorizonMode.KEYFRAMED_ROLL);
        out.setLookAtActorId(take.getLookAtActorId());
        if (take.getLookAtGroupId() != null) out.setLookAtGroupId(take.getLookAtGroupId());
        out.setFollowActorMovement(take.isFollowActorMovement());
        out.setFovOverride(take.getFovOverride());
        out.setKeepLevelHorizon(take.isKeepLevelHorizon());

        int kfIndex = 1;
        Float prevUnwrappedYaw = null;
        for (int i = 0; i < dense.size(); i++) {
            if (!keep[i]) continue;
            DenseSample ds = dense.get(i);
            CameraSample c = ds.camera();
            float yaw = prevUnwrappedYaw == null
                    ? c.yaw()
                    : prevUnwrappedYaw + MathHelper.wrapDegrees(c.yaw() - prevUnwrappedYaw);
            prevUnwrappedYaw = yaw;
            CameraKeyframe kf = new CameraKeyframe(clipName + " #" + kfIndex++, ds.time());
            Vec3d p = c.position();
            kf.setPosition(new Vector3f((float) p.x, (float) p.y, (float) p.z));
            kf.setRotation(new Vector3f(c.pitch(), yaw, c.roll()));
            kf.setFov(c.fov());
            kf.setSegmentType(CameraKeyframe.SegmentPathType.CATMULL_ROM);
            out.addKeyframe(kf);
        }
        return out.getKeyframes().size() >= 2 ? Optional.of(out) : Optional.empty();
    }

    /**
     * Builds a detached {@link TimelineTrack} containing the simplified {@link CustomPathClip},
     * ready to commit via a single undoable {@code AddTrackCommand}.
     */
    public static Optional<TimelineTrack> simplifyToTrack(
            TimelineTrack sourceTrack,
            RecordedPathClip take,
            double positionTolerance,
            double angleToleranceDeg,
            String name) {
        var simplified = simplify(take, positionTolerance, angleToleranceDeg, name);
        if (simplified.isEmpty()) return Optional.empty();
        String trackName = simplified.get().getName();
        TimelineTrack track = new TimelineTrack(trackName, TrackType.CAMERA);
        if (sourceTrack != null) {
            track.copyCameraViewportFrom(sourceTrack);
            track.setCameraDefaultInterpolation(sourceTrack.getCameraDefaultInterpolation());
        }
        track.addCameraPathClip(simplified.get());
        return Optional.of(track);
    }

    private static void rdp(
            List<DenseSample> samples,
            int lo,
            int hi,
            double posTol,
            double angTol,
            boolean[] keep) {
        if (hi <= lo + 1) return;
        DenseSample a = samples.get(lo);
        DenseSample b = samples.get(hi);
        float span = Math.max(1e-6f, b.time() - a.time());

        int splitIdx = -1;
        double maxNormError = 1.0; // > 1.0 means exceeds tolerance
        for (int i = lo + 1; i < hi; i++) {
            DenseSample cur = samples.get(i);
            float u = Math.clamp((cur.time() - a.time()) / span, 0f, 1f);
            Vec3d interpPos = a.camera().position().lerp(b.camera().position(), u);
            double posErr = cur.camera().position().distanceTo(interpPos) / posTol;

            float interpYaw = a.camera().yaw() + MathHelper.wrapDegrees(b.camera().yaw() - a.camera().yaw()) * u;
            float interpPitch = a.camera().pitch() + (b.camera().pitch() - a.camera().pitch()) * u;
            double yawErr = Math.abs(MathHelper.wrapDegrees(cur.camera().yaw() - interpYaw));
            double pitchErr = Math.abs(cur.camera().pitch() - interpPitch);
            double angErr = Math.hypot(yawErr, pitchErr) / angTol;

            double err = Math.max(posErr, angErr);
            if (err > maxNormError) {
                maxNormError = err;
                splitIdx = i;
            }
        }
        if (splitIdx > lo && splitIdx < hi) {
            keep[splitIdx] = true;
            rdp(samples, lo, splitIdx, posTol, angTol, keep);
            rdp(samples, splitIdx, hi, posTol, angTol, keep);
        }
    }
}
