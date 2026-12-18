package com.director.ui.timeline.ui;

import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.playback.camera.CameraCurveChannels;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.timeline.playback.camera.TimelineCameraPathManager;
import com.director.ui.timeline.commands.AddAutomationKeyframeCommand;
import com.director.ui.timeline.commands.AddCameraPathKeyframeCommand;
import com.director.ui.timeline.commands.ChangeBezierHandleCommand;
import com.director.ui.timeline.commands.RemoveAutomationKeyframeCommand;
import com.director.ui.timeline.commands.RemoveCameraPathKeyframeCommand;
import com.director.ui.timeline.commands.SetCameraKeyframeChannelCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.ImVec2;
import imgui.flag.ImGuiMouseButton;
import org.joml.Vector3f;

import java.util.List;
import java.util.Locale;

/**
 * Curve view of the active camera track. The line is sampled from {@link TimelineCameraPathManager},
 * so position bezier already matches playback. Handle dots exist only on X/Y/Z for manual bezier keys
 * and are shown for the selected or active keyframe.
 */
public final class CameraGraphEditor {
    private static final CameraCurveChannels[] CHANNELS = CameraCurveChannels.values();
    private static final int MIN_SAMPLES = 48;
    private static final int MAX_SAMPLES = 512;
    private static final float SAMPLE_STEP_PX = 3.0f;

    private static final float TIME_RULER_H = 18.0f;
    private static final float AXIS_GUTTER_W = 48.0f;
    private static final float MIN_PLOT_W_FOR_GUTTER = 140.0f;
    private static final float LANE_PAD_Y = 5.0f;

    // ImGui ABGR 配色
    private static final int COL_BG_PLOT = 0xFF1A1D22;
    private static final int COL_BG_GUTTER = 0xFF14171C;
    private static final int COL_BG_RULER = 0xFF171A20;
    private static final int COL_GRID_MINOR = 0xFF20242C;
    private static final int COL_GRID_MAJOR = 0xFF292F3B;
    private static final int COL_GRID_ZERO = 0xFF3E4759;
    private static final int COL_LANE_SEP = 0xFF2E3543;
    private static final int COL_TEXT_TICK = 0xFF8D96A8;
    private static final int COL_TEXT_LABEL = 0xFFD9DEE8;
    private static final int COL_TEXT_VALUE = 0xFFB4BED0;
    private static final int COL_PLAYHEAD = 0xAAFFFFFF;
    private static final int COL_HANDLE_LINE = 0xAAFFCC66;
    private static final int COL_HANDLE_DOT = 0xFFFFCC66;
    private static final int COL_DRAG_DOT = 0xFF55E8FF;
    private static final int COL_WHITE = 0xFFFFFFFF;
    private static final int COL_KEY_OUTLINE = 0xCC0D1014;
    private static final int COL_BADGE_BG = 0xCC12151B;
    private static final int COL_READOUT_BG = 0xE613161D;
    private static final int COL_READOUT_BORDER = 0xFF424B5E;

    private enum Drag { NONE, VALUE, IN, OUT }

    private int channelIndex;
    private Drag drag = Drag.NONE;
    private CameraKeyframe dragKey;
    private CameraCurveChannels dragChannel;
    private float dragValue;

    private CameraKeyframe selectedKey;
    private CameraCurveChannels selectedChannel;
    private Target hoveredTarget;
    private CameraCurveChannels hoveredChannel;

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
        if (selectedKey != null && !keys.contains(selectedKey)) {
            selectedKey = null;
            selectedChannel = null;
        }

        var sampler = new TimelineCameraPathManager();
        sampler.setDefaultInterpolation(track.getCameraDefaultInterpolation());
        sampler.setKeyframes(keys);

        float plotX = ImGui.getCursorScreenPosX();
        float plotY = ImGui.getCursorScreenPosY();
        float plotW = Math.max(20f, ImGui.getContentRegionAvailX());
        float plotH = Math.max(20f, ImGui.getContentRegionAvailY());
        ImGui.invisibleButton("##cameraPlot", plotW, plotH);

