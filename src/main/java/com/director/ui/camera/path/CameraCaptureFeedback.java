package com.director.ui.camera.path;

import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.playback.camera.TimelineCameraController;
import net.minecraft.client.MinecraftClient;
import net.minecraft.text.Text;

/** Reports capture failures from the camera editor and timeline. */
public final class CameraCaptureFeedback {
    private CameraCaptureFeedback() {}

    public static boolean capture(CameraKeyframe keyframe) {
        var result = TimelineCameraController.getInstance().captureFromCurrentCamera(keyframe);
        if (result == TimelineCameraController.CaptureResult.CAPTURED) return true;

        var client = MinecraftClient.getInstance();
        if (client != null && client.inGameHud != null) {
            String key = result == TimelineCameraController.CaptureResult.CAMERA_CONTROLLED
                    ? "gui.director.camera.capture_controlled"
                    : "gui.director.camera.capture_unavailable";
            client.inGameHud.setOverlayMessage(Text.translatable(key), false);
        }
        return false;
    }
}
