package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.export.video.VideoExportManager;
import com.director.i18n.DirectorI18n;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.weather.WeatherKeyframe;
import com.director.timeline.playback.weather.TimelineWeatherController;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.ImVec2;
import imgui.type.ImBoolean;
import imgui.type.ImFloat;
import imgui.type.ImInt;

/**
 * 天气关键帧属性适配器。
 *
 * <p>用于编辑时间轴天气轨道上的 {@link WeatherKeyframe}，改动自动同步至
 * {@link TimelineWeatherController} 并记录至撤销/重做历史。</p>
 */
public class WeatherKeyframePropertyAdapter implements IPropertyAdapter<WeatherKeyframe> {

    private static final String TITLE = Icons.LIGHTNING + " 天气关键帧";

    // ImGui 临时对象
    private final ImFloat timeFloat = new ImFloat();
    private final ImFloat rainFloat = new ImFloat();
    private final ImFloat snowFloat = new ImFloat();
    private final ImFloat wetnessFloat = new ImFloat();
    private final ImFloat thunderFloat = new ImFloat();
    private final ImFloat windFloat = new ImFloat();
    private final ImFloat lightningFloat = new ImFloat();
    private final ImFloat stormDarknessFloat = new ImFloat();
    private final ImFloat cloudDensityFloat = new ImFloat();
    private final ImFloat cloudSpeedFloat = new ImFloat();
    private final ImFloat cloudBrightnessFloat = new ImFloat();
    private final ImFloat windDirectionFloat = new ImFloat();
    private final ImBoolean visualOnlyThunderBool = new ImBoolean();

    private final ImInt weatherPresetIndex = new ImInt();
    private final ImInt interpolationIndex = new ImInt();

    // 拖拽合并单步 Undo 状态
    private WeatherKeyframe editingKeyframe;
    private WeatherSnapshot dragOriginSnapshot;
    private String dragOriginDescription;
    private boolean dragTimeOnly;

    private static final String[] PRESET_LABELS = buildPresetLabels();
    private static final String[] INTERPOLATION_LABELS = buildInterpolationLabels();

    private static String[] buildPresetLabels() {
        WeatherKeyframe.WeatherType[] types = WeatherKeyframe.WeatherType.values();
        String[] labels = new String[types.length];
        for (int i = 0; i < types.length; i++) {
            labels[i] = types[i].getDisplayName();
        }
        return labels;
    }

    private static String[] buildInterpolationLabels() {
        TimelineInterpolation[] types = TimelineInterpolation.values();
        String[] labels = new String[types.length];
        for (int i = 0; i < types.length; i++) {
            labels[i] = types[i].getDisplayName();
        }
        return labels;
    }

