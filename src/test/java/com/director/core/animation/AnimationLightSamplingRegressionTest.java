package com.director.core.animation;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.5.3-B.3-A (DIR-061-05): Regression tests for {@link AnimationLightSampler} covering
 * daytime/night open air, enclosed dark rooms, underground tunnels, torches, emissive blocks,
 * glass roofs, Nether/End, LevelSlice bounds, large suppressed containers, and non-destructive export.
 */
class AnimationLightSamplingRegressionTest {

    private static final class MockLightGrid implements AnimationLightSampler.LightGrid {
        final int minX, minY, minZ, maxX, maxY, maxZ;
        final Set<Long> suppressed = new HashSet<>();
        final Set<Long> opaque = new HashSet<>();
        final Map<Long, Integer> blockLights = new HashMap<>();
        final Map<Long, Integer> skyLights = new HashMap<>();
        int defaultSkyLight;
        int defaultBlockLight;

        MockLightGrid(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            this.minX = minX; this.minY = minY; this.minZ = minZ;
            this.maxX = maxX; this.maxY = maxY; this.maxZ = maxZ;
        }

        static long pack(int x, int y, int z) {
            return (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
        }

        void suppress(int x, int y, int z) {
            suppressed.add(pack(x, y, z));
            opaque.add(pack(x, y, z));
            blockLights.put(pack(x, y, z), 0);
            skyLights.put(pack(x, y, z), 0);
        }

        void setOpaqueCeiling(int x, int y, int z) {
            opaque.add(pack(x, y, z));
            blockLights.put(pack(x, y, z), 0);
            skyLights.put(pack(x, y, z), 0);
        }

        void setAirLight(int x, int y, int z, int bl, int sl) {
            blockLights.put(pack(x, y, z), bl);
            skyLights.put(pack(x, y, z), sl);
        }

        @Override public boolean inBounds(int x, int y, int z) {
            return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
        }
        @Override public boolean isSuppressed(int x, int y, int z) { return suppressed.contains(pack(x, y, z)); }
        @Override public boolean isOpaqueOccluder(int x, int y, int z) { return opaque.contains(pack(x, y, z)); }
        @Override public int getBlockLight(int x, int y, int z) { return blockLights.getOrDefault(pack(x, y, z), defaultBlockLight); }
        @Override public int getSkyLight(int x, int y, int z) { return skyLights.getOrDefault(pack(x, y, z), defaultSkyLight); }
    }

    @Test
    void openAirSuppressedContainerBorrowsRealSkyLight() {
        MockLightGrid grid = new MockLightGrid(-16, 0, -16, 16, 128, 16);
        grid.defaultSkyLight = 15;
        // 5-block tall suppressed column (simulating large container interior during non-destructive EXPORT)
        for (int y = 64; y <= 68; y++) {
            grid.suppress(0, y, 0);
            grid.suppress(1, y, 0);
            grid.suppress(-1, y, 0);
            grid.suppress(0, y, 1);
            grid.suppress(0, y, -1);
        }
        grid.setOpaqueCeiling(0, 63, 0); // ground below

        var sample = AnimationLightSampler.sampleCompensatedLight(grid, 0, 64, 0, 0, 16);
        assertEquals(0, sample.blockLight());
        assertEquals(15, sample.skyLight(), "open air above suppressed stack should supply real skyLight=15");
    }

    @Test
    void enclosedDarkRoomAndUndergroundTunnelNeverInjectFakeSkyLight() {
        MockLightGrid grid = new MockLightGrid(-16, 0, -16, 16, 128, 16);
        grid.defaultSkyLight = 0;
        grid.defaultBlockLight = 0;
        // Real sky exists at y=80 above earth, and outside x=10, but opaque ceiling & walls enclose (0,64,0)
        grid.setAirLight(0, 80, 0, 0, 15);
        grid.setAirLight(10, 64, 0, 0, 15);
        grid.setOpaqueCeiling(0, 67, 0);
        for (int y = 64; y <= 66; y++) {
            grid.setOpaqueCeiling(3, y, 0);
            grid.setOpaqueCeiling(-3, y, 0);
            grid.setOpaqueCeiling(0, y, 3);
            grid.setOpaqueCeiling(0, y, -3);
        }
        grid.suppress(0, 64, 0);

        var sample = AnimationLightSampler.sampleCompensatedLight(grid, 0, 64, 0, 0, 16, true);
        assertEquals(0, sample.blockLight());
        assertEquals(0, sample.skyLight(), "enclosed room with opaque walls & ceiling must remain dark (never sky=15)");
    }

