package com.director.lighting;

public record LightGroup(boolean enabled, float gain, LightEffect effect) {
    public static final LightGroup DEFAULT = new LightGroup(true, 1, LightEffect.NONE);
    public LightGroup {
        effect = effect == null ? LightEffect.NONE : effect;
        if (!Float.isFinite(gain) || gain < 0 || gain > 2) throw new IllegalArgumentException("Invalid light group gain");
    }
}