    @Override
    public boolean renderProperties(WeatherKeyframe kf) {
        if (kf == null) {
            resetTransientState(null);
            UITheme.label(DirectorI18n.translate("gui.director.properties.weather.keyframe.none"), UITheme.DarkTheme.TEXT_DISABLED);
            return false;
        }

        if (editingKeyframe != kf) {
            resetTransientState(kf);
        }

        TimelineWeatherController weatherController = TimelineWeatherController.getInstance();
        TimelineModel timelineModel = DirectorServices.get().containerTimeline().getTimelineModel();

        TimelineTrack keyframeTrack = timelineModel != null ? timelineModel.findTrackForKeyframe(kf) : null;
        TimelineTrack activeTrack = weatherController.getActiveWeatherTrack();
        boolean isTrackActive = (keyframeTrack != null && keyframeTrack == activeTrack);

        if (!isTrackActive) {
            UITheme.title(Icons.LIGHTNING + " " + DirectorI18n.translate("gui.director.properties.weather.keyframe.title"));
            InlineNotice.draw(InlineNotice.Level.WARNING, DirectorI18n.translate("gui.director.properties.weather.keyframe.inactive"));
            if (Card.begin("weather.inactive", "轨道状态")) {
                PropertyRow.value("当前激活轨道", activeTrack != null ? activeTrack.getName() : "（无）");
                if (keyframeTrack != null) {
                    PropertyRow.value("所在轨道", keyframeTrack.getName());
                    boolean canActivate = !VideoExportManager.getInstance().isExporting()
                            && (timelineModel == null || (!timelineModel.isPlaying() && !timelineModel.isScrubbing()));
                    ImGui.beginDisabled(!canActivate);
                    try {
                        if (ImGui.button("激活此天气轨道", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                            weatherController.bindActiveTrack(keyframeTrack);
                            weatherController.previewAt(kf.getTime());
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

        UITheme.title(Icons.LIGHTNING + " " + DirectorI18n.translate("gui.director.properties.weather.keyframe.title"));

        if (locked) {
            revertPendingDragIfNeeded(weatherController);
            if (!exporting) {
                InlineNotice.drawReason(DirectorI18n.translate(trackLocked
                        ? "gui.director.properties.lock.weather_track"
                        : playing ? "gui.director.properties.lock.playing"
                        : "gui.director.properties.lock.scrubbing"));
            }
        }

        ImGui.beginDisabled(locked);
        try {
            // ==========================================================
            // 基础信息
            // ==========================================================
            if (Card.begin("weather.basic", "基础信息")) {
                timeFloat.set(kf.getTime());
                PropertyRow.field("时间");
                if (ImGui.dragFloat("##时间 (秒)", timeFloat.getData(), 0.02f, 0.0f, 10_000f, "%.2f s")
                        && Float.isFinite(timeFloat.get())) {
                    beginDragUndo(kf, "调整天气关键帧时间", true);
                    kf.setTime(Math.max(0.0f, timeFloat.get()));
                    timeChanged = true;
                }
                finishDragUndoIfDeactivated(kf, timelineModel, weatherController, ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("关键帧在时间线上的位置");
                }

                // 天气预设
                WeatherKeyframe.WeatherType currentType = kf.getWeatherType() != null
                        ? kf.getWeatherType() : WeatherKeyframe.WeatherType.CUSTOM;
                weatherPresetIndex.set(currentType.ordinal());
                WeatherKeyframe.WeatherType[] types = WeatherKeyframe.WeatherType.values();

                PropertyRow.field("天气预设");
                if (ImGui.combo("##天气预设", weatherPresetIndex, PRESET_LABELS)) {
                    WeatherKeyframe.WeatherType newType = types[weatherPresetIndex.get()];
                    if (newType != currentType) {
                        WeatherSnapshot before = WeatherSnapshot.capture(kf);
                        kf.applyWeatherPreset(newType);
                        commitInstantUndo(kf, timelineModel, weatherController, before, "切换天气预设", false);
                        parameterChanged = true;
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("选择一个天气模式并自动应用参数，可在下方手动微调");
                }

                // 插值方式
                TimelineInterpolation currentInterp = kf.getInterpolation() != null
                        ? kf.getInterpolation() : TimelineInterpolation.SMOOTH;
                interpolationIndex.set(currentInterp.ordinal());
                TimelineInterpolation[] interpolationTypes = TimelineInterpolation.values();

                PropertyRow.field("插值模式");
                if (ImGui.combo("##插值模式", interpolationIndex, INTERPOLATION_LABELS)) {
                    TimelineInterpolation newInterp = interpolationTypes[interpolationIndex.get()];
                    if (newInterp != currentInterp) {
                        WeatherSnapshot before = WeatherSnapshot.capture(kf);
                        kf.setInterpolation(newInterp);
                        commitInstantUndo(kf, timelineModel, weatherController, before, "修改天气插值模式", false);
                        parameterChanged = true;
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("线性：匀速变化 | 平滑：缓入缓出 | 步进：瞬间切换");
                }
            }
            Card.end();

            // ==========================================================
            // 降水 (Precipitation)
            // ==========================================================
            if (Card.begin("weather.precipitation", "降水")) {
                // 雨强度
                rainFloat.set(kf.getRainIntensity());
                PropertyRow.field("雨强度");
                if (ImGui.sliderFloat("##雨强度", rainFloat.getData(), 0.0f, 1.0f, "%.2f")
                        && Float.isFinite(rainFloat.get())) {
                    beginDragUndo(kf, "调整雨强度", false);
                    float value = rainFloat.get();
                    float snowIntensity = kf.getSnowIntensity();
                    markCustom(kf);
                    if (value > 0.01f) {
                        kf.setRainStrength(value);
                        kf.setRainType(snowIntensity > 0.01f
                                ? WeatherKeyframe.RainType.SLEET
                                : WeatherKeyframe.RainType.RAIN);
                    } else {
                        kf.setRainType(snowIntensity > 0.01f
                                ? WeatherKeyframe.RainType.SNOW
                                : WeatherKeyframe.RainType.NONE);
                        kf.setRainStrength(0f);
                    }
                    parameterChanged = true;
                }
                finishDragUndoIfDeactivated(kf, timelineModel, weatherController, ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("控制雨量密度和视觉厚度，0 = 无雨，1 = 暴雨");
                }

                // 雪强度
                snowFloat.set(kf.getSnowIntensity());
                PropertyRow.field("雪强度");
                if (ImGui.sliderFloat("##雪强度", snowFloat.getData(), 0.0f, 1.0f, "%.2f")
                        && Float.isFinite(snowFloat.get())) {
                    beginDragUndo(kf, "调整雪强度", false);
                    float value = snowFloat.get();
                    float rainIntensity = kf.getRainIntensity();
                    markCustom(kf);
                    if (value > 0.01f) {
                        kf.setSnowStrength(value);
                        kf.setRainType(rainIntensity > 0.01f
                                ? WeatherKeyframe.RainType.SLEET
                                : WeatherKeyframe.RainType.SNOW);
                    } else {
                        kf.setRainType(rainIntensity > 0.01f
                                ? WeatherKeyframe.RainType.RAIN
                                : WeatherKeyframe.RainType.NONE);
                        kf.setSnowStrength(0f);
                    }
                    parameterChanged = true;
                }
                finishDragUndoIfDeactivated(kf, timelineModel, weatherController, ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("控制雪花数量与覆盖感，0 = 无雪，1 = 暴雪");
                }

                // 地面湿度
                wetnessFloat.set(kf.getWetness());
                PropertyRow.field("地面湿度");
                if (ImGui.sliderFloat("##地面湿度", wetnessFloat.getData(), 0.0f, 1.0f, "%.2f")
                        && Float.isFinite(wetnessFloat.get())) {
                    beginDragUndo(kf, "调整地面湿度", false);
                    markCustom(kf);
                    kf.setPuddleLevel(wetnessFloat.get());
                    parameterChanged = true;
                }
                finishDragUndoIfDeactivated(kf, timelineModel, weatherController, ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("控制地面潮湿感和水滴效果，0 = 干燥，1 = 很湿");
                }
            }
            Card.end();

            // ==========================================================
            // 云层 (Clouds)
            // ==========================================================
            if (Card.begin("weather.clouds", "云层")) {
                cloudDensityFloat.set(kf.getCloudDensity());
                PropertyRow.field("云量");
                if (ImGui.sliderFloat("##云量", cloudDensityFloat.getData(), 0.0f, 1.0f, "%.2f")
                        && Float.isFinite(cloudDensityFloat.get())) {
                    beginDragUndo(kf, "调整云量", false);
                    markCustom(kf);
                    kf.setCloudDensity(cloudDensityFloat.get());
                    parameterChanged = true;
                }
                finishDragUndoIfDeactivated(kf, timelineModel, weatherController, ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("控制云层覆盖度和天空阴影感，0 = 晴朗，1 = 厚云");
                }

                cloudSpeedFloat.set(kf.getCloudSpeed());
                PropertyRow.field("云速");
                if (ImGui.sliderFloat("##云速", cloudSpeedFloat.getData(), 0.0f, 3.0f, "%.2f")
                        && Float.isFinite(cloudSpeedFloat.get())) {
                    beginDragUndo(kf, "调整云速", false);
                    markCustom(kf);
                    kf.setCloudSpeed(cloudSpeedFloat.get());
                    parameterChanged = true;
                }
                finishDragUndoIfDeactivated(kf, timelineModel, weatherController, ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("控制云层移动速度倍数");
                }

                cloudBrightnessFloat.set(kf.getCloudBrightness());
                PropertyRow.field("云亮度");
                if (ImGui.sliderFloat("##云亮度", cloudBrightnessFloat.getData(), 0.3f, 1.2f, "%.2f")
                        && Float.isFinite(cloudBrightnessFloat.get())) {
                    beginDragUndo(kf, "调整云亮度", false);
                    markCustom(kf);
                    kf.setCloudBrightness(cloudBrightnessFloat.get());
                    parameterChanged = true;
                }
                finishDragUndoIfDeactivated(kf, timelineModel, weatherController, ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("控制云的颜色亮度，0.3 = 很暗，1.0 = 正常，1.2 = 很亮");
                }
            }
            Card.end();

            // ==========================================================
            // 风 (Wind)
            // ==========================================================
            if (Card.begin("weather.wind", "风")) {
                windFloat.set(kf.getWindStrength());
                PropertyRow.field("风强度");
                if (ImGui.sliderFloat("##风强度", windFloat.getData(), 0.0f, 1.0f, "%.2f")
                        && Float.isFinite(windFloat.get())) {
                    beginDragUndo(kf, "调整风强度", false);
                    markCustom(kf);
                    kf.setWindStrength(windFloat.get());
                    parameterChanged = true;
                }
                finishDragUndoIfDeactivated(kf, timelineModel, weatherController, ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("影响雨雪的偏斜程度与飘动感，0 = 无风，1 = 狂风");
                }

                if (kf.getWindStrength() <= 0.01f) {
                    InlineNotice.drawReason("当前风强度为 0，增大风强度后风向效果才会生效");
                }

                // 风方向可视化控件（方向盘）
                windDirectionFloat.set(kf.getWindDirectionDegrees());
                float[] windDirArr = { windDirectionFloat.get() };
                boolean dialDeactivated = drawWindDirectionDial(windDirArr);
                if (Math.abs(windDirArr[0] - windDirectionFloat.get()) > 0.1f) {
                    beginDragUndo(kf, "调整风向", false);
                    markCustom(kf);
                    kf.setWindDirectionDegrees(windDirArr[0]);
                    windDirectionFloat.set(windDirArr[0]);
                    parameterChanged = true;
                }
                finishDragUndoIfDeactivated(kf, timelineModel, weatherController, dialDeactivated);

                // 角度数值滑块（精确调整）
                PropertyRow.field("方向角");
                if (ImGui.sliderFloat("##方向角 (°)", windDirectionFloat.getData(), 0.0f, 360.0f, "%.0f°")
                        && Float.isFinite(windDirectionFloat.get())) {
                    beginDragUndo(kf, "调整风向角", false);
                    markCustom(kf);
                    kf.setWindDirectionDegrees(windDirectionFloat.get());
                    parameterChanged = true;
                }
                finishDragUndoIfDeactivated(kf, timelineModel, weatherController, ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("0° = 东（+X），90° = 南（+Z），180° = 西（-X），270° = 北（-Z）");
                }

                // 东/南/西/北 快捷方向按钮（4等分单行）
                String[] dirNames = { "东 0°", "南 90°", "西 180°", "北 270°" };
                float[] dirAngles = { 0f, 90f, 180f, 270f };
                float curAngle = ((kf.getWindDirectionDegrees() % 360f) + 360f) % 360f;
                float spx = ImGui.getStyle().getItemSpacing().x;
                float btnW = Math.max(UITheme.scaled(42f), (ImGui.getContentRegionAvailX() - spx * 3f) * 0.25f);
                float[] activeCol = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
                for (int i = 0; i < dirAngles.length; i++) {
                    if (i > 0) {
                        ImGui.sameLine();
                    }
                    float diff = Math.abs(curAngle - dirAngles[i]);
                    if (diff > 180f) {
                        diff = 360f - diff;
                    }
                    boolean isCurrentDir = diff <= 5f;
                    if (isCurrentDir) {
                        ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button,
                                activeCol[0], activeCol[1], activeCol[2], activeCol[3]);
                    }
                    try {
                        if (ImGui.button(dirNames[i] + "##wind_quick_" + i, btnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                            WeatherSnapshot before = WeatherSnapshot.capture(kf);
                            markCustom(kf);
                            kf.setWindDirectionDegrees(dirAngles[i]);
                            commitInstantUndo(kf, timelineModel, weatherController, before, "设置快捷风向", false);
                            parameterChanged = true;
                        }
                    } finally {
                        if (isCurrentDir) {
                            ImGui.popStyleColor();
                        }
                    }
                }
            }
            Card.end();

            // ==========================================================
            // 雷暴 (Thunderstorm)
            // ==========================================================
            boolean hasThunder = kf.getThunderIntensity() > 0.01f;
            if (Card.begin("weather.thunder", "雷暴", hasThunder)) {
                thunderFloat.set(kf.getThunderIntensity());
                PropertyRow.field("雷暴强度");
                if (ImGui.sliderFloat("##雷暴强度", thunderFloat.getData(), 0.0f, 1.0f, "%.2f")
                        && Float.isFinite(thunderFloat.get())) {
                    beginDragUndo(kf, "调整雷暴强度", false);
                    markCustom(kf);
                    kf.setThunderStrength(thunderFloat.get());
                    parameterChanged = true;
                }
                finishDragUndoIfDeactivated(kf, timelineModel, weatherController, ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("控制闪电、雷声、整体压暗效果，0 = 无雷，1 = 频繁闪电");
                }

                boolean thunderSubDisabled = kf.getThunderIntensity() <= 0.01f;
                if (thunderSubDisabled) {
                    InlineNotice.drawReason("当前雷暴强度为 0，增大雷暴强度后以下闪电选项才会生效");
                }
                ImGui.beginDisabled(thunderSubDisabled);
                try {
                    lightningFloat.set(kf.getLightningFrequency());
                    PropertyRow.field("闪电频率");
                    if (ImGui.sliderFloat("##闪电频率", lightningFloat.getData(), 0.0f, 5.0f, "%.2f")
                            && Float.isFinite(lightningFloat.get())) {
                        beginDragUndo(kf, "调整闪电频率", false);
                        markCustom(kf);
                        kf.setLightningFrequency(lightningFloat.get());
                        parameterChanged = true;
                    }
                    finishDragUndoIfDeactivated(kf, timelineModel, weatherController, ImGui.isItemDeactivatedAfterEdit());
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("每秒可能触发闪电的概率因子，值越高闪电越频繁");
                    }

                    visualOnlyThunderBool.set(kf.isVisualOnlyThunder());
                    PropertyRow.label("只视觉雷暴（导演安全模式）");
                    if (ImGui.checkbox("##只视觉雷暴（导演安全模式）", visualOnlyThunderBool)) {
                        WeatherSnapshot before = WeatherSnapshot.capture(kf);
                        markCustom(kf);
                        kf.setVisualOnlyThunder(visualOnlyThunderBool.get());
                        commitInstantUndo(kf, timelineModel, weatherController, before, "切换只视觉雷暴模式", false);
                        parameterChanged = true;
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("开启：只播放闪白和雷声，不会生成真实闪电或破坏世界（推荐）\n"
                                + "关闭：生成真实 LightningEntity，可能点火、影响世界（慎用）");
                    }
                } finally {
                    ImGui.endDisabled();
                }
            }
            Card.end();

            // ==========================================================
            // 天空/光照 (Sky / Lighting)
            // ==========================================================
            boolean hasSkyDarkness = kf.getStormDarkness() > 0.01f;
            if (Card.begin("weather.sky", "天空/光照", hasSkyDarkness)) {
                stormDarknessFloat.set(kf.getStormDarkness());
                PropertyRow.field("天空变暗");
                if (ImGui.sliderFloat("##天空变暗", stormDarknessFloat.getData(), 0.0f, 1.0f, "%.2f")
                        && Float.isFinite(stormDarknessFloat.get())) {
                    beginDragUndo(kf, "调整天空变暗", false);
                    markCustom(kf);
                    kf.setStormDarkness(stormDarknessFloat.get());
                    parameterChanged = true;
                }
                finishDragUndoIfDeactivated(kf, timelineModel, weatherController, ImGui.isItemDeactivatedAfterEdit());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("整体天空亮度降低（阴天效果），0 = 正常，1 = 完全黑");
                }
            }
            Card.end();

            // ==========================================================
            // 氛围粒子场 (Deterministic Ambient Particle Field)
            // ==========================================================
            var ambientPresets = com.director.atmosphere.AmbientParticlePreset.values();
            boolean hasAmbient = kf.getAmbientParticlePreset() != com.director.atmosphere.AmbientParticlePreset.NONE;
            if (Card.begin("weather.ambient_particles", "氛围粒子场", hasAmbient)) {
                String[] presetLabels = new String[ambientPresets.length];
                for (int i = 0; i < ambientPresets.length; i++) {
                    presetLabels[i] = ambientPresets[i].displayName();
                }
                ImInt presetIdx = new ImInt(kf.getAmbientParticlePreset().ordinal());
                PropertyRow.field("粒子类型");
                if (ImGui.combo("##ambient_preset", presetIdx, presetLabels)) {
                    int idx = Math.clamp(presetIdx.get(), 0, ambientPresets.length - 1);
                    WeatherSnapshot before = WeatherSnapshot.capture(kf);
                    markCustom(kf);
                    kf.setAmbientParticlePreset(ambientPresets[idx]);
                    commitInstantUndo(kf, timelineModel, weatherController, before, "切换氛围粒子类型", false);
                    parameterChanged = true;
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("纯确定性氛围微粒（尘埃/花粉/萤火虫/落叶/灰烬），预览、静帧与视频导出完全一致");
                }

                if (kf.getAmbientParticlePreset() != com.director.atmosphere.AmbientParticlePreset.NONE) {
                    float[] densArr = { kf.getAmbientParticleDensity() };
                    PropertyRow.field("粒子密度");
                    if (ImGui.sliderFloat("##ambient_density", densArr, 0.05f, 1.0f, "%.2f")
                            && Float.isFinite(densArr[0])) {
                        beginDragUndo(kf, "调整氛围粒子密度", false);
                        markCustom(kf);
                        kf.setAmbientParticleDensity(densArr[0]);
                        parameterChanged = true;
                    }
                    finishDragUndoIfDeactivated(kf, timelineModel, weatherController, ImGui.isItemDeactivatedAfterEdit());

                    float[] windArr = { kf.getAmbientParticleWindSpeed() };
                    PropertyRow.field("飘动风速");
                    if (ImGui.sliderFloat("##ambient_wind", windArr, 0.0f, 3.0f, "%.2f")
                            && Float.isFinite(windArr[0])) {
                        beginDragUndo(kf, "调整氛围粒子风速", false);
                        markCustom(kf);
                        kf.setAmbientParticleWindSpeed(windArr[0]);
                        parameterChanged = true;
                    }
                    finishDragUndoIfDeactivated(kf, timelineModel, weatherController, ImGui.isItemDeactivatedAfterEdit());

                    ImBoolean customBoxBool = new ImBoolean(kf.isAmbientParticleCustomBox());
                    PropertyRow.label("限定区域盒");
                    if (ImGui.checkbox("##ambient_custom_box", customBoxBool)) {
                        WeatherSnapshot before = WeatherSnapshot.capture(kf);
                        markCustom(kf);
                        kf.setAmbientParticleCustomBox(customBoxBool.get());
                        commitInstantUndo(kf, timelineModel, weatherController, before, "切换氛围粒子区域模式", false);
                        parameterChanged = true;
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("关闭：围绕当前相机世界空间无限平铺；开启：仅在指定世界区域盒内飘浮");
                    }

                    if (kf.isAmbientParticleCustomBox()) {
                        float[] centerArr = { kf.getAmbientBoxCenterX(), kf.getAmbientBoxCenterY(), kf.getAmbientBoxCenterZ() };
                        PropertyRow.field("区域中心");
                        if (ImGui.dragFloat3("##ambient_box_center", centerArr, 0.5f, -30000000f, 30000000f, "%.1f")) {
                            beginDragUndo(kf, "调整氛围区域中心", false);
                            markCustom(kf);
                            kf.setAmbientBoxCenter(centerArr[0], centerArr[1], centerArr[2]);
                            parameterChanged = true;
                        }
                        finishDragUndoIfDeactivated(kf, timelineModel, weatherController, ImGui.isItemDeactivatedAfterEdit());

                        float[] sizeArr = { kf.getAmbientBoxSizeX(), kf.getAmbientBoxSizeY(), kf.getAmbientBoxSizeZ() };
                        PropertyRow.field("区域尺寸");
                        if (ImGui.dragFloat3("##ambient_box_size", sizeArr, 0.5f, 2.0f, 128.0f, "%.1f")) {
                            beginDragUndo(kf, "调整氛围区域尺寸", false);
                            markCustom(kf);
                            kf.setAmbientBoxSize(sizeArr[0], sizeArr[1], sizeArr[2]);
                            parameterChanged = true;
                        }
                        finishDragUndoIfDeactivated(kf, timelineModel, weatherController, ImGui.isItemDeactivatedAfterEdit());

                        if (ImGui.button("使用当前相机位置##ambient_use_cam", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                            var client = net.minecraft.client.MinecraftClient.getInstance();
                            if (client != null && client.gameRenderer != null && client.gameRenderer.getCamera() != null) {
                                var pos = client.gameRenderer.getCamera().getPos();
                                WeatherSnapshot before = WeatherSnapshot.capture(kf);
                                markCustom(kf);
                                kf.setAmbientBoxCenter((float) pos.x, (float) pos.y, (float) pos.z);
                                commitInstantUndo(kf, timelineModel, weatherController, before, "定位氛围区域到相机", false);
                                parameterChanged = true;
                            }
                        }
                    }
                }
            }
            Card.end();
        } finally {
            ImGui.endDisabled();
        }

        // ==========================================================
        // 触发天气控制器刷新与脏标记
        // ==========================================================
        if (parameterChanged) {
            if (timelineModel != null) {
                timelineModel.markDirty();
            }
            weatherController.rebuildFromActiveTrack();
            weatherController.previewAt(kf.getTime());
        } else if (timeChanged) {
            if (timelineModel != null) {
                timelineModel.markDirty();
            }
            weatherController.rebuildFromActiveTrack();
        }

        return parameterChanged || timeChanged;
    }

    /**
     * 绘制风方向可视化控件（方向盘）。
     *
     * <p>与 Minecraft 世界坐标系一致：0° = 东（+X，右），90° = 南（+Z，下），
     * 180° = 西（-X，左），270° = 北（-Z，上）。</p>
     *
     * @param angleDeg 角度值（度），拖拽时就地修改
     * @return 本帧是否结束拖拽交互
     */
    private boolean drawWindDirectionDial(float[] angleDeg) {
        final float radius = UITheme.scaled(42.0f);
        final float labelMargin = UITheme.scaled(16.0f);
        final float boxSize = (radius + labelMargin) * 2.0f;

        ImGui.text("风方向");

        ImGui.pushID("风方向");
        ImGui.invisibleButton("##wind_dir", boxSize, boxSize);

        float cx = ImGui.getItemRectMinX() + labelMargin + radius;
        float cy = ImGui.getItemRectMinY() + labelMargin + radius;
        drawWindDialGraphics(angleDeg[0], radius, cx, cy);

        if (ImGui.isItemActive()) {
            float mx = ImGui.getIO().getMousePosX();
            float my = ImGui.getIO().getMousePosY();
            float vx = mx - cx;
            float vy = my - cy;
            if (vx * vx + vy * vy > 1e-4f) {
                // ImGui +X 向右(东=0°)，+Y 向下(南=90°)，直接与世界坐标系一致
                float newAngle = (float) Math.toDegrees(Math.atan2(vy, vx));
                while (newAngle < 0f) {
                    newAngle += 360f;
                }
                while (newAngle >= 360f) {
                    newAngle -= 360f;
                }
                angleDeg[0] = newAngle;
            }
        }
        boolean deactivated = ImGui.isItemDeactivated();
        ImGui.popID();
        return deactivated;
    }

    private static void drawWindDialGraphics(float angleDeg, float radius, float cx, float cy) {
        var drawList = ImGui.getWindowDrawList();
        float ringThickness = UITheme.scaled(2.0f);
        float tickLength = UITheme.scaled(7.0f);
        float tickThickness = UITheme.scaled(1.5f);
        float pointerThickness = UITheme.scaled(3.0f);
        float dotRadius = UITheme.scaled(3.5f);
        float textPad = UITheme.scaled(4.0f);

        drawList.addCircle(cx, cy, radius, 0xFFAAAAAA, 32, ringThickness);

        // 四个主方位刻度：东(0°)、南(90°)、西(180°)、北(270°)
        drawList.addLine(cx + radius - tickLength, cy, cx + radius, cy, 0xFF888888, tickThickness);
        drawList.addLine(cx, cy + radius - tickLength, cx, cy + radius, 0xFF888888, tickThickness);
        drawList.addLine(cx - radius + tickLength, cy, cx - radius, cy, 0xFF888888, tickThickness);
        drawList.addLine(cx, cy - radius + tickLength, cx, cy - radius, 0xFF888888, tickThickness);

        // 方位文字标注
        drawCardinalLabel(drawList, "东", cx + radius + textPad, cy, 0.0f, 0.5f);
        drawCardinalLabel(drawList, "南", cx, cy + radius + textPad, 0.5f, 0.0f);
        drawCardinalLabel(drawList, "西", cx - radius - textPad, cy, 1.0f, 0.5f);
        drawCardinalLabel(drawList, "北", cx, cy - radius - textPad, 0.5f, 1.0f);

        // 当前风向指针：0° 指向正右（东），顺时针增加
        double rad = Math.toRadians(angleDeg);
        float dx = (float) Math.cos(rad);
        float dy = (float) Math.sin(rad);
        float pointerLen = radius - UITheme.scaled(5.0f);

        drawList.addLine(cx, cy, cx + dx * pointerLen, cy + dy * pointerLen, 0xFF00CCFF, pointerThickness);
        drawList.addCircleFilled(cx, cy, dotRadius, 0xFF00CCFF, 12);
    }

    private static void drawCardinalLabel(
            imgui.ImDrawList drawList, String text, float anchorX, float anchorY, float alignX, float alignY) {
        ImVec2 size = new ImVec2();
        ImGui.calcTextSize(size, text);
        float x = anchorX - size.x * alignX;
        float y = anchorY - size.y * alignY;
        drawList.addText(x, y, 0xFFCCCCCC, text);
    }

    @Override
    public Class<WeatherKeyframe> getTargetType() {
        return WeatherKeyframe.class;
    }

    @Override
    public String getAdapterName() {
        return "天气关键帧";
    }

    private static void markCustom(WeatherKeyframe kf) {
        if (kf.getWeatherType() != WeatherKeyframe.WeatherType.CUSTOM) {
            kf.setWeatherType(WeatherKeyframe.WeatherType.CUSTOM);
        }
    }

    private void revertPendingDragIfNeeded(TimelineWeatherController weatherController) {
        if (editingKeyframe != null && dragOriginSnapshot != null) {
            dragOriginSnapshot.applyTo(editingKeyframe);
            if (weatherController != null) {
                weatherController.rebuildFromActiveTrack();
            }
        }
        dragOriginSnapshot = null;
        dragOriginDescription = null;
        dragTimeOnly = false;
    }

    private void resetTransientState(WeatherKeyframe next) {
        revertPendingDragIfNeeded(TimelineWeatherController.getInstance());
        editingKeyframe = next;
    }

    private void beginDragUndo(WeatherKeyframe kf, String description, boolean timeOnly) {
        if (dragOriginSnapshot == null) {
            dragOriginSnapshot = WeatherSnapshot.capture(kf);
            dragOriginDescription = description;
            dragTimeOnly = timeOnly;
        }
    }

    private void finishDragUndoIfDeactivated(
            WeatherKeyframe kf,
            TimelineModel timelineModel,
            TimelineWeatherController weatherController,
            boolean deactivated) {
        if (!deactivated || dragOriginSnapshot == null) {
            return;
        }
        WeatherSnapshot before = dragOriginSnapshot;
        WeatherSnapshot after = WeatherSnapshot.capture(kf);
        String desc = dragOriginDescription != null ? dragOriginDescription : "修改天气关键帧";
        boolean timeOnly = dragTimeOnly;
        dragOriginSnapshot = null;
        dragOriginDescription = null;
        dragTimeOnly = false;

        if (!after.equals(before) && timelineModel != null) {
            before.applyTo(kf);
            executeWeatherCommand(kf, timelineModel, weatherController, before, after, desc, timeOnly);
        }
    }

    private void commitInstantUndo(
            WeatherKeyframe kf,
            TimelineModel timelineModel,
            TimelineWeatherController weatherController,
            WeatherSnapshot before,
            String description,
            boolean timeOnly) {
        WeatherSnapshot after = WeatherSnapshot.capture(kf);
        if (!after.equals(before) && timelineModel != null) {
            before.applyTo(kf);
            executeWeatherCommand(kf, timelineModel, weatherController, before, after, description, timeOnly);
        }
    }

    private static void executeWeatherCommand(
            WeatherKeyframe kf,
            TimelineModel timelineModel,
            TimelineWeatherController weatherController,
            WeatherSnapshot before,
            WeatherSnapshot after,
            String description,
            boolean timeOnly) {
        Runnable undo = () -> {
            before.applyTo(kf);
            weatherController.rebuildFromActiveTrack();
            if (!timeOnly) {
                weatherController.previewAt(kf.getTime());
            }
        };
        Runnable redo = () -> {
            after.applyTo(kf);
            weatherController.rebuildFromActiveTrack();
            if (!timeOnly) {
                weatherController.previewAt(kf.getTime());
            }
        };
        TimelineCommandBridge.execute(new StateChangeCommand(timelineModel, description, undo, redo));
    }

    private record WeatherSnapshot(
            float time,
            WeatherKeyframe.WeatherType weatherType,
            TimelineInterpolation interpolation,
            float rainStrength,
            float snowStrength,
            WeatherKeyframe.RainType rainType,
            float rainParticleDensity,
            float puddleLevel,
            float thunderStrength,
            float lightningFrequency,
            boolean visualOnlyThunder,
            float windStrength,
            float windDirectionDegrees,
            float stormDarkness,
            float cloudDensity,
            float cloudSpeed,
            float cloudBrightness,
            com.director.atmosphere.AmbientParticlePreset ambientParticlePreset,
            float ambientParticleDensity,
            float ambientParticleWindSpeed,
            boolean ambientParticleCustomBox,
            float ambientBoxCenterX,
            float ambientBoxCenterY,
            float ambientBoxCenterZ,
            float ambientBoxSizeX,
            float ambientBoxSizeY,
            float ambientBoxSizeZ) {

        static WeatherSnapshot capture(WeatherKeyframe kf) {
            return new WeatherSnapshot(
                    kf.getTime(),
                    kf.getWeatherType(),
                    kf.getInterpolation(),
                    kf.getRainStrength(),
                    kf.getSnowStrength(),
                    kf.getRainType(),
                    kf.getRainParticleDensity(),
                    kf.getPuddleLevel(),
                    kf.getThunderStrength(),
                    kf.getLightningFrequency(),
                    kf.isVisualOnlyThunder(),
                    kf.getWindStrength(),
                    kf.getWindDirectionDegrees(),
                    kf.getStormDarkness(),
                    kf.getCloudDensity(),
                    kf.getCloudSpeed(),
                    kf.getCloudBrightness(),
                    kf.getAmbientParticlePreset(),
                    kf.getAmbientParticleDensity(),
                    kf.getAmbientParticleWindSpeed(),
                    kf.isAmbientParticleCustomBox(),
                    kf.getAmbientBoxCenterX(),
                    kf.getAmbientBoxCenterY(),
                    kf.getAmbientBoxCenterZ(),
                    kf.getAmbientBoxSizeX(),
                    kf.getAmbientBoxSizeY(),
                    kf.getAmbientBoxSizeZ());
        }

        void applyTo(WeatherKeyframe kf) {
            kf.setTime(time);
            if (weatherType != null) {
                kf.setWeatherType(weatherType);
            }
            if (interpolation != null) {
                kf.setInterpolation(interpolation);
            }
            kf.setRainStrength(rainStrength);
            kf.setSnowStrength(snowStrength);
            if (rainType != null) {
                kf.setRainType(rainType);
            }
            kf.setRainParticleDensity(rainParticleDensity);
            kf.setPuddleLevel(puddleLevel);
            kf.setThunderStrength(thunderStrength);
            kf.setLightningFrequency(lightningFrequency);
            kf.setVisualOnlyThunder(visualOnlyThunder);
            kf.setWindStrength(windStrength);
            kf.setWindDirectionDegrees(windDirectionDegrees);
            kf.setStormDarkness(stormDarkness);
            kf.setCloudDensity(cloudDensity);
            kf.setCloudSpeed(cloudSpeed);
            kf.setCloudBrightness(cloudBrightness);
            kf.setAmbientParticlePreset(ambientParticlePreset);
            kf.setAmbientParticleDensity(ambientParticleDensity);
            kf.setAmbientParticleWindSpeed(ambientParticleWindSpeed);
            kf.setAmbientParticleCustomBox(ambientParticleCustomBox);
            kf.setAmbientBoxCenter(ambientBoxCenterX, ambientBoxCenterY, ambientBoxCenterZ);
            kf.setAmbientBoxSize(ambientBoxSizeX, ambientBoxSizeY, ambientBoxSizeZ);
        }
    }
}
