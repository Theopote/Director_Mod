package com.director.ui.timeline.ui;

import com.director.export.video.VideoExportManager;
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
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.commands.AddAutomationKeyframeCommand;
import com.director.ui.timeline.commands.AddCameraPathKeyframeCommand;
import com.director.ui.timeline.commands.ApplyCameraKeyframeEasingCommand;
import com.director.ui.timeline.commands.BatchSetCameraKeyframeChannelCommand;
import com.director.ui.timeline.commands.ChangeBezierHandleCommand;
import com.director.ui.timeline.commands.RemoveAutomationKeyframeCommand;
import com.director.ui.timeline.commands.RemoveCameraPathKeyframeCommand;
import com.director.ui.timeline.commands.SetCameraKeyframeChannelCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.ImGuiIO;
import imgui.ImVec2;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiMouseButton;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Curve view of the active camera track. The line is sampled from {@link TimelineCameraPathManager},
 * so position bezier already matches playback. Supports adaptive grids, multi-select marquee,
 * per-channel visibility/lock toggles, independent zoom/pan, and right-click easing presets.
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
    private static final float MIN_TIME_SPAN = 0.05f;
    private static final float MAX_TIME_SPAN = 3600.0f;
    private static final float MARQUEE_THRESHOLD_PX = 4.0f;
    private static final String EASING_POPUP_ID = "##cameraGraphEasingPopup";

    // ImGui ABGR 配色
    private static final int COL_BG_PLOT = 0xFF1A1D22;
    private static final int COL_BG_PLOT_ALT = 0xFF1F232A;
    private static final int COL_BG_GAP = 0x660B0D11;
    private static final int COL_BG_GUTTER = 0xFF14171C;
    private static final int COL_BG_GUTTER_ALT = 0xFF181C22;
    private static final int COL_BG_RULER = 0xFF171A20;
    private static final int COL_GRID_MINOR = 0xFF20242C;
    private static final int COL_GRID_MAJOR = 0xFF292F3B;
    private static final int COL_GRID_ZERO = 0xFF3E4759;
    private static final int COL_LANE_SEP = 0xFF2E3543;
    private static final int COL_LANE_GROUP_SEP = 0xFF3E485B;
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
    private static final int COL_MARQUEE_FILL = 0x30FF8C5B;
    private static final int COL_MARQUEE_BORDER = 0xCCFFA87A;
    private static final int COL_BTN_ACTIVE = UITheme.imCol32(66, 120, 204, 255);
    private static final int COL_BTN_ACTIVE_HOVER = UITheme.imCol32(84, 140, 224, 255);

    private enum Drag { NONE, VALUE, IN, OUT, MARQUEE, PAN }

    private int channelIndex;
    private final String[] channelLabels = buildInitialChannelLabels();
    private final EnumSet<CameraCurveChannels> hiddenChannels = EnumSet.noneOf(CameraCurveChannels.class);

    private static String[] buildInitialChannelLabels() {
        String[] labels = new String[CHANNELS.length + 1];
        labels[0] = "All";
        for (int i = 0; i < CHANNELS.length; i++) {
            labels[i + 1] = CHANNELS[i].label();
        }
        return labels;
    }
    private final EnumSet<CameraCurveChannels> lockedChannels = EnumSet.noneOf(CameraCurveChannels.class);

    private Drag drag = Drag.NONE;
    private CameraKeyframe dragKey;
    private CameraCurveChannels dragChannel;
    private float dragStartValue;
    private float dragValue;
    private float dragLastMouseY;
    private Range dragLockedRange;
    private long gapHintUntilNanos;

    private final Set<CameraKeyframe> selectedKeys = new LinkedHashSet<>();
    private CameraCurveChannels selectedChannel;
    private Target hoveredTarget;
    private CameraCurveChannels hoveredChannel;
    private CameraCurveChannels hoveredLaneChannel;

    // 框选状态
    private float marqueeStartX;
    private float marqueeStartY;
    private float marqueeCurX;
    private float marqueeCurY;
    private boolean marqueeActive;
    private boolean marqueeAdditive;

    // 独立视图缩放/平移状态
    private boolean hasCustomTimeView;
    private float customViewStart;
    private float customViewSpan = 1f;
    private final EnumMap<CameraCurveChannels, Range> customRanges = new EnumMap<>(CameraCurveChannels.class);
    private float panLastMouseX;
    private float panLastMouseY;
    private CameraCurveChannels panChannel;

    // 右键缓动菜单上下文
    private CameraKeyframe contextMenuKey;
    private CameraCurveChannels contextMenuChannel;

    private float viewStart;
    private float viewSpan = 1f;

    // 轨道/工程切换追踪与采样缓存（避免每帧重建采样器与跨片段错误连线）
    private TimelineModel lastRenderedModel;
    private TimelineTrack lastRenderedTrack;
    private long cachedSamplerEditRevision = Long.MIN_VALUE;
    private boolean cachedSamplerWasDragging;
    private GraphSampler cachedSampler;
    private final EnumMap<CameraCurveChannels, Range> cachedAutoRanges = new EnumMap<>(CameraCurveChannels.class);
    private float cachedAutoRangeStart = Float.NaN;
    private float cachedAutoRangeSpan = Float.NaN;

    /**
     * 按 CustomPathClip 隔离的曲线采样器：每个 CustomPathClip 独立采样（遵守 fovOverride），
     * 片段间隙不强行跨片段连线；支持拖拽期间对临时关键帧副本实时变形预览而不污染原数据。
     */
    public static final class GraphSampler {
        private record ClipSegment(CustomPathClip clip, TimelineCameraPathManager manager) {}
        private final List<ClipSegment> clipSegments;
        private final float[] mergedStarts;
        private final float[] mergedEnds;
        private final TimelineCameraPathManager automationManager;

        public GraphSampler(TimelineTrack track, java.util.Map<CameraKeyframe, CameraKeyframe> previewOverrides) {
            List<ClipSegment> segments = new ArrayList<>();
            if (track != null) {
                for (var pathClip : track.getCameraPathClips()) {
                    if (pathClip instanceof CustomPathClip custom && custom.isEnabled() && custom.hasKeyframes()) {
                        var mgr = new TimelineCameraPathManager();
                        mgr.setDefaultInterpolation(track.getCameraDefaultInterpolation());
                        mgr.setUniformArcLength(custom.getSpeedMode() == CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH);
                        List<CameraKeyframe> frames = new ArrayList<>(custom.getKeyframes().size());
                        for (CameraKeyframe k : custom.getKeyframes()) {
                            frames.add(previewOverrides != null && previewOverrides.containsKey(k)
                                    ? previewOverrides.get(k) : k);
                        }
                        mgr.setKeyframes(frames);
                        segments.add(new ClipSegment(custom, mgr));
                    }
                }
            }
            segments.sort(java.util.Comparator.comparingDouble(s -> s.clip.getStartTime()));
            this.clipSegments = segments;
            if (segments.isEmpty()) {
                this.mergedStarts = new float[0];
                this.mergedEnds = new float[0];
            } else {
                List<float[]> merged = new ArrayList<>(segments.size());
                for (ClipSegment seg : segments) {
                    float s = seg.clip.getStartTime();
                    float e = seg.clip.getEndTime();
                    if (!merged.isEmpty() && s <= merged.getLast()[1]) {
                        merged.getLast()[1] = Math.max(merged.getLast()[1], e);
                    } else {
                        merged.add(new float[]{s, e});
                    }
                }
                this.mergedStarts = new float[merged.size()];
                this.mergedEnds = new float[merged.size()];
                for (int i = 0; i < merged.size(); i++) {
                    this.mergedStarts[i] = merged.get(i)[0];
                    this.mergedEnds[i] = merged.get(i)[1];
                }
            }

            List<CameraKeyframe> autoKeys = new ArrayList<>();
            if (track != null) {
                for (var sel : track.getAutomationKeyframes()) {
                    if (sel instanceof CameraKeyframe ck) {
                        autoKeys.add(previewOverrides != null && previewOverrides.containsKey(ck)
                                ? previewOverrides.get(ck) : ck);
                    }
                }
            }
            if (!autoKeys.isEmpty()) {
                var mgr = new TimelineCameraPathManager();
                mgr.setDefaultInterpolation(track.getCameraDefaultInterpolation());
                mgr.setKeyframes(autoKeys);
                this.automationManager = mgr;
            } else {
                this.automationManager = null;
            }
        }

        public java.util.Optional<com.director.timeline.playback.camera.CameraSample> sample(float time) {
            for (ClipSegment seg : clipSegments) {
                if (time >= seg.clip.getStartTime() - 1e-4f && time <= seg.clip.getEndTime() + 1e-4f) {
                    var opt = seg.manager.sample(time);
                    if (opt.isPresent() && seg.clip.hasFovOverride()) {
                        var s = opt.get();
                        return java.util.Optional.of(new com.director.timeline.playback.camera.CameraSample(
                                s.position(), s.yaw(), s.pitch(), s.roll(), seg.clip.getFovOverride(),
                                s.nearPlane(), s.farPlane(), s.depthOfFieldEnabled(), s.focusDistance(), s.aperture()));
                    }
                    return opt;
                }
            }
            if (automationManager != null) {
                return automationManager.sample(time);
            }
            return java.util.Optional.empty();
        }

        public boolean hasActiveCurveAt(float time) {
            for (ClipSegment seg : clipSegments) {
                if (time >= seg.clip.getStartTime() - 1e-4f && time <= seg.clip.getEndTime() + 1e-4f) {
                    return true;
                }
            }
            return automationManager != null;
        }

        public boolean hasGapShading() {
            return !clipSegments.isEmpty() && automationManager == null;
        }

        public int mergedIntervalCount() {
            return mergedStarts.length;
        }

        public float mergedStart(int i) {
            return mergedStarts[i];
        }

        public float mergedEnd(int i) {
            return mergedEnds[i];
        }
    }

    private void clearSamplerCache() {
        cachedSampler = null;
        cachedSamplerEditRevision = Long.MIN_VALUE;
        cachedSamplerWasDragging = false;
        cachedAutoRanges.clear();
        cachedAutoRangeStart = Float.NaN;
        cachedAutoRangeSpan = Float.NaN;
    }

    private GraphSampler resolveSampler(TimelineModel model, TimelineTrack track) {
        boolean liveDrag = (drag == Drag.VALUE || drag == Drag.IN || drag == Drag.OUT)
                && dragKey != null && dragChannel != null && Float.isFinite(dragValue);
        long rev = model.getEditRevision();
        if (!liveDrag && !cachedSamplerWasDragging && cachedSampler != null
                && cachedSamplerEditRevision == rev && lastRenderedTrack == track && lastRenderedModel == model) {
            return cachedSampler;
        }
        java.util.Map<CameraKeyframe, CameraKeyframe> overrides = null;
        if (liveDrag) {
            overrides = new java.util.IdentityHashMap<>();
            if (drag == Drag.VALUE) {
                float delta = dragValue - dragStartValue;
                if (selectedKeys.size() > 1 && selectedKeys.contains(dragKey)) {
                    for (CameraKeyframe k : selectedKeys) {
                        CameraKeyframe copy = k.copy();
                        dragChannel.write(copy, dragChannel.read(k) + delta);
                        overrides.put(k, copy);
                    }
                } else {
                    CameraKeyframe copy = dragKey.copy();
                    dragChannel.write(copy, dragValue);
                    overrides.put(dragKey, copy);
                }
            } else {
                CameraKeyframe copy = dragKey.copy();
                Vector3f in = new Vector3f(dragKey.getBezierInHandle());
                Vector3f out = new Vector3f(dragKey.getBezierOutHandle());
                float rel = dragValue - dragChannel.read(dragKey);
                if (drag == Drag.OUT) {
                    setComponent(out, dragChannel, rel);
                    if (copy.getHandleMode() == CameraKeyframe.HandleMode.ALIGNED) in.set(out).negate();
                } else {
                    setComponent(in, dragChannel, rel);
                    if (copy.getHandleMode() == CameraKeyframe.HandleMode.ALIGNED) out.set(in).negate();
                }
                copy.setBezierInHandle(in);
                copy.setBezierOutHandle(out);
                overrides.put(dragKey, copy);
            }
        }
        cachedSampler = new GraphSampler(track, overrides);
        cachedSamplerEditRevision = rev;
        cachedSamplerWasDragging = liveDrag;
        if (liveDrag) {
            cachedAutoRanges.clear();
        }
        return cachedSampler;
    }

    private void cancelEditDrag() {
        if (drag != Drag.PAN) {
            drag = Drag.NONE;
        }
        dragKey = null;
        dragChannel = null;
        dragLockedRange = null;
        marqueeActive = false;
    }

    private void cancelAllDrags() {
        drag = Drag.NONE;
        dragKey = null;
        dragChannel = null;
        dragLockedRange = null;
        marqueeActive = false;
        panChannel = null;
    }

    public void render(TimelineModel model, TimelineCommandHistory history, float visibleStart, float visibleEnd) {
        if (model == null || history == null) return;
        boolean exporting = VideoExportManager.getInstance().isExporting();
        if (exporting) {
            cancelEditDrag();
        }

        float externalStart = Math.max(0f, visibleStart);
        float externalSpan = Math.max(MIN_TIME_SPAN, visibleEnd - externalStart);
        if (hasCustomTimeView) {
            viewStart = Math.max(0f, customViewStart);
            viewSpan = Math.clamp(customViewSpan, MIN_TIME_SPAN, MAX_TIME_SPAN);
        } else {
            viewStart = externalStart;
            viewSpan = externalSpan;
        }

        TimelineTrack track = resolveTargetTrack(model);
        if (track != lastRenderedTrack || model != lastRenderedModel) {
            lastRenderedModel = model;
            lastRenderedTrack = track;
            resetView();
            cancelAllDrags();
            selectedKeys.clear();
            selectedChannel = null;
            contextMenuKey = null;
            gapHintUntilNanos = 0L;
            clearSamplerCache();
        }
        if (track == null) {
            cancelAllDrags();
            selectedKeys.clear();
            selectedChannel = null;
            contextMenuKey = null;
            ImGui.textDisabled(DirectorI18n.translate(DirectorLang.Timeline.CAMERA_GRAPH_EMPTY));
            return;
        }

        List<CameraKeyframe> keys = CameraCurveChannels.collect(track);
        syncSelectionFromModel(model, keys);
        selectedKeys.retainAll(keys);
        if (selectedKeys.isEmpty()) {
            selectedChannel = null;
        }
        if (contextMenuKey != null && !keys.contains(contextMenuKey)) {
            contextMenuKey = null;
        }

        renderToolbar(track, keys, model.getDuration(), track.isLocked(), exporting);
        renderChannelToggles();

        List<CameraCurveChannels> activeChannels = resolveVisibleChannels();
        if (activeChannels.isEmpty()) {
            cancelAllDrags();
            ImGui.textDisabled(DirectorI18n.translate("gui.director.camera.graph.all_hidden"));
            return;
        }

        GraphSampler sampler = resolveSampler(model, track);

        float plotX = ImGui.getCursorScreenPosX();
        float plotY = ImGui.getCursorScreenPosY();
        float plotW = Math.max(20f, ImGui.getContentRegionAvailX());
        float plotH = Math.max(20f, ImGui.getContentRegionAvailY());
        ImGui.invisibleButton("##cameraPlot", plotW, plotH);

        float gutterW = plotW >= UITheme.scaled(MIN_PLOT_W_FOR_GUTTER) ? UITheme.scaled(AXIS_GUTTER_W) : 0f;
        float rulerH = plotH >= UITheme.scaled(64f)
                ? Math.max(UITheme.scaled(TIME_RULER_H), ImGui.getTextLineHeight() + UITheme.scaled(4f))
                : 0f;
        float curveX = plotX + gutterW;
        float curveY = plotY + rulerH;
        float curveW = Math.max(16f, plotW - gutterW);
        float curveH = Math.max(16f, plotH - rulerH);

        int lanes = activeChannels.size();
        float laneH = curveH / lanes;
        int samples = sampleCount(curveW);

        // 先处理视图快捷键、缩放平移与交互，保证本帧即呈现最新状态
        boolean plotHovered = ImGui.isItemHovered();
        if (plotHovered) {
            float my = ImGui.getMousePosY();
            int hLane = (int) ((my - curveY) / laneH);
            hoveredLaneChannel = (my >= curveY && hLane >= 0 && hLane < lanes) ? activeChannels.get(hLane) : null;
        } else {
            hoveredLaneChannel = null;
        }
        handleViewNavigation(plotHovered, model, keys, model.getDuration(), sampler, activeChannels, curveX, curveY, curveW, laneH, samples);
        if (!exporting && !track.isLocked() && !selectedKeys.isEmpty()
                && (plotHovered || ImGui.isWindowFocused()) && !ImGui.getIO().getWantTextInput()
                && (selectedChannel == null || !lockedChannels.contains(selectedChannel))
                && ImGui.isKeyPressed(GLFW.GLFW_KEY_DELETE)) {
            List<CameraKeyframe> toDelete = new ArrayList<>(selectedKeys);
            selectedKeys.clear();
            selectedChannel = null;
            removeBatch(history, model, track, toDelete);
            syncSelectionToModel(model);
            clearSamplerCache();
        }
        if (!exporting && (plotHovered || drag != Drag.NONE)) {
            interact(history, model, track, sampler, keys, activeChannels, curveX, curveY, curveW, laneH, samples);
            if ((drag == Drag.VALUE || drag == Drag.IN || drag == Drag.OUT) && dragKey != null) {
                sampler = resolveSampler(model, track);
            }
        } else if (exporting || (!plotHovered && drag == Drag.NONE)) {
            hoveredTarget = null;
            hoveredChannel = null;
        }

        // 若视图操作修改了自定义时间范围，立即同步本帧渲染范围
        if (hasCustomTimeView) {
            viewStart = Math.max(0f, customViewStart);
            viewSpan = Math.clamp(customViewSpan, MIN_TIME_SPAN, MAX_TIME_SPAN);
        } else {
            viewStart = externalStart;
            viewSpan = externalSpan;
        }

        ImDrawList draw = ImGui.getWindowDrawList();
        draw.pushClipRect(plotX, plotY, plotX + plotW, plotY + plotH, true);
        try {
            draw.addRectFilled(plotX, plotY, plotX + plotW, plotY + plotH, COL_BG_PLOT);
            if (gutterW > 0f) {
                draw.addRectFilled(plotX, curveY, curveX, plotY + plotH, COL_BG_GUTTER);
            }
            // 微对比交替泳道底色 + 悬停/拖拽聚焦底光
            for (int lane = 0; lane < lanes; lane++) {
                CameraCurveChannels channel = activeChannels.get(lane);
                float laneTop = curveY + lane * laneH;
                float laneBottom = laneTop + laneH;
                if ((lane & 1) == 1) {
                    draw.addRectFilled(curveX, laneTop, plotX + plotW, laneBottom, COL_BG_PLOT_ALT);
                    if (gutterW > 0f) {
                        draw.addRectFilled(plotX, laneTop, curveX, laneBottom, COL_BG_GUTTER_ALT);
                    }
                }
                boolean focusedLane = ((drag == Drag.VALUE || drag == Drag.IN || drag == Drag.OUT) && dragChannel == channel)
                        || (drag == Drag.NONE && hoveredLaneChannel == channel);
                if (focusedLane) {
                    draw.addRectFilled(plotX, laneTop, plotX + plotW, laneBottom, dimAlpha(color(channel), 0.06f));
                    draw.addRectFilled(plotX, laneTop, plotX + UITheme.scaled(2.5f), laneBottom, dimAlpha(color(channel), 0.85f));
                }
            }
            if (rulerH > 0f) {
                draw.addRectFilled(plotX, plotY, plotX + plotW, curveY, COL_BG_RULER);
                draw.addLine(plotX, curveY, plotX + plotW, curveY, COL_LANE_SEP, 1f);
            }

            drawTimeGrid(draw, curveX, plotY, curveY, curveW, curveH, rulerH);

            if (gutterW > 0f) {
                draw.addLine(curveX, plotY, curveX, plotY + plotH, COL_LANE_SEP, 1f);
            }

            float playhead = model.getCurrentTime();
            for (int lane = 0; lane < lanes; lane++) {
                CameraCurveChannels channel = activeChannels.get(lane);
                float laneTop = curveY + lane * laneH;
                if (lane > 0) {
                    boolean groupBreak = channelGroup(activeChannels.get(lane - 1)) != channelGroup(channel);
                    draw.addLine(plotX, laneTop, plotX + plotW, laneTop,
                            groupBreak ? COL_LANE_GROUP_SEP : COL_LANE_SEP,
                            groupBreak ? UITheme.scaled(2.0f) : 1f);
                }
                drawLane(draw, track, sampler, keys, channel, plotX, gutterW, curveX, laneTop, curveW, laneH, playhead, samples);
            }

            if (rulerH > 0f && playhead >= viewStart && playhead <= viewStart + viewSpan) {
                float playX = toX(curveX, curveW, playhead);
                float triHalfW = UITheme.scaled(4f);
                float triH = UITheme.scaled(7f);
                draw.addTriangleFilled(
                    playX - triHalfW, curveY - triH,
                    playX + triHalfW, curveY - triH,
                    playX, curveY,
                    COL_WHITE
                );
            }

            // 框选矩形
            if (drag == Drag.MARQUEE && marqueeActive) {
                float x1 = Math.min(marqueeStartX, marqueeCurX);
                float y1 = Math.min(marqueeStartY, marqueeCurY);
                float x2 = Math.max(marqueeStartX, marqueeCurX);
                float y2 = Math.max(marqueeStartY, marqueeCurY);
                draw.addRectFilled(x1, y1, x2, y2, COL_MARQUEE_FILL, 1.5f);
                draw.addRect(x1, y1, x2, y2, COL_MARQUEE_BORDER, 1.5f);
            }

            // 拖动时的实时"时间 / 数值"浮动读数
            if ((drag == Drag.VALUE || drag == Drag.IN || drag == Drag.OUT) && dragKey != null && dragChannel != null) {
                drawDragReadout(draw, plotX, plotY, plotW, plotH, dragKey, dragChannel, drag, dragValue);
            }
        } finally {
            draw.popClipRect();
        }

        renderEasingContextMenu(history, model, track, keys, exporting);

        if (!exporting && drag != Drag.NONE && drag != Drag.PAN && ImGui.isMouseReleased(ImGuiMouseButton.Left)) {
            if (drag == Drag.MARQUEE) {
                finishMarqueeSelection(model, sampler, keys, activeChannels, curveX, curveY, curveW, laneH, samples);
            } else {
                commit(history, model);
                clearSamplerCache();
            }
        }
        if (drag == Drag.PAN && !ImGui.isMouseDown(ImGuiMouseButton.Middle)) {
            drag = Drag.NONE;
            panChannel = null;
        }
    }

    private void renderToolbar(TimelineTrack track, List<CameraKeyframe> keys, float duration, boolean trackLocked, boolean exporting) {
        channelLabels[0] = DirectorI18n.translate(DirectorLang.Timeline.CAMERA_GRAPH_ALL);
        channelIndex = Math.clamp(channelIndex, 0, channelLabels.length - 1);

        // 目标摄像机轨道徽章
        String trackName = (track.getName() != null && !track.getName().isBlank()) ? track.getName() : "Camera";
        boolean isActiveTrack = track == TimelineCameraController.getInstance().getActiveCameraTrack();
        if (isActiveTrack) {
            UITheme.colored(UITheme.Semantic.INFO, Icons.VIDEO + " " + trackName);
        } else {
            ImGui.textDisabled(Icons.VIDEO + " " + trackName + DirectorI18n.translate("gui.director.camera.graph.track_inactive_suffix"));
        }

        ImGui.sameLine();
        ImGui.setNextItemWidth(UITheme.scaled(96f));
        if (ImGui.beginCombo("##cameraChannel", channelLabels[channelIndex])) {
            try {
                for (int i = 0; i < channelLabels.length; i++) {
                    if (ImGui.selectable(channelLabels[i], i == channelIndex)) {
                        channelIndex = i;
                        if (i > 0) {
                            hiddenChannels.remove(CHANNELS[i - 1]);
                        }
                    }
                }
            } finally {
                ImGui.endCombo();
            }
        }

        // 快捷分组按钮：全部 / 位置 / 旋转 / FOV
        ImGui.sameLine();
        renderGroupButton(DirectorI18n.translate("gui.director.camera.graph.group_all") + "##grpAll",
                channelIndex == 0 && hiddenChannels.isEmpty(), () -> {
                    channelIndex = 0;
                    hiddenChannels.clear();
                });
        ImGui.sameLine(0f, UITheme.scaled(2f));
        renderGroupButton(DirectorI18n.translate("gui.director.camera.graph.group_pos") + "##grpPos",
                isGroupOnlyVisible(0), () -> showOnlyGroup(0));
        ImGui.sameLine(0f, UITheme.scaled(2f));
        renderGroupButton(DirectorI18n.translate("gui.director.camera.graph.group_rot") + "##grpRot",
                isGroupOnlyVisible(1), () -> showOnlyGroup(1));
        ImGui.sameLine(0f, UITheme.scaled(2f));
        renderGroupButton(DirectorI18n.translate("gui.director.camera.graph.group_fov") + "##grpFov",
                isGroupOnlyVisible(2), () -> showOnlyGroup(2));

        ImGui.sameLine();
        if (ImGui.smallButton(DirectorI18n.translate("gui.director.camera.graph.fit_btn") + "##graphFit")) {
            fitAllView(keys, duration);
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(DirectorI18n.translate("gui.director.camera.graph.fit_tooltip"));
        }

        ImGui.sameLine();
        boolean viewDetached = hasCustomTimeView || !customRanges.isEmpty();
        if (viewDetached) {
            ImGui.pushStyleColor(ImGuiCol.Button, COL_BTN_ACTIVE);
            ImGui.pushStyleColor(ImGuiCol.ButtonHovered, COL_BTN_ACTIVE_HOVER);
        }
        try {
            if (ImGui.smallButton(DirectorI18n.translate("gui.director.camera.graph.reset_btn") + "##graphReset")) {
                resetView();
            }
        } finally {
            if (viewDetached) {
                ImGui.popStyleColor(2);
            }
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(DirectorI18n.translate("gui.director.camera.graph.reset_tooltip"));
        }

        if (exporting) {
            ImGui.sameLine();
            ImGui.textDisabled(Icons.LOCK + " " + DirectorI18n.translate("gui.director.camera.graph.export_locked"));
        } else if (trackLocked) {
            ImGui.sameLine();
            ImGui.textDisabled(Icons.LOCK + " " + DirectorI18n.translate("gui.director.camera.graph.track_locked"));
        } else if (System.nanoTime() < gapHintUntilNanos) {
            ImGui.sameLine();
            UITheme.colored(UITheme.Semantic.WARNING, Icons.WARNING + " " + DirectorI18n.translate("gui.director.camera.graph.gap_add_hint"));
        } else if (!selectedKeys.isEmpty()) {
            ImGui.sameLine();
            ImGui.textDisabled(DirectorI18n.translate("gui.director.camera.graph.selected_hint", selectedKeys.size()));
        }
    }

    private static void renderGroupButton(String label, boolean active, Runnable action) {
        if (active) {
            ImGui.pushStyleColor(ImGuiCol.Button, COL_BTN_ACTIVE);
            ImGui.pushStyleColor(ImGuiCol.ButtonHovered, COL_BTN_ACTIVE_HOVER);
        }
        try {
            if (ImGui.smallButton(label)) {
                action.run();
            }
        } finally {
            if (active) {
                ImGui.popStyleColor(2);
            }
        }
    }

    private boolean isGroupOnlyVisible(int group) {
        List<CameraCurveChannels> visible = resolveVisibleChannels();
        if (visible.isEmpty()) return false;
        int expected = 0;
        for (CameraCurveChannels ch : CHANNELS) {
            if (channelGroup(ch) == group) expected++;
        }
        if (visible.size() != expected) return false;
        for (CameraCurveChannels ch : visible) {
            if (channelGroup(ch) != group) return false;
        }
        return true;
    }

    private void showOnlyGroup(int group) {
        channelIndex = 0;
        hiddenChannels.clear();
        for (CameraCurveChannels ch : CHANNELS) {
            if (channelGroup(ch) != group) {
                hiddenChannels.add(ch);
            }
        }
    }

    private static int channelGroup(CameraCurveChannels ch) {
        return switch (ch) {
            case X, Y, Z -> 0;
            case YAW, PITCH, ROLL -> 1;
            case FOV -> 2;
        };
    }

    private void renderChannelToggles() {
        float windowRightX = ImGui.getWindowPosX() + ImGui.getWindowContentRegionMaxX();
        float groupGap = UITheme.scaled(6f);
        float innerGap = UITheme.scaled(1f);
        float framePadX = ImGui.getStyle().getFramePaddingX();
        float iconBtnsW = ImGui.calcTextSize(Icons.VISIBLE).x + ImGui.calcTextSize(Icons.LOCK).x + framePadX * 4f + innerGap * 2f;

        for (int i = 0; i < CHANNELS.length; i++) {
            CameraCurveChannels ch = CHANNELS[i];
            boolean visible = !hiddenChannels.contains(ch);
            boolean locked = lockedChannels.contains(ch);
            float groupW = ImGui.calcTextSize(ch.label()).x + framePadX * 2f + iconBtnsW;
            if (i > 0 && ImGui.getItemRectMaxX() + groupGap + groupW <= windowRightX) {
                ImGui.sameLine(0f, groupGap);
            }

            // 通道名（点击快速切换单通道/全部）
            int labelCol = visible ? color(ch) : 0xFF666C7A;
            ImGui.pushStyleColor(ImGuiCol.Text, labelCol);
            try {
                if (ImGui.smallButton(ch.label() + "##chSolo_" + ch.name())) {
                    int targetIndex = ch.ordinal() + 1;
                    if (channelIndex == targetIndex) {
                        channelIndex = 0;
                    } else {
                        channelIndex = targetIndex;
                        hiddenChannels.remove(ch);
                    }
                }
            } finally {
                ImGui.popStyleColor();
            }

            ImGui.sameLine(0f, innerGap);
            ImGui.pushStyleColor(ImGuiCol.Text, visible ? COL_TEXT_LABEL : 0xFF646A78);
            try {
                if (ImGui.smallButton((visible ? Icons.VISIBLE : Icons.INVISIBLE) + "##chVis_" + ch.name())) {
                    if (visible) {
                        hiddenChannels.add(ch);
                        if (channelIndex == ch.ordinal() + 1) {
                            channelIndex = 0;
                        }
                    } else {
                        hiddenChannels.remove(ch);
                    }
                }
            } finally {
                ImGui.popStyleColor();
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(DirectorI18n.translate(
                        visible ? "gui.director.camera.graph.hide_channel" : "gui.director.camera.graph.show_channel",
                        ch.label()));
            }

            ImGui.sameLine(0f, innerGap);
            ImGui.pushStyleColor(ImGuiCol.Text, locked ? 0xFF66CCFF : 0xFF7B8394);
            try {
                if (ImGui.smallButton((locked ? Icons.LOCK : Icons.UNLOCK) + "##chLock_" + ch.name())) {
                    if (locked) {
                        lockedChannels.remove(ch);
                    } else {
                        lockedChannels.add(ch);
                    }
                }
            } finally {
                ImGui.popStyleColor();
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(DirectorI18n.translate(
                        locked ? "gui.director.camera.graph.unlock_channel" : "gui.director.camera.graph.lock_channel",
                        ch.label()));
            }
        }
    }

    private List<CameraCurveChannels> resolveVisibleChannels() {
        List<CameraCurveChannels> result = new ArrayList<>();
        if (channelIndex > 0 && channelIndex <= CHANNELS.length) {
            CameraCurveChannels solo = CHANNELS[channelIndex - 1];
            if (!hiddenChannels.contains(solo)) {
                result.add(solo);
            }
            return result;
        }
        for (CameraCurveChannels ch : CHANNELS) {
            if (!hiddenChannels.contains(ch)) {
                result.add(ch);
            }
        }
        return result;
    }

    private void handleViewNavigation(boolean plotHovered, TimelineModel model, List<CameraKeyframe> keys, float duration,
                                      GraphSampler sampler, List<CameraCurveChannels> activeChannels,
                                      float curveX, float curveY, float curveW, float laneH, int samples) {
        ImGuiIO io = ImGui.getIO();

        // 快捷键 F（适配全部）、Home（复位）与 Esc（取消拖动或清空选区）
        if ((plotHovered || ImGui.isWindowFocused()) && !io.getWantTextInput()) {
            if (ImGui.isKeyPressed(GLFW.GLFW_KEY_ESCAPE)) {
                if (drag != Drag.NONE) {
                    cancelAllDrags();
                    clearSamplerCache();
                } else if (!selectedKeys.isEmpty()) {
                    selectedKeys.clear();
                    selectedChannel = null;
                    syncSelectionToModel(model);
                }
            } else if (ImGui.isKeyPressed(GLFW.GLFW_KEY_F)) {
                fitAllView(keys, duration);
            } else if (ImGui.isKeyPressed(GLFW.GLFW_KEY_HOME)) {
                resetView();
            }
        }

        // 中键平移（横向时间 + 当前泳道纵轴）
        if (plotHovered && drag == Drag.NONE && ImGui.isMouseClicked(ImGuiMouseButton.Middle)) {
            drag = Drag.PAN;
            panLastMouseX = ImGui.getMousePosX();
            panLastMouseY = ImGui.getMousePosY();
            int lane = (int) ((panLastMouseY - curveY) / laneH);
            panChannel = (lane >= 0 && lane < activeChannels.size()) ? activeChannels.get(lane) : null;
            if (!hasCustomTimeView) {
                hasCustomTimeView = true;
                customViewStart = viewStart;
                customViewSpan = viewSpan;
            }
            return;
        }

        if (drag == Drag.PAN && ImGui.isMouseDown(ImGuiMouseButton.Middle)) {
            float mx = ImGui.getMousePosX();
            float my = ImGui.getMousePosY();
            float dx = mx - panLastMouseX;
            float dy = my - panLastMouseY;
            panLastMouseX = mx;
            panLastMouseY = my;

            if (Math.abs(dx) > 1e-3f) {
                float dt = -(dx / Math.max(1f, curveW)) * customViewSpan;
                customViewStart = Math.max(0f, customViewStart + dt);
            }
            if (panChannel != null && Math.abs(dy) > 1e-3f) {
                Range cur = resolveRange(sampler, keys, panChannel, Math.min(samples, 128));
                float padY = lanePadY();
                float usableH = Math.max(1f, laneH - padY * 2f);
                float dv = (dy / usableH) * (cur.max - cur.min);
                customRanges.put(panChannel, new Range(cur.min + dv, cur.max + dv));
            }
            return;
        }

        // 滚轮缩放：默认缩放时间，Ctrl+滚轮缩放纵轴数值
        if (!plotHovered) return;
        float wheel = io.getMouseWheel();
        if (Math.abs(wheel) < 1e-4f) return;

        float zoomFactor = wheel > 0f ? 0.85f : 1.18f;
        float mouseX = ImGui.getMousePosX();
        float mouseY = ImGui.getMousePosY();

        if (io.getKeyCtrl()) {
            int lane = (int) ((mouseY - curveY) / laneH);
            if (lane < 0 || lane >= activeChannels.size()) return;
            CameraCurveChannels ch = activeChannels.get(lane);
            float laneTop = curveY + lane * laneH;
            Range cur = resolveRange(sampler, keys, ch, Math.min(samples, 128));
            float padY = lanePadY();
            float usableH = Math.max(1f, laneH - padY * 2f);
            float normY = Math.clamp((mouseY - laneTop - padY) / usableH, 0f, 1f);
            float anchorVal = cur.max - normY * (cur.max - cur.min);
            Range zoomed = zoomRange(cur, anchorVal, zoomFactor);
            customRanges.put(ch, zoomed);
        } else {
            float normX = Math.clamp((mouseX - curveX) / Math.max(1f, curveW), 0f, 1f);
            float anchorTime = viewStart + normX * viewSpan;
            float newSpan = Math.clamp(viewSpan * zoomFactor, MIN_TIME_SPAN, MAX_TIME_SPAN);
            float newStart = Math.max(0f, anchorTime - normX * newSpan);
            hasCustomTimeView = true;
            customViewStart = newStart;
            customViewSpan = newSpan;
        }
    }

    private void fitAllView(List<CameraKeyframe> keys, float duration) {
        customRanges.clear();
        if (keys == null || keys.isEmpty()) {
            hasCustomTimeView = true;
            customViewStart = 0f;
            customViewSpan = Math.max(1f, duration);
            return;
        }
        float minT = Float.POSITIVE_INFINITY;
        float maxT = Float.NEGATIVE_INFINITY;
        for (CameraKeyframe key : keys) {
            minT = Math.min(minT, key.getTime());
            maxT = Math.max(maxT, key.getTime());
        }
        float span = Math.max(0.5f, maxT - minT);
        float pad = span * 0.08f;
        hasCustomTimeView = true;
        customViewStart = Math.max(0f, minT - pad);
        customViewSpan = Math.clamp(span + pad * 2f, MIN_TIME_SPAN, MAX_TIME_SPAN);
    }

    private void resetView() {
        hasCustomTimeView = false;
        customRanges.clear();
    }

    private void renderEasingContextMenu(TimelineCommandHistory history, TimelineModel model,
                                         TimelineTrack track, List<CameraKeyframe> keys, boolean exporting) {
        if (!ImGui.beginPopup(EASING_POPUP_ID)) {
            return;
        }
        try {
            if (exporting) {
                ImGui.textDisabled(DirectorI18n.translate("gui.director.camera.graph.export_locked_menu"));
                return;
            }
            if (track.isLocked() || (contextMenuChannel != null && lockedChannels.contains(contextMenuChannel))) {
                ImGui.textDisabled(DirectorI18n.translate("gui.director.camera.graph.channel_or_track_locked"));
                return;
            }
            List<CameraKeyframe> targets = selectedKeys.isEmpty() && contextMenuKey != null
                    ? List.of(contextMenuKey)
                    : new ArrayList<>(selectedKeys);
            if (targets.isEmpty()) {
                ImGui.textDisabled(DirectorI18n.translate("gui.director.camera.graph.no_editable_keys"));
                return;
            }
            ImGui.textDisabled(DirectorI18n.translate("gui.director.camera.graph.easing_header", targets.size()));
            ImGui.separator();
            for (ApplyCameraKeyframeEasingCommand.EasingPreset preset : ApplyCameraKeyframeEasingCommand.EasingPreset.values()) {
                if (ImGui.menuItem(preset.label() + "##easing_" + preset.name())) {
                    history.executeCommand(new ApplyCameraKeyframeEasingCommand(model, keys, targets, preset));
                }
            }
            ImGui.separator();
            if (ImGui.menuItem(Icons.DELETE + " " + DirectorI18n.translate("gui.director.camera.graph.delete_selected_menu", targets.size()) + "##deleteKeys")) {
                selectedKeys.removeAll(targets);
                if (selectedKeys.isEmpty()) selectedChannel = null;
                removeBatch(history, model, track, targets);
                syncSelectionToModel(model);
                clearSamplerCache();
            }
        } finally {
            ImGui.endPopup();
        }
    }

    private void drawTimeGrid(ImDrawList draw, float curveX, float plotY, float curveY,
                              float curveW, float curveH, float rulerH) {
        int targetTicks = Math.max(2, (int) (curveW / UITheme.scaled(85f)));
        float majorStep = chooseNiceStep(viewSpan, targetTicks);
        if (majorStep <= 0f || !Float.isFinite(majorStep)) return;

        float minorStep = majorStep * 0.5f;
        float firstMinor = (float) Math.ceil(viewStart / minorStep) * minorStep;
        float viewEnd = viewStart + viewSpan;
        float tickH = UITheme.scaled(4f);
        float labelPadX = UITheme.scaled(3f);
        float labelPadY = Math.max(1f, (rulerH - ImGui.getTextLineHeight()) * 0.5f);

        for (float t = firstMinor; t <= viewEnd + minorStep * 0.01f; t += minorStep) {
            float tx = toX(curveX, curveW, t);
            if (tx < curveX - 0.5f || tx > curveX + curveW + 0.5f) continue;
            float ratio = Math.abs((t / majorStep) - Math.round(t / majorStep));
            boolean isMajor = ratio < 0.02f;
            draw.addLine(tx, curveY, tx, curveY + curveH, isMajor ? COL_GRID_MAJOR : COL_GRID_MINOR, 1f);
            if (isMajor && rulerH > 0f) {
                draw.addLine(tx, curveY - tickH, tx, curveY, COL_TEXT_TICK, 1f);
                String tickLabel = formatTimeTick(t, majorStep);
                draw.addText(tx + labelPadX, plotY + labelPadY, COL_TEXT_TICK, tickLabel);
            }
        }
    }

    private void drawLane(ImDrawList draw, TimelineTrack track, GraphSampler sampler, List<CameraKeyframe> keys,
                          CameraCurveChannels channel, float plotX, float gutterW, float curveX, float y,
                          float w, float h, float playhead, int samples) {
        Range range = resolveRange(sampler, keys, channel, Math.min(samples, 128));
        boolean locked = lockedChannels.contains(channel);
        int chColor = locked ? dimAlpha(color(channel), 0.45f) : color(channel);

        // 1. 纵向数值网格与左侧纵轴刻度
        drawValueGrid(draw, plotX, gutterW, curveX, y, w, h, range);

        // 2. 自适应采样平滑曲线（按 CustomPathClip 区间分段绘制，片段空档叠加暗色遮罩且不连线）
        draw.pushClipRect(curveX, y, curveX + w, y + h, true);
        try {
        if (sampler.hasGapShading()) {
            drawGapShading(draw, sampler, curveX, y, w, h);
        }
        float strokeW = UITheme.scaled(locked ? 1.25f : 1.75f);
        boolean prevValid = sampler.hasActiveCurveAt(viewStart);
        float previousX = curveX;
        float previousY = prevValid ? toY(y, h, range, valueAt(sampler, channel, viewStart)) : 0f;
        for (int i = 1; i <= samples; i++) {
            float t = viewStart + viewSpan * i / samples;
            boolean curValid = sampler.hasActiveCurveAt(t);
            float px = toX(curveX, w, t);
            if (curValid) {
                float py = toY(y, h, range, valueAt(sampler, channel, t));
                if (prevValid) {
                    draw.addLine(previousX, previousY, px, py, chColor, strokeW);
                }
                previousX = px;
                previousY = py;
            }
            prevValid = curValid;
        }

        // 3. 关键帧与按需显示的贝塞尔手柄（与拾取条件一致，且不跨片段连线）
        for (int i = 0; i < keys.size(); i++) {
            CameraKeyframe key = keys.get(i);
            float kx = toX(curveX, w, key.getTime());
            float ky = toY(y, h, range, pointValue(key, channel));

            boolean isSelected = selectedKeys.contains(key) && (selectedChannel == null || selectedChannel == channel);
            boolean isDraggingKey = drag == Drag.VALUE && dragChannel == channel
                    && (dragKey == key || selectedKeys.contains(key));
            boolean isHoveredKey = !locked && hoveredTarget != null && hoveredTarget.key == key
                    && hoveredTarget.drag == Drag.VALUE && hoveredChannel == channel;
            boolean showHandles = !locked && position(channel) && manual(key)
                    && (isSelected || dragKey == key);

            if (showHandles) {
                if (i > 0 && sameSegment(track, keys.get(i - 1), key)) {
                    boolean hHover = hoveredTarget != null && hoveredTarget.key == key
                            && hoveredTarget.drag == Drag.IN && hoveredChannel == channel;
                    boolean hDrag = drag == Drag.IN && dragKey == key && dragChannel == channel;
                    drawHandle(draw, kx, ky, curveX, w, y, h, range,
                            lerp(keys.get(i - 1).getTime(), key.getTime(), 2f / 3f),
                            handleComponent(key, channel, false), hHover, hDrag);
                }
                if (i + 1 < keys.size() && sameSegment(track, key, keys.get(i + 1))) {
                    boolean hHover = hoveredTarget != null && hoveredTarget.key == key
                            && hoveredTarget.drag == Drag.OUT && hoveredChannel == channel;
                    boolean hDrag = drag == Drag.OUT && dragKey == key && dragChannel == channel;
                    drawHandle(draw, kx, ky, curveX, w, y, h, range,
                            lerp(key.getTime(), keys.get(i + 1).getTime(), 1f / 3f),
                            handleComponent(key, channel, true), hHover, hDrag);
                }
            }

            if (isDraggingKey) {
                float r = UITheme.scaled(5.5f);
                draw.addCircleFilled(kx, ky, r, COL_DRAG_DOT);
                draw.addCircle(kx, ky, r, COL_WHITE, 0, UITheme.scaled(1.8f));
            } else if (isSelected) {
                float r = UITheme.scaled(5.2f);
                draw.addCircleFilled(kx, ky, r, chColor);
                draw.addCircle(kx, ky, r, COL_WHITE, 0, UITheme.scaled(1.8f));
            } else if (isHoveredKey) {
                draw.addCircleFilled(kx, ky, UITheme.scaled(5.0f), chColor);
                draw.addCircle(kx, ky, UITheme.scaled(5.8f), 0xCCFFFFFF, 0, UITheme.scaled(1.2f));
            } else {
                float r = UITheme.scaled(3.8f);
                draw.addCircleFilled(kx, ky, r, chColor);
                draw.addCircle(kx, ky, r, COL_KEY_OUTLINE, 0, UITheme.scaled(1.0f));
            }
        }

        // 4. 播放头竖线与曲线交点标记（空档区不误画 0 点，徽章显示 --）
        boolean playheadValid = sampler.hasActiveCurveAt(playhead);
        float playValue = playheadValid ? valueAt(sampler, channel, playhead) : Float.NaN;
        if (playhead >= viewStart && playhead <= viewStart + viewSpan) {
            float playX = toX(curveX, w, playhead);
            draw.addLine(playX, y, playX, y + h, COL_PLAYHEAD, 1f);
            if (playheadValid) {
                float playY = toY(y, h, range, playValue);
                draw.addCircleFilled(playX, playY, UITheme.scaled(3.2f), chColor);
                draw.addCircle(playX, playY, UITheme.scaled(3.6f), COL_WHITE, 0, UITheme.scaled(1.1f));
            }
        }

        // 5. 通道名与当前播放头数值徽章（锁定时附加锁标识）
        String badgeLabel = locked ? Icons.LOCK + " " + channel.label() : channel.label();
        drawChannelBadge(draw, curveX, y, chColor, badgeLabel, playValue);
        } finally {
            draw.popClipRect();
        }
    }

    private void drawGapShading(ImDrawList draw, GraphSampler sampler, float curveX, float y, float w, float h) {
        float viewEnd = viewStart + viewSpan;
        float cursorT = viewStart;
        int count = sampler.mergedIntervalCount();
        for (int i = 0; i < count; i++) {
            float segStart = sampler.mergedStart(i);
            float segEnd = sampler.mergedEnd(i);
            if (segEnd <= viewStart) continue;
            if (segStart >= viewEnd) break;
            if (segStart > cursorT) {
                float gx1 = toX(curveX, w, cursorT);
                float gx2 = toX(curveX, w, segStart);
                if (gx2 > gx1 + 0.5f) {
                    draw.addRectFilled(gx1, y, gx2, y + h, COL_BG_GAP);
                }
            }
            cursorT = Math.max(cursorT, segEnd);
        }
        if (cursorT < viewEnd) {
            float gx1 = toX(curveX, w, cursorT);
            float gx2 = curveX + w;
            if (gx2 > gx1 + 0.5f) {
                draw.addRectFilled(gx1, y, gx2, y + h, COL_BG_GAP);
            }
        }
    }

    private void drawValueGrid(ImDrawList draw, float plotX, float gutterW, float curveX,
                               float y, float w, float h, Range range) {
        float span = range.max - range.min;
        if (span <= 1e-6f || !Float.isFinite(span)) return;

        if (range.min <= 0f && range.max >= 0f) {
            float zeroY = toY(y, h, range, 0f);
            draw.addLine(curveX, zeroY, curveX + w, zeroY, COL_GRID_ZERO, 1f);
        }

        float lineHeight = ImGui.getTextLineHeight();
        if (h < UITheme.scaled(46f)) {
            float midVal = (range.min + range.max) * 0.5f;
            float midY = toY(y, h, range, midVal);
            draw.addLine(curveX, midY, curveX + w, midY, COL_GRID_MINOR, 1f);
            if (gutterW > 0f && h >= lineHeight * 1.8f) {
                drawAxisTickText(draw, plotX, gutterW, y + 1f, formatAxisValue(range.max, span));
                drawAxisTickText(draw, plotX, gutterW, y + h - lineHeight - 1f, formatAxisValue(range.min, span));
            }
            return;
        }

        int targetDivisions = h >= UITheme.scaled(96f) ? 4 : 2;
        float step = chooseNiceStep(span, targetDivisions);
        if (step <= 0f || !Float.isFinite(step)) return;

        float firstTick = (float) Math.ceil(range.min / step) * step;
        float lastLabelBottom = y - 100f;
        float minGap = UITheme.scaled(2f);
        for (float val = firstTick; val <= range.max + step * 0.01f; val += step) {
            float ty = toY(y, h, range, val);
            if (ty < y + 1f || ty > y + h - 1f) continue;

            boolean isZero = Math.abs(val) < step * 0.001f;
            if (!isZero) {
                draw.addLine(curveX, ty, curveX + w, ty, COL_GRID_MAJOR, 1f);
            }
            if (gutterW > 0f) {
                float textY = Math.clamp(ty - lineHeight * 0.5f, y + 1f, y + h - lineHeight - 1f);
                if (textY >= lastLabelBottom + minGap || Math.abs(textY - lastLabelBottom) > lineHeight) {
                    drawAxisTickText(draw, plotX, gutterW, textY, formatAxisValue(isZero ? 0f : val, step));
                    lastLabelBottom = textY + lineHeight;
                }
            }
        }
    }

    private static void drawAxisTickText(ImDrawList draw, float plotX, float gutterW, float textY, String text) {
        ImVec2 size = ImGui.calcTextSize(text);
        float textX = Math.max(plotX + UITheme.scaled(2f), plotX + gutterW - size.x - UITheme.scaled(5f));
        draw.addText(textX, textY, COL_TEXT_TICK, text);
    }

    private static void drawChannelBadge(ImDrawList draw, float curveX, float y,
                                         int chColor, String label, float playValue) {
        String valueText = Float.isFinite(playValue) ? formatReadoutValue(playValue) : "--";
        String combined = label + "  " + valueText;
        ImVec2 labelSize = ImGui.calcTextSize(label);
        ImVec2 totalSize = ImGui.calcTextSize(combined);

        float bx = curveX + UITheme.scaled(6f);
        float by = y + UITheme.scaled(3f);
        float padX = UITheme.scaled(5f);
        float padY = UITheme.scaled(2f);
        float accentW = UITheme.scaled(3f);
        float bw = accentW + padX + totalSize.x + padX;
        float bh = totalSize.y + padY * 2f;

        draw.addRectFilled(bx, by, bx + bw, by + bh, COL_BADGE_BG, UITheme.scaled(2f));
        draw.addRectFilled(bx, by, bx + accentW, by + bh, chColor, UITheme.scaled(1f));
        float textX = bx + accentW + padX;
        float textY = by + padY;
        draw.addText(textX, textY, COL_TEXT_LABEL, label);
        draw.addText(textX + labelSize.x, textY, COL_TEXT_VALUE, "  " + valueText);
    }

    private void drawHandle(ImDrawList draw, float kx, float ky, float x, float w, float y, float h,
                            Range range, float time, float value, boolean hovered, boolean dragging) {
        float hx = toX(x, w, time);
        float hy = toY(y, h, range, value);
        draw.addLine(kx, ky, hx, hy, dragging ? COL_WHITE : COL_HANDLE_LINE, UITheme.scaled(dragging ? 1.5f : 1.1f));
        if (dragging) {
            float r = UITheme.scaled(4.5f);
            draw.addCircleFilled(hx, hy, r, COL_DRAG_DOT);
            draw.addCircle(hx, hy, r, COL_WHITE, 0, UITheme.scaled(1.5f));
        } else if (hovered) {
            float r = UITheme.scaled(4.2f);
            draw.addCircleFilled(hx, hy, r, COL_HANDLE_DOT);
            draw.addCircle(hx, hy, r, COL_WHITE, 0, UITheme.scaled(1.3f));
        } else {
            draw.addCircleFilled(hx, hy, UITheme.scaled(3.2f), COL_BG_PLOT);
            draw.addCircle(hx, hy, UITheme.scaled(3.5f), COL_HANDLE_DOT, 0, UITheme.scaled(1.5f));
        }
    }

    private void drawDragReadout(ImDrawList draw, float plotX, float plotY, float plotW, float plotH,
                                 CameraKeyframe key, CameraCurveChannels channel, Drag kind, float value) {
        String tag = switch (kind) {
            case IN -> channel.label() + " In";
            case OUT -> channel.label() + " Out";
            default -> selectedKeys.size() > 1
                    ? DirectorI18n.translate("gui.director.camera.graph.frames_count", channel.label(), selectedKeys.size())
                    : channel.label();
        };
        float delta = value - dragStartValue;
        String text = (kind == Drag.VALUE && selectedKeys.size() > 1)
                ? String.format(Locale.ROOT, "%s  Δ %+.2f", tag, delta)
                : String.format(Locale.ROOT, "%s  T %.2fs / V %s", tag, key.getTime(), formatReadoutValue(value));
        if (ImGui.getIO().getKeyAlt()) {
            text = text + "  [" + DirectorI18n.translate("gui.director.camera.graph.fine_tune_tag") + "]";
        }
        ImVec2 textSize = ImGui.calcTextSize(text);

        float accentW = UITheme.scaled(3f);
        float padX = UITheme.scaled(6f);
        float padY = UITheme.scaled(3f);
        float margin = UITheme.scaled(4f);
        float bw = accentW + padX + textSize.x + padX;
        float bh = textSize.y + padY * 2f;

        float bx = Math.clamp(ImGui.getMousePosX() + UITheme.scaled(12f), plotX + margin, Math.max(plotX + margin, plotX + plotW - bw - margin));
        float by = Math.clamp(ImGui.getMousePosY() - bh - UITheme.scaled(10f), plotY + margin, Math.max(plotY + margin, plotY + plotH - bh - margin));

        float rounding = UITheme.scaled(3f);
        draw.addRectFilled(bx, by, bx + bw, by + bh, COL_READOUT_BG, rounding);
        draw.addRect(bx, by, bx + bw, by + bh, COL_READOUT_BORDER, rounding);
        draw.addRectFilled(bx, by, bx + accentW, by + bh, color(channel), UITheme.scaled(1f));
        draw.addText(bx + accentW + padX, by + padY, COL_WHITE, text);
    }

    private void interact(TimelineCommandHistory history, TimelineModel model, TimelineTrack track,
                          GraphSampler sampler, List<CameraKeyframe> keys,
                          List<CameraCurveChannels> activeChannels,
                          float x, float y, float w, float laneH, int samples) {
        float mouseX = ImGui.getMousePosX();
        float mouseY = ImGui.getMousePosY();

        if (drag == Drag.PAN) {
            return;
        }

        if (drag == Drag.MARQUEE && ImGui.isMouseDown(ImGuiMouseButton.Left)) {
            marqueeCurX = mouseX;
            marqueeCurY = mouseY;
            if (!marqueeActive && Math.hypot(marqueeCurX - marqueeStartX, marqueeCurY - marqueeStartY) >= UITheme.scaled(MARQUEE_THRESHOLD_PX)) {
                marqueeActive = true;
            }
            return;
        }

        if ((drag == Drag.VALUE || drag == Drag.IN || drag == Drag.OUT)
                && dragChannel != null && ImGui.isMouseDown(ImGuiMouseButton.Left)) {
            int dragLane = activeChannels.indexOf(dragChannel);
            if (dragLane < 0) return;
            Range dragRange = resolveRange(sampler, keys, dragChannel, Math.min(samples, 128));
            float padY = lanePadY();
            float usableH = Math.max(1f, laneH - padY * 2f);
            float dy = mouseY - dragLastMouseY;
            dragLastMouseY = mouseY;
            if (Math.abs(dy) > 1e-4f) {
                float scale = ImGui.getIO().getKeyAlt() ? 0.1f : 1.0f;
                dragValue -= (dy / usableH) * (dragRange.max - dragRange.min) * scale;
            }
            return;
        }

        int lanes = activeChannels.size();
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

        CameraCurveChannels channel = activeChannels.get(lane);
        boolean channelLocked = lockedChannels.contains(channel);
        float top = y + lane * laneH;
        Range range = resolveRange(sampler, keys, channel, Math.min(samples, 128));
        Target target = channelLocked ? null : pick(track, keys, channel, x, top, w, laneH, range, mouseX, mouseY);
        hoveredTarget = target;
        hoveredChannel = target != null ? channel : null;

        // 右键关键帧：弹出缓动预设菜单
        if (drag == Drag.NONE && ImGui.isMouseClicked(ImGuiMouseButton.Right)) {
            if (!track.isLocked() && !channelLocked && target != null && target.drag == Drag.VALUE) {
                if (!selectedKeys.contains(target.key)) {
                    selectedKeys.clear();
                    selectedKeys.add(target.key);
                }
                selectedChannel = channel;
                contextMenuKey = target.key;
                contextMenuChannel = channel;
                ImGui.openPopup(EASING_POPUP_ID);
            }
            return;
        }

        if (!ImGui.isMouseClicked(ImGuiMouseButton.Left) || drag != Drag.NONE) return;
        if (track.isLocked() || channelLocked) return;

        if (ImGui.isMouseDoubleClicked(ImGuiMouseButton.Left)) {
            if (target != null && target.drag == Drag.VALUE) {
                selectedKeys.remove(target.key);
                if (selectedKeys.isEmpty()) selectedChannel = null;
                remove(history, model, track, target.key);
                syncSelectionToModel(model);
                clearSamplerCache();
            } else if (target == null) {
                add(history, model, track, sampler, viewStart + (mouseX - x) / w * viewSpan);
                syncSelectionToModel(model);
                clearSamplerCache();
            }
            return;
        }

        boolean shiftHeld = ImGui.getIO().getKeyShift();
        if (target == null) {
            // 空白处按下左键：准备框选（未拖动则松手时清空选区）
            drag = Drag.MARQUEE;
            marqueeStartX = mouseX;
            marqueeStartY = mouseY;
            marqueeCurX = mouseX;
            marqueeCurY = mouseY;
            marqueeActive = false;
            marqueeAdditive = shiftHeld;
            return;
        }

        if (target.drag == Drag.VALUE) {
            if (shiftHeld) {
                if (selectedKeys.contains(target.key)) {
                    selectedKeys.remove(target.key);
                    syncSelectionToModel(model);
                    return;
                }
                selectedKeys.add(target.key);
            } else if (!selectedKeys.contains(target.key)) {
                selectedKeys.clear();
                selectedKeys.add(target.key);
            }
        } else {
            selectedKeys.clear();
            selectedKeys.add(target.key);
        }
        syncSelectionToModel(model);

        selectedChannel = channel;
        drag = target.drag;
        dragKey = target.key;
        dragChannel = channel;
        dragLockedRange = range;
        dragStartValue = target.value;
        dragValue = target.value;
        dragLastMouseY = mouseY;
    }

    private void finishMarqueeSelection(TimelineModel model, GraphSampler sampler, List<CameraKeyframe> keys,
                                        List<CameraCurveChannels> activeChannels,
                                        float curveX, float curveY, float curveW, float laneH, int samples) {
        drag = Drag.NONE;
        if (!marqueeActive) {
            if (!marqueeAdditive) {
                selectedKeys.clear();
                selectedChannel = null;
                syncSelectionToModel(model);
            }
            return;
        }
        marqueeActive = false;

        float minX = Math.min(marqueeStartX, marqueeCurX);
        float maxX = Math.max(marqueeStartX, marqueeCurX);
        float minY = Math.min(marqueeStartY, marqueeCurY);
        float maxY = Math.max(marqueeStartY, marqueeCurY);

        if (!marqueeAdditive) {
            selectedKeys.clear();
            selectedChannel = null;
        }

        CameraCurveChannels hitChannel = null;
        for (int lane = 0; lane < activeChannels.size(); lane++) {
            CameraCurveChannels ch = activeChannels.get(lane);
            if (lockedChannels.contains(ch)) continue;
            float laneTop = curveY + lane * laneH;
            float laneBottom = laneTop + laneH;
            if (maxY < laneTop || minY > laneBottom) continue;

            Range range = resolveRange(sampler, keys, ch, Math.min(samples, 128));
            for (CameraKeyframe key : keys) {
                float kx = toX(curveX, curveW, key.getTime());
                float ky = toY(laneTop, laneH, range, channelValue(key, ch));
                if (kx >= minX && kx <= maxX && ky >= minY && ky <= maxY) {
                    selectedKeys.add(key);
                    hitChannel = ch;
                }
            }
        }
        if (hitChannel != null && selectedChannel == null) {
            selectedChannel = hitChannel;
        }
        syncSelectionToModel(model);
    }

    private void commit(TimelineCommandHistory history, TimelineModel model) {
        CameraKeyframe key = dragKey;
        CameraCurveChannels channel = dragChannel;
        Drag kind = drag;
        float value = dragValue;
        float delta = value - dragStartValue;
        drag = Drag.NONE;
        dragKey = null;
        dragChannel = null;
        dragLockedRange = null;
        if (VideoExportManager.getInstance().isExporting()) return;
        if (key == null || channel == null || kind == Drag.NONE || !Float.isFinite(value)) return;
        TimelineTrack track = ownerTrack(model, key);
        if (track == null || track.isLocked() || lockedChannels.contains(channel)) return;

        if (kind == Drag.VALUE) {
            if (Math.abs(delta) <= 1e-6f) return;
            if (selectedKeys.size() > 1 && selectedKeys.contains(key)) {
                history.executeCommand(new BatchSetCameraKeyframeChannelCommand(
                        model, channel, new ArrayList<>(selectedKeys), delta));
            } else if (Float.compare(channel.read(key), value) != 0) {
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

    private Target pick(TimelineTrack track, List<CameraKeyframe> keys, CameraCurveChannels channel, float x, float y, float w, float h,
                        Range range, float mouseX, float mouseY) {
        Target best = null;
        double bestDistance = UITheme.scaled(9.0f);
        for (int i = 0; i < keys.size(); i++) {
            CameraKeyframe key = keys.get(i);
            double keyDistance = Math.hypot(mouseX - toX(x, w, key.getTime()), mouseY - toY(y, h, range, pointValue(key, channel)));
            if (keyDistance <= bestDistance) {
                best = new Target(key, Drag.VALUE, pointValue(key, channel));
                bestDistance = keyDistance;
            }

            boolean handlesVisible = position(channel) && manual(key)
                    && (selectedKeys.contains(key) || key == dragKey);
            if (!handlesVisible) continue;

            if (i > 0 && sameSegment(track, keys.get(i - 1), key)) {
                float time = lerp(keys.get(i - 1).getTime(), key.getTime(), 2f / 3f);
                float value = handleComponent(key, channel, false);
                double handleDistance = Math.hypot(mouseX - toX(x, w, time), mouseY - toY(y, h, range, value));
                if (handleDistance <= bestDistance) {
                    best = new Target(key, Drag.IN, value);
                    bestDistance = handleDistance;
                }
            }
            if (i + 1 < keys.size() && sameSegment(track, key, keys.get(i + 1))) {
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
                     GraphSampler sampler, float time) {
        time = Math.max(0f, Math.min(model.getDuration(), time));
        CustomPathClip path = track.findCustomPathClipAt(time);
        boolean trackHasCustomClips = track.getCameraPathClips().stream().anyMatch(c -> c instanceof CustomPathClip);
        if (path == null && trackHasCustomClips) {
            // 现代工作流：轨道已有 Custom 片段时，在空档双击不静默创建孤立的轨道级自动化关键帧，并给出提示
            gapHintUntilNanos = System.nanoTime() + 3_000_000_000L;
            return;
        }
        CameraKeyframe key = new CameraKeyframe(String.format(Locale.ROOT, "KF %.2f", time), time);
        sampler.sample(time).ifPresent(sample -> {
            key.setPosition(new Vector3f((float) sample.position().x, (float) sample.position().y, (float) sample.position().z));
            key.setRotation(new Vector3f(sample.pitch(), sample.yaw(), sample.roll()));
            key.setFov(sample.fov());
        });
        if (path != null) history.executeCommand(new AddCameraPathKeyframeCommand(model, path, key));
        else history.executeCommand(new AddAutomationKeyframeCommand(model, track, key));
        selectedKeys.clear();
        selectedKeys.add(key);
    }

    public static void removeBatch(TimelineCommandHistory history, TimelineModel model,
                            TimelineTrack track, List<CameraKeyframe> keys) {
        if (keys == null || keys.isEmpty()) return;
        if (keys.size() == 1) {
            remove(history, model, track, keys.getFirst());
            return;
        }
        List<com.director.ui.timeline.commands.TimelineCommand> subCmds = new ArrayList<>(keys.size());
        for (CameraKeyframe key : keys) {
            CustomPathClip path = track.findCustomPathClipForKeyframe(key);
            if (path != null) subCmds.add(new RemoveCameraPathKeyframeCommand(model, path, key));
            else subCmds.add(new RemoveAutomationKeyframeCommand(model, track, key));
        }
        history.executeCommand(new com.director.ui.timeline.commands.BaseTimelineCommand(model, "camera_keyframes_deleted_batch") {
            private final List<com.director.ui.timeline.commands.TimelineCommand> applied = new ArrayList<>();
            @Override
            protected void doExecute() {
                applied.clear();
                for (var cmd : subCmds) {
                    if (cmd.executeResult() == com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED) {
                        applied.add(cmd);
                    }
                }
                if (applied.isEmpty()) {
                    setResult(com.director.ui.timeline.commands.TimelineCommand.Result.NO_CHANGE);
                }
            }
            @Override
            protected void doUndo() {
                for (int i = applied.size() - 1; i >= 0; i--) {
                    applied.get(i).undoResult();
                }
                applied.clear();
            }
            @Override
            public String getDescription() {
                return DirectorI18n.translate("gui.director.camera.graph.delete_batch_desc", applied.size());
            }
        });
    }

    private static void remove(TimelineCommandHistory history, TimelineModel model, TimelineTrack track, CameraKeyframe key) {
        CustomPathClip path = track.findCustomPathClipForKeyframe(key);
        if (path != null) history.executeCommand(new RemoveCameraPathKeyframeCommand(model, path, key));
        else history.executeCommand(new RemoveAutomationKeyframeCommand(model, track, key));
    }

    private float pointValue(CameraKeyframe key, CameraCurveChannels channel) {
        if (drag == Drag.VALUE && dragChannel == channel) {
            if (dragKey == key) {
                return dragValue;
            }
            if (selectedKeys.contains(key)) {
                return channel.read(key) + (dragValue - dragStartValue);
            }
        }
        return channel.read(key);
    }

    private static float channelValue(CameraKeyframe key, CameraCurveChannels channel) {
        return channel.read(key);
    }

    private float handleComponent(CameraKeyframe key, CameraCurveChannels channel, boolean out) {
        if (dragKey == key && (drag == Drag.IN || drag == Drag.OUT)) {
            boolean draggingThisSide = (out && drag == Drag.OUT) || (!out && drag == Drag.IN);
            if (dragChannel == channel) {
                if (draggingThisSide) {
                    return dragValue;
                }
                if (key.getHandleMode() == CameraKeyframe.HandleMode.ALIGNED) {
                    return 2f * channel.read(key) - dragValue;
                }
            } else if (!draggingThisSide && key.getHandleMode() == CameraKeyframe.HandleMode.ALIGNED) {
                return channel.read(key) - component(drag == Drag.OUT ? key.getBezierOutHandle() : key.getBezierInHandle(), channel);
            }
        }
        return channel.read(key) + component(out ? key.getBezierOutHandle() : key.getBezierInHandle(), channel);
    }

    private record Target(CameraKeyframe key, Drag drag, float value) {}
    record Range(float min, float max) {}

    private Range resolveRange(GraphSampler sampler, List<CameraKeyframe> keys,
                               CameraCurveChannels channel, int rangeSamples) {
        if ((drag == Drag.VALUE || drag == Drag.IN || drag == Drag.OUT)
                && dragChannel == channel && dragLockedRange != null) {
            return dragLockedRange;
        }
        Range manual = customRanges.get(channel);
        if (manual != null && Float.isFinite(manual.min) && Float.isFinite(manual.max) && manual.max - manual.min > 1e-5f) {
            return manual;
        }
        if (Float.compare(cachedAutoRangeStart, viewStart) != 0 || Float.compare(cachedAutoRangeSpan, viewSpan) != 0) {
            cachedAutoRanges.clear();
            cachedAutoRangeStart = viewStart;
            cachedAutoRangeSpan = viewSpan;
        }
        Range cached = cachedAutoRanges.get(channel);
        if (cached != null) {
            return cached;
        }
        Range computed = autoRange(sampler, keys, channel, rangeSamples);
        cachedAutoRanges.put(channel, computed);
        return computed;
    }

    private Range autoRange(GraphSampler sampler, List<CameraKeyframe> keys,
                            CameraCurveChannels channel, int rangeSamples) {
        float min = Float.POSITIVE_INFINITY;
        float max = Float.NEGATIVE_INFINITY;
        float viewEnd = viewStart + viewSpan;
        int steps = Math.max(MIN_SAMPLES, rangeSamples);
        for (int i = 0; i <= steps; i++) {
            float t = viewStart + viewSpan * i / steps;
            if (!sampler.hasActiveCurveAt(t)) continue;
            float value = valueAt(sampler, channel, t);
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

    /** 以锚点数值为中心缩放纵轴范围（限制最小/最大跨度，防止数值发散）。 */
    static Range zoomRange(Range current, float anchorValue, float factor) {
        if (current == null || !Float.isFinite(factor) || factor <= 0f) {
            return new Range(-1f, 1f);
        }
        float oldSpan = Math.max(1e-4f, current.max - current.min);
        float newSpan = Math.clamp(oldSpan * factor, 0.02f, 100000f);
        float ratio = Math.clamp((anchorValue - current.min) / oldSpan, 0f, 1f);
        float newMin = anchorValue - ratio * newSpan;
        return new Range(newMin, newMin + newSpan);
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

    private static int dimAlpha(int abgr, float factor) {
        int a = (abgr >>> 24) & 0xFF;
        int scaledA = Math.clamp(Math.round(a * factor), 0, 255);
        return (scaledA << 24) | (abgr & 0x00FFFFFF);
    }

    private static float valueAt(GraphSampler sampler, CameraCurveChannels channel, float time) {
        return sampler.sample(time).map(channel::read).orElse(0f);
    }

    private float toX(float x, float w, float time) {
        return x + w * ((time - viewStart) / viewSpan);
    }

    private static float lanePadY() {
        return UITheme.scaled(LANE_PAD_Y);
    }

    private static boolean sameSegment(TimelineTrack track, CameraKeyframe a, CameraKeyframe b) {
        if (track == null || a == null || b == null) return false;
        return track.findCustomPathClipForKeyframe(a) == track.findCustomPathClipForKeyframe(b);
    }

    private static float toY(float y, float h, Range range, float value) {
        float padY = lanePadY();
        float usable = Math.max(1f, h - padY * 2f);
        return y + (1f - (value - range.min) / (range.max - range.min)) * usable + padY;
    }

    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }

    private long lastSyncedModelSelectionRev = Long.MIN_VALUE;

    private void syncSelectionFromModel(TimelineModel model, List<CameraKeyframe> trackKeys) {
        if (model == null) return;
        long rev = model.getActorEditContextRevision();
        if (rev == lastSyncedModelSelectionRev) return;
        lastSyncedModelSelectionRev = rev;
        selectedKeys.clear();
        for (Object item : model.getSelectedItems()) {
            if (item instanceof CameraKeyframe kf && trackKeys.contains(kf)) {
                selectedKeys.add(kf);
            }
        }
        if (selectedKeys.isEmpty()) {
            selectedChannel = null;
        }
    }

    private void syncSelectionToModel(TimelineModel model) {
        if (model == null) return;
        model.clearSelection();
        boolean first = true;
        CameraKeyframe primary = null;
        for (CameraKeyframe kf : selectedKeys) {
            model.selectItem(kf, !first);
            if (first) {
                primary = kf;
                first = false;
            }
        }
        lastSyncedModelSelectionRev = model.getActorEditContextRevision();
        if (com.director.core.DirectorServices.isInitialized()) {
            com.director.core.DirectorServices.get().uiSelection().setCurrentSelection(primary);
        }
    }

    /**
     * Phase 2.9-C.1 (C.1.5): 解析曲线编辑器目标摄像机轨道。
     * 若当前选中了某条摄像机轨道、路径片段或关键帧（即使轨道未激活），优先编辑其所属轨道，
     * 不改变工程激活输出轨道；未选中时回退到当前激活摄像机轨道。
     */
    public static TimelineTrack resolveTargetTrack(TimelineModel model) {
        if (model == null) return null;
        for (Object sel : model.getSelectedItems()) {
            TimelineTrack resolved = com.director.client.renderer.CameraPathRenderer.getInstance()
                    .resolveOverlayTargetTrack(model, sel);
            if (resolved != null && resolved.getType() == TrackType.CAMERA && model.getTracks().contains(resolved)) {
                if (sel instanceof TimelineTrack || sel instanceof com.director.timeline.model.camera.path.CameraPathClip
                        || sel instanceof CameraKeyframe) {
                    return resolved;
                }
            }
        }
        return activeTrack(model);
    }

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
