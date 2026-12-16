package com.director.ui.timeline.ui;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.playback.camera.CameraCurveChannels;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.timeline.playback.camera.TimelineCameraPathManager;
import com.director.ui.timeline.commands.AddAutomationKeyframeCommand;
import com.director.ui.timeline.commands.AddCameraPathKeyframeCommand;
import com.director.ui.timeline.commands.ChangeBezierHandleCommand;
import com.director.ui.timeline.commands.RemoveAutomationKeyframeCommand;
import com.director.ui.timeline.commands.RemoveCameraPathKeyframeCommand;
import com.director.ui.timeline.commands.SetCameraKeyframeChannelCommand;
import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiMouseButton;
import org.joml.Vector3f;

import java.util.List;

/**
 * Curve view of the active camera track. The line is sampled from {@link TimelineCameraPathManager},
 * so position bezier already matches playback. Handle dots exist only on X/Y/Z for manual bezier keys.
 */
public final class CameraGraphEditor {
    private static final CameraCurveChannels[] CHANNELS = CameraCurveChannels.values();
    private static final int SAMPLES = 48;
    private enum Drag { NONE, VALUE, IN, OUT }

    private int channelIndex;
    private Drag drag = Drag.NONE;
    private CameraKeyframe dragKey;
    private CameraCurveChannels dragChannel;
    private float dragValue;
    private float viewStart;
    private float viewSpan = 1f;

    public void render(TimelineModel model, TimelineCommandHistory history, float visibleStart, float visibleEnd) {
        if (model == null || history == null) return;
        viewStart = Math.max(0f, visibleStart);
        viewSpan = Math.max(0.001f, visibleEnd - viewStart);
        TimelineTrack track = activeTrack(model);
        if (track == null) {
            ImGui.textDisabled(DirectorI18n.translate(DirectorLang.Timeline.CAMERA_GRAPH_EMPTY));
            return;
        }
        String[] labels = new String[CHANNELS.length + 1];
        labels[0] = DirectorI18n.translate(DirectorLang.Timeline.CAMERA_GRAPH_ALL);
        for (int i = 0; i < CHANNELS.length; i++) labels[i + 1] = CHANNELS[i].label();
        channelIndex = Math.clamp(channelIndex, 0, labels.length - 1);
        if (ImGui.beginCombo("##cameraChannel", labels[channelIndex])) {
            for (int i = 0; i < labels.length; i++) {
                if (ImGui.selectable(labels[i], i == channelIndex)) channelIndex = i;
            }
            ImGui.endCombo();
        }
        List<CameraKeyframe> keys = CameraCurveChannels.collect(track);
        var sampler = new TimelineCameraPathManager();
        sampler.setDefaultInterpolation(track.getCameraDefaultInterpolation());
        sampler.setKeyframes(keys);
        float plotX = ImGui.getCursorScreenPosX();
        float plotY = ImGui.getCursorScreenPosY();
        float plotW = Math.max(20f, ImGui.getContentRegionAvailX());
        float plotH = Math.max(20f, ImGui.getContentRegionAvailY());
        ImGui.invisibleButton("##cameraPlot", plotW, plotH);
        ImDrawList draw = ImGui.getWindowDrawList();
        draw.addRectFilled(plotX, plotY, plotX + plotW, plotY + plotH, 0xFF1A1D22);
        int lanes = channelIndex == 0 ? CHANNELS.length : 1;
        float laneH = plotH / lanes;
        draw.pushClipRect(plotX, plotY, plotX + plotW, plotY + plotH, true);
        for (int lane = 0; lane < lanes; lane++) {
            CameraCurveChannels channel = channelIndex == 0 ? CHANNELS[lane] : CHANNELS[channelIndex - 1];
            drawLane(draw, sampler, keys, channel, plotX, plotY + lane * laneH, plotW, laneH, model.getCurrentTime());
        }
        draw.popClipRect();
        if (ImGui.isItemHovered() || drag != Drag.NONE) interact(history, model, track, sampler, keys, plotX, plotY, plotW, laneH, lanes);
        if (drag != Drag.NONE && ImGui.isMouseReleased(ImGuiMouseButton.Left)) commit(history, model);
    }

