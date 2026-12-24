package com.director.ui.actor.path;

import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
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

    /** Left-button down: arm only — do not mutate {@code points}. */
    public void press(List<Vec3d> points, Vec3d candidate) {
        cancel(points);
        phase = Phase.ARMED;
        origin = candidate;
        snapshot = List.copyOf(points);
    }

    /**
     * While held: once motion exceeds {@code moveThresholdSq}, enter DRAWING and append samples.
     * @return true if points were mutated
     */
    public boolean move(List<Vec3d> points, Vec3d sample, double moveThresholdSq, double minSampleDistSq, int maxPoints) {
        if (phase == Phase.IDLE || sample == null || points == null) return false;
        if (phase == Phase.ARMED) {
            Vec3d reference = origin != null ? origin : sample;
            if (sample.squaredDistanceTo(reference) < moveThresholdSq) return false;
            phase = Phase.DRAWING;
            if (origin != null) append(points, origin, minSampleDistSq, maxPoints);
        }
        if (phase == Phase.DRAWING) {
            append(points, sample, minSampleDistSq, maxPoints);
            return true;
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
        // DRAWING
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
