package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.export.video.VideoExportManager;
import com.director.i18n.DirectorI18n;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.season.SeasonKeyframe;
import com.director.timeline.playback.season.TimelineSeasonController;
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
import imgui.flag.ImGuiColorEditFlags;
import imgui.type.ImFloat;
import imgui.type.ImInt;
import org.joml.Vector3f;

/**
 * 季节关键帧属性适配器。
 *
 * <p>用于编辑时间轴季节轨道上的 {@link SeasonKeyframe}，改动自动同步至
 * {@link TimelineSeasonController} 并记录至撤销/重做历史。</p>
 */
public class SeasonKeyframePropertyAdapter implements IPropertyAdapter<SeasonKeyframe> {

    private static final String TITLE = "季节关键帧";

    // 临时变量对象（减少 GC）
    private final ImFloat timeFloat = new ImFloat();
    private final ImInt seasonTypeIndex = new ImInt();
    private final ImInt interpolationIndex = new ImInt();

    // 积雪与气候参数
    private final ImFloat snowAmountFloat = new ImFloat();
    private final ImFloat snowlineFloat = new ImFloat();
    private final ImInt snowThicknessInt = new ImInt();
    private final ImFloat humidityFloat = new ImFloat();
    private final ImFloat freezeStrengthFloat = new ImFloat();

    // Tint 颜色缓存 [0..1]
    private final float[] grassTintArr = new float[3];
    private final float[] foliageTintArr = new float[3];
    private final float[] skyTintArr = new float[3];
    private final float[] fogTintArr = new float[3];
    private final float[] lightTintArr = new float[3];

    // 拖拽合并单步 Undo 状态
    private SeasonKeyframe editingKeyframe;
    private SeasonSnapshot dragOriginSnapshot;
    private String dragOriginDescription;
    private boolean dragTimeOnly;

    private static final String[] SEASON_TYPE_LABELS = SeasonKeyframe.SEASON_TYPE_LABELS;
    private static final String[] INTERPOLATION_LABELS = SeasonKeyframe.INTERPOLATION_LABELS;