    private void drawLane(ImDrawList draw, TimelineCameraPathManager sampler, List<CameraKeyframe> keys,
                          CameraCurveChannels channel, float x, float y, float w, float h, float playhead) {
        Range range = range(sampler, keys, channel);
        float previousX = x;
        float previousY = toY(y, h, range, valueAt(sampler, channel, viewStart));
        for (int i = 0; i <= SAMPLES; i++) {
            float t = viewStart + viewSpan * i / SAMPLES;
            float px = toX(x, w, t);
            float py = toY(y, h, range, valueAt(sampler, channel, t));
            if (i > 0) draw.addLine(previousX, previousY, px, py, color(channel), 1.5f);
            previousX = px;
            previousY = py;
        }
        for (int i = 0; i < keys.size(); i++) {
            CameraKeyframe key = keys.get(i);
            float kx = toX(x, w, key.getTime());
            float ky = toY(y, h, range, pointValue(key, channel));
            draw.addCircleFilled(kx, ky, 4f, color(channel));
            if (position(channel) && manual(key)) {
                if (i > 0) handle(draw, kx, ky, x, w, y, h, range, lerp(keys.get(i - 1).getTime(), key.getTime(), 2f / 3f), handleComponent(key, channel, false));
                if (i + 1 < keys.size()) handle(draw, kx, ky, x, w, y, h, range, lerp(key.getTime(), keys.get(i + 1).getTime(), 1f / 3f), handleComponent(key, channel, true));
            }
        }
        if (playhead >= viewStart && playhead <= viewStart + viewSpan) {
            float playX = toX(x, w, playhead);
            draw.addLine(playX, y, playX, y + h, 0x88FFFFFF, 1f);
        }
        draw.addText(x + 4f, y + 2f, 0xFFCCCCCC, channel.label());
    }

    private void handle(ImDrawList draw, float kx, float ky, float x, float w, float y, float h, Range range, float time, float value) {
        float hx = toX(x, w, time);
        float hy = toY(y, h, range, value);
        draw.addLine(kx, ky, hx, hy, 0x88FFCC66, 1f);
        draw.addCircle(hx, hy, 3.5f, 0xFFFFCC66, 0, 1.5f);
    }

    private void interact(TimelineCommandHistory history, TimelineModel model, TimelineTrack track, TimelineCameraPathManager sampler,
                          List<CameraKeyframe> keys, float x, float y, float w, float laneH, int lanes) {
        float mouseX = ImGui.getMousePosX();
        float mouseY = ImGui.getMousePosY();
        if (drag != Drag.NONE && dragChannel != null && ImGui.isMouseDown(ImGuiMouseButton.Left)) {
            int dragLane = channelIndex == 0 ? dragChannel.ordinal() : 0;
            float dragTop = y + dragLane * laneH;
            Range dragRange = range(sampler, keys, dragChannel);
            dragValue = dragRange.max - ((mouseY - dragTop - 2f) / Math.max(1f, laneH - 4f)) * (dragRange.max - dragRange.min);
            return;
        }
        int lane = (int) ((mouseY - y) / laneH);
        if (lane < 0 || lane >= lanes) return;
        CameraCurveChannels channel = channelIndex == 0 ? CHANNELS[lane] : CHANNELS[channelIndex - 1];
        float top = y + lane * laneH;
        Range range = range(sampler, keys, channel);
        if (!ImGui.isMouseClicked(ImGuiMouseButton.Left) || drag != Drag.NONE) return;
        if (track.isLocked()) return;
        Target target = pick(keys, channel, x, top, w, laneH, range, mouseX, mouseY);
        if (ImGui.isMouseDoubleClicked(ImGuiMouseButton.Left)) {
            if (target != null && target.drag == Drag.VALUE) remove(history, model, track, target.key);
            else if (target == null) add(history, model, track, sampler, viewStart + (mouseX - x) / w * viewSpan);
            return;
        }
        if (target == null) return;
        drag = target.drag;
        dragKey = target.key;
        dragChannel = channel;
        dragValue = target.value;
    }

