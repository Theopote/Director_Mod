package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.export.video.VideoExportManager;
import com.director.i18n.DirectorI18n;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.time.TimeKeyframe;
import com.director.timeline.playback.time.TimelineWorldController;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiHoveredFlags;
import imgui.type.ImBoolean;
import imgui.type.ImFloat;
import imgui.type.ImInt;
import net.minecraft.client.MinecraftClient;

/**
 * 时间关键帧属性适配器。
 *
 * <p>用于编辑时间轴时间轨道上的 {@link TimeKeyframe}，改动自动同步至
 * {@link TimelineWorldController} 并记录至撤销/重做历史。</p>
 */
public class TimeKeyframePropertyAdapter implements IPropertyAdapter<TimeKeyframe> {

    private static final String TITLE = "时间关键帧";

    // 复用的临时对象，减少 GC 压力
    private final ImFloat timeFloat = new ImFloat();
    private final ImFloat sunElevationFloat = new ImFloat();
    private final ImFloat sunAzimuthFloat = new ImFloat();
    private final ImFloat worldTimeFloat = new ImFloat();
    private final ImInt interpolationIndex = new ImInt();
    private final ImBoolean useNaturalTimeBool = new ImBoolean();

    // 拖拽合并单步 Undo 状态
    private TimeKeyframe editingKeyframe;
    private TimeSnapshot dragOriginSnapshot;
    private String dragOriginDescription;
    private boolean dragTimeOnly;

    private static final String[] TIME_INTERPOLATION_LABELS = buildTimeInterpolationLabels();

    private static String[] buildTimeInterpolationLabels() {
        TimeKeyframe.TimeInterpolation[] types = TimeKeyframe.TimeInterpolation.values();
        String[] labels = new String[types.length];
        for (int i = 0; i < types.length; i++) {
            labels[i] = switch (types[i]) {
                case DEFAULT -> "默认（跟随轨道）";
                case LINEAR -> "线性";
                case CATMULL_ROM -> "平滑（Smoothstep）";
                case BEZIER -> "更平滑（Smootherstep）";
                case STEP -> "阶梯";
            };
        }
        return labels;
    }

