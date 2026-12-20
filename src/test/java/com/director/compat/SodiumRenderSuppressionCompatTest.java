package com.director.compat;

import com.director.core.animation.WholeContainerRenderSections;
import com.director.core.container.visibility.BlockVisualStateManager;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.5.3-B.3 unit tests for Sodium rendering suppression (COMPAT-01 / COMPAT-03):
 * <ul>
 *   <li>Lock-free suppression index consistency across writes, COW rollback, dimension switches, and concurrent worker reads.</li>
 *   <li>Optional Mixin plugin gating so Vanilla/CI builds never require Sodium classes.</li>
 *   <li>Sodium dirty-section coalescing and 1-block boundary neighbor invalidation.</li>
 * </ul>
 */
class SodiumRenderSuppressionCompatTest {

    private static final RegistryKey<World> OVERWORLD =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "overworld"));
    private static final RegistryKey<World> NETHER =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "the_nether"));

    @AfterEach
    void tearDown() {
        BlockVisualStateManager.getInstance().clearAll();
        WholeContainerRenderSections.getInstance().setSodiumModeOverrideForTest(null);
        WholeContainerRenderSections.getInstance().reset(null);
        SodiumRenderCompatState.resetForTest();
    }

    @Test
    void threadSafeSuppressionIndexTracksWritesMutationsRollbackAndDimensionIsolation() {
        var mgr = BlockVisualStateManager.getInstance();
        mgr.clearAll();
        mgr.onClientWorldChanged(OVERWORLD);

        BlockPos pos = new BlockPos(12, 64, -8);
        UUID ownerA = UUID.randomUUID();
        UUID ownerB = UUID.randomUUID();

        assertFalse(BlockVisualStateManager.hasAnyWorldSuppressedFast());
        assertFalse(BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(OVERWORLD, pos));

        // 1. Suppress in Overworld -> visible in Overworld, NOT in Nether
        var hiddenSuppressed = BlockVisualStateManager.BlockVisualState.hidden().withSuppressWorldRendering(true);
        mgr.setBlockState(new BlockVisualStateManager.PositionKey(OVERWORLD, pos), hiddenSuppressed, ownerA);

        assertTrue(BlockVisualStateManager.hasAnyWorldSuppressedFast());
        assertTrue(BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(OVERWORLD, 12, 64, -8));
        assertFalse(BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(NETHER, 12, 64, -8));

        // 2. Direct in-place mutation of installed state keeps thread-safe index synchronized
        hiddenSuppressed.setSuppressWorldRendering(false);
        assertFalse(BlockVisualStateManager.hasAnyWorldSuppressedFast());
        assertFalse(BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(OVERWORLD, pos));

        hiddenSuppressed.setSuppressWorldRendering(true);
        assertTrue(BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(OVERWORLD, pos));

        // 3. COW transaction rollback restores previous suppression state
        BlockPos pos2 = new BlockPos(13, 64, -8);
        mgr.beginContainerUpdate(ownerB);
        mgr.setBlockState(new BlockVisualStateManager.PositionKey(OVERWORLD, pos2),
                BlockVisualStateManager.BlockVisualState.hidden().withSuppressWorldRendering(true), ownerB);
        assertTrue(BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(OVERWORLD, pos2));

        mgr.rollbackContainerUpdate(ownerB);
        assertFalse(BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(OVERWORLD, pos2));
        assertTrue(BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(OVERWORLD, pos));

        // 4. Clearing ownerA removes last suppressed block and resets fast-path flag
        mgr.clearOverridesFor(ownerA);
        assertFalse(BlockVisualStateManager.hasAnyWorldSuppressedFast());
        assertFalse(BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(OVERWORLD, pos));
    }

    @Test
    void concurrentWorkerReadsDuringMutationsNeverThrow() throws Exception {
        var mgr = BlockVisualStateManager.getInstance();
        mgr.clearAll();
        mgr.onClientWorldChanged(OVERWORLD);

        UUID owner = UUID.randomUUID();
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(2);
        ExecutorService workers = Executors.newFixedThreadPool(2);

        try {
            for (int t = 0; t < 2; t++) {
                workers.submit(() -> {
                    started.countDown();
                    try {
                        int i = 0;
                        while (running.get()) {
                            BlockVisualStateManager.hasAnyWorldSuppressedFast();
                            BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(OVERWORLD, i & 63, 64, 0);
                            i++;
                        }
                    } catch (Throwable ex) {
                        failure.compareAndSet(null, ex);
                    }
                });
            }
            assertTrue(started.await(5, TimeUnit.SECONDS));

            var hidden = BlockVisualStateManager.BlockVisualState.hidden().withSuppressWorldRendering(true);
            var normal = BlockVisualStateManager.BlockVisualState.normal();
            for (int round = 0; round < 40; round++) {
                for (int x = 0; x < 64; x++) {
                    mgr.setBlockState(new BlockVisualStateManager.PositionKey(OVERWORLD, new BlockPos(x, 64, 0)),
                            (round & 1) == 0 ? hidden : normal, owner);
                }
            }
            mgr.clearAll();
        } finally {
            running.set(false);
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
        }

        assertNull(failure.get(), () -> "Worker thread threw during concurrent suppression reads: " + failure.get());
    }

    @Test
    void mixinPluginGatesSodiumMixinsOnlyWhenSodiumLoaded() throws Exception {
        Class<?> pluginClass = Class.forName("com.director.mixin.DirectorMixinPlugin");
        Method shouldApply = pluginClass.getDeclaredMethod("shouldApplyMixin", String.class, boolean.class);
        shouldApply.setAccessible(true);

        assertFalse((Boolean) shouldApply.invoke(null, "com.director.mixin.sodium.SodiumBlockRendererMixin", false));
        assertTrue((Boolean) shouldApply.invoke(null, "com.director.mixin.sodium.SodiumBlockRendererMixin", true));
        assertFalse((Boolean) shouldApply.invoke(null, "com.director.mixin.sodium.SodiumDefaultFluidRendererMixin", false));
        assertTrue((Boolean) shouldApply.invoke(null, "com.director.mixin.sodium.SodiumDefaultFluidRendererMixin", true));
        assertFalse((Boolean) shouldApply.invoke(null, "com.director.mixin.sodium.SodiumLightDataAccessMixin", false));
        assertTrue((Boolean) shouldApply.invoke(null, "com.director.mixin.sodium.SodiumLightDataAccessMixin", true));
        assertTrue((Boolean) shouldApply.invoke(null, "com.director.mixin.BlockRenderManagerMixin", false));
        assertTrue((Boolean) shouldApply.invoke(null, "com.director.mixin.WorldRendererMixin", false));

        SodiumRenderCompatState.resetForTest();
        assertEquals("none", SodiumRenderCompatState.adapterSummary());
        SodiumRenderCompatState.markBlockRendererApplied();
        SodiumRenderCompatState.markOcclusionCacheApplied();
        SodiumRenderCompatState.markFluidRendererApplied();
        SodiumRenderCompatState.markLightDataAccessApplied();
        assertEquals("block+occlusion+fluid+light", SodiumRenderCompatState.adapterSummary());
    }

    @Test
    void sodiumDirtySectionSchedulingCoalescesAndIncludesBoundaryNeighbors() {
        var sections = WholeContainerRenderSections.getInstance();
        Object fakeWorld = new Object();
        sections.reset(fakeWorld);
        sections.setSodiumModeOverrideForTest(true);

        // 1. 30 interior blocks inside section (1, 4, 2) -> coalesced into 1 section rebuild
        for (int dx = 1; dx <= 6; dx++) {
            for (int dz = 1; dz <= 5; dz++) {
                sections.request(fakeWorld, new BlockPos(16 + dx, 64 + 5, 32 + dz));
            }
        }
        assertTrue(sections.pendingCount(fakeWorld) >= 1);

        List<String> scheduled = new ArrayList<>();
        int count = sections.drainSodiumDirtySections(fakeWorld,
                (sx, sy, sz) -> scheduled.add(sx + "," + sy + "," + sz));
        assertEquals(1, count);
        assertEquals(List.of("1,4,2"), scheduled);

        // Draining again with no new requests schedules nothing
        assertEquals(0, sections.drainSodiumDirtySections(fakeWorld,
                (sx, sy, sz) -> fail("Unexpected duplicate rebuild")));

        // 2. Boundary block at x=16 (x&15==0), interior y=65, interior z=35 -> dirties (1,4,2) AND (0,4,2)
        sections.request(fakeWorld, new BlockPos(16, 65, 35));
        scheduled.clear();
        int boundaryCount = sections.drainSodiumDirtySections(fakeWorld,
                (sx, sy, sz) -> scheduled.add(sx + "," + sy + "," + sz));
        assertEquals(2, boundaryCount);
        assertTrue(scheduled.contains("1,4,2"));
        assertTrue(scheduled.contains("0,4,2"));
    }
}
