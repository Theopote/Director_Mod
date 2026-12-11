package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineSelectable;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Reads and writes the camera channels the graph editor draws. */
public enum CameraCurveChannels {
    X, Y, Z, YAW, PITCH, ROLL, FOV;

    public String label() {
        return switch (this) {
            case X -> "X";
            case Y -> "Y";
            case Z -> "Z";
            case YAW -> "Yaw";
            case PITCH -> "Pitch";
            case ROLL -> "Roll";
            case FOV -> "FOV";
        };
    }

    public float read(CameraKeyframe key) {
        Vector3f position = key.getPosition();
        Vector3f rotation = key.getRotation();
        return switch (this) {
            case X -> position.x;
            case Y -> position.y;
            case Z -> position.z;
            case PITCH -> rotation.x;
            case YAW -> rotation.y;
            case ROLL -> rotation.z;
            case FOV -> key.getFov();
        };
    }

    public float read(CameraSample sample) {
        return switch (this) {
            case X -> (float) sample.position().x;
            case Y -> (float) sample.position().y;
            case Z -> (float) sample.position().z;
            case YAW -> sample.yaw();
            case PITCH -> sample.pitch();
            case ROLL -> sample.roll();
            case FOV -> sample.fov();
        };
    }

    public void write(CameraKeyframe key, float value) {
        Vector3f position = new Vector3f(key.getPosition());
        Vector3f rotation = new Vector3f(key.getRotation());
        switch (this) {
            case X -> position.x = value;
            case Y -> position.y = value;
            case Z -> position.z = value;
            case PITCH -> rotation.x = value;
            case YAW -> rotation.y = value;
            case ROLL -> rotation.z = value;
            case FOV -> key.setFov(value);
        }
        if (this == X || this == Y || this == Z) key.setPosition(position);
        if (this == YAW || this == PITCH || this == ROLL) key.setRotation(rotation);
    }

    public static List<CameraKeyframe> collect(TimelineTrack track) {
        List<CameraKeyframe> result = new ArrayList<>();
        if (track == null || track.getType() != TrackType.CAMERA) return result;
        for (TimelineSelectable selectable : track.getAutomationKeyframes()) {
            if (selectable instanceof CameraKeyframe key) result.add(key);
        }
        for (CameraPathClip clip : track.getCameraPathClips()) {
            if (clip instanceof CustomPathClip custom) result.addAll(custom.getKeyframes());
        }
        result.sort(Comparator.comparing(CameraKeyframe::getTime));
        return result;
    }
}
