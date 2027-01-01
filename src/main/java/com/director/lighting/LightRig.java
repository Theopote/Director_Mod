package com.director.lighting;

import java.util.UUID;

/** Scene-owned appearance and attachment, independent of animated parameter snapshots. */
public record LightRig(
        boolean spotlight,
        float angle,
        float softness,
        float emitterSize,
        UUID actorId,
        boolean beamEnabled,
        float beamIntensity,
        int beamColorRgb,
        float beamLength
) {
    public static final float DEFAULT_BEAM_INTENSITY = 0.35f;
    public static final int DEFAULT_BEAM_COLOR_RGB = 0xFFF4D6;
    public static final float MAX_BEAM_INTENSITY = 2.0f;
    public static final float MAX_BEAM_LENGTH = 64.0f;

    public static final LightRig DEFAULT = new LightRig(false, 45, .3f, 0, null);

    /** Backward-compatible 5-arg constructor (volumetric beam disabled by default). */
    public LightRig(boolean spotlight, float angle, float softness, float emitterSize, UUID actorId) {
        this(spotlight, angle, softness, emitterSize, actorId,
                false, DEFAULT_BEAM_INTENSITY, DEFAULT_BEAM_COLOR_RGB, 0.0f);
    }

    public LightRig {
        if (!Float.isFinite(angle) || angle < 1 || angle > 175
                || !Float.isFinite(softness) || softness < 0 || softness > 1
                || !Float.isFinite(emitterSize) || emitterSize < 0 || emitterSize > 8) {
            throw new IllegalArgumentException("Invalid light rig");
        }
        beamIntensity = Float.isFinite(beamIntensity)
                ? Math.max(0.0f, Math.min(MAX_BEAM_INTENSITY, beamIntensity))
                : DEFAULT_BEAM_INTENSITY;
        beamColorRgb = beamColorRgb & 0xFFFFFF;
        beamLength = Float.isFinite(beamLength)
                ? Math.max(0.0f, Math.min(MAX_BEAM_LENGTH, beamLength))
                : 0.0f;
    }

    /** Effective beam color RGB (falls back to warm sunlight white when deserialized from legacy JSON as 0). */
    public int resolvedBeamColorRgb() {
        return beamColorRgb == 0 ? DEFAULT_BEAM_COLOR_RGB : beamColorRgb;
    }

    /** Effective beam length in blocks (0 = auto-follow light radius). */
    public float resolvedBeamLength(float lightRadius) {
        float fallback = Float.isFinite(lightRadius) && lightRadius > 0.25f ? lightRadius : 8.0f;
        return beamLength > 0.01f ? beamLength : Math.min(MAX_BEAM_LENGTH, fallback);
    }

    /** Returns a copy keeping object-level fields (spotlight, emitterSize, actorId, beam) with animated cone angle/softness. */
    public LightRig withCone(float nextAngle, float nextSoftness) {
        float safeAngle = Float.isFinite(nextAngle) ? Math.max(1f, Math.min(175f, nextAngle)) : this.angle;
        float safeSoftness = Float.isFinite(nextSoftness) ? Math.max(0f, Math.min(1f, nextSoftness)) : this.softness;
        if (Float.compare(safeAngle, this.angle) == 0 && Float.compare(safeSoftness, this.softness) == 0) {
            return this;
        }
        return new LightRig(spotlight, safeAngle, safeSoftness, emitterSize, actorId,
                beamEnabled, beamIntensity, beamColorRgb, beamLength);
    }

    /** Returns a copy with updated actor/camera attachment while preserving all rig & beam fields. */
    public LightRig withActorId(UUID nextActorId) {
        return new LightRig(spotlight, angle, softness, emitterSize, nextActorId,
                beamEnabled, beamIntensity, beamColorRgb, beamLength);
    }

    /** Returns a copy with updated volumetric beam appearance settings. */
    public LightRig withBeam(boolean nextEnabled, float nextIntensity, int nextColorRgb, float nextLength) {
        return new LightRig(spotlight, angle, softness, emitterSize, actorId,
                nextEnabled, nextIntensity, nextColorRgb, nextLength);
    }
}
