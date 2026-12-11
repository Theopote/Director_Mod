package com.director.lighting;

import java.util.UUID;

/** Scene-owned appearance and attachment, independent of animated parameter snapshots. */
public record LightRig(boolean spotlight, float angle, float softness, float emitterSize, UUID actorId) {
    public static final LightRig DEFAULT = new LightRig(false, 45, .3f, 0, null);
    public LightRig {
        if (!Float.isFinite(angle) || angle < 1 || angle > 175
                || !Float.isFinite(softness) || softness < 0 || softness > 1
                || !Float.isFinite(emitterSize) || emitterSize < 0 || emitterSize > 8) {
            throw new IllegalArgumentException("Invalid light rig");
        }
    }
}