    @Override
    public boolean renderProperties(SeasonKeyframe keyframe) {
        if (keyframe == null) {
            resetTransientState(null);
            UITheme.label(DirectorI18n.translate("gui.director.properties.season.keyframe.none"), UITheme.DarkTheme.TEXT_DISABLED);
            return false;
        }

        if (editingKeyframe != keyframe) {
            resetTransientState(keyframe);
        }

        TimelineModel timelineModel = DirectorServices.get().containerTimeline().getTimelineModel();
        TimelineTrack keyframeTrack = timelineModel != null ? timelineModel.findTrackForKeyframe(keyframe) : null;

        TimelineSeasonController seasonController = TimelineSeasonController.getInstance();
        TimelineTrack activeTrack = seasonController.getActiveSeasonTrack();
        boolean isTrackActive = (keyframeTrack != null && keyframeTrack == activeTrack);

        if (!isTrackActive) {
            UITheme.title(Icons.CALENDAR + " " + DirectorI18n.translate("gui.director.properties.season.keyframe.title"));
            InlineNotice.draw(InlineNotice.Level.WARNING, DirectorI18n.translate("gui.director.properties.season.keyframe.inactive"));
            if (Card.begin("season.inactive", "轨道状态")) {
                PropertyRow.value("当前激活轨道", activeTrack != null ? activeTrack.getName() : "（无）");
                if (keyframeTrack != null) {
                    PropertyRow.value("所在轨道", keyframeTrack.getName());
                    boolean canActivate = !VideoExportManager.getInstance().isExporting()
                            && (timelineModel == null || (!timelineModel.isPlaying() && !timelineModel.isScrubbing()));
                    ImGui.beginDisabled(!canActivate);
                    try {
                        if (ImGui.button("激活此季节轨道", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                            seasonController.setActiveSeasonTrack(keyframeTrack);
                            seasonController.previewAtKeyframeTime(keyframe.getTime());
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
        boolean paramChanged = false;

        UITheme.title(Icons.CALENDAR + " " + DirectorI18n.translate("gui.director.properties.season.keyframe.title"));

        if (!exporting && (trackLocked || playing || scrubbing)) {
            InlineNotice.drawReason(DirectorI18n.translate(trackLocked
                    ? "gui.director.properties.lock.season_track"
                    : playing ? "gui.director.properties.lock.playing"
                    : "gui.director.properties.lock.scrubbing"));
        }

        ImGui.beginDisabled(locked);
        try {
            // ===========================================================
            // 1. 基础信息（时间 + 插值）
            // ===========================================================
            if (Card.begin("season.basic", "基础信息")) {
                float maxTime = timelineModel != null ? Math.max(1.0f, timelineModel.getDuration()) : 10_000f;
                timeFloat.set(keyframe.getTime());
                PropertyRow.field("时间位置");
                if (ImGui.dragFloat("##时间位置", timeFloat.getData(), 0.05f, 0f, maxTime, "%.2fs")
                        && Float.isFinite(timeFloat.get())) {
                    beginDragUndo(keyframe, "调整季节关键帧时间", true);
                    keyframe.setTime(Math.max(0f, timeFloat.get()));
                    timeChanged = true;
                }
                finishDragUndoIfDeactivated(keyframe, keyframeTrack, timelineModel, seasonController,
                        ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("关键帧在时间线上的位置");
                }

                SeasonKeyframe.Interpolation[] interpTypes = SeasonKeyframe.Interpolation.values();
                SeasonKeyframe.Interpolation currentInterp = keyframe.getInterpolation() != null
                        ? keyframe.getInterpolation() : SeasonKeyframe.Interpolation.SMOOTH;
                interpolationIndex.set(currentInterp.ordinal());

                PropertyRow.field("插值类型");
                if (ImGui.combo("##插值类型", interpolationIndex, INTERPOLATION_LABELS)) {
                    SeasonKeyframe.Interpolation nextInterp = interpTypes[interpolationIndex.get()];
                    if (nextInterp != currentInterp) {
                        SeasonSnapshot before = SeasonSnapshot.capture(keyframe);
                        keyframe.setInterpolation(nextInterp);
                        commitInstantUndo(keyframe, keyframeTrack, timelineModel, seasonController,
                                before, "修改季节插值类型", false);
                        paramChanged = true;
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("线性：匀速变化 | 平滑：缓入缓出 | 曲线：Catmull-Rom 样条");
                }
            }
            Card.end();

            // ===========================================================
            // 2. 季节类型与预设
            // ===========================================================
            if (Card.begin("season.season", "季节类型")) {
                SeasonKeyframe.SeasonType currentSeason = keyframe.getSeasonType() != null
                        ? keyframe.getSeasonType() : SeasonKeyframe.SeasonType.DEFAULT;
                seasonTypeIndex.set(currentSeason.ordinal());
                SeasonKeyframe.SeasonType[] types = SeasonKeyframe.SeasonType.values();

                PropertyRow.field("季节类型");
                if (ImGui.combo("##季节类型", seasonTypeIndex, SEASON_TYPE_LABELS)) {
                    SeasonKeyframe.SeasonType newType = types[seasonTypeIndex.get()];
                    if (newType != currentSeason) {
                        SeasonSnapshot before = SeasonSnapshot.capture(keyframe);
                        keyframe.applySeasonPreset(newType);
                        commitInstantUndo(keyframe, keyframeTrack, timelineModel, seasonController,
                                before, "切换季节预设", false);
                        paramChanged = true;
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("选择季节会自动应用对应的湿度、积雪与颜色趋势");
                }

                // 一键季节预设按钮（2×2 等宽网格，高亮当前季节）
                float spx = ImGui.getStyle().getItemSpacing().x;
                float btnW2 = Math.max(UITheme.scaled(64f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
                float btnH = UITheme.Spacing.BUTTON_HEIGHT;

                if (drawSeasonPresetButton(Icons.SPRING + " 春季预设",
                        currentSeason == SeasonKeyframe.SeasonType.SPRING, btnW2, btnH)) {
                    SeasonSnapshot before = SeasonSnapshot.capture(keyframe);
                    keyframe.applySeasonPreset(SeasonKeyframe.SeasonType.SPRING);
                    commitInstantUndo(keyframe, keyframeTrack, timelineModel, seasonController,
                            before, "应用春季预设", false);
                    paramChanged = true;
                }
                ImGui.sameLine();
                if (drawSeasonPresetButton(Icons.LIGHT + " 夏季预设",
                        currentSeason == SeasonKeyframe.SeasonType.SUMMER, btnW2, btnH)) {
                    SeasonSnapshot before = SeasonSnapshot.capture(keyframe);
                    keyframe.applySeasonPreset(SeasonKeyframe.SeasonType.SUMMER);
                    commitInstantUndo(keyframe, keyframeTrack, timelineModel, seasonController,
                            before, "应用夏季预设", false);
                    paramChanged = true;
                }

                if (drawSeasonPresetButton(Icons.COLOR + " 秋季预设",
                        currentSeason == SeasonKeyframe.SeasonType.AUTUMN, btnW2, btnH)) {
                    SeasonSnapshot before = SeasonSnapshot.capture(keyframe);
                    keyframe.applySeasonPreset(SeasonKeyframe.SeasonType.AUTUMN);
                    commitInstantUndo(keyframe, keyframeTrack, timelineModel, seasonController,
                            before, "应用秋季预设", false);
                    paramChanged = true;
                }
                ImGui.sameLine();
                if (drawSeasonPresetButton(Icons.PARTICLE + " 冬季预设",
                        currentSeason == SeasonKeyframe.SeasonType.WINTER, btnW2, btnH)) {
                    SeasonSnapshot before = SeasonSnapshot.capture(keyframe);
                    keyframe.applySeasonPreset(SeasonKeyframe.SeasonType.WINTER);
                    commitInstantUndo(keyframe, keyframeTrack, timelineModel, seasonController,
                            before, "应用冬季预设", false);
                    paramChanged = true;
                }

                // 电影色调预设（1×2 等宽网格）
                if (ImGui.button(Icons.FILM + " 电影冷色", btnW2, btnH)) {
                    SeasonSnapshot before = SeasonSnapshot.capture(keyframe);
                    keyframe.applyFilmPresetCold();
                    commitInstantUndo(keyframe, keyframeTrack, timelineModel, seasonController,
                            before, "应用电影冷色预设", false);
                    paramChanged = true;
                }
                ImGui.sameLine();
                if (ImGui.button(Icons.FILM + " 电影暖色", btnW2, btnH)) {
                    SeasonSnapshot before = SeasonSnapshot.capture(keyframe);
                    keyframe.applyFilmPresetWarm();
                    commitInstantUndo(keyframe, keyframeTrack, timelineModel, seasonController,
                            before, "应用电影暖色预设", false);
                    paramChanged = true;
                }
            }
            Card.end();

            // ===========================================================
            // 3. 气候预设（默认折叠，2×3 等宽网格）
            // ===========================================================
            if (Card.begin("season.presets", "气候预设", false)) {
                float spx = ImGui.getStyle().getItemSpacing().x;
                float btnW2 = Math.max(UITheme.scaled(64f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
                float btnH = UITheme.Spacing.BUTTON_HEIGHT;

                if (ImGui.button(Icons.FILTER + " 温带湿润", btnW2, btnH)) {
                    SeasonSnapshot before = SeasonSnapshot.capture(keyframe);
                    keyframe.applyClimatePresetTemperate();
                    commitInstantUndo(keyframe, keyframeTrack, timelineModel, seasonController,
                            before, "应用温带湿润气候预设", false);
                    paramChanged = true;
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("预设会同时调整湿度、雪/冰参数与颜色趋势");
                }
                ImGui.sameLine();
                if (ImGui.button(Icons.FILTER + " 大陆性", btnW2, btnH)) {
                    SeasonSnapshot before = SeasonSnapshot.capture(keyframe);
                    keyframe.applyClimatePresetContinental();
                    commitInstantUndo(keyframe, keyframeTrack, timelineModel, seasonController,
                            before, "应用大陆性气候预设", false);
                    paramChanged = true;
                }

                if (ImGui.button(Icons.FILTER + " 海洋性", btnW2, btnH)) {
                    SeasonSnapshot before = SeasonSnapshot.capture(keyframe);
                    keyframe.applyClimatePresetMaritime();
                    commitInstantUndo(keyframe, keyframeTrack, timelineModel, seasonController,
                            before, "应用海洋性气候预设", false);
                    paramChanged = true;
                }
                ImGui.sameLine();
                if (ImGui.button(Icons.FILTER + " 高山寒冷", btnW2, btnH)) {
                    SeasonSnapshot before = SeasonSnapshot.capture(keyframe);
                    keyframe.applyClimatePresetHighland();
                    commitInstantUndo(keyframe, keyframeTrack, timelineModel, seasonController,
                            before, "应用高山寒冷气候预设", false);
                    paramChanged = true;
                }

                if (ImGui.button(Icons.FILTER + " 季风湿润", btnW2, btnH)) {
                    SeasonSnapshot before = SeasonSnapshot.capture(keyframe);
                    keyframe.applyClimatePresetMonsoonWet();
                    commitInstantUndo(keyframe, keyframeTrack, timelineModel, seasonController,
                            before, "应用季风湿润气候预设", false);
                    paramChanged = true;
                }
                ImGui.sameLine();
                if (ImGui.button(Icons.FILTER + " 沙漠干燥", btnW2, btnH)) {
                    SeasonSnapshot before = SeasonSnapshot.capture(keyframe);
                    keyframe.applyClimatePresetDesertDry();
                    commitInstantUndo(keyframe, keyframeTrack, timelineModel, seasonController,
                            before, "应用沙漠干燥气候预设", false);
                    paramChanged = true;
                }
            }
            Card.end();

            // ===========================================================
            // 4. 气候、积雪与冰冻
            // ===========================================================
            if (Card.begin("season.climate_snow", "气候、积雪与冰冻")) {
                humidityFloat.set(keyframe.getHumidity());
                PropertyRow.field("湿度");
                if (ImGui.sliderFloat("##湿度", humidityFloat.getData(), 0f, 1f, "%.2f")
                        && Float.isFinite(humidityFloat.get())) {
                    beginDragUndo(keyframe, "调整季节湿度", false);
                    keyframe.setHumidity(humidityFloat.get());
                    paramChanged = true;
                }
                finishDragUndoIfDeactivated(keyframe, keyframeTrack, timelineModel, seasonController,
                        ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("0.0 = 干燥，1.0 = 潮湿（用于长期气候趋势）");
                }

                freezeStrengthFloat.set(keyframe.getFreezeStrength());
                PropertyRow.field("冰覆盖度");
                if (ImGui.sliderFloat("##冰覆盖度", freezeStrengthFloat.getData(), 0f, 1f, "%.2f")
                        && Float.isFinite(freezeStrengthFloat.get())) {
                    beginDragUndo(keyframe, "调整冰覆盖度", false);
                    keyframe.setFreezeStrength(freezeStrengthFloat.get());
                    paramChanged = true;
                }
                finishDragUndoIfDeactivated(keyframe, keyframeTrack, timelineModel, seasonController,
                        ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("0.0 = 无结冰，1.0 = 几乎全覆盖（区域内的占比概率）");
                }

                snowAmountFloat.set(keyframe.getSnowAmount());
                PropertyRow.field("雪覆盖度");
                if (ImGui.sliderFloat("##雪覆盖度", snowAmountFloat.getData(), 0f, 1f, "%.2f")
                        && Float.isFinite(snowAmountFloat.get())) {
                    beginDragUndo(keyframe, "调整雪覆盖度", false);
                    keyframe.setSnowAmount(snowAmountFloat.get());
                    paramChanged = true;
                }
                finishDragUndoIfDeactivated(keyframe, keyframeTrack, timelineModel, seasonController,
                        ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("0.0 = 无积雪，1.0 = 几乎全覆盖（区域内的占比概率）");
                }

                boolean snowSubDisabled = keyframe.getSnowAmount() <= 0.01f;
                if (snowSubDisabled) {
                    InlineNotice.drawReason("当前雪覆盖度为 0，增大雪覆盖度后雪线高度与积雪厚度才会生效");
                }
                ImGui.beginDisabled(snowSubDisabled);
                try {
                    snowlineFloat.set(keyframe.getSnowlineHeight());
                    PropertyRow.field("雪线高度 (Y)");
                    if (ImGui.dragFloat("##雪线高度 (Y)", snowlineFloat.getData(), 1f, -64f, 320f, "%.0f")
                            && Float.isFinite(snowlineFloat.get())) {
                        beginDragUndo(keyframe, "调整雪线高度", false);
                        keyframe.setSnowlineHeight(snowlineFloat.get());
                        paramChanged = true;
                    }
                    finishDragUndoIfDeactivated(keyframe, keyframeTrack, timelineModel, seasonController,
                            ImGui.isItemDeactivatedAfterEdit());
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("大部分积雪在雪线高度以上生成，小部分在雪线以下附近过渡");
                    }

                    snowThicknessInt.set(keyframe.getSnowThickness());
                    PropertyRow.field("积雪厚度");
                    if (ImGui.sliderInt("##积雪厚度", snowThicknessInt.getData(), 0, 10)) {
                        beginDragUndo(keyframe, "调整积雪厚度", false);
                        keyframe.setSnowThickness(snowThicknessInt.get());
                        paramChanged = true;
                    }
                    finishDragUndoIfDeactivated(keyframe, keyframeTrack, timelineModel, seasonController,
                            ImGui.isItemDeactivatedAfterEdit());
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("0 = 无厚度，10 = 最大厚度（大多数区域覆盖此层数，带正态分布扰动）");
                    }
                } finally {
                    ImGui.endDisabled();
                }
            }
            Card.end();

            // ===========================================================
            // 5. 颜色与光照（有非零偏移时自动展开 + 一键重置）
            // ===========================================================
            boolean hasAnyTint = hasNonZeroTint(keyframe);
            if (Card.begin("season.lighting", "颜色与光照", hasAnyTint)) {
                int flags = ImGuiColorEditFlags.DisplayRGB
                        | ImGuiColorEditFlags.InputRGB
                        | ImGuiColorEditFlags.PickerHueWheel
                        | ImGuiColorEditFlags.NoAlpha;

                tintToColor(keyframe.getGrassTint(), grassTintArr);
                tintToColor(keyframe.getFoliageTint(), foliageTintArr);
                tintToColor(keyframe.getSkyTint(), skyTintArr);
                tintToColor(keyframe.getFogTint(), fogTintArr);
                tintToColor(keyframe.getLightTint(), lightTintArr);

                PropertyRow.field("草地颜色趋势");
                if (ImGui.colorEdit3("##草地颜色趋势", grassTintArr, flags)) {
                    beginDragUndo(keyframe, "调整草地颜色趋势", false);
                    keyframe.setGrassTint(colorToTint(grassTintArr));
                    paramChanged = true;
                }
                finishDragUndoIfDeactivated(keyframe, keyframeTrack, timelineModel, seasonController,
                        ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("颜色偏移趋势：0.25 = 无变化，<0.25 = 减弱，>0.25 = 增强");
                }

                PropertyRow.field("树叶颜色趋势");
                if (ImGui.colorEdit3("##树叶颜色趋势", foliageTintArr, flags)) {
                    beginDragUndo(keyframe, "调整树叶颜色趋势", false);
                    keyframe.setFoliageTint(colorToTint(foliageTintArr));
                    paramChanged = true;
                }
                finishDragUndoIfDeactivated(keyframe, keyframeTrack, timelineModel, seasonController,
                        ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("与原始生物群系颜色相乘：finalColor = original × (1 + tint)");
                }

                PropertyRow.field("天空颜色趋势");
                if (ImGui.colorEdit3("##天空颜色趋势", skyTintArr, flags)) {
                    beginDragUndo(keyframe, "调整天空颜色趋势", false);
                    keyframe.setSkyTint(colorToTint(skyTintArr));
                    paramChanged = true;
                }
                finishDragUndoIfDeactivated(keyframe, keyframeTrack, timelineModel, seasonController,
                        ImGui.isItemDeactivatedAfterEdit());

                PropertyRow.field("雾颜色趋势");
                if (ImGui.colorEdit3("##雾颜色趋势", fogTintArr, flags)) {
                    beginDragUndo(keyframe, "调整雾颜色趋势", false);
                    keyframe.setFogTint(colorToTint(fogTintArr));
                    paramChanged = true;
                }
                finishDragUndoIfDeactivated(keyframe, keyframeTrack, timelineModel, seasonController,
                        ImGui.isItemDeactivatedAfterEdit());

                PropertyRow.field("光照颜色趋势");
                if (ImGui.colorEdit3("##光照颜色趋势", lightTintArr, flags)) {
                    beginDragUndo(keyframe, "调整光照颜色趋势", false);
                    keyframe.setLightTint(colorToTint(lightTintArr));
                    paramChanged = true;
                }
                finishDragUndoIfDeactivated(keyframe, keyframeTrack, timelineModel, seasonController,
                        ImGui.isItemDeactivatedAfterEdit());

                ImGui.beginDisabled(!hasAnyTint);
                try {
                    if (ImGui.button("重置颜色偏移", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                        SeasonSnapshot before = SeasonSnapshot.capture(keyframe);
                        keyframe.setGrassTint(new Vector3f(0f, 0f, 0f));
                        keyframe.setFoliageTint(new Vector3f(0f, 0f, 0f));
                        keyframe.setSkyTint(new Vector3f(0f, 0f, 0f));
                        keyframe.setFogTint(new Vector3f(0f, 0f, 0f));
                        keyframe.setLightTint(new Vector3f(0f, 0f, 0f));
                        commitInstantUndo(keyframe, keyframeTrack, timelineModel, seasonController,
                                before, "重置季节颜色偏移", false);
                        paramChanged = true;
                    }
                } finally {
                    ImGui.endDisabled();
                }
            }
            Card.end();
        } finally {
            ImGui.endDisabled();
        }

        // ===========================================================
        // 参数更新触发 Season 系统与脏标记
        // ===========================================================
        if (paramChanged) {
            if (timelineModel != null) {
                timelineModel.markDirty();
            }
            seasonController.rebuildFromActiveTrack();
            seasonController.previewAtKeyframeTime(keyframe.getTime());
        } else if (timeChanged) {
            if (timelineModel != null) {
                timelineModel.markDirty();
            }
            keyframeTrack.removeAutomationKeyframe(keyframe.getId());
            keyframeTrack.addAutomationKeyframe(keyframe);
            seasonController.rebuildFromActiveTrack();
        }

        return paramChanged || timeChanged;
    }

    @Override
    public Class<SeasonKeyframe> getTargetType() {
        return SeasonKeyframe.class;
    }

    @Override
    public String getAdapterName() {
        return TITLE;
    }

    private static boolean drawSeasonPresetButton(String label, boolean active, float width, float height) {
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

    private static boolean hasNonZeroTint(SeasonKeyframe kf) {
        return isNonZero(kf.getGrassTint())
                || isNonZero(kf.getFoliageTint())
                || isNonZero(kf.getSkyTint())
                || isNonZero(kf.getFogTint())
                || isNonZero(kf.getLightTint());
    }

    private static boolean isNonZero(Vector3f v) {
        return v != null && (Math.abs(v.x) > 1e-4f || Math.abs(v.y) > 1e-4f || Math.abs(v.z) > 1e-4f);
    }

    // ===========================================================
    // Undo/Redo 快照管理
    // ===========================================================

    private void revertPendingDragIfNeeded() {
        if (editingKeyframe != null && dragOriginSnapshot != null) {
            dragOriginSnapshot.applyTo(editingKeyframe);
            TimelineSeasonController.getInstance().rebuildFromActiveTrack();
        }
        dragOriginSnapshot = null;
        dragOriginDescription = null;
        dragTimeOnly = false;
    }

    private void resetTransientState(SeasonKeyframe next) {
        revertPendingDragIfNeeded();
        editingKeyframe = next;
    }

    private void beginDragUndo(SeasonKeyframe kf, String description, boolean timeOnly) {
        if (dragOriginSnapshot == null) {
            dragOriginSnapshot = SeasonSnapshot.capture(kf);
            dragOriginDescription = description;
            dragTimeOnly = timeOnly;
        }
    }

    private void finishDragUndoIfDeactivated(
            SeasonKeyframe kf,
            TimelineTrack track,
            TimelineModel timelineModel,
            TimelineSeasonController seasonController,
            boolean deactivated) {
        if (!deactivated || dragOriginSnapshot == null) {
            return;
        }
        SeasonSnapshot before = dragOriginSnapshot;
        SeasonSnapshot after = SeasonSnapshot.capture(kf);
        String desc = dragOriginDescription != null ? dragOriginDescription : "修改季节关键帧";
        boolean timeOnly = dragTimeOnly;
        dragOriginSnapshot = null;
        dragOriginDescription = null;
        dragTimeOnly = false;

        if (!after.equals(before) && timelineModel != null) {
            before.applyTo(kf);
            executeSeasonCommand(kf, track, timelineModel, seasonController, before, after, desc, timeOnly);
        }
    }

    private void commitInstantUndo(
            SeasonKeyframe kf,
            TimelineTrack track,
            TimelineModel timelineModel,
            TimelineSeasonController seasonController,
            SeasonSnapshot before,
            String description,
            boolean timeOnly) {
        SeasonSnapshot after = SeasonSnapshot.capture(kf);
        if (!after.equals(before) && timelineModel != null) {
            before.applyTo(kf);
            executeSeasonCommand(kf, track, timelineModel, seasonController, before, after, description, timeOnly);
        }
    }

    private static void executeSeasonCommand(
            SeasonKeyframe kf,
            TimelineTrack track,
            TimelineModel timelineModel,
            TimelineSeasonController seasonController,
            SeasonSnapshot before,
            SeasonSnapshot after,
            String description,
            boolean timeOnly) {
        Runnable undo = () -> {
            before.applyTo(kf);
            if (timeOnly && track != null) {
                track.removeAutomationKeyframe(kf.getId());
                track.addAutomationKeyframe(kf);
            }
            seasonController.rebuildFromActiveTrack();
            if (!timeOnly) {
                seasonController.previewAtKeyframeTime(kf.getTime());
            }
        };
        Runnable redo = () -> {
            after.applyTo(kf);
            if (timeOnly && track != null) {
                track.removeAutomationKeyframe(kf.getId());
                track.addAutomationKeyframe(kf);
            }
            seasonController.rebuildFromActiveTrack();
            if (!timeOnly) {
                seasonController.previewAtKeyframeTime(kf.getTime());
            }
        };
        TimelineCommandBridge.execute(new StateChangeCommand(timelineModel, description, undo, redo));
    }

    private record SeasonSnapshot(
            float time,
            SeasonKeyframe.SeasonType seasonType,
            SeasonKeyframe.Interpolation interpolation,
            float humidity,
            float snowAmount,
            float snowlineHeight,
            int snowThickness,
            float freezeStrength,
            Vector3f grassTint,
            Vector3f foliageTint,
            Vector3f skyTint,
            Vector3f fogTint,
            Vector3f lightTint) {

        static SeasonSnapshot capture(SeasonKeyframe kf) {
            return new SeasonSnapshot(
                    kf.getTime(),
                    kf.getSeasonType(),
                    kf.getInterpolation(),
                    kf.getHumidity(),
                    kf.getSnowAmount(),
                    kf.getSnowlineHeight(),
                    kf.getSnowThickness(),
                    kf.getFreezeStrength(),
                    copyVec(kf.getGrassTint()),
                    copyVec(kf.getFoliageTint()),
                    copyVec(kf.getSkyTint()),
                    copyVec(kf.getFogTint()),
                    copyVec(kf.getLightTint()));
        }

        void applyTo(SeasonKeyframe kf) {
            if (seasonType != null && kf.getSeasonType() != seasonType) {
                kf.applySeasonPreset(seasonType);
            }
            kf.setTime(time);
            if (interpolation != null) {
                kf.setInterpolation(interpolation);
            }
            kf.setHumidity(humidity);
            kf.setSnowAmount(snowAmount);
            kf.setSnowlineHeight(snowlineHeight);
            kf.setSnowThickness(snowThickness);
            kf.setFreezeStrength(freezeStrength);
            kf.setGrassTint(new Vector3f(grassTint));
            kf.setFoliageTint(new Vector3f(foliageTint));
            kf.setSkyTint(new Vector3f(skyTint));
            kf.setFogTint(new Vector3f(fogTint));
            kf.setLightTint(new Vector3f(lightTint));
        }

        private static Vector3f copyVec(Vector3f v) {
            return v != null ? new Vector3f(v.x, v.y, v.z) : new Vector3f();
        }
    }

    // ===========================================================
    // 工具函数：Tint ↔ ColorEdit3 显示值
    // ===========================================================

    private static final float TINT_DISPLAY_MIN = -1.0f;
    private static final float TINT_DISPLAY_MAX = 3.0f;
    private static final float TINT_DISPLAY_RANGE = TINT_DISPLAY_MAX - TINT_DISPLAY_MIN;

    private void tintToColor(Vector3f tint, float[] outColor) {
        if (tint == null) {
            outColor[0] = 0.25f;
            outColor[1] = 0.25f;
            outColor[2] = 0.25f;
            return;
        }
        outColor[0] = clamp01((tint.x - TINT_DISPLAY_MIN) / TINT_DISPLAY_RANGE);
        outColor[1] = clamp01((tint.y - TINT_DISPLAY_MIN) / TINT_DISPLAY_RANGE);
        outColor[2] = clamp01((tint.z - TINT_DISPLAY_MIN) / TINT_DISPLAY_RANGE);
    }

    private Vector3f colorToTint(float[] color) {
        return new Vector3f(
                color[0] * TINT_DISPLAY_RANGE + TINT_DISPLAY_MIN,
                color[1] * TINT_DISPLAY_RANGE + TINT_DISPLAY_MIN,
                color[2] * TINT_DISPLAY_RANGE + TINT_DISPLAY_MIN
        );
    }

    private float clamp01(float v) {
        return Math.clamp(v, 0f, 1f);
    }
}
