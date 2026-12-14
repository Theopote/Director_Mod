package com.director.core.animation;

import com.director.core.container.visibility.ClientSectionInvalidation;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class OcclusionInputsTest {
    @Test void unchangedPassReusesInputsButEditsCameraAndClipIdentityBreakReuse() {
        Object clip = new String("clip");
        var first = new OcclusionSurfaceRenderer.Inputs(List.of());
        var pos = new BlockPos.Mutable(0, 0, 0);
        first.append(clip, pos, null, .5f, true);
        pos.set(-1, 0, 0);
        first.append(clip, pos, null, .5f, false);
        var previous = first.finish();
        assertEquals(BlockPos.ORIGIN, previous.getFirst().pos());
        for (int change = 0; change < 6; change++) {
            var next = new OcclusionSurfaceRenderer.Inputs(previous);
            next.append(clip, BlockPos.ORIGIN, null, .5f, true);
            if (change != 5)
                next.append(change == 1 ? new String("clip") : clip, change == 2 ? BlockPos.ORIGIN : pos,
                        null, change == 3 ? .7f : .5f, change == 4);
            var result = next.finish();
            if (change == 0) assertSame(previous, result);
            else assertNotSame(previous, result);
            assertSame(previous.getFirst(), result.getFirst());
            assertEquals(change == 5 ? 1 : 2, result.size());
        }
        assertTrue(new OcclusionSurfaceRenderer.Inputs(previous).finish().isEmpty());
    }

    @Test void cachedSectionsStillObserveBoundaryWritesAndCapacityLimit() {
        var batch = new OcclusionSurfaceRenderer.Inputs(List.of());
        for (int i = 0; i < 8192; i++)
            assertTrue(batch.append(null, new BlockPos(i & 15, i >> 8, (i >> 4) & 15), null, .5f, true));
        assertFalse(batch.append(null, BlockPos.ORIGIN, null, .5f, true));
        var keys = OcclusionSurfaceRenderer.sectionKeys(batch.finish());
        assertEquals(2, keys.length);
        var tracker = new ClientSectionInvalidation();
        var world = new Object();
        tracker.reset(world);
        long before = tracker.fingerprint(keys);
        tracker.invalidateBlock(world, new BlockPos(1000, 0, 0));
        assertEquals(before, tracker.fingerprint(keys));
        tracker.invalidateBlock(world, new BlockPos(-1, 0, 0));
        assertNotEquals(before, tracker.fingerprint(keys));
    }
}