        float gutterW = plotW >= MIN_PLOT_W_FOR_GUTTER ? AXIS_GUTTER_W : 0f;
        float rulerH = plotH >= 64f ? TIME_RULER_H : 0f;
        float curveX = plotX + gutterW;
        float curveY = plotY + rulerH;
        float curveW = Math.max(16f, plotW - gutterW);
        float curveH = Math.max(16f, plotH - rulerH);

        int lanes = channelIndex == 0 ? CHANNELS.length : 1;
        float laneH = curveH / lanes;
        int samples = sampleCount(curveW);

        // 先处理悬停与交互，保证本帧绘制即可体现最新选中/悬停/拖拽状态
        boolean hovered = ImGui.isItemHovered();
        if (hovered || drag != Drag.NONE) {
            interact(history, model, track, sampler, keys, curveX, curveY, curveW, laneH, lanes, samples);
        } else {
            hoveredTarget = null;
            hoveredChannel = null;
        }

        ImDrawList draw = ImGui.getWindowDrawList();
        draw.pushClipRect(plotX, plotY, plotX + plotW, plotY + plotH, true);

        // 背景与标尺/纵轴槽
        draw.addRectFilled(plotX, plotY, plotX + plotW, plotY + plotH, COL_BG_PLOT);
        if (gutterW > 0f) {
            draw.addRectFilled(plotX, curveY, curveX, plotY + plotH, COL_BG_GUTTER);
        }
        if (rulerH > 0f) {
            draw.addRectFilled(plotX, plotY, plotX + plotW, curveY, COL_BG_RULER);
            draw.addLine(plotX, curveY, plotX + plotW, curveY, COL_LANE_SEP, 1f);
        }

        // 横向时间网格与顶部时间刻度
        drawTimeGrid(draw, curveX, plotY, curveY, curveW, curveH, rulerH);

        if (gutterW > 0f) {
            draw.addLine(curveX, plotY, curveX, plotY + plotH, COL_LANE_SEP, 1f);
        }

        float playhead = model.getCurrentTime();
        for (int lane = 0; lane < lanes; lane++) {
            CameraCurveChannels channel = channelIndex == 0 ? CHANNELS[lane] : CHANNELS[channelIndex - 1];
            float laneTop = curveY + lane * laneH;
            if (lane > 0) {
                draw.addLine(plotX, laneTop, plotX + plotW, laneTop, COL_LANE_SEP, 1f);
            }
            drawLane(draw, sampler, keys, channel, plotX, gutterW, curveX, laneTop, curveW, laneH, playhead, samples);
        }

        // 顶部时间标尺上的播放头小三角
        if (rulerH > 0f && playhead >= viewStart && playhead <= viewStart + viewSpan) {
            float playX = toX(curveX, curveW, playhead);
            draw.addTriangleFilled(
                playX - 4f, curveY - 7f,
                playX + 4f, curveY - 7f,
                playX, curveY,
                COL_WHITE
            );
        }

        // 拖动时的实时"时间 / 数值"浮动读数
        if (drag != Drag.NONE && dragKey != null && dragChannel != null) {
            drawDragReadout(draw, plotX, plotY, plotW, plotH, dragKey, dragChannel, drag, dragValue);
        }

        draw.popClipRect();

