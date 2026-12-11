package com.director.export.video;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExportSceneReadinessTest {
    @Test void missingChunksAndPendingUploadsResetStablePasses() {
        var barrier = new ExportSceneReadiness();
        assertFalse(barrier.ready(1, false));
        assertFalse(barrier.ready(0, false));
        assertFalse(barrier.ready(0, true));
        assertFalse(barrier.ready(0, false));
        assertTrue(barrier.ready(0, false));
        assertFalse(barrier.ready(1, false));
        // Each exported time gets its own barrier, including cuts and stills.
        assertFalse(new ExportSceneReadiness().ready(0, false));
    }

    @Test void chunkCoverageUsesCameraCoordinatesAndFloorsNegativePositions() {
        assertEquals(0, ExportSceneReadiness.missingChunks(-0.1, -16.1, 0, (x,z) -> x == -1 && z == -2));
        assertEquals(8, ExportSceneReadiness.missingChunks(160, 320, 1, (x,z) -> x == 10 && z == 20));
        assertEquals(0, ExportSceneReadiness.missingChunks(160, 320, 2, (x,z) -> true));
    }
}
