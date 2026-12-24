package com.director.ui.actor.path;

import net.minecraft.util.math.Vec3d;

import java.util.List;

/**
 * Ground-paint input state: press arms a candidate; motion past a threshold starts sampling;
 * click-release selects without mutating; cancel restores the pre-stroke snapshot.
 */
public final class ActorPathGroundStroke {
    public enum Phase { IDLE, ARMED, DRAWING }
    public enum Release { NONE, SELECT, COMMIT }

    private Phase phase = Phase.IDLE;
    private Vec3d origin;
    private List<Vec3d> snapshot = List.of();

    public Phase phase() {
        return phase;
    }

    public boolean isActive() {
        return phase != Phase.IDLE;
    }

    public Vec3d origin() {
        return origin;
    }

    /** Left-button down: arm only — do not mutate {@code points}. {@code candidate} may be null. */
    public void press(List<Vec3d> points, Vec3d candidate) {
        cancel(points);
        phase = Phase.ARMED;
        origin = candidate;
        snapshot = points == null ? List.of() : List.copyOf(points);
    }

    /**
     * While held: first valid sample becomes origin when press missed ground; once motion exceeds
     * threshold, enter DRAWING and append samples.
     * @return true only if {@code points} was actually mutated
     */
    public boolean move(List<Vec3d> points, Vec3d sample, double moveThresholdSq, double minSampleDistSq, int maxPoints) {
        if (phase == Phase.IDLE || points == null) return false;
        if (sample == null) return false;

        if (phase == Phase.ARMED) {
            if (origin == null) {
                // Press missed ground; first valid sample becomes the candidate origin.
                origin = sample;
                return false;
            }
            if (sample.squaredDistanceTo(origin) < moveThresholdSq) return false;
            phase = Phase.DRAWING;
            int before = points.size();
            append(points, origin, minSampleDistSq, maxPoints);
            append(points, sample, minSampleDistSq, maxPoints);
            return points.size() != before;
        }

        if (phase == Phase.DRAWING) {
            int before = points.size();
            append(points, sample, minSampleDistSq, maxPoints);
            return points.size() != before;
        }
        return false;
    }

    public Release release(List<Vec3d> points) {
        if (phase == Phase.IDLE) return Release.NONE;
        if (phase == Phase.ARMED) {
            restore(points);
            clear();
            return Release.SELECT;
        }
        clear();
        return Release.COMMIT;
    }

    /** Abort without committing; restores the pre-press point set. */
    public void cancel(List<Vec3d> points) {
        if (phase == Phase.IDLE) return;
        restore(points);
        clear();
    }

    private void restore(List<Vec3d> points) {
        if (points == null) return;
        points.clear();
        points.addAll(snapshot);
    }

    private void clear() {
        phase = Phase.IDLE;
        origin = null;
        snapshot = List.of();
    }

    private static void append(List<Vec3d> points, Vec3d pos, double minSampleDistSq, int maxPoints) {
        if (pos == null || points.size() >= maxPoints) return;
        if (!points.isEmpty() && points.getLast().squaredDistanceTo(pos) < minSampleDistSq) return;
        points.add(pos);
    }
}