        if (drag != Drag.NONE && ImGui.isMouseReleased(ImGuiMouseButton.Left)) {
            commit(history, model);
        }
    }

    private void drawTimeGrid(ImDrawList draw, float curveX, float plotY, float curveY,
                              float curveW, float curveH, float rulerH) {
        int targetTicks = Math.max(2, (int) (curveW / 85f));
        float majorStep = chooseNiceStep(viewSpan, targetTicks);
        if (majorStep <= 0f || !Float.isFinite(majorStep)) return;

        float minorStep = majorStep * 0.5f;
        float firstMinor = (float) Math.ceil(viewStart / minorStep) * minorStep;
        float viewEnd = viewStart + viewSpan;

        for (float t = firstMinor; t <= viewEnd + minorStep * 0.01f; t += minorStep) {
            float tx = toX(curveX, curveW, t);
            if (tx < curveX - 0.5f || tx > curveX + curveW + 0.5f) continue;
            float ratio = Math.abs((t / majorStep) - Math.round(t / majorStep));
            boolean isMajor = ratio < 0.02f;
            draw.addLine(tx, curveY, tx, curveY + curveH, isMajor ? COL_GRID_MAJOR : COL_GRID_MINOR, 1f);
            if (isMajor && rulerH > 0f) {
                draw.addLine(tx, curveY - 4f, tx, curveY, COL_TEXT_TICK, 1f);
                String tickLabel = formatTimeTick(t, majorStep);
                draw.addText(tx + 3f, plotY + 2f, COL_TEXT_TICK, tickLabel);
            }
        }
    }

    private void drawLane(ImDrawList draw, TimelineCameraPathManager sampler, List<CameraKeyframe> keys,
                          CameraCurveChannels channel, float plotX, float gutterW, float curveX, float y,
                          float w, float h, float playhead, int samples) {
        Range range = range(sampler, keys, channel, Math.min(samples, 128));
        int chColor = color(channel);

        // 1. 纵向数值网格与左侧纵轴刻度（按泳道高度自适应密度）
        drawValueGrid(draw, plotX, gutterW, curveX, y, w, h, range);

        // 2. 自适应采样平滑曲线（约每 3px 一个采样点）
        draw.pushClipRect(curveX, y, curveX + w, y + h, true);
        float previousX = curveX;
        float previousY = toY(y, h, range, valueAt(sampler, channel, viewStart));
        for (int i = 1; i <= samples; i++) {
            float t = viewStart + viewSpan * i / samples;
            float px = toX(curveX, w, t);
            float py = toY(y, h, range, valueAt(sampler, channel, t));
            draw.addLine(previousX, previousY, px, py, chColor, 1.75f);
            previousX = px;
            previousY = py;
        }

        // 3. 关键帧与按需显示的贝塞尔手柄
        for (int i = 0; i < keys.size(); i++) {
            CameraKeyframe key = keys.get(i);
            float kx = toX(curveX, w, key.getTime());
            float ky = toY(y, h, range, pointValue(key, channel));

            boolean isDraggingKey = drag == Drag.VALUE && dragKey == key && dragChannel == channel;
            boolean isSelected = selectedKey == key && (selectedChannel == null || selectedChannel == channel);
            boolean isHoveredKey = hoveredTarget != null && hoveredTarget.key == key
                && hoveredTarget.drag == Drag.VALUE && hoveredChannel == channel;
            boolean showHandles = position(channel) && manual(key)
                && (isSelected || dragKey == key || (hoveredTarget != null && hoveredTarget.key == key && hoveredChannel == channel));

            if (showHandles) {
                if (i > 0) {
                    boolean hHover = hoveredTarget != null && hoveredTarget.key == key
                        && hoveredTarget.drag == Drag.IN && hoveredChannel == channel;
                    boolean hDrag = drag == Drag.IN && dragKey == key && dragChannel == channel;
                    drawHandle(draw, kx, ky, curveX, w, y, h, range,
                        lerp(keys.get(i - 1).getTime(), key.getTime(), 2f / 3f),
                        handleComponent(key, channel, false), hHover, hDrag);
                }
                if (i + 1 < keys.size()) {
                    boolean hHover = hoveredTarget != null && hoveredTarget.key == key
                        && hoveredTarget.drag == Drag.OUT && hoveredChannel == channel;
                    boolean hDrag = drag == Drag.OUT && dragKey == key && dragChannel == channel;
                    drawHandle(draw, kx, ky, curveX, w, y, h, range,
                        lerp(key.getTime(), keys.get(i + 1).getTime(), 1f / 3f),
                        handleComponent(key, channel, true), hHover, hDrag);
                }
            }

            if (isDraggingKey) {
                draw.addCircleFilled(kx, ky, 5.5f, COL_DRAG_DOT);
                draw.addCircle(kx, ky, 5.5f, COL_WHITE, 0, 1.8f);
            } else if (isSelected) {
                draw.addCircleFilled(kx, ky, 5.2f, chColor);
                draw.addCircle(kx, ky, 5.2f, COL_WHITE, 0, 1.8f);
            } else if (isHoveredKey) {
                draw.addCircleFilled(kx, ky, 5.0f, chColor);
                draw.addCircle(kx, ky, 5.8f, 0xCCFFFFFF, 0, 1.2f);
            } else {
                draw.addCircleFilled(kx, ky, 3.8f, chColor);
                draw.addCircle(kx, ky, 3.8f, COL_KEY_OUTLINE, 0, 1.0f);
            }
        }

        // 4. 播放头竖线与曲线交点标记
        float playValue = valueAt(sampler, channel, playhead);
        if (playhead >= viewStart && playhead <= viewStart + viewSpan) {
            float playX = toX(curveX, w, playhead);
            float playY = toY(y, h, range, playValue);
            draw.addLine(playX, y, playX, y + h, COL_PLAYHEAD, 1f);
            draw.addCircleFilled(playX, playY, 3.2f, chColor);
            draw.addCircle(playX, playY, 3.6f, COL_WHITE, 0, 1.1f);
        }

        // 5. 通道名与当前播放头数值徽章
        drawChannelBadge(draw, curveX, y, chColor, channel.label(), playValue);
        draw.popClipRect();
    }

    private void drawValueGrid(ImDrawList draw, float plotX, float gutterW, float curveX,
                               float y, float w, float h, Range range) {
        float span = range.max - range.min;
        if (span <= 1e-6f || !Float.isFinite(span)) return;

        // 零线优先绘制为略亮参考线
        if (range.min <= 0f && range.max >= 0f) {
            float zeroY = toY(y, h, range, 0f);
            draw.addLine(curveX, zeroY, curveX + w, zeroY, COL_GRID_ZERO, 1f);
        }

        float lineHeight = ImGui.getTextLineHeight();
        if (h < 46f) {
            // 极窄泳道（如 All 模式下小窗口）：仅画中线，并在高度允许时标出上下极值
            float midVal = (range.min + range.max) * 0.5f;
            float midY = toY(y, h, range, midVal);
            draw.addLine(curveX, midY, curveX + w, midY, COL_GRID_MINOR, 1f);
            if (gutterW > 0f && h >= lineHeight * 1.8f) {
                drawAxisTickText(draw, plotX, gutterW, y + 1f, formatAxisValue(range.max, span));
                drawAxisTickText(draw, plotX, gutterW, y + h - lineHeight - 1f, formatAxisValue(range.min, span));
            }
            return;
        }

        int targetDivisions = h >= 96f ? 4 : 2;
        float step = chooseNiceStep(span, targetDivisions);
        if (step <= 0f || !Float.isFinite(step)) return;

        float firstTick = (float) Math.ceil(range.min / step) * step;
        float lastLabelBottom = y - 100f;
        for (float val = firstTick; val <= range.max + step * 0.01f; val += step) {
            float ty = toY(y, h, range, val);
            if (ty < y + 1f || ty > y + h - 1f) continue;

            boolean isZero = Math.abs(val) < step * 0.001f;
            if (!isZero) {
                draw.addLine(curveX, ty, curveX + w, ty, COL_GRID_MAJOR, 1f);
            }
            if (gutterW > 0f) {
                float textY = Math.clamp(ty - lineHeight * 0.5f, y + 1f, y + h - lineHeight - 1f);
                if (textY >= lastLabelBottom + 2f || Math.abs(textY - lastLabelBottom) > lineHeight) {
                    drawAxisTickText(draw, plotX, gutterW, textY, formatAxisValue(isZero ? 0f : val, step));
                    lastLabelBottom = textY + lineHeight;
                }
            }
        }
    }

    private static void drawAxisTickText(ImDrawList draw, float plotX, float gutterW, float textY, String text) {
        ImVec2 size = ImGui.calcTextSize(text);
        float textX = Math.max(plotX + 2f, plotX + gutterW - size.x - 5f);
        draw.addText(textX, textY, COL_TEXT_TICK, text);
    }

    private static void drawChannelBadge(ImDrawList draw, float curveX, float y,
                                         int chColor, String label, float playValue) {
        String valueText = formatReadoutValue(playValue);
        String combined = label + "  " + valueText;
        ImVec2 labelSize = ImGui.calcTextSize(label);
        ImVec2 totalSize = ImGui.calcTextSize(combined);

        float bx = curveX + 6f;
        float by = y + 3f;
        float padX = 5f;
        float padY = 2f;
        float accentW = 3f;
        float bw = accentW + padX + totalSize.x + padX;
        float bh = totalSize.y + padY * 2f;

        draw.addRectFilled(bx, by, bx + bw, by + bh, COL_BADGE_BG, 2f);
        draw.addRectFilled(bx, by, bx + accentW, by + bh, chColor, 1f);
        float textX = bx + accentW + padX;
        float textY = by + padY;
        draw.addText(textX, textY, COL_TEXT_LABEL, label);
        draw.addText(textX + labelSize.x, textY, COL_TEXT_VALUE, "  " + valueText);
    }

    private void drawHandle(ImDrawList draw, float kx, float ky, float x, float w, float y, float h,
                            Range range, float time, float value, boolean hovered, boolean dragging) {
        float hx = toX(x, w, time);
        float hy = toY(y, h, range, value);
        draw.addLine(kx, ky, hx, hy, dragging ? COL_WHITE : COL_HANDLE_LINE, dragging ? 1.5f : 1.1f);
        if (dragging) {
            draw.addCircleFilled(hx, hy, 4.5f, COL_DRAG_DOT);
            draw.addCircle(hx, hy, 4.5f, COL_WHITE, 0, 1.5f);
        } else if (hovered) {
            draw.addCircleFilled(hx, hy, 4.2f, COL_HANDLE_DOT);
            draw.addCircle(hx, hy, 4.2f, COL_WHITE, 0, 1.3f);
        } else {
            draw.addCircleFilled(hx, hy, 3.2f, COL_BG_PLOT);
            draw.addCircle(hx, hy, 3.5f, COL_HANDLE_DOT, 0, 1.5f);
        }
    }

    private void drawDragReadout(ImDrawList draw, float plotX, float plotY, float plotW, float plotH,
                                 CameraKeyframe key, CameraCurveChannels channel, Drag kind, float value) {
        String tag = switch (kind) {
            case IN -> channel.label() + " In";
            case OUT -> channel.label() + " Out";
            default -> channel.label();
        };
        String text = String.format(Locale.ROOT, "%s  T %.2fs / V %s", tag, key.getTime(), formatReadoutValue(value));
        ImVec2 textSize = ImGui.calcTextSize(text);

        float accentW = 3f;
        float padX = 6f;
        float padY = 3f;
        float bw = accentW + padX + textSize.x + padX;
        float bh = textSize.y + padY * 2f;

        float bx = Math.clamp(ImGui.getMousePosX() + 12f, plotX + 4f, Math.max(plotX + 4f, plotX + plotW - bw - 4f));
        float by = Math.clamp(ImGui.getMousePosY() - bh - 10f, plotY + 4f, Math.max(plotY + 4f, plotY + plotH - bh - 4f));

        draw.addRectFilled(bx, by, bx + bw, by + bh, COL_READOUT_BG, 3f);
        draw.addRect(bx, by, bx + bw, by + bh, COL_READOUT_BORDER, 3f);
        draw.addRectFilled(bx, by, bx + accentW, by + bh, color(channel), 1f);
        draw.addText(bx + accentW + padX, by + padY, COL_WHITE, text);
    }

    private void interact(TimelineCommandHistory history, TimelineModel model, TimelineTrack track,
                          TimelineCameraPathManager sampler, List<CameraKeyframe> keys,
                          float x, float y, float w, float laneH, int lanes, int samples) {
        float mouseX = ImGui.getMousePosX();
        float mouseY = ImGui.getMousePosY();
        if (drag != Drag.NONE && dragChannel != null && ImGui.isMouseDown(ImGuiMouseButton.Left)) {
            int dragLane = channelIndex == 0 ? dragChannel.ordinal() : 0;
            float dragTop = y + dragLane * laneH;
            Range dragRange = range(sampler, keys, dragChannel, Math.min(samples, 128));
            float usableH = Math.max(1f, laneH - LANE_PAD_Y * 2f);
            dragValue = dragRange.max - ((mouseY - dragTop - LANE_PAD_Y) / usableH) * (dragRange.max - dragRange.min);
            return;
        }

        if (mouseX < x || mouseX > x + w || mouseY < y || mouseY > y + laneH * lanes) {
            hoveredTarget = null;
            hoveredChannel = null;
            return;
        }

        int lane = (int) ((mouseY - y) / laneH);
        if (lane < 0 || lane >= lanes) {
            hoveredTarget = null;
            hoveredChannel = null;
            return;
        }

        CameraCurveChannels channel = channelIndex == 0 ? CHANNELS[lane] : CHANNELS[channelIndex - 1];
        float top = y + lane * laneH;
        Range range = range(sampler, keys, channel, Math.min(samples, 128));
        Target target = pick(keys, channel, x, top, w, laneH, range, mouseX, mouseY);
        hoveredTarget = target;
        hoveredChannel = target != null ? channel : null;

        if (!ImGui.isMouseClicked(ImGuiMouseButton.Left) || drag != Drag.NONE) return;
        if (track.isLocked()) return;

        if (ImGui.isMouseDoubleClicked(ImGuiMouseButton.Left)) {
            if (target != null && target.drag == Drag.VALUE) {
                if (selectedKey == target.key) {
                    selectedKey = null;
                    selectedChannel = null;
                }
                remove(history, model, track, target.key);
            } else if (target == null) {
                add(history, model, track, sampler, viewStart + (mouseX - x) / w * viewSpan);
            }
            return;
        }

        if (target == null) {
            selectedKey = null;
            selectedChannel = null;
            return;
        }

        selectedKey = target.key;
        selectedChannel = channel;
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
        double bestDistance = 9.0;
        for (int i = 0; i < keys.size(); i++) {
            CameraKeyframe key = keys.get(i);
            double keyDistance = Math.hypot(mouseX - toX(x, w, key.getTime()), mouseY - toY(y, h, range, pointValue(key, channel)));
            if (keyDistance <= bestDistance) {
                best = new Target(key, Drag.VALUE, pointValue(key, channel));
                bestDistance = keyDistance;
            }

            // 仅在关键帧已选中或处于拖拽状态时允许拾取贝塞尔手柄，与视觉显示一致
            boolean handlesVisible = position(channel) && manual(key)
                && (key == selectedKey || key == dragKey);
            if (!handlesVisible) continue;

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

    private void add(TimelineCommandHistory history, TimelineModel model, TimelineTrack track,
                     TimelineCameraPathManager sampler, float time) {
        time = Math.max(0f, Math.min(model.getDuration(), time));
        CameraKeyframe key = new CameraKeyframe(String.format(Locale.ROOT, "KF %.2f", time), time);
        sampler.sample(time).ifPresent(sample -> {
            key.setPosition(new Vector3f((float) sample.position().x, (float) sample.position().y, (float) sample.position().z));
            key.setRotation(new Vector3f(sample.pitch(), sample.yaw(), sample.roll()));
            key.setFov(sample.fov());
        });
        CustomPathClip path = track.findCustomPathClipAt(time);
        if (path != null) history.executeCommand(new AddCameraPathKeyframeCommand(model, path, key));
        else history.executeCommand(new AddAutomationKeyframeCommand(model, track, key));
        selectedKey = key;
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

    private Range range(TimelineCameraPathManager sampler, List<CameraKeyframe> keys,
                        CameraCurveChannels channel, int rangeSamples) {
        float min = Float.POSITIVE_INFINITY;
        float max = Float.NEGATIVE_INFINITY;
        float viewEnd = viewStart + viewSpan;
        int steps = Math.max(MIN_SAMPLES, rangeSamples);
        for (int i = 0; i <= steps; i++) {
            float value = valueAt(sampler, channel, viewStart + viewSpan * i / steps);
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
        float pad = (max - min) * 0.12f;
        return new Range(min - pad, max + pad);
    }

    /** 根据绘图区宽度自适应计算曲线采样点数（约每 3px 一个点，限制在 48~512）。 */
    static int sampleCount(float plotWidthPx) {
        if (!Float.isFinite(plotWidthPx) || plotWidthPx <= 0f) {
            return MIN_SAMPLES;
        }
        int adaptive = (int) Math.ceil(plotWidthPx / SAMPLE_STEP_PX);
        return Math.clamp(adaptive, MIN_SAMPLES, MAX_SAMPLES);
    }

    /** 为时间轴或纵轴挑选 1 / 2 / 5 × 10^n 风格的整洁刻度步长。 */
    static float chooseNiceStep(float span, int targetDivisions) {
        if (!Float.isFinite(span) || span <= 0f) {
            return 1f;
        }
        float raw = span / Math.max(1, targetDivisions);
        double exponent = Math.floor(Math.log10(raw));
        double magnitude = Math.pow(10.0, exponent);
        double normalized = raw / magnitude;
        double nice;
        if (normalized <= 1.5) {
            nice = 1.0;
        } else if (normalized <= 3.0) {
            nice = 2.0;
        } else if (normalized <= 7.0) {
            nice = 5.0;
        } else {
            nice = 10.0;
        }
        return (float) (nice * magnitude);
    }

    static String formatAxisValue(float value, float step) {
        if (Math.abs(value) < 1e-4f) {
            return "0";
        }
        if (step >= 1f && Math.abs(value - Math.rint(value)) < 1e-3f) {
            return String.format(Locale.ROOT, "%.0f", value);
        }
        if (step >= 0.1f) {
            return String.format(Locale.ROOT, "%.1f", value);
        }
        return String.format(Locale.ROOT, "%.2f", value);
    }

    static String formatTimeTick(float seconds, float majorStep) {
        if (Math.abs(seconds) < 1e-4f) {
            return "0s";
        }
        if (majorStep >= 1f && Math.abs(seconds - Math.rint(seconds)) < 1e-3f) {
            return String.format(Locale.ROOT, "%.0fs", seconds);
        }
        if (majorStep >= 0.1f) {
            return String.format(Locale.ROOT, "%.1fs", seconds);
        }
        return String.format(Locale.ROOT, "%.2fs", seconds);
    }

    private static String formatReadoutValue(float value) {
        if (Math.abs(value) < 1e-4f) {
            return "0.00";
        }
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private static float valueAt(TimelineCameraPathManager sampler, CameraCurveChannels channel, float time) {
        return sampler.sample(time).map(channel::read).orElse(0f);
    }

    private float toX(float x, float w, float time) {
        return x + w * ((time - viewStart) / viewSpan);
    }

    private static float toY(float y, float h, Range range, float value) {
        float usable = Math.max(1f, h - LANE_PAD_Y * 2f);
        return y + (1f - (value - range.min) / (range.max - range.min)) * usable + LANE_PAD_Y;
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
