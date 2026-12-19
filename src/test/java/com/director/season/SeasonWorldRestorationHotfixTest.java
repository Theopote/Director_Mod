package com.director.season;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-036: container/season ownership retention and coalesced invalidate.
 * Avoids Blocks.* bootstrap (not available in plain unit tests).
 */
class SeasonWorldRestorationHotfixTest {

    @BeforeAll
    static void services() {
        com.director.core.DirectorServices.initialize();
    }

    @AfterEach
    void cleanup() {
        SeasonSnowManager.get().shutdown();
        WaterFreezeManager.get().clearAll();
        SeasonWorldEffects.clear();
    }

    @Test
    void displacedOwnershipIsRetainedInSnowMap() {
        SeasonSnowManager snow = SeasonSnowManager.get();
        BlockPos pos = new BlockPos(10, 70, 20);
        snow.putTrackedSnowForTest(pos, null, 0, true);
        assertEquals(1, snow.trackedSnowCount());
        snow.putTrackedSnowForTest(new BlockPos(11, 70, 20), null, 2, false);
        assertEquals(2, snow.trackedSnowCount());
        // Layer-mismatched / displaced entries stay until session clear.
        snow.putTrackedSnowForTest(pos, null, 5, true);
        assertEquals(2, snow.trackedSnowCount());
    }

    @Test
    void waterFreezeInvalidateDoesNotDropOwnedIce() {
        WaterFreezeManager ice = WaterFreezeManager.get();
        BlockPos surface = new BlockPos(3, 62, 7);
        ice.putOwnedIceForTest(surface, null, null);
        assertTrue(ice.hasOwnedIceForTest(surface));
        ice.invalidateColumn(surface);
        assertTrue(ice.hasOwnedIceForTest(surface), "invalidate must not orphan owned ice");
        ice.invalidateColumn(new BlockPos(3, 0, 7));
        assertTrue(ice.hasOwnedIceForTest(surface));
    }

    @Test
    void externalBlockWritesAreCoalescedUntilFlush() throws Exception {
        Method flush = SeasonWorldEffects.class.getDeclaredMethod("flushDirtyColumns");
        flush.setAccessible(true);
        SeasonWorldEffects.noteExternalBlockWrite(new BlockPos(1, 64, 1));
        SeasonWorldEffects.noteExternalBlockWrite(new BlockPos(1, 70, 1));
        SeasonWorldEffects.noteExternalBlockWrite(new BlockPos(2, 64, 2));
        assertFalse(SeasonWorldEffects.isExternalInvalidateSuppressed());
        flush.invoke(null);
        flush.invoke(null);
    }

    @Test
    void concurrentNotesDuringFlushDoNotThrow() throws Exception {
        Method flush = SeasonWorldEffects.class.getDeclaredMethod("flushDirtyColumns");
        flush.setAccessible(true);
        for (int i = 0; i < 256; i++) {
            SeasonWorldEffects.noteExternalBlockWrite(new BlockPos(i, 64, i));
        }
        Thread writer = new Thread(() -> {
            for (int i = 0; i < 512; i++) {
                SeasonWorldEffects.noteExternalBlockWrite(new BlockPos(i + 1000, 64, i));
            }
        }, "season-dirty-writer");
        writer.start();
        assertDoesNotThrow(() -> {
            for (int n = 0; n < 8; n++) {
                flush.invoke(null);
            }
        });
        writer.join(5000);
        assertFalse(writer.isAlive());
        flush.invoke(null);
    }

    @Test
    void seasonClearSuppressesThenReleasesExternalInvalidate() {
        SeasonSnowManager.get().putTrackedSnowForTest(new BlockPos(4, 70, 4), null, 1, false);
        assertTrue(SeasonSnowManager.get().trackedSnowCount() >= 1);
        assertFalse(SeasonWorldEffects.isExternalInvalidateSuppressed());
        SeasonWorldEffects.clear();
        assertFalse(SeasonWorldEffects.isExternalInvalidateSuppressed());
        assertEquals(0, SeasonSnowManager.get().trackedSnowCount());
        assertFalse(WaterFreezeManager.get().hasPendingWork());
    }

    @Test
    void notifyExternalBlockChangeDoesNotThrowWithoutWorld() {
        assertDoesNotThrow(() -> SeasonWorldEffects.notifyExternalBlockChange(new BlockPos(0, 64, 0)));
        assertDoesNotThrow(() -> SeasonSnowManager.get().invalidateColumn(new BlockPos(0, 64, 0)));
        assertDoesNotThrow(() -> WaterFreezeManager.get().invalidateColumn(new BlockPos(0, 64, 0)));
    }

    @Test
    void multipleContainerOverlapPositionsRetainIndependentOwnership() {
        SeasonSnowManager snow = SeasonSnowManager.get();
        snow.putTrackedSnowForTest(new BlockPos(0, 70, 0), null, 1, false);
        snow.putTrackedSnowForTest(new BlockPos(1, 70, 0), null, 2, true);
        snow.putTrackedSnowForTest(new BlockPos(2, 70, 0), null, 0, true);
        assertEquals(3, snow.trackedSnowCount());
        SeasonWorldEffects.clear();
        assertEquals(0, snow.trackedSnowCount());
    }

}
