package com.director.export.video;

import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExportPlayerCameraTest {
    @Test void waitingAndLaterFramesKeepTheFirstNativePositionHeadingAndFovUntilRestoration() {
        var camera = new ExportPlayerCamera();
        var first = camera.capture(new Vec3d(10, 64, -20), 90, 30, 85);
        assertSame(first, camera.capture(new Vec3d(100, 0, 200), 180, -30, 100));
        assertEquals(85, camera.sample().fov());
        camera.clear();
        assertNull(camera.sample());
        assertEquals(Vec3d.ZERO, camera.capture(Vec3d.ZERO, 0, 0, 70).position());
    }
}
