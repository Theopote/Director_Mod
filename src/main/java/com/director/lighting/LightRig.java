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

    /** Returns a copy keeping object-level fields (spotlight, emitterSize, actorId) with animated cone angle/softness. */
    public LightRig withCone(float nextAngle, float nextSoftness) {
        float safeAngle = Float.isFinite(nextAngle) ? Math.max(1f, Math.min(175f, nextAngle)) : this.angle;
        float safeSoftness = Float.isFinite(nextSoftness) ? Math.max(0f, Math.min(1f, nextSoftness)) : this.softness;
        if (Float.compare(safeAngle, this.angle) == 0 && Float.compare(safeSoftness, this.softness) == 0) {
            return this;
        }
        return new LightRig(spotlight, safeAngle, safeSoftness, emitterSize, actorId);
    }
}
