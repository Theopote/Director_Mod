package com.director.export.video;

import com.director.timeline.playback.camera.CameraSample;
import net.minecraft.util.math.Vec3d;

/** One immutable native player view per export; never moves the player entity. */
final class ExportPlayerCamera {
    private volatile CameraSample sample;
    CameraSample capture(Vec3d position, float yaw, float pitch, float fov) {
        if (sample == null) sample = new CameraSample(position, yaw, pitch, 0, fov, .05f, 1024, false, 10, 2.8f);
        return sample;
    }
    CameraSample sample() { return sample; }
    void restore(CameraSample value) { sample = value; }
    void clear() { sample = null; }
}
