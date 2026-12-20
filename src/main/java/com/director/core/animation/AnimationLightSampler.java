package com.director.core.animation;

/**
 * Unified bounded light compensation strategy shared by Vanilla/overlay rendering
 * ({@link BlockAnimationRenderer}, {@link WholeContainerRenderView}) and Sodium worker-thread
 * lighting ({@code SodiumLightDataAccessMixin}) (DIR-061-05).
 *
 * <p>Eliminates pitch-black cells caused by still-solid suppressed blocks WITHOUT ever forcing
 * {@code skyLight = 15} based on {@code hasSkyLight()}. Enclosed underground rooms, caves,
 * tunnels, and opaque roofs preserve their true darkness because upward probing stops immediately
 * upon hitting any real unsuppressed opaque occluder.</p>
 */
public final class AnimationLightSampler {
    public static final int DEFAULT_MAX_UP_SCAN = 16;

    private static final int[] DX = {0, 1, -1, 0, 0, 0};
    private static final int[] DY = {1, 0, 0, 0, 0, -1};
    private static final int[] DZ = {0, 0, 0, 1, -1, 0};

    public record LightSample(int blockLight, int skyLight) {}

    /**
     * Backend-agnostic light and occlusion probe interface (implemented over {@code ClientWorld},
     * {@code BlockRenderView}, or Sodium {@code LevelSlice} with explicit {@code BlockBox} bounds).
     */
    public interface LightGrid {
        boolean inBounds(int x, int y, int z);

        boolean isSuppressed(int x, int y, int z);

        /** True when (x, y, z) holds a real unsuppressed opaque block (ceiling/wall). */
        boolean isOpaqueOccluder(int x, int y, int z);

        int getBlockLight(int x, int y, int z);

        int getSkyLight(int x, int y, int z);
    }

    private AnimationLightSampler() {}

    /**
     * Samples ambient light for a suppressed or solid-occluded cell without inventing fake sky light
     * in enclosed dark spaces.
     */
    public static LightSample sampleCompensatedLight(
            LightGrid grid, int x, int y, int z, int selfLuminance, int maxUpScan) {
        return sampleCompensatedLight(grid, x, y, z, selfLuminance, maxUpScan, false);
    }

