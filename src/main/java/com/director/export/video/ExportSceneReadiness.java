package com.director.export.video;

import java.util.function.BiPredicate;

/** Per-capture barrier: require two consecutive completed world passes at the same time. */
final class ExportSceneReadiness {
    private int stablePasses;

    boolean ready(int missingChunks, boolean pendingTerrain) {
        stablePasses = missingChunks == 0 && !pendingTerrain ? stablePasses + 1 : 0;
        return stablePasses >= 2;
    }

    void reset() {
        stablePasses = 0;
    }

    static int missingChunks(double x, double z, int radius, BiPredicate<Integer, Integer> loaded) {
        int cx = (int) Math.floor(x / 16), cz = (int) Math.floor(z / 16), missing = 0;
        for (int dx = -radius; dx <= radius; dx++)
            for (int dz = -radius; dz <= radius; dz++)
                // Server chunk delivery is circular; square corners may never be sent.
                if (dx * dx + dz * dz <= radius * radius && !loaded.test(cx + dx, cz + dz)) missing++;
        return missing;
    }

    static int radius(int effectiveViewDistance) { return Math.max(0, effectiveViewDistance - 2); }
}