    @Test
    void suppressedCavityClippedByLevelSliceBoundaryBridgesSkyLightAcrossSectionSeam() {
        // Section sy=4 (volume y=62..81, z=14..33): back wall at z=16, suppressed cavity continues
        // into z=15,14 and clips at volume minZ=14 (real roof at y=81 blocks +Y).
        MockLightGrid slice = new MockLightGrid(0, 62, 14, 15, 81, 33);
        slice.setOpaqueCeiling(5, 81, 15);
        slice.setOpaqueCeiling(5, 79, 16);
        slice.suppress(5, 79, 15);
        slice.suppress(5, 79, 14);

        var horizSeam = AnimationLightSampler.sampleCompensatedLight(slice, 5, 79, 15, 0, 16, true);
        assertEquals(10, horizSeam.skyLight(),
                "suppressed cavity clipped horizontally by LevelSlice 2-block border must bridge ambient light");

        // Nether (dimensionHasSkyLight=false) never bridges sky light across seam
        var netherSeam = AnimationLightSampler.sampleCompensatedLight(slice, 5, 79, 15, 0, 16, false);
        assertEquals(0, netherSeam.skyLight());
    }

    @Test
    void carvedHillsideOverhangBorrowsAttenuatedHorizontalSkyLightDuringExport() {
        MockLightGrid grid = new MockLightGrid(-16, 0, -16, 16, 128, 16);
        grid.defaultSkyLight = 0;
        grid.defaultBlockLight = 0;
        // Hillside overhang: real stone roof at y=66, real back wall at z=-1, suppressed cavity z=0..5, open sky at z=6
        grid.setOpaqueCeiling(0, 66, 0);
        grid.setOpaqueCeiling(0, 64, -1);
        for (int z = 0; z <= 5; z++) {
            grid.suppress(0, 64, z);
        }
        grid.setAirLight(0, 64, 6, 0, 15);

        // At back of alcove (z=0), cave mouth is 6 blocks away -> physically attenuated skyLight = 15 - (6 - 1) = 10
        var backSample = AnimationLightSampler.sampleCompensatedLight(grid, 0, 64, 0, 0, 16);
        assertEquals(10, backSample.skyLight(),
                "carved hillside alcove under overhang must borrow attenuated horizontal skyLight from cave mouth");
        assertEquals(0, backSample.blockLight());
    }

    @Test
    void torchLitRoomAndEmissiveBlockUseRealBlockLight() {
        MockLightGrid grid = new MockLightGrid(-16, 0, -16, 16, 128, 16);
        grid.setOpaqueCeiling(0, 68, 0);
        grid.suppress(0, 64, 0);
        grid.setAirLight(1, 64, 0, 12, 0);

        var torchRoom = AnimationLightSampler.sampleCompensatedLight(grid, 0, 64, 0, 0, 16);
        assertEquals(12, torchRoom.blockLight());
        assertEquals(0, torchRoom.skyLight());

        var emissive = AnimationLightSampler.sampleCompensatedLight(grid, 0, 64, 0, 15, 16);
        assertEquals(15, emissive.blockLight());
        assertEquals(0, emissive.skyLight());
    }

    @Test
    void glassRoofAllowsRealSkyLightThrough() {
        MockLightGrid grid = new MockLightGrid(-16, 0, -16, 16, 128, 16);
        grid.defaultSkyLight = 0;
        grid.suppress(0, 64, 0);
        // y=65 is non-opaque glass (0 local light), y=66 is open sky
        grid.setAirLight(0, 65, 0, 0, 0);
        grid.setAirLight(0, 66, 0, 0, 15);

        var sample = AnimationLightSampler.sampleCompensatedLight(grid, 0, 64, 0, 0, 16);
        assertEquals(15, sample.skyLight(), "non-opaque glass roof should allow real skyLight above");
    }

    @Test
    void netherEndAndLevelSliceBoundsStaySafeAndDark() {
        // Bounded LevelSlice ending at y=66 (no exception, never invents sky=15)
        MockLightGrid slice = new MockLightGrid(0, 60, 0, 15, 66, 15);
        slice.suppress(0, 64, 0);
        slice.suppress(0, 65, 0);
        slice.suppress(0, 66, 0);

        var edge = AnimationLightSampler.sampleCompensatedLight(slice, 0, 64, 0, 0, 16);
        assertEquals(0, edge.blockLight());
        assertEquals(0, edge.skyLight(), "out-of-bounds slice edge must stop cleanly without inventing sky=15");

        // Nether with nearby glowstone
        slice.setAirLight(1, 64, 0, 14, 0);
        var nether = AnimationLightSampler.sampleCompensatedLight(slice, 0, 64, 0, 0, 16);
        assertEquals(14, nether.blockLight());
        assertEquals(0, nether.skyLight());
    }

    @Test
    void suppressedAirCellsWithValidRealSkyLightAreNeverZeroedOut() {
        MockLightGrid grid = new MockLightGrid(0, 60, 0, 15, 70, 15);
        // Simulate preview after ContainerVisibilityService removed blocks to AIR while visual state
        // still marks all cells in the cavity as suppressed: real skyLight=15 is already present!
        for (int y = 64; y <= 70; y++) {
            grid.suppress(5, y, 5);
            grid.setAirLight(5, y, 5, 0, 15);
        }
        grid.setAirLight(5, 64, 5, 0, 0); // current cell reads 0, suppressed neighbor above has real skyLight=15
        var sample = AnimationLightSampler.sampleCompensatedLight(grid, 5, 64, 5, 0, 16);
        assertEquals(15, sample.skyLight(),
                "suppressed neighbor cell that is already AIR with skyLight=15 must supply its real light");
    }
}
