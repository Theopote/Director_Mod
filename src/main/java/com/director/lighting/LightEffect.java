package com.director.lighting;

/** A deterministic brightness envelope evaluated from timeline time, without adding keys. */
public record LightEffect(Mode mode, float depth, float frequency, int seed) {
    public enum Mode { NONE, FLICKER, BREATH, PULSE }
    public static final LightEffect NONE = new LightEffect(Mode.NONE, 0, 1, 0);

    public LightEffect {
        mode = mode == null ? Mode.NONE : mode;
        if (!Float.isFinite(depth) || depth < 0 || depth > 1
                || !Float.isFinite(frequency) || frequency < .05f || frequency > 10) {
            throw new IllegalArgumentException("Invalid light effect");
        }
    }

    public float multiplier(double seconds, java.util.UUID lightId) {
        if (mode == Mode.NONE || depth == 0) return 1;
        double phase = (mix(lightId.getLeastSignificantBits() ^ seed) >>> 11) * 0x1.0p-53;
        double cycle = seconds * frequency + phase;
        double value = switch (mode) {
            case NONE -> 1;
            case BREATH -> .5 - .5 * Math.cos(cycle * Math.PI * 2);
            case PULSE -> cycle - Math.floor(cycle) < .5 ? 1 : 0;
            case FLICKER -> {
                // Stable 10 Hz samples limit terrain rebuild requests during playback and export.
                long bucket = (long) Math.floor(seconds * 10);
                long cell = (long) Math.floor(bucket * .1 * frequency + phase);
                yield (mix(cell ^ lightId.getLeastSignificantBits() ^ seed) >>> 11) * 0x1.0p-53;
            }
        };
        return (float) (1 - depth + depth * value);
    }

    private static long mix(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }
}
