package com.director.lighting;

/** Timeline times in seconds. Equal times switch the light on immediately. */
public record LightTurnOn(float start, float end) {
    public LightTurnOn {
        if (!Float.isFinite(start) || !Float.isFinite(end) || start > end) {
            throw new IllegalArgumentException("Invalid light turn-on interval");
        }
    }

    public float multiplierAt(float time) {
        if (time >= end) return 1;
        if (time <= start) return 0;
        float progress = (time - start) / (end - start);
        return progress * progress * (3 - 2 * progress);
    }

    LightTurnOn offset(float delta) {
        return new LightTurnOn(start + delta, end + delta);
    }
}