    @Override
    public boolean renderProperties(TimeKeyframe keyframe) {
        if (keyframe == null) {
            resetTransientState(null);
            UITheme.label(DirectorI18n.translate("gui.director.properties.time.keyframe.none"), UITheme.DarkTheme.TEXT_DISABLED);
            return false;
        }

        if (editingKeyframe != keyframe) {
            resetTransientState(keyframe);
        }

        TimelineModel timelineModel = DirectorServices.get().containerTimeline().getTimelineModel();
        TimelineTrack keyframeTrack = timelineModel != null ? timelineModel.findTrackForKeyframe(keyframe) : null;
        TimelineWorldController controller = TimelineWorldController.getInstance();
        TimelineTrack activeTrack = controller.getActiveTimeTrack();
        boolean isTrackActive = (keyframeTrack != null && keyframeTrack == activeTrack);

        if (!isTrackActive) {
            UITheme.title(Icons.CLOCK + " " + DirectorI18n.translate("gui.director.properties.time.keyframe.title"));
            InlineNotice.draw(InlineNotice.Level.WARNING, DirectorI18n.translate("gui.director.properties.time.keyframe.inactive"));
            if (Card.begin("time.inactive", "轨道状态")) {
                PropertyRow.value("当前激活轨道", activeTrack != null ? activeTrack.getName() : "（无）");
                if (keyframeTrack != null) {
                    PropertyRow.value("所在轨道", keyframeTrack.getName());
                    boolean canActivate = !VideoExportManager.getInstance().isExporting()
                            && (timelineModel == null || (!timelineModel.isPlaying() && !timelineModel.isScrubbing()));
                    ImGui.beginDisabled(!canActivate);
                    try {
                        if (ImGui.button("激活此时间轨道", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                            controller.setActiveTimeTrack(keyframeTrack);
                            controller.previewAtKeyframeTime(keyframe.getTime());
                        }
                    } finally {
                        ImGui.endDisabled();
                    }
                }
            }
            Card.end();
            return false;
        }

        boolean trackLocked = keyframeTrack.isLocked();
        boolean playing = timelineModel != null && timelineModel.isPlaying();
        boolean scrubbing = timelineModel != null && timelineModel.isScrubbing();
        boolean exporting = VideoExportManager.getInstance().isExporting();
        boolean locked = trackLocked || playing || scrubbing || exporting;

        boolean timeChanged = false;
        boolean parameterChanged = false;

        UITheme.title(Icons.CLOCK + " " + DirectorI18n.translate("gui.director.properties.time.keyframe.title"));

        if (!exporting && (trackLocked || playing || scrubbing)) {
            InlineNotice.drawReason(DirectorI18n.translate(trackLocked
                    ? "gui.director.properties.lock.time_track"
                    : playing ? "gui.director.properties.lock.playing"
                    : "gui.director.properties.lock.scrubbing"));
        }

        ImGui.beginDisabled(locked);
        try {
            // ========== 基础信息（时间 + 插值） ==========
            if (Card.begin("time.basic", "基础信息")) {
                float maxTime = timelineModel != null ? Math.max(1.0f, timelineModel.getDuration()) : 10_000f;
                timeFloat.set(keyframe.getTime());
                PropertyRow.field("时间");
                if (ImGui.dragFloat("##时间", timeFloat.getData(), 0.05f, 0.0f, maxTime, "%.2fs")
                        && Float.isFinite(timeFloat.get())) {
                    beginDragUndo(keyframe, "调整时间关键帧位置", true);
                    keyframe.setTime(Math.max(0.0f, timeFloat.get()));
                    timeChanged = true;
                }
                finishDragUndoIfDeactivated(keyframe, keyframeTrack, timelineModel, controller,
                        ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("关键帧在时间线上的位置");
                }

                TimeKeyframe.TimeInterpolation[] timeTypes = TimeKeyframe.TimeInterpolation.values();

                TimeKeyframe.TimeInterpolation curPath = keyframe.getPathInterpolation() != null
                        ? keyframe.getPathInterpolation() : TimeKeyframe.TimeInterpolation.DEFAULT;
                interpolationIndex.set(curPath.ordinal());
                PropertyRow.field("位置插值");
                if (ImGui.combo("##位置插值", interpolationIndex, TIME_INTERPOLATION_LABELS)) {
                    TimeKeyframe.TimeInterpolation nextPath = timeTypes[interpolationIndex.get()];
                    if (nextPath != curPath) {
                        TimeSnapshot before = TimeSnapshot.capture(keyframe);
                        keyframe.setPathInterpolation(nextPath);
                        commitInstantUndo(keyframe, keyframeTrack, timelineModel, controller,
                                before, "修改时间位置插值", false);
                        parameterChanged = true;
                    }
                }

                TimeKeyframe.TimeInterpolation curAngle = keyframe.getAngleInterpolation() != null
                        ? keyframe.getAngleInterpolation() : TimeKeyframe.TimeInterpolation.DEFAULT;
                interpolationIndex.set(curAngle.ordinal());
                PropertyRow.field("方位插值");
                if (ImGui.combo("##方位插值", interpolationIndex, TIME_INTERPOLATION_LABELS)) {
                    TimeKeyframe.TimeInterpolation nextAngle = timeTypes[interpolationIndex.get()];
                    if (nextAngle != curAngle) {
                        TimeSnapshot before = TimeSnapshot.capture(keyframe);
                        keyframe.setAngleInterpolation(nextAngle);
                        commitInstantUndo(keyframe, keyframeTrack, timelineModel, controller,
                                before, "修改太阳方位插值", false);
                        parameterChanged = true;
                    }
                }
            }
            Card.end();

            // ========== 世界时间设置 ==========
            if (Card.begin("time.world", "世界时间设置")) {
                useNaturalTimeBool.set(keyframe.isUseNaturalTime());

                if (ImGui.radioButton("使用世界时间（Minecraft 原版）", useNaturalTimeBool.get())) {
                    if (!useNaturalTimeBool.get()) {
                        TimeSnapshot before = TimeSnapshot.capture(keyframe);
                        keyframe.setUseNaturalTime(true);
                        commitInstantUndo(keyframe, keyframeTrack, timelineModel, controller,
                                before, "切换为世界时间模式", false);
                        parameterChanged = true;
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("使用 Minecraft 原版日夜时间（播放/拖动时冻结推进避免闪烁），适合自然时间流逝");
                }

                if (ImGui.radioButton("自定义太阳高度 / 方位（由时间轨道控制）", !useNaturalTimeBool.get())) {
                    if (useNaturalTimeBool.get()) {
                        TimeSnapshot before = TimeSnapshot.capture(keyframe);
                        keyframe.setUseNaturalTime(false);
                        commitInstantUndo(keyframe, keyframeTrack, timelineModel, controller,
                                before, "切换为自定义太阳模式", false);
                        parameterChanged = true;
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("冻结原版时间并完全由时间轨道控制太阳高度与方位角，适合自定义光照或倒放/加速");
                }

                if (keyframe.isUseNaturalTime()) {
                    long normalizedTime = Math.floorMod(keyframe.getWorldTimeTicks(), 24000L);
                    worldTimeFloat.set(normalizedTime);
                    PropertyRow.field("世界时间");
                    if (ImGui.sliderFloat("##世界时间（tick）", worldTimeFloat.getData(), 0.0f, 24000.0f, "%.0f ticks")
                            && Float.isFinite(worldTimeFloat.get())) {
                        beginDragUndo(keyframe, "调整世界时间", false);
                        long newWorldTime = Math.floorMod((long) worldTimeFloat.get(), 24000L);
                        keyframe.setWorldTimeTicks(newWorldTime);
                        parameterChanged = true;
                    }
                    finishDragUndoIfDeactivated(keyframe, keyframeTrack, timelineModel, controller,
                            ImGui.isItemDeactivatedAfterEdit());

                    long latestTicks = Math.floorMod(keyframe.getWorldTimeTicks(), 24000L);
                    PropertyRow.value("对应时刻", describeWorldTime(latestTicks));

                    // 2×2 等宽预设时间网格（高亮当前命中预设）
                    String[] presetLabels = {
                            Icons.LIGHT + " 日出 06:00",
                            Icons.LIGHT + " 正午 12:00",
                            Icons.TIME + " 日落 18:00",
                            Icons.TIME + " 午夜 00:00"
                    };
                    long[] presetTicks = { 0L, 6000L, 12000L, 18000L };
                    String[] presetDescs = { "设置日出时间", "设置正午时间", "设置日落时间", "设置午夜时间" };

                    float spx = ImGui.getStyle().getItemSpacing().x;
                    float btnW2 = Math.max(UITheme.scaled(64f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
                    float btnH = UITheme.Spacing.BUTTON_HEIGHT;

                    for (int i = 0; i < presetTicks.length; i++) {
                        if (i % 2 != 0) {
                            ImGui.sameLine();
                        }
                        boolean isActive = tickCircularDiff(latestTicks, presetTicks[i]) <= 100L;
                        if (drawHighlightButton(presetLabels[i] + "##time_preset_" + i, isActive, btnW2, btnH)) {
                            applyWorldTimePreset(keyframe, keyframeTrack, timelineModel, controller,
                                    presetTicks[i], presetDescs[i]);
                            parameterChanged = true;
                        }
                    }

                    MinecraftClient client = MinecraftClient.getInstance();
                    boolean hasWorld = client != null && client.world != null;
                    ImGui.beginDisabled(!hasWorld);
                    try {
                        if (ImGui.button("同步当前世界时间", -1f, btnH) && hasWorld) {
                            long currentTime = Math.floorMod(client.world.getTimeOfDay(), 24000L);
                            applyWorldTimePreset(keyframe, keyframeTrack, timelineModel, controller,
                                    currentTime, "同步当前世界时间");
                            parameterChanged = true;
                        }
                        if (!hasWorld && !locked && ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
                            ImGui.setTooltip("当前未进入世界，无法读取世界时间");
                        }
                    } finally {
                        ImGui.endDisabled();
                    }
                } else {
                    InlineNotice.drawReason("自定义太阳模式下原版世界时间将被冻结，由轨道完全控制太阳轨迹");

                    sunElevationFloat.set(keyframe.getSunElevation());
                    PropertyRow.field("太阳高度角");
                    if (ImGui.sliderFloat("##太阳高度角（Elevation）", sunElevationFloat.getData(), -60.0f, 60.0f, "%.1f°")
                            && Float.isFinite(sunElevationFloat.get())) {
                        beginDragUndo(keyframe, "调整太阳高度角", false);
                        keyframe.setSunElevation(sunElevationFloat.get());
                        parameterChanged = true;
                    }
                    finishDragUndoIfDeactivated(keyframe, keyframeTrack, timelineModel, controller,
                            ImGui.isItemDeactivatedAfterEdit());
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("0° = 地平线，60° = 最高点（正午），负值表示地平线以下（夜晚）");
                    }

                    sunAzimuthFloat.set(keyframe.getSunAzimuth());
                    PropertyRow.field("太阳方位角");
                    if (ImGui.sliderFloat("##太阳方位角（Azimuth）", sunAzimuthFloat.getData(), 0.0f, 360.0f, "%.1f°")
                            && Float.isFinite(sunAzimuthFloat.get())) {
                        beginDragUndo(keyframe, "调整太阳方位角", false);
                        keyframe.setSunAzimuth(sunAzimuthFloat.get());
                        parameterChanged = true;
                    }
                    finishDragUndoIfDeactivated(keyframe, keyframeTrack, timelineModel, controller,
                            ImGui.isItemDeactivatedAfterEdit());
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("0° = 正北，90° = 正东，180° = 正南，270° = 正西");
                    }

                    // 4 等分单行快捷太阳方位栏
                    String[] azNames = { "北 0°", "东 90°", "南 180°", "西 270°" };
                    float[] azAngles = { 0f, 90f, 180f, 270f };
                    float curAz = ((keyframe.getSunAzimuth() % 360f) + 360f) % 360f;
                    float spx = ImGui.getStyle().getItemSpacing().x;
                    float btnW4 = Math.max(UITheme.scaled(42f), (ImGui.getContentRegionAvailX() - spx * 3f) * 0.25f);
                    float btnH = UITheme.Spacing.BUTTON_HEIGHT;

                    for (int i = 0; i < azAngles.length; i++) {
                        if (i > 0) {
                            ImGui.sameLine();
                        }
                        float diff = Math.abs(curAz - azAngles[i]);
                        if (diff > 180f) {
                            diff = 360f - diff;
                        }
                        if (drawHighlightButton(azNames[i] + "##sun_az_" + i, diff <= 5f, btnW4, btnH)) {
                            TimeSnapshot before = TimeSnapshot.capture(keyframe);
                            keyframe.setSunAzimuth(azAngles[i]);
                            commitInstantUndo(keyframe, keyframeTrack, timelineModel, controller,
                                    before, "设置太阳快捷方位角", false);
                            parameterChanged = true;
                        }
                    }
                }
            }
            Card.end();
        } finally {
            ImGui.endDisabled();
        }

        if (parameterChanged) {
            if (timelineModel != null) {
                timelineModel.markDirty();
            }
            controller.rebuildFromActiveTrack();
            controller.previewAtKeyframeTime(keyframe.getTime());
        } else if (timeChanged) {
            if (timelineModel != null) {
                timelineModel.markDirty();
            }
            keyframeTrack.removeAutomationKeyframe(keyframe.getId());
            keyframeTrack.addAutomationKeyframe(keyframe);
            controller.rebuildFromActiveTrack();
        }

        return timeChanged || parameterChanged;
    }

    private static boolean drawHighlightButton(String label, boolean active, float width, float height) {
        if (active) {
            float[] accent = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
            ImGui.pushStyleColor(ImGuiCol.Button, accent[0], accent[1], accent[2], accent[3]);
        }
        try {
            return ImGui.button(label, width, height);
        } finally {
            if (active) {
                ImGui.popStyleColor();
            }
        }
    }

    private static long tickCircularDiff(long a, long b) {
        long diff = Math.abs(a - b);
        return Math.min(diff, 24000L - diff);
    }

    private void applyWorldTimePreset(
            TimeKeyframe keyframe,
            TimelineTrack track,
            TimelineModel timelineModel,
            TimelineWorldController controller,
            long ticks,
            String description) {
        TimeSnapshot before = TimeSnapshot.capture(keyframe);
        keyframe.setWorldTimeTicks(Math.floorMod(ticks, 24000L));
        commitInstantUndo(keyframe, track, timelineModel, controller, before, description, false);
    }

    /**
     * 描述世界时间（tick）对应的时间段。
     */
    private String describeWorldTime(long timeTicks) {
        long normalized = Math.floorMod(timeTicks, 24000L);
        int hour = (int) ((normalized / 1000 + 6) % 24);
        int minute = (int) ((normalized % 1000) * 60 / 1000);
        String clockTime = String.format("%02d:%02d", hour, minute);

        String period;
        if (normalized < 1000) {
            period = "日出";
        } else if (normalized < 6000) {
            period = "上午";
        } else if (normalized < 6500) {
            period = "正午";
        } else if (normalized < 11500) {
            period = "下午";
        } else if (normalized < 13000) {
            period = "日落";
        } else if (normalized < 17500) {
            period = "夜晚";
        } else if (normalized < 18500) {
            period = "午夜";
        } else if (normalized < 23000) {
            period = "深夜";
        } else {
            period = "凌晨";
        }
        return period + " (" + clockTime + ")";
    }

    @Override
    public Class<TimeKeyframe> getTargetType() {
        return TimeKeyframe.class;
    }

    @Override
    public String getAdapterName() {
        return TITLE;
    }

    // ========== Undo/Redo 快照管理 ==========

    private void revertPendingDragIfNeeded() {
        if (editingKeyframe != null && dragOriginSnapshot != null) {
            dragOriginSnapshot.applyTo(editingKeyframe);
            TimelineWorldController.getInstance().rebuildFromActiveTrack();
        }
        dragOriginSnapshot = null;
        dragOriginDescription = null;
        dragTimeOnly = false;
    }

    private void resetTransientState(TimeKeyframe next) {
        revertPendingDragIfNeeded();
        editingKeyframe = next;
    }

    private void beginDragUndo(TimeKeyframe kf, String description, boolean timeOnly) {
        if (dragOriginSnapshot == null) {
            dragOriginSnapshot = TimeSnapshot.capture(kf);
            dragOriginDescription = description;
            dragTimeOnly = timeOnly;
        }
    }

    private void finishDragUndoIfDeactivated(
            TimeKeyframe kf,
            TimelineTrack track,
            TimelineModel timelineModel,
            TimelineWorldController controller,
            boolean deactivated) {
        if (!deactivated || dragOriginSnapshot == null) {
            return;
        }
        TimeSnapshot before = dragOriginSnapshot;
        TimeSnapshot after = TimeSnapshot.capture(kf);
        String desc = dragOriginDescription != null ? dragOriginDescription : "修改时间关键帧";
        boolean timeOnly = dragTimeOnly;
        dragOriginSnapshot = null;
        dragOriginDescription = null;
        dragTimeOnly = false;

        if (!after.equals(before) && timelineModel != null) {
            before.applyTo(kf);
            executeTimeCommand(kf, track, timelineModel, controller, before, after, desc, timeOnly);
        }
    }

    private void commitInstantUndo(
            TimeKeyframe kf,
            TimelineTrack track,
            TimelineModel timelineModel,
            TimelineWorldController controller,
            TimeSnapshot before,
            String description,
            boolean timeOnly) {
        TimeSnapshot after = TimeSnapshot.capture(kf);
        if (!after.equals(before) && timelineModel != null) {
            before.applyTo(kf);
            executeTimeCommand(kf, track, timelineModel, controller, before, after, description, timeOnly);
        }
    }

    private static void executeTimeCommand(
            TimeKeyframe kf,
            TimelineTrack track,
            TimelineModel timelineModel,
            TimelineWorldController controller,
            TimeSnapshot before,
            TimeSnapshot after,
            String description,
            boolean timeOnly) {
        Runnable undo = () -> {
            before.applyTo(kf);
            if (timeOnly && track != null) {
                track.removeAutomationKeyframe(kf.getId());
                track.addAutomationKeyframe(kf);
            }
            controller.rebuildFromActiveTrack();
            if (!timeOnly) {
                controller.previewAtKeyframeTime(kf.getTime());
            }
        };
        Runnable redo = () -> {
            after.applyTo(kf);
            if (timeOnly && track != null) {
                track.removeAutomationKeyframe(kf.getId());
                track.addAutomationKeyframe(kf);
            }
            controller.rebuildFromActiveTrack();
            if (!timeOnly) {
                controller.previewAtKeyframeTime(kf.getTime());
            }
        };
        TimelineCommandBridge.execute(new StateChangeCommand(timelineModel, description, undo, redo));
    }

    private record TimeSnapshot(
            float time,
            boolean useNaturalTime,
            long worldTimeTicks,
            float sunElevation,
            float sunAzimuth,
            TimeKeyframe.TimeInterpolation pathInterpolation,
            TimeKeyframe.TimeInterpolation angleInterpolation) {

        static TimeSnapshot capture(TimeKeyframe kf) {
            return new TimeSnapshot(
                    kf.getTime(),
                    kf.isUseNaturalTime(),
                    kf.getWorldTimeTicks(),
                    kf.getSunElevation(),
                    kf.getSunAzimuth(),
                    kf.getPathInterpolation(),
                    kf.getAngleInterpolation());
        }

        void applyTo(TimeKeyframe kf) {
            kf.setTime(time);
            kf.setUseNaturalTime(useNaturalTime);
            kf.setWorldTimeTicks(worldTimeTicks);
            kf.setSunElevation(sunElevation);
            kf.setSunAzimuth(sunAzimuth);
            if (pathInterpolation != null) {
                kf.setPathInterpolation(pathInterpolation);
            }
            if (angleInterpolation != null) {
                kf.setAngleInterpolation(angleInterpolation);
            }
        }
    }
}
