package com.director.lighting;

/** Group-level playback multiplier/effect plus editor lock flag (lock never affects playback/export). */
public record LightGroup(boolean enabled, float gain, LightEffect effect, boolean locked) {
    public static final LightGroup DEFAULT = new LightGroup(true, 1, LightEffect.NONE, false);

    public LightGroup(boolean enabled, float gain, LightEffect effect) {
        this(enabled, gain, effect, false);
    }

    public LightGroup {
        effect = effect == null ? LightEffect.NONE : effect;
        if (!Float.isFinite(gain) || gain < 0 || gain > 2) throw new IllegalArgumentException("Invalid light group gain");
    }

    public LightGroup withLocked(boolean locked) {
        return new LightGroup(enabled, gain, effect, locked);
    }
}
