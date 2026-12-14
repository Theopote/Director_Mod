package com.director.core.container.visibility;

import com.director.core.container.BlockStore;
import com.director.core.container.Container;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkSectionPos;
import org.junit.jupiter.api.Test;
import java.util.HashMap;
import static org.junit.jupiter.api.Assertions.*;

class ClientSectionInvalidationTest {
    @Test void chunkLoadAndUnloadInvalidatesOnlyThatColumnIncludingNegativeSections() {
        var tracker = new ClientSectionInvalidation();
        var world = new Object();
        long a = ChunkSectionPos.asLong(-2, -4, 3), b = ChunkSectionPos.asLong(-2, 10, 3);
        long other = ChunkSectionPos.asLong(-1, 10, 3);
        var ta = tracker.token(world, a); var tb = tracker.token(world, b); var tc = tracker.token(world, other);
        long before = tracker.revision();
        tracker.invalidateChunk(world, -2, 3, -4, 20);
        assertTrue(tracker.revision() > before);
        assertFalse(tracker.unchanged(world, a, ta)); assertFalse(tracker.unchanged(world, b, tb));
        assertTrue(tracker.unchanged(world, other, tc));
        tracker.invalidateChunk(new Object(), -1, 3, -4, 20);
        assertTrue(tracker.unchanged(world, other, tc));
    }

    @Test void capacityEvictionIsConservativeAndWorldSwitchNeverReusesProofs() {
        var tracker = new ClientSectionInvalidation(); var world = new Object();
        Object first = tracker.token(world, 0);
        for (long i = 1; i <= 8192; i++) tracker.token(world, i);
        assertFalse(tracker.unchanged(world, 0, first));
        long before = tracker.revision();
        tracker.invalidateVisual(BlockPos.ORIGIN);
        assertTrue(tracker.revision() > before, "Evicted proofs must still wake on visual writes");
        Object last = tracker.token(world, 8192);
        tracker.reset(new Object());
        assertFalse(tracker.unchanged(world, 8192, last));
    }

    @Test void visualWritesTemporaryRestoreClearAndMutableStateEditsInvalidateProofs() {
        var tracker = ClientSectionInvalidation.getInstance();
        var manager = BlockVisualStateManager.getInstance();
        manager.clearAll(); var world = new Object(); tracker.reset(world);
        var pos = new BlockPos(1, 2, 3); long section = ClientSectionInvalidation.section(pos);
        var normal = tracker.token(world, section);
        manager.setBlockState(pos, BlockVisualStateManager.BlockVisualState.normal());
        assertTrue(tracker.unchanged(world, section, normal));
        manager.setAnimatedBlockState(pos, BlockVisualStateManager.BlockVisualState.normal().withSuppressWorldRendering(true));
        assertFalse(tracker.unchanged(world, section, normal));
        var suppressed = tracker.token(world, section);
        manager.beginTimelineFrame();
        assertFalse(tracker.unchanged(world, section, suppressed));
        var restored = tracker.token(world, section);
        manager.getBlockState(pos).setHidden(true);
        assertFalse(tracker.unchanged(world, section, restored));
        var hidden = tracker.token(world, section);
        manager.clearFrame();
        assertFalse(tracker.unchanged(world, section, hidden));
        manager.clearAll(); tracker.reset(null);
    }

    @Test void snapshotWritesAdvanceRevisionAndWakeWatchedSections() {
        var store = new BlockStore(); var tracker = ClientSectionInvalidation.getInstance();
        var world = new Object(); tracker.reset(world);
        var pos = BlockPos.ORIGIN; long section = ClientSectionInvalidation.section(pos);
        long before = store.getRevision(); var token = tracker.token(world, section);
        store.add(pos, new BlockStore.Entry(null, null));
        assertTrue(store.getRevision() > before);
        assertFalse(tracker.unchanged(world, section, token));
        before = store.getRevision(); token = tracker.token(world, section);
        store.remove(pos);
        assertTrue(store.getRevision() > before);
        assertFalse(tracker.unchanged(world, section, token));
        store.add(pos, new BlockStore.Entry(null, null)); token = tracker.token(world, section);
        before = store.getRevision(); store.clear();
        assertTrue(store.getRevision() > before);
        assertFalse(tracker.unchanged(world, section, token));
        tracker.reset(null);
    }