    /**
     * Samples ambient light for a suppressed or solid-occluded cell.
     *
     * @param dimensionHasSkyLight when {@code true}, if a ray traverses suppressed blocks all the
     *                             way to a truncated {@code LevelSlice} boundary ({@code !inBounds})
     *                             without hitting any real opaque ceiling/wall, preserves ambient
     *                             sky light across the 16-block section seam instead of snapping to 0.
     *                             Sealed rooms/tunnels hit real opaque walls/ceilings first and stay dark.
     */
    public static LightSample sampleCompensatedLight(
            LightGrid grid, int x, int y, int z, int selfLuminance, int maxUpScan, boolean dimensionHasSkyLight) {
        int bestBlock = clampLight(selfLuminance);
        int bestSky = 0;

        // 1. Check 6 cardinal neighbors within bounds. Even if a neighbor is suppressed, its real
        //    world cell may already be AIR with valid light (e.g. preview after block removal).
        for (int i = 0; i < 6; i++) {
            int nx = x + DX[i];
            int ny = y + DY[i];
            int nz = z + DZ[i];
            if (!grid.inBounds(nx, ny, nz)) {
                continue;
            }
            int bl = clampLight(grid.getBlockLight(nx, ny, nz));
            int sl = clampLight(grid.getSkyLight(nx, ny, nz));
            if (bl > bestBlock) bestBlock = bl;
            if (sl > bestSky) bestSky = sl;
        }

        // 2. If still dark (e.g. interior of a large suppressed container or carved hillside overhang
        //    during non-destructive EXPORT), probe upward (+Y, unattenuated sky light) and along the
        //    4 horizontal axes (+X/-X/+Z/-Z, physically attenuated by -1/block) through suppressed
        //    or non-opaque cells. Each ray stops immediately upon hitting a real unsuppressed opaque
        //    wall/ceiling so sealed underground rooms/tunnels remain authentically dark.
        boolean hitUpBoundsWhileSuppressed = false;
        boolean hitHorizBoundsWhileSuppressed = false;
        if (bestSky < 14 && maxUpScan > 0) {
            // 2a. Upward ray (+Y): skyLight does not attenuate vertically downward in Minecraft.
            boolean prevSuppressed = grid.isSuppressed(x, y, z);
            for (int up = 1; up <= maxUpScan; up++) {
                int ny = y + up;
                if (!grid.inBounds(x, ny, z)) {
                    if (prevSuppressed) hitUpBoundsWhileSuppressed = true;
                    break;
                }
                int bl = clampLight(grid.getBlockLight(x, ny, z));
                int sl = clampLight(grid.getSkyLight(x, ny, z));
                int attenBl = Math.max(0, bl - (up - 1));
                if (attenBl > bestBlock) bestBlock = attenBl;
                if (sl > bestSky) bestSky = sl;
                if (bestSky >= 15) {
                    break;
                }
                boolean cellSuppressed = grid.isSuppressed(x, ny, z);
                if (!cellSuppressed && grid.isOpaqueOccluder(x, ny, z)) {
                    prevSuppressed = false;
                    break;
                }
                prevSuppressed = cellSuppressed;
                if (up == maxUpScan && prevSuppressed) {
                    hitUpBoundsWhileSuppressed = true;
                }
            }

            // 2b. Horizontal rays (+X, -X, +Z, -Z): handles hillside alcoves / overhangs whose +Y
            //     hits a real roof while real sunlight/torchlight enters horizontally from the mouth.
            if (bestSky < 14) {
                int maxHoriz = Math.min(maxUpScan, 14);
                int maxYStep = (grid.inBounds(x, y + 1, z)
                        && (grid.isSuppressed(x, y + 1, z) || !grid.isOpaqueOccluder(x, y + 1, z))) ? 1 : 0;
                for (int yOff = 0; yOff <= maxYStep; yOff++) {
                    if (yOff == 1 && bestSky >= 10) {
                        break;
                    }
                    int py = y + yOff;
                    for (int dir = 1; dir <= 4; dir++) {
                        int stepX = DX[dir];
                        int stepZ = DZ[dir];
                        boolean prevHorizSuppressed = grid.isSuppressed(x, py, z);
                        for (int dist = 1; dist <= maxHoriz; dist++) {
                            int nx = x + stepX * dist;
                            int nz = z + stepZ * dist;
                            if (!grid.inBounds(nx, py, nz)) {
                                if (prevHorizSuppressed) hitHorizBoundsWhileSuppressed = true;
                                break;
                            }
                            if (dist >= 2 || yOff > 0) {
                                int bl = clampLight(grid.getBlockLight(nx, py, nz));
                                int sl = clampLight(grid.getSkyLight(nx, py, nz));
                                int penalty = (dist - 1) + yOff;
                                int attenBl = Math.max(0, bl - penalty);
                                int attenSl = Math.max(0, sl - penalty);
                                if (attenBl > bestBlock) bestBlock = attenBl;
                                if (attenSl > bestSky) bestSky = attenSl;
                                if (sl >= 15) {
                                    break;
                                }
                            }
                            boolean cellSuppressed = grid.isSuppressed(nx, py, nz);
                            if (!cellSuppressed && grid.isOpaqueOccluder(nx, py, nz)) {
                                break;
                            }
                            prevHorizSuppressed = cellSuppressed;
                        }
                    }
                }
            }

            // 2c. Section-seam continuation: if a suppressed cavity was clipped by LevelSlice's
            //     2-block neighbor border without hitting a real opaque ceiling/wall, bridge ambient
            //     sky light smoothly across the section seam.
            if (dimensionHasSkyLight) {
                if (hitUpBoundsWhileSuppressed && bestSky < 15) {
                    bestSky = 15;
                } else if (hitHorizBoundsWhileSuppressed && bestSky < 10) {
                    bestSky = 10;
                }
            }
        }

        return new LightSample(bestBlock, bestSky);
    }

    public static int clampLight(int level) {
        return level < 0 ? 0 : Math.min(level, 15);
    }
}