    private void commit(TimelineCommandHistory history, TimelineModel model) {
        CameraKeyframe key = dragKey;
        CameraCurveChannels channel = dragChannel;
        Drag kind = drag;
        float value = dragValue;
        drag = Drag.NONE;
        dragKey = null;
        if (key == null || channel == null || kind == Drag.NONE || !Float.isFinite(value)) return;
        TimelineTrack track = ownerTrack(model, key);
        if (track == null || track.isLocked()) return;
        if (kind == Drag.VALUE) {
            if (Float.compare(channel.read(key), value) != 0) {
                history.executeCommand(new SetCameraKeyframeChannelCommand(model, key, channel, value));
            }
            return;
        }
        Vector3f in = new Vector3f(key.getBezierInHandle());
        Vector3f out = new Vector3f(key.getBezierOutHandle());
        float relativeValue = value - channel.read(key);
        if (kind == Drag.OUT) {
            setComponent(out, channel, relativeValue);
            if (key.getHandleMode() == CameraKeyframe.HandleMode.ALIGNED) {
                in.set(out).negate();
            }
        } else {
            setComponent(in, channel, relativeValue);
            if (key.getHandleMode() == CameraKeyframe.HandleMode.ALIGNED) {
                out.set(in).negate();
            }
        }
        history.executeCommand(new ChangeBezierHandleCommand(model, track, key, in, out));
    }

    private Target pick(List<CameraKeyframe> keys, CameraCurveChannels channel, float x, float y, float w, float h,
                        Range range, float mouseX, float mouseY) {
        Target best = null;
        double bestDistance = 8.0;
        for (int i = 0; i < keys.size(); i++) {
            CameraKeyframe key = keys.get(i);
            double keyDistance = Math.hypot(mouseX - toX(x, w, key.getTime()), mouseY - toY(y, h, range, pointValue(key, channel)));
            if (keyDistance <= bestDistance) {
                best = new Target(key, Drag.VALUE, pointValue(key, channel));
                bestDistance = keyDistance;
            }
            if (!position(channel) || !manual(key)) continue;
            if (i > 0) {
                float time = lerp(keys.get(i - 1).getTime(), key.getTime(), 2f / 3f);
                float value = handleComponent(key, channel, false);
                double handleDistance = Math.hypot(mouseX - toX(x, w, time), mouseY - toY(y, h, range, value));
                if (handleDistance <= bestDistance) {
                    best = new Target(key, Drag.IN, value);
                    bestDistance = handleDistance;
                }
            }
            if (i + 1 < keys.size()) {
                float time = lerp(key.getTime(), keys.get(i + 1).getTime(), 1f / 3f);
                float value = handleComponent(key, channel, true);
                double handleDistance = Math.hypot(mouseX - toX(x, w, time), mouseY - toY(y, h, range, value));
                if (handleDistance <= bestDistance) {
                    best = new Target(key, Drag.OUT, value);
                    bestDistance = handleDistance;
                }
            }
        }
        return best;
    }

    private void add(TimelineCommandHistory history, TimelineModel model, TimelineTrack track, TimelineCameraPathManager sampler, float time) {
        time = Math.max(0f, Math.min(model.getDuration(), time));
        CameraKeyframe key = new CameraKeyframe(String.format("KF %.2f", time), time);
        sampler.sample(time).ifPresent(sample -> {
            key.setPosition(new Vector3f((float) sample.position().x, (float) sample.position().y, (float) sample.position().z));
            key.setRotation(new Vector3f(sample.pitch(), sample.yaw(), sample.roll()));
            key.setFov(sample.fov());
        });
        CustomPathClip path = track.findCustomPathClipAt(time);
        if (path != null) history.executeCommand(new AddCameraPathKeyframeCommand(model, path, key));
        else history.executeCommand(new AddAutomationKeyframeCommand(model, track, key));
    }

    private static void remove(TimelineCommandHistory history, TimelineModel model, TimelineTrack track, CameraKeyframe key) {
        CustomPathClip path = track.findCustomPathClipForKeyframe(key);
        if (path != null) history.executeCommand(new RemoveCameraPathKeyframeCommand(model, path, key));
        else history.executeCommand(new RemoveAutomationKeyframeCommand(model, track, key));
    }