    @Test void batchedSnapshotWritesLeaveUnrelatedSectionsAndFingerprints() {
        var tracker = ClientSectionInvalidation.getInstance();
        var world = new Object();
        tracker.reset(world);
        try {
            BlockPos farPos = new BlockPos(1000, 0, 0);
            long far = ClientSectionInvalidation.section(farPos);
            long near = ClientSectionInvalidation.section(BlockPos.ORIGIN);
            var farToken = tracker.token(world, far);
            long farFingerprint = tracker.fingerprint(new long[] {far});
            long nearFingerprint = tracker.fingerprint(new long[] {near});
            var store = new BlockStore();
            var batch = new HashMap<BlockPos, BlockStore.Entry>();
            for (int x = 0; x < 32; x++) batch.put(new BlockPos(x, 0, 0), new BlockStore.Entry(null, null));
            long storeRevision = store.getRevision();
            long revision = tracker.revision();
            store.addAll(batch);
            assertEquals(storeRevision + 1, store.getRevision());
            assertEquals(revision + 1, tracker.revision());
            assertTrue(tracker.unchanged(world, far, farToken));
            assertEquals(farFingerprint, tracker.fingerprint(new long[] {far}));
            assertNotEquals(nearFingerprint, tracker.fingerprint(new long[] {near}));

            Container other = new Container("far-container");
            other.addBlocks(java.util.List.of(farPos));
            long otherFingerprint = other.sectionFingerprint();
            store.clear();
            assertEquals(storeRevision + 2, store.getRevision());
            assertEquals(otherFingerprint, other.sectionFingerprint());
            assertTrue(tracker.unchanged(world, far, farToken));
            tracker.invalidateAllVisual();
            assertNotEquals(otherFingerprint, other.sectionFingerprint());
            assertFalse(tracker.unchanged(world, far, farToken));
        } finally {
            tracker.reset(null);
        }
    }

    @Test void epochHistoryCompactionIsBoundedAndNeverResurrectsOldProofs() throws Exception {
        var tracker=new ClientSectionInvalidation();var world=new Object();
        long untouched=999999;
        var proof=tracker.token(world,untouched);
        long initial=tracker.fingerprint(new long[]{0});
        tracker.invalidate(world,0);
        for(long i=1;i<=8192;i++) tracker.invalidate(world,i);
        var field=ClientSectionInvalidation.class.getDeclaredField("sectionEpochs");field.setAccessible(true);
        assertTrue(((java.util.Map<?,?>)field.get(tracker)).size()<=8192);
        assertNotEquals(initial,tracker.fingerprint(new long[]{0}));
        assertFalse(tracker.unchanged(world,untouched,proof));
        var fresh=tracker.token(world,untouched);
        assertTrue(tracker.unchanged(world,untouched,fresh));
    }

    @Test void blockWritesExpireOnlySectionsWithinOneBlockIncludingDiagonalAo() {
        for (int coordinate : new int[]{-17, -16, -1, 0, 1, 14, 15, 16}) {
            var tracker = new ClientSectionInvalidation();
            var world = new Object();
            var pos = new BlockPos(coordinate, coordinate, coordinate);
            var affected = new java.util.HashSet<Long>();
            for (var sample : BlockPos.iterate(pos.add(-1, -1, -1), pos.add(1, 1, 1)))
                affected.add(ClientSectionInvalidation.section(sample));
            var tokens = new HashMap<Long, Object>();
            for (int x = -3; x <= 2; x++) for (int y = -3; y <= 2; y++) for (int z = -3; z <= 2; z++) {
                long key = ChunkSectionPos.asLong(x, y, z);
                tokens.put(key, tracker.token(world, key));
            }
            long before = tracker.revision();
            tracker.invalidateBlock(world, pos);
            assertEquals(before + 1, tracker.revision());
            tokens.forEach((key, token) -> assertEquals(!affected.contains(key), tracker.unchanged(world, key, token)));
        }
    }

    @Test void lightAndChunkEventsExpireLocalFingerprintsInOneBatch() {
        var tracker = new ClientSectionInvalidation();
        var world = new Object();
        tracker.reset(world);
        long[] corner = {ChunkSectionPos.asLong(-1, -1, 1)};
        long[] bottom = {ChunkSectionPos.asLong(1, -4, -1)};
        long[] outside = {ChunkSectionPos.asLong(2, 0, 0), ChunkSectionPos.asLong(0, 20, 0)};
        long a = tracker.fingerprint(corner), b = tracker.fingerprint(bottom), c = tracker.fingerprint(outside);
        long before = tracker.revision();
        tracker.invalidateLighting(world, 0, 0, 0);
        assertEquals(before + 1, tracker.revision());
        assertNotEquals(a, tracker.fingerprint(corner));
        assertEquals(b, tracker.fingerprint(bottom));
        tracker.invalidateChunkAndNeighbors(world, 0, 0, -4, 20);
        assertEquals(before + 2, tracker.revision());
        assertNotEquals(b, tracker.fingerprint(bottom));
        assertEquals(c, tracker.fingerprint(outside));
    }
}
