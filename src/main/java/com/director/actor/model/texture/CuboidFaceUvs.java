package com.director.actor.model.texture;

import java.util.Arrays;
import java.util.Objects;

/**
 * Per-face UV rectangles copied from Blockbench .bbmodel faces (pixel coordinates),
 * with optional per-face clockwise UV rotation in degrees (0 / 90 / 180 / 270) ordered as
 * {@code [north, south, east, west, up, down]}.
 */
public record CuboidFaceUvs(
        float[] north,
        float[] south,
        float[] east,
        float[] west,
        float[] up,
        float[] down,
        int[] rotations
) {
    public static final int FACE_NORTH = 0;
    public static final int FACE_SOUTH = 1;
    public static final int FACE_EAST = 2;
    public static final int FACE_WEST = 3;
    public static final int FACE_UP = 4;
    public static final int FACE_DOWN = 5;

    public CuboidFaceUvs(
            float[] north,
            float[] south,
            float[] east,
            float[] west,
            float[] up,
            float[] down) {
        this(north, south, east, west, up, down, null);
    }

    public CuboidFaceUvs {
        north = copy(north);
        south = copy(south);
        east = copy(east);
        west = copy(west);
        up = copy(up);
        down = copy(down);
        rotations = normalizeRotations(rotations);
    }

    public boolean hasAnyFace() {
        return north != null || south != null || east != null || west != null || up != null || down != null;
    }

    public int rotation(int faceIndex) {
        if (rotations == null || faceIndex < 0 || faceIndex >= rotations.length) {
            return 0;
        }
        return rotations[faceIndex];
    }

    public boolean hasAnyRotation() {
        if (rotations == null) return false;
        for (int r : rotations) {
            if (r != 0) return true;
        }
        return false;
    }

    private static float[] copy(float[] values) {
        return values == null ? null : Arrays.copyOf(values, values.length);
    }

    private static int[] normalizeRotations(int[] raw) {
        if (raw == null || raw.length == 0) {
            return null;
        }
        int[] out = new int[6];
        boolean any = false;
        for (int i = 0; i < Math.min(6, raw.length); i++) {
            int norm = Math.floorMod(raw[i], 360);
            if (norm == 90 || norm == 180 || norm == 270) {
                out[i] = norm;
                any = true;
            }
        }
        return any ? out : null;
    }

    public static CuboidFaceUvs uniform(float[] uv) {
        Objects.requireNonNull(uv, "uv");
        return new CuboidFaceUvs(uv, uv, uv, uv, uv, uv);
    }
}