    private float pointValue(CameraKeyframe key, CameraCurveChannels channel) {
        return drag == Drag.VALUE && dragKey == key && dragChannel == channel ? dragValue : channel.read(key);
    }

    private float handleComponent(CameraKeyframe key, CameraCurveChannels channel, boolean out) {
        if (dragKey == key && dragChannel == channel && ((out && drag == Drag.OUT) || (!out && drag == Drag.IN))) return dragValue;
        return channel.read(key) + component(out ? key.getBezierOutHandle() : key.getBezierInHandle(), channel);
    }

    private record Target(CameraKeyframe key, Drag drag, float value) {}
    private record Range(float min, float max) {}

    private Range range(TimelineCameraPathManager sampler, List<CameraKeyframe> keys, CameraCurveChannels channel) {
        float min = Float.POSITIVE_INFINITY;
        float max = Float.NEGATIVE_INFINITY;
        float viewEnd = viewStart + viewSpan;
        for (int i = 0; i <= SAMPLES; i++) {
            float value = valueAt(sampler, channel, viewStart + viewSpan * i / SAMPLES);
            min = Math.min(min, value);
            max = Math.max(max, value);
        }
        for (CameraKeyframe key : keys) {
            if (key.getTime() < viewStart - 0.001f || key.getTime() > viewEnd + 0.001f) continue;
            min = Math.min(min, channel.read(key));
            max = Math.max(max, channel.read(key));
        }
        if (!Float.isFinite(min) || !Float.isFinite(max)) return new Range(-1f, 1f);
        if (max - min < 0.001f) return new Range(min - 1f, max + 1f);
        float pad = (max - min) * 0.1f;
        return new Range(min - pad, max + pad);
    }

    private static float valueAt(TimelineCameraPathManager sampler, CameraCurveChannels channel, float time) {
        return sampler.sample(time).map(channel::read).orElse(0f);
    }

    private float toX(float x, float w, float time) {
        return x + w * ((time - viewStart) / viewSpan);
    }

    private static float toY(float y, float h, Range range, float value) {
        return y + (1f - (value - range.min) / (range.max - range.min)) * (h - 4f) + 2f;
    }

    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }

    private static TimelineTrack activeTrack(TimelineModel model) {
        TimelineTrack active = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (active != null && model.getTracks().contains(active)) return active;
        for (TimelineTrack track : model.getTracks()) {
            if (track != null && track.getType() == TrackType.CAMERA) return track;
        }
        return null;
    }

    private static TimelineTrack ownerTrack(TimelineModel model, CameraKeyframe key) {
        for (TimelineTrack track : model.getTracks()) {
            if (track != null && (track.getAutomationKeyframes().contains(key) || track.findCustomPathClipForKeyframe(key) != null)) return track;
        }
        return activeTrack(model);
    }

    private static boolean position(CameraCurveChannels channel) {
        return channel == CameraCurveChannels.X || channel == CameraCurveChannels.Y || channel == CameraCurveChannels.Z;
    }

    private static boolean manual(CameraKeyframe key) {
        return key.getHandleMode() != CameraKeyframe.HandleMode.AUTO
                && (key.getKeyType() == CameraKeyframe.KeyType.MANUAL_BEZIER || key.getSegmentType() == CameraKeyframe.SegmentPathType.BEZIER);
    }

    private static float component(Vector3f value, CameraCurveChannels channel) {
        return switch (channel) {
            case Y -> value.y;
            case Z -> value.z;
            default -> value.x;
        };
    }

    private static void setComponent(Vector3f value, CameraCurveChannels channel, float component) {
        switch (channel) {
            case Y -> value.y = component;
            case Z -> value.z = component;
            default -> value.x = component;
        }
    }

    private static int color(CameraCurveChannels channel) {
        return switch (channel) {
            case X -> 0xFF5B8CFF;
            case Y -> 0xFF62C554;
            case Z -> 0xFF4EC4E0;
            case YAW -> 0xFFE0A15A;
            case PITCH -> 0xFFD27BD2;
            case ROLL -> 0xFFE06B6B;
            case FOV -> 0xFFF2E27A;
        };
    }
}
