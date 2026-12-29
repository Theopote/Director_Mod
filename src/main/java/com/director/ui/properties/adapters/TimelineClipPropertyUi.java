package com.director.ui.properties.adapters;

import com.director.ui.feedback.InlineNotice;
import com.director.core.DirectorServices;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.WholeContainerAnimation;
import com.director.core.animation.WholeContainerAnimationPresets;
import com.director.core.animation.WholeContainerAnimationConfig;
import com.director.core.animation.easing.EasingFunction;
import com.director.core.animation.transform.AnimationTransformerFactory;
import com.director.core.animation.transform.IAnimationTransformer;
import com.director.core.container.AnimationMode;
import com.director.core.animation.effect.BlockEffectRegistry;
import com.director.core.animation.effect.EffectInstance;
import com.director.core.animation.effect.EffectType;
import com.director.core.animation.effect.IBlockEffect;
import com.director.core.animation.effect.preset.EffectPreset;
import com.director.core.animation.effect.preset.EffectPresetRegistry;
import com.director.core.animation.sequence.ConcurrencyMode;
import com.director.core.animation.sequence.SequenceMode;
import com.director.core.animation.sequence.SequenceParameters;
import com.director.core.animation.sequence.TimeMappingStrategy;
import com.director.core.animation.sequence.evaluator.FillType;
import com.director.core.animation.sequence.evaluator.FlowType;
import com.director.core.animation.sequence.evaluator.FloodSeedMode;
import com.director.core.animation.sequence.evaluator.OriginType;
import com.director.i18n.ClipPropertyUiI18n;
import com.director.i18n.DirectorLang;
import com.director.i18n.TransformerUiI18n;
import com.director.ui.util.EffectClipboardManager;
import com.director.ui.theme.UITheme;
import com.director.timeline.model.TimelineClip;
import com.director.ui.theme.Icons;
import imgui.ImDrawList;
import com.director.ui.properties.NumericFieldReset;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.Card;

import imgui.ImGui;
import imgui.ImVec2;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiHoveredFlags;
import imgui.flag.ImGuiTreeNodeFlags;
import imgui.type.ImBoolean;
import imgui.type.ImInt;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Vec3d;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Shared ImGui rendering for container and demolition {@link TimelineClip} property panels.
 */
public class TimelineClipPropertyUi {

    private static final Logger LOGGER = LoggerFactory.getLogger(TimelineClipPropertyUi.class);

    enum SectionFilter {
        ALL("gui.director.properties.clip.tab_all"),
        BASIC("gui.director.properties.clip.tab_basic"),
        ANIMATION("gui.director.properties.clip.tab_animation"),
        SEQUENCE("gui.director.properties.clip.tab_sequence"),
        EFFECTS("gui.director.properties.clip.tab_effects");

        private final String langKey;

        SectionFilter(String langKey) {
            this.langKey = langKey;
        }

        String label() {
            return com.director.i18n.DirectorI18n.translate(langKey);
        }
    }

    private SectionFilter activeSection = SectionFilter.ALL;
    private final ImInt addEffectSelectedIndex = new ImInt(0);
    private final ImBoolean showSequenceAdvanced = new ImBoolean(false);
    private final ImInt animationModeIndex = new ImInt();
    private final ImInt easingFunctionIndex = new ImInt();
    private final ImBoolean opacityFade = new ImBoolean(false);
    private TimelineClip pendingEffectConfirmClip;
    private com.director.timeline.model.TimelineModel pendingEffectConfirmModel;
    private EffectPreset pendingPresetToReplace;
    private boolean pendingClearAllEffects;

    private void clearPendingEffectConfirmation() {
        pendingEffectConfirmClip = null;
        pendingEffectConfirmModel = null;
        pendingPresetToReplace = null;
        pendingClearAllEffects = false;
    }

    private void syncPendingEffectConfirmation(TimelineClip clip, boolean readOnly, boolean hasEffects) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (readOnly || !hasEffects || clip != pendingEffectConfirmClip || model != pendingEffectConfirmModel) {
            clearPendingEffectConfirmation();
        }
    }

    private static String ellipsizeHeader(String text, float maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0f) {
            return "";
        }
        if (ImGui.calcTextSize(text).x <= maxWidth) {
            return text;
        }
        String ellipsis = "...";
        float ellipsisW = ImGui.calcTextSize(ellipsis).x;
        if (ellipsisW >= maxWidth) {
            return ellipsis;
        }
        int lo = 0;
        int hi = text.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (ImGui.calcTextSize(text.substring(0, mid)).x + ellipsisW <= maxWidth) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return text.substring(0, lo) + ellipsis;
    }

    /**
     * 渲染顶部紧凑片段摘要条：关联容器名 + 定位容器按钮 + 起止时间与模式徽章。
     */
    private void renderClipSummaryStrip(TimelineClip clip, TimelineClipUiVariant variant) {
        if (clip == null) {
            return;
        }
        boolean demolition = variant == TimelineClipUiVariant.DEMOLITION;
        var config = clip.getAnimationConfigForEditing();
        boolean wholeContainer = config != null && config.isWholeContainer();
        com.director.core.container.Container container = null;
        if (clip.getBoundContainerId() != null) {
            try {
                container = DirectorServices.get().containers().getContainer(clip.getBoundContainerId());
            } catch (Exception ignored) {
            }
        }
        String title = container != null && container.getName() != null && !container.getName().isEmpty()
                ? container.getName()
                : (clip.getBoundContainerName() != null && !clip.getBoundContainerName().isEmpty()
                        ? clip.getBoundContainerName()
                        : (clip.getLabel() != null && !clip.getLabel().isEmpty()
                                ? clip.getLabel()
                                : com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.unnamed")));

        float btnSize = UITheme.Spacing.BUTTON_HEIGHT;
        float spx = ImGui.getStyle().getItemSpacing().x;
        float rowRightX = ImGui.getCursorPosX() + ImGui.getContentRegionAvailX();

        String kindBadge = com.director.i18n.DirectorI18n.translate(demolition
                ? "gui.director.properties.clip.badge_demolition"
                : "gui.director.properties.clip.badge_build");

        ImGui.alignTextToFramePadding();
        ImGui.text(Icons.CONTAINER + " [" + kindBadge + "] " + title);
        if (container != null) {
            final com.director.core.container.Container targetContainer = container;
            ImGui.sameLine(Math.max(ImGui.getCursorPosX() + spx, rowRightX - btnSize));
            if (ImGui.button(Icons.CROSSHAIR + "##clip_select_container", btnSize, btnSize)) {
                DirectorServices.get().containers().selectContainer(targetContainer);
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.select_bound_container"));
            }
        }

        String modeSummary;
        if (wholeContainer) {
            var eff = config.getWholeContainer() != null ? config.getWholeContainer().getEffect() : null;
            boolean exitPhase = config.getPhase() == ClipAnimationConfig.AnimationPhase.EXIT;
            modeSummary = wholeText("whole") + (eff != null ? " · " + wholeEffectDisplayName(eff, exitPhase) : "");
        } else {
            AnimationMode mode = config != null && config.getMode() != null ? config.getMode() : AnimationMode.INSTANT;
            modeSummary = wholeText("per_block") + " · " + mode.getDisplayName();
        }
        ImGui.textDisabled(String.format("%s %.2fs %s %.2fs (%.2fs)  |  %s",
                Icons.CLOCK, clip.getStartTime(), Icons.ARROW_RIGHT, clip.getEndTime(), clip.getLength(), modeSummary));
        UITheme.spacingSmall();
    }

    /**
     * 渲染顶部紧凑分区切换条（全部 / 基础 / 序列 / 动画 / 特效），减少长属性面板的滚动负担。
     */
    SectionFilter renderSectionFilterBar(TimelineClip clip, int effectCount) {
        return renderSectionFilterBar(clip, effectCount, TimelineClipUiVariant.CONTAINER);
    }

    SectionFilter renderSectionFilterBar(TimelineClip clip, int effectCount, TimelineClipUiVariant variant) {
        renderClipSummaryStrip(clip, variant);
        boolean wholeContainer = clip != null
                && clip.getAnimationConfigForEditing() != null
                && clip.getAnimationConfigForEditing().isWholeContainer();
        if (wholeContainer && activeSection == SectionFilter.SEQUENCE) {
            activeSection = SectionFilter.ALL;
        }

        SectionFilter[] visibleSections = wholeContainer
                ? new SectionFilter[]{SectionFilter.ALL, SectionFilter.BASIC, SectionFilter.ANIMATION, SectionFilter.EFFECTS}
                : SectionFilter.values();

        float spx = ImGui.getStyle().getItemSpacing().x;
        float avail = ImGui.getContentRegionAvailX();
        float btnW = Math.max(UITheme.scaled(36f), (avail - spx * (visibleSections.length - 1)) / visibleSections.length);
        float btnH = UITheme.Spacing.BUTTON_HEIGHT;

        for (int i = 0; i < visibleSections.length; i++) {
            SectionFilter sec = visibleSections[i];
            if (i > 0) {
                ImGui.sameLine();
            }
            boolean selected = activeSection == sec;
            String text = sec == SectionFilter.EFFECTS && !wholeContainer && effectCount > 0
                    ? sec.label() + "(" + effectCount + ")"
                    : sec.label();
            if (selected) {
                float[] fill = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
                ImGui.pushStyleColor(ImGuiCol.Button, fill[0], fill[1], fill[2], fill[3]);
                ImGui.pushStyleColor(ImGuiCol.ButtonHovered, fill[0], fill[1], fill[2], fill[3]);
            }
            try {
                if (ImGui.button(text + "##clipSec_" + sec.name(), btnW, btnH)) {
                    activeSection = sec;
                }
            } finally {
                if (selected) {
                    ImGui.popStyleColor(2);
                }
            }
        }
        ImGui.separator();
        return activeSection;
    }
    private static final int EASING_CURVE_SAMPLES = 100;
    private float[] easingCurveCache = new float[EASING_CURVE_SAMPLES];
    private EasingFunction cachedEasingFunction = null;

    // ImGui dragFloat 的 format 必须为纯 ASCII printf 格式；含中文会导致 imgui-java 原生崩溃。
    private static final String IMGUI_FMT_FLOAT0 = "%.0f";
    private static final String IMGUI_FMT_FLOAT1 = "%.1f";
    private static final String IMGUI_FMT_FLOAT2 = "%.2f";

    private int animationParamsSkipFrames = 0;
    private final Map<TimelineClip, com.director.timeline.model.TimelineModel> pendingSoundRefreshes =
            new java.util.WeakHashMap<>();

    void queueSoundRefresh(TimelineClip clip, boolean modified) {
        if (!modified) return;
        pendingSoundRefreshes.put(clip, DirectorServices.get().containerTimeline().getTimelineModel());
    }
    private final TimelineClipEditSession clipEdits =
            new TimelineClipEditSession(clip ->
                    com.director.ui.timeline.audio.TimelineAudioService.getInstance()
                            .refreshAutoSoundEventsIfNeeded(clip));

    void beginClipEdit(TimelineClip clip) {
        clipEdits.beginFrame(DirectorServices.get().containerTimeline().getTimelineModel(), clip);
    }

    void endClipEdit(TimelineClip clip, boolean modified) {
        clipEdits.endFrame(modified, ImGui.isAnyItemActive(), wholeText("edit"));
    }

    void cancelClipEdit() {
        clipEdits.cancel();
    }

    void finishClipEditIfIdle(TimelineClip clip) {
        // Observe selection/project changes even when every section is collapsed.
        clipEdits.beginFrame(DirectorServices.get().containerTimeline().getTimelineModel(), clip);
        clipEdits.finishIfIdle(ImGui.isAnyItemActive());
        if (!ImGui.isAnyItemActive() && !pendingSoundRefreshes.isEmpty()) {
            var pending = new java.util.HashMap<>(pendingSoundRefreshes);
            pendingSoundRefreshes.clear();
            var activeModel = DirectorServices.get().containerTimeline().getTimelineModel();
            pending.forEach((clipToRefresh, model) -> {
                if (model != null && model == activeModel && model.findTrackForClip(clipToRefresh) != null)
                    com.director.ui.timeline.audio.TimelineAudioService.getInstance()
                            .refreshAutoSoundEventsIfNeeded(clipToRefresh);
            });
        }
    }

    static String[] getEasingFunctionLabels() {
        try {
            return buildEasingLabels();
        } catch (Exception e) {
            LOGGER.error("初始化缓动函数标签失败: {}", e.getMessage(), e);
            return new String[] { EasingFunction.LINEAR.getDisplayName() };
        }
    }

    /**
     * 构建缓动函数标签数组
     */
    static String[] buildEasingLabels() {
        EasingFunction[] functions = EasingFunction.values();
        String[] labels = new String[functions.length];
        for (int i = 0; i < functions.length; i++) {
            labels[i] = functions[i].getDisplayName();
        }
        return labels;
    }

    /**
     * 构建枚举标签缓存
     */
    static <T extends Enum<T>> String[] buildEnumLabels(T[] values) {
        return Arrays.stream(values).map(v -> {
            try {
                return (String) v.getClass().getMethod("getDisplayName").invoke(v);
            } catch (Exception e) {
                return v.toString();
            }
        }).toArray(String[]::new);
    }

    /**
     * 获取枚举的显示名称数组（复用 buildEnumLabels 逻辑）
     */
    <T extends Enum<T>> String[] getAllEnumDisplayNames(T[] values) {
        return buildEnumLabels(values);
    }

    float getFloatParam(Map<String, Object> params) {
        return com.director.core.animation.ClipAnimationConfig.opacityFadeIntensity(params);
    }

    /**
     * 安全获取布尔参数
     *
     * @param params 参数Map
     * @return 参数值或默认值
     */
    boolean getBooleanParam(Map<String, Object> params) {
        if (params == null)
            return false;
        Object val = params.get("opacityFade");
        if (val == null) {
            return false;
        }
        return switch (val) {
            case Boolean b -> b;
            case String s -> Boolean.parseBoolean(s);
            default -> {
                LOGGER.warn("参数 {} 类型不匹配，期望 Boolean 或 String，实际: {}", "opacityFade", val.getClass().getSimpleName());
                yield false;
            }
        };
    }

    /**
     * 渲染「序列行为」面板
     * <p>
     * 新版 UI 采用 Flow + Fill + Origin + Weight + Modifiers 的 3 步流水线：
     * <p>
     * 1. 切分方式 (Flow) —— 决定整体波浪的方向/形状（按层、球形、柱形、随机）
     * 2. 起始锚点 (Origin) —— 决定从哪里开始（底部中心、几何中心、自定义）
     * 3. 内部填充 (Fill) —— 决定局部纹理（线性扫描、径向、螺旋、噪点）
     * 4. 层级分离度 + 修饰 —— 实现"严格分层 / 软过渡 + 反向 / 往复"
     */

    boolean renderBasicProperties(TimelineClip clip, TimelineClipUiVariant variant) {
        boolean modified = false;
        ClipAnimationConfig config = clip.getAnimationConfigForEditing();

        PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.BASIC_START_TIME));
        float[] startVal = { clip.getStartTime() };
        if (ImGui.dragFloat("##StartTime", startVal, 0.05f, 0f, 10000f, "%.2fs")) {
            clip.setStartTime(Math.max(0f, startVal[0]));
            modified = true;
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.BASIC_START_TIME_TOOLTIP));
        }

        PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.BASIC_DURATION));
        float[] lengthVal = { clip.getLength() };
        if (ImGui.dragFloat("##Length", lengthVal, 0.05f, 0.05f, 10000f, "%.2fs")) {
            clip.setLength(lengthVal[0]);
            modified = true;
        }
        if (ImGui.isItemHovered()) {
            String lengthTooltip = variant == TimelineClipUiVariant.DEMOLITION
                    ? ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.BASIC_DURATION_TOOLTIP_DEMOLITION)
                    : ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.BASIC_DURATION_TOOLTIP_BUILD);
            ImGui.setTooltip(config != null && config.isWholeContainer()
                    ? wholeText("clip_span_hint") : lengthTooltip);
        }

        var timelineModel = DirectorServices.get().containerTimeline().getTimelineModel();
        if (timelineModel != null) {
            float playhead = Math.max(0f, timelineModel.getCurrentTime());
            float spx = ImGui.getStyle().getItemSpacing().x;
            float halfW = Math.max(UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
            float btnH = UITheme.Spacing.BUTTON_HEIGHT;
            if (ImGui.button(Icons.ALIGN_LEFT + " "
                    + com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.snap_start")
                    + "##clip_snap_start", halfW, btnH)) {
                clip.setStartTime(playhead);
                modified = true;
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(com.director.i18n.DirectorI18n.translate(
                        "gui.director.properties.clip.snap_start_tooltip", playhead));
            }
            ImGui.sameLine();
            boolean canSnapEnd = playhead > clip.getStartTime() + 0.05f;
            ImGui.beginDisabled(!canSnapEnd);
            if (ImGui.button(Icons.ALIGN_RIGHT + " "
                    + com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.snap_end")
                    + "##clip_snap_end", halfW, btnH) && canSnapEnd) {
                clip.setLength(playhead - clip.getStartTime());
                modified = true;
            }
            if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(canSnapEnd
                        ? com.director.i18n.DirectorI18n.translate(
                                "gui.director.properties.clip.snap_end_tooltip", playhead, playhead - clip.getStartTime())
                        : com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.snap_end_disabled"));
            }
            ImGui.endDisabled();
        }

        int clipColor = clip.getColor();
        float[] colorRGBA = colorIntToFloat(clipColor);
        PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.BASIC_CLIP_COLOR));
        if (ImGui.colorEdit4("##clip_basic_clip_color", colorRGBA,
                imgui.flag.ImGuiColorEditFlags.NoAlpha |
                        imgui.flag.ImGuiColorEditFlags.DisplayRGB |
                        imgui.flag.ImGuiColorEditFlags.InputRGB)) {
            int newColor = colorFloatToInt(colorRGBA);
            clip.setColor(newColor);
            modified = true;
        }

        return modified;
    }

    /**
     * 渲染独立的「淡化与透视」卡片内容（遮挡透视 + 动画后淡化），默认折叠以保持首屏整洁。
     * 拆除片段播完后不留方块，仅保留「淡化前方已建容器」，隐藏无意义的「允许被后续片段淡化」与「动画后淡化」。
     */
    boolean renderFadeAndVisibilitySection(TimelineClip clip, TimelineClipUiVariant variant) {
        boolean modified = false;
        boolean demolition = variant == TimelineClipUiVariant.DEMOLITION;
        ClipAnimationConfig config = clip.getAnimationConfigForEditing();

        if (!demolition) {
            UITheme.subheading(com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.occlusion_fade_subheading"));
        }

        ImBoolean autoFade = new ImBoolean(clip.isAutoFadePreviousClips());
        PropertyRow.label(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.BASIC_AUTO_FADE_PREVIOUS));
        if (ImGui.checkbox("##clip_basic_auto_fade_previous", autoFade)) {
            clip.setAutoFadePreviousClips(autoFade.get());
            modified = true;
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.auto_fade_previous_tooltip"));
        }

        if (clip.isAutoFadePreviousClips()) {
            float[] opacity = { clip.getAutoFadeOpacity() };
            PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.BASIC_FADE_OPACITY));
            if (ImGui.sliderFloat("##clip_basic_fade_opacity", opacity, 0.0f, 1.0f, "%.2f")) {
                clip.setAutoFadeOpacity(opacity[0]);
                modified = true;
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.auto_fade_opacity_tooltip"));
            }
            ImBoolean onlyOccluding = new ImBoolean(clip.isAutoFadeOnlyOccluding());
            PropertyRow.label(com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.auto_fade_only_occluding"));
            if (ImGui.checkbox("##clip_basic_auto_fade_only_occluding", onlyOccluding)) {
                clip.setAutoFadeOnlyOccluding(onlyOccluding.get());
                modified = true;
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.auto_fade_only_occluding_tooltip"));
            }
        }

        if (demolition) {
            return modified;
        }

        if (config != null) {
            ImBoolean occlusionTransparency = new ImBoolean(config.isOcclusionTransparencyEnabled());
            PropertyRow.label(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.BASIC_OCCLUSION_TRANSPARENCY));
            if (ImGui.checkbox("##clip_basic_occlusion_transparency", occlusionTransparency)) {
                config.setOcclusionTransparencyEnabled(occlusionTransparency.get());
                modified = true;
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.occlusion_transparency_tooltip"));
            }
        }

        ImGui.separator();

        UITheme.subheading(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.BASIC_POST_ANIMATION_FADE_HEADER));
        ImBoolean fadeEnabled = new ImBoolean(clip.isPostAnimationFadeEnabled());
        PropertyRow.label(com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.post_fade_enable"));
        if (ImGui.checkbox("##clip_post_fade_enabled", fadeEnabled)) {
            clip.setPostAnimationFadeEnabled(fadeEnabled.get());
            modified = true;
        }
        ImGui.textWrapped(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.BASIC_POST_ANIMATION_FADE_HINT));
        UITheme.spacingSmall();

        boolean postFadeActive = fadeEnabled.get();
        ImGui.beginDisabled(!postFadeActive);
        float[] fadeStart = { clip.getPostAnimationFadeStart() };
        PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.BASIC_FADE_START_SECONDS));
        if (ImGui.dragFloat("##clip_basic_fade_start_seconds", fadeStart, 0.1f, 0.0f, 10.0f, "%.1fs")) {
            clip.setPostAnimationFadeStart(fadeStart[0]);
            if (clip.getPostAnimationFadeEnd() < fadeStart[0]) {
                clip.setPostAnimationFadeEnd(fadeStart[0]);
            }
            modified = true;
        }

        float[] fadeEnd = { Math.max(fadeStart[0], clip.getPostAnimationFadeEnd()) };
        PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.BASIC_FADE_END_SECONDS));
        if (ImGui.dragFloat("##clip_basic_fade_end_seconds", fadeEnd, 0.1f, fadeStart[0], 30.0f, "%.1fs")) {
            clip.setPostAnimationFadeEnd(Math.max(fadeStart[0], fadeEnd[0]));
            modified = true;
        }
        ImGui.endDisabled();

        if (!postFadeActive) {
            ImGui.textDisabled(com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.post_fade_disabled_off"));
        } else if (fadeEnd[0] > fadeStart[0]) {
            float fadeDuration = fadeEnd[0] - fadeStart[0];
            ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.BASIC_FADE_DURATION_INFO,
                    fadeDuration, fadeStart[0], fadeEnd[0]));
        } else if (fadeEnd[0] == fadeStart[0] && fadeStart[0] > 0.0f) {
            InlineNotice.draw(InlineNotice.Level.WARNING, ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.BASIC_FADE_INSTANT_WARNING));
        } else {
            ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.BASIC_FADE_DISABLED));
        }

        return modified;
    }

    private static String wholeEffectDisplayName(WholeContainerAnimationConfig.Effect effect, boolean exit) {
        return switch (effect) {
            case SCALE -> wholeText(exit ? "shrink" : "scale");
            case FLY -> wholeText(exit ? "fly_out" : "fly_in");
            case ROTATE -> wholeText(exit ? "rotate_out" : "rotate_in");
            case TRANSFORM -> wholeText(exit ? "transform_out" : "transform_in");
            case FADE -> wholeText(exit ? "fade_out" : "fade_in");
            case INSTANT -> wholeText(exit ? "instant_out" : "instant_in");
        };
    }

    boolean renderAnimationSettings(TimelineClip clip, TimelineClipUiVariant variant) {
        try {
            return renderAnimationSettingsInternal(clip, TimelineClipAnimationPolicy.forVariant(variant));
        } catch (Exception e) {
            LOGGER.error("渲染动画设置时发生异常: {}", e.getMessage(), e);
            InlineNotice.draw(InlineNotice.Level.ERROR, ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.ERROR_RENDER_ANIMATION, e.getMessage()));
            return false;
        }
    }

    private boolean renderAnimationSettingsInternal(TimelineClip clip, TimelineClipAnimationPolicy policy) {
        boolean modified = false;

        ClipAnimationConfig config = clip.getAnimationConfigForEditing();
        if (config == null) {
            LOGGER.warn("片段的动画配置为空");
            ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.ANIMATION_CONFIG_EMPTY));
            return false;
        }

        AnimationMode currentMode = config.getMode();
        if (currentMode == null) {
            currentMode = AnimationMode.INSTANT;
            config.setMode(currentMode);
        }

        String currentEasing = config.getEasing();
        if (currentEasing == null || currentEasing.isEmpty()) {
            currentEasing = EasingFunction.LINEAR.name();
            config.setEasing(currentEasing);
        }

        UITheme.subheading(policy.sectionTitle());
        if (policy.sectionHint() != null) {
            UITheme.label(policy.sectionHint(), UITheme.DarkTheme.TEXT_DISABLED);
            UITheme.spacingSmall();
        }

        if (config.getPhase() != policy.phase()) {
            config.setPhase(policy.phase());
            modified = true;
        }

        PropertyRow.label(wholeText("scope"));
        boolean isWholeScope = config.isWholeContainer();
        float scopeSpx = ImGui.getStyle().getItemSpacing().x;
        float scopeBtnW = Math.max(UITheme.scaled(48f), (ImGui.getContentRegionAvailX() - scopeSpx) * 0.5f);
        float scopeBtnH = UITheme.Spacing.BUTTON_HEIGHT;
        float[] activeFill = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
        if (!isWholeScope) {
            ImGui.pushStyleColor(ImGuiCol.Button, activeFill[0], activeFill[1], activeFill[2], activeFill[3]);
            ImGui.pushStyleColor(ImGuiCol.ButtonHovered, activeFill[0], activeFill[1], activeFill[2], activeFill[3]);
        }
        try {
            if (ImGui.button(wholeText("per_block") + "##clip_scope_per_block", scopeBtnW, scopeBtnH) && isWholeScope) {
                config.setScope(ClipAnimationConfig.AnimationScope.PER_BLOCK);
                modified = true;
            }
        } finally {
            if (!isWholeScope) {
                ImGui.popStyleColor(2);
            }
        }
        ImGui.sameLine();
        if (isWholeScope) {
            ImGui.pushStyleColor(ImGuiCol.Button, activeFill[0], activeFill[1], activeFill[2], activeFill[3]);
            ImGui.pushStyleColor(ImGuiCol.ButtonHovered, activeFill[0], activeFill[1], activeFill[2], activeFill[3]);
        }
        try {
            if (ImGui.button(wholeText("whole") + "##clip_scope_whole", scopeBtnW, scopeBtnH) && !isWholeScope) {
                config.setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
                modified = true;
            }
        } finally {
            if (isWholeScope) {
                ImGui.popStyleColor(2);
            }
        }
        if (config.isWholeContainer()) {
            return renderWholeContainerSettings(clip, config, policy) || modified;
        }

        AnimationMode[] availableModes = policy.availableModes();
        String[] availableLabels = Arrays.stream(availableModes)
                .map(policy::labelForMode)
                .toArray(String[]::new);

        int selectedIdx = 0;
        for (int i = 0; i < availableModes.length; i++) {
            if (availableModes[i] == currentMode) {
                selectedIdx = i;
                break;
            }
        }
        if (selectedIdx == 0 && currentMode != availableModes[0]) {
            AnimationMode fallback = policy.invalidModeFallback();
            config.setMode(fallback);
            currentMode = fallback;
            for (int i = 0; i < availableModes.length; i++) {
                if (availableModes[i] == currentMode) {
                    selectedIdx = i;
                    break;
                }
            }
            modified = true;
        }
        animationModeIndex.set(selectedIdx);

        boolean animationModeJustChanged = false;
        ImGui.pushItemWidth(ImGui.getContentRegionAvailX());
        if (ImGui.combo("##AnimMode", animationModeIndex, availableLabels)) {
            int newIndex = animationModeIndex.get();
            if (newIndex < 0 || newIndex >= availableModes.length) {
                newIndex = 0;
            }
            AnimationMode newMode = availableModes[newIndex];
            config.setMode(newMode);
            currentMode = newMode;

            try {
                IAnimationTransformer transformer = AnimationTransformerFactory.getInstance().getTransformer(newMode);
                if (transformer != null) {
                    String recommended = transformer.getRecommendedEasing();
                    if (recommended != null && !recommended.isEmpty()) {
                        config.setEasing(recommended);
                        currentEasing = recommended;
                    }

                    Map<String, Object> params = config.getParams();
                    Map<String, Object> defaultParams = transformer.getDefaultParams();
                    if (defaultParams != null) {
                        TimelineClipAnimationControls.applyActionDefaults(config, defaultParams, false);
                    }
                }
            } catch (Exception e) {
                LOGGER.warn("获取推荐缓动函数时出错: {}", e.getMessage());
            }

            animationModeJustChanged = true;
            animationParamsSkipFrames = 2;
            modified = true;
        }
        ImGui.popItemWidth();
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(policy.modeComboTooltip());
        }

        try {
            drawHelpBox(policy.descriptionForMode(currentMode));
        } catch (Exception e) {
            LOGGER.error("显示模式描述时出错: {}", e.getMessage(), e);
        }

        float[] actionDelay = {config.getDelay()};
        PropertyRow.field(wholeText("per_block_delay"));
        if (ImGui.dragFloat("##clip_per_block_delay", actionDelay, 0.05f, 0, 300, "%.2fs")) {
            config.setDelay(actionDelay[0]);
            modified = true;
        }
        if (ImGui.isItemHovered()) ImGui.setTooltip(wholeText("per_block_delay_hint"));
        ImGui.beginDisabled(currentMode == AnimationMode.INSTANT);
        float[] duration = { clip.getAnimationConfigForEditing().getDuration() };
        PropertyRow.field(wholeText("per_block_duration"));
        if (ImGui.dragFloat("##clip_per_block_duration", duration, 0.01f, 0.0001f, 300f, "%.4fs")) {
            if (duration[0] < 0.0f) {
                duration[0] = 0.0f;
            }
            config.getSequenceParameters().setPerBlockDuration(0);
            config.setDuration(duration[0]);
            modified = true;
        }
        if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
            ImGui.setTooltip(policy.durationTooltip());
        }

        UITheme.spacingSmall();
        Map<String, Object> params = config.getParams();

        try {
            IAnimationTransformer transformer = AnimationTransformerFactory.getInstance().getTransformer(currentMode);
            if (transformer != null) {
                Map<String, Object> defaultParams = transformer.getDefaultParams();
                if (defaultParams != null) {
                    defaultParams.forEach(params::putIfAbsent);
                }
                try {
                    // 模式切换当帧跳过参数控件：避免 combo 弹窗未关闭时重建 dragFloat 导致 ImGui 原生崩溃
                    if (animationParamsSkipFrames <= 0
                            && !animationModeJustChanged
                            && renderAnimationParamsDirectly(currentMode, params)) {
                        modified = true;
                    }
                    if (animationParamsSkipFrames > 0) {
                        animationParamsSkipFrames--;
                    }
                } catch (Exception e) {
                    LOGGER.warn("渲染动画参数时出错: {}", e.getMessage(), e);
                    InlineNotice.draw(InlineNotice.Level.ERROR, ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.ERROR_RENDER_PARAMS, e.getMessage()));
                }
            } else {
                LOGGER.warn("未找到动画模式 {} 对应的 Transformer", currentMode);
                ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.ANIMATION_NO_TRANSFORMER));
            }
        } catch (Exception e) {
            LOGGER.error("渲染动画参数时出错: {}", e.getMessage(), e);
            InlineNotice.draw(InlineNotice.Level.ERROR, ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.ERROR_GENERIC, e.getMessage()));
        }

        EasingFunction currentEasingFunc;
        try {
            currentEasingFunc = EasingFunction.fromString(currentEasing);
        } catch (Exception e) {
            currentEasingFunc = EasingFunction.LINEAR;
        }

        int easingOrdinal = currentEasingFunc.ordinal();
        String[] easingLabels = getEasingFunctionLabels();
        if (easingOrdinal >= easingLabels.length) {
            easingOrdinal = 0;
        }
        easingFunctionIndex.set(easingOrdinal);

        PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.ANIMATION_EASING_HEADER));
        if (ImGui.combo("##Easing", easingFunctionIndex, easingLabels)) {
            int newIdx = easingFunctionIndex.get();
            if (newIdx < 0 || newIdx >= EasingFunction.values().length) {
                newIdx = 0;
            }
            EasingFunction newFunc = EasingFunction.values()[newIdx];
            config.setEasing(newFunc.name());
            currentEasingFunc = newFunc;
            modified = true;
        }
        if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
            ImGui.setTooltip(currentEasingFunc.getDescription());
        }

        renderEasingCurvePreview(currentEasingFunc);
        ImGui.endDisabled();
        if (currentMode == AnimationMode.INSTANT) ImGui.textWrapped(wholeText("instant_no_action"));

        UITheme.subheading(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.ANIMATION_ADVANCED_HEADER));

        // This modifier is implemented only for ENTER; native exit actions provide their own fade.
        if (policy.phase() == ClipAnimationConfig.AnimationPhase.ENTER && currentMode != AnimationMode.INSTANT) {
            opacityFade.set(getBooleanParam(params));
            PropertyRow.label(policy.opacityFadeLabel());
            if (ImGui.checkbox("##clip_opacity_fade", opacityFade)) {
                params.put("opacityFade", opacityFade.get());
                modified = true;
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(policy.opacityFadeTooltip());
            }

            if (opacityFade.get()) {
                ImGui.sameLine();
                float fadeIntensity = getFloatParam(params);
                float[] fadeArr = { fadeIntensity };
                ImGui.setNextItemWidth(-1f);
                if (ImGui.dragFloat("##FadeIntensity", fadeArr, 0.05f, 0.1f, 2.0f, IMGUI_FMT_FLOAT2)) {
                    params.put("opacityFadeIntensity", fadeArr[0]);
                    modified = true;
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.ANIMATION_FADE_INTENSITY_TOOLTIP));
                }
            }
        }

        ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.ANIMATION_FLASH_WHITE_HINT));

        if (ImGui.button(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.ANIMATION_RESTORE_DEFAULTS))) {
            try {
                IAnimationTransformer transformer = AnimationTransformerFactory.getInstance().getTransformer(currentMode);
                if (transformer != null) {
                    Map<String, Object> defaultParams = transformer.getDefaultParams();
                    if (defaultParams != null) {
                        TimelineClipAnimationControls.applyActionDefaults(config, defaultParams, true);
                        opacityFade.set(false);
                        modified = true;
                    }
                }
            } catch (Exception e) {
                LOGGER.error("恢复默认值时出错: {}", e.getMessage(), e);
                InlineNotice.draw(InlineNotice.Level.ERROR, ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.ERROR_RESTORE, e.getMessage()));
            }
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.ANIMATION_RESTORE_DEFAULTS_TOOLTIP));
        }

        return modified;
    }

    private static String wholeText(String key) {
        return ClipPropertyUiI18n.tr("gui.director.properties.clip_ui.whole_animation." + key);
    }

    private boolean renderWholeContainerSettings(TimelineClip clip, ClipAnimationConfig config,
            TimelineClipAnimationPolicy policy) {
        boolean modified = false;
        boolean exit = policy.phase() == ClipAnimationConfig.AnimationPhase.EXIT;
        PropertyRow.field(wholeText("presets"));
        if (ImGui.beginCombo("##clip_presets", wholeText("choose_preset"))) {
            for (var preset : WholeContainerAnimationPresets.Preset.values()) {
                String key = preset.name().toLowerCase(java.util.Locale.ROOT);
                if (ImGui.selectable(wholeText("preset." + key + (exit ? ".exit" : ".enter")))) {
                    var container = clip.getBoundContainerId() == null ? null
                            : DirectorServices.get().containers().getContainer(clip.getBoundContainerId());
                    WholeContainerAnimationPresets.apply(config, preset,
                            container != null ? container.getBoundingBox() : null);
                    modified = true;
                }
                if (ImGui.isItemHovered() && (preset == WholeContainerAnimationPresets.Preset.ELASTIC_GROW
                        || preset == WholeContainerAnimationPresets.Preset.BOUNCE_DROP
                        || preset == WholeContainerAnimationPresets.Preset.ARC_FLY))
                    ImGui.setTooltip(wholeText("preset." + key + ".hint"));
            }
            ImGui.endCombo();
        }
        if (ImGui.isItemHovered()) ImGui.setTooltip(wholeText("preset_hint"));
        if (ImGui.button(wholeText("reset_transform"))) {
            WholeContainerAnimationPresets.resetTransform(config);
            modified = true;
        }
        if (ImGui.isItemHovered()) ImGui.setTooltip(wholeText("reset_hint"));
        WholeContainerAnimationConfig settings = config.getWholeContainer();
        ImInt effect = new ImInt(settings.getEffect().ordinal());
        PropertyRow.field(wholeText("effect"));
        if (ImGui.combo("##clip_effect", effect,
                new String[] {wholeText(exit ? "shrink" : "scale"), wholeText(exit ? "fly_out" : "fly_in"),
                        wholeText(exit ? "rotate_out" : "rotate_in"), wholeText(exit ? "transform_out" : "transform_in"),
                        wholeText(exit ? "fade_out" : "fade_in"), wholeText(exit ? "instant_out" : "instant_in")})) {
            settings.setEffect(WholeContainerAnimationConfig.Effect.values()[effect.get()]);
            modified = true;
        }
        ImGui.textWrapped(wholeText("hint"));
        boolean combined = settings.getEffect() == WholeContainerAnimationConfig.Effect.TRANSFORM;
        boolean instant = settings.getEffect() == WholeContainerAnimationConfig.Effect.INSTANT;
        if (combined) {
            modified |= renderWholeChannelToggle("channel_translation", settings.isTranslationEnabled(), settings::setTranslationEnabled);
            modified |= renderWholeChannelToggle("channel_rotation", settings.isRotationEnabled(), settings::setRotationEnabled);
            modified |= renderWholeChannelToggle("channel_scale", settings.isScaleEnabled(), settings::setScaleEnabled);
            modified |= renderWholeChannelToggle("channel_opacity", settings.isOpacityEnabled(), settings::setOpacityEnabled);
        }
        if (settings.usesTranslation() || settings.usesRotation() || settings.usesScale()) {
            ImInt pivot = new ImInt(settings.getPivot().ordinal());
            PropertyRow.field(wholeText("pivot"));
            if (ImGui.combo("##clip_pivot", pivot,
                    new String[] {wholeText("center"), wholeText("bottom_center"), wholeText("custom_pivot")})) {
                settings.setPivot(WholeContainerAnimationConfig.Pivot.values()[pivot.get()]);
                modified = true;
            }
            if (settings.getPivot() == WholeContainerAnimationConfig.Pivot.CUSTOM) {
                float[] pivotOffset = {settings.getPivotX(), settings.getPivotY(), settings.getPivotZ()};
                PropertyRow.field(wholeText("pivot_offset"));
                if (ImGui.dragFloat3("##clip_pivot_offset", pivotOffset, 0.1f, -10000, 10000, "%.2f")
                        | NumericFieldReset.applyVec(pivotOffset, 0f, 0f, 0f)) {
                    settings.setCustomPivot(pivotOffset[0], pivotOffset[1], pivotOffset[2]);
                    modified = true;
                }
                NumericFieldReset.tip("0, 0, 0");
                ImGui.textWrapped(wholeText("pivot_hint"));
            }
        }
        if (settings.usesScale()) {
            float[] scale = {settings.getScale()};
            PropertyRow.field(wholeText(exit ? "end_scale" : "start_scale"));
            if (ImGui.dragFloat("##clip_end_scale", scale, 0.01f, 0, 10, "%.2f")
                    | NumericFieldReset.apply(scale, 0.0f)) {
                settings.setScale(scale[0]);
                modified = true;
            }
            NumericFieldReset.tip("0.00");
        }
        if (settings.usesTranslation()) {
            ImInt path = new ImInt(settings.getFlightPath().ordinal());
            PropertyRow.field(wholeText("flight_path"));
            if (ImGui.combo("##clip_flight_path", path,
                    new String[] {wholeText("path_straight"), wholeText("path_arc")})) {
                settings.setFlightPath(WholeContainerAnimationConfig.FlightPath.values()[path.get()]);
                modified = true;
            }
            if (settings.getFlightPath() == WholeContainerAnimationConfig.FlightPath.ARC) {
                float[] height = {settings.getArcHeight()};
                PropertyRow.field(wholeText("arc_height"));
                if (ImGui.dragFloat("##clip_arc_height", height, 0.1f, -1000, 1000, "%.2f")
                        | NumericFieldReset.apply(height, 3.0f)) {
                    settings.setArcHeight(height[0]); modified = true;
                }
                NumericFieldReset.tip("3.00");
                ImGui.textWrapped(wholeText("arc_hint"));
            }
            float[] offset = {settings.getOffsetX(), settings.getOffsetY(), settings.getOffsetZ()};
            PropertyRow.field(wholeText(exit ? "end_offset" : "start_offset"));
            if (ImGui.dragFloat3("##clip_end_offset", offset, 0.1f, -10000, 10000, "%.2f")
                    | NumericFieldReset.applyVec(offset, 0f, 10f, 0f)) {
                settings.setOffset(offset[0], offset[1], offset[2]);
                modified = true;
            }
            NumericFieldReset.tip("0, 10, 0");
        }
        if (settings.usesRotation()) {
            float[] rotation = {settings.getRotationX(), settings.getRotationY(), settings.getRotationZ()};
            PropertyRow.field(wholeText(exit ? "end_rotation" : "start_rotation"));
            if (ImGui.dragFloat3("##clip_end_rotation", rotation, 1, -3600, 3600, "%.1f")
                    | NumericFieldReset.applyVec(rotation, 0f, 180f, 0f)) {
                settings.setRotation(rotation[0], rotation[1], rotation[2]);
                modified = true;
            }
            NumericFieldReset.tip("0, 180, 0");
            ImGui.textWrapped(wholeText("rotation_hint"));
        }
        if (settings.usesOpacity()) {
            float[] opacity = {settings.getOpacity()};
            PropertyRow.field(wholeText(exit ? "end_opacity" : "start_opacity"));
            if (ImGui.dragFloat("##clip_end_opacity", opacity, 0.01f, 0, 1, "%.2f")
                    | NumericFieldReset.apply(opacity, 0.0f)) {
                settings.setOpacity(opacity[0]);
                modified = true;
            }
            NumericFieldReset.tip("0.00");
        }
        if (settings.usesGeometry()) {
            ImInt motion = new ImInt(settings.getMotion().ordinal());
            PropertyRow.field(wholeText("motion"));
            if (ImGui.combo("##clip_motion", motion,
                    new String[] {wholeText("motion_none"), wholeText("motion_elastic"), wholeText("motion_bounce")})) {
                settings.setMotion(WholeContainerAnimationConfig.Motion.values()[motion.get()]);
                modified = true;
            }
            if (settings.getMotion() != WholeContainerAnimationConfig.Motion.NONE) {
                float[] strength = {settings.getMotionStrength()};
                PropertyRow.field(wholeText("motion_strength"));
                if (ImGui.dragFloat("##clip_motion_strength", strength, 0.01f, 0, 1, "%.2f")
                        | NumericFieldReset.apply(strength, 1.0f)) {
                    settings.setMotionStrength(strength[0]); modified = true;
                }
                NumericFieldReset.tip("1.00");
                float[] damping = {settings.getMotionDamping()};
                PropertyRow.field(wholeText("motion_damping"));
                if (ImGui.dragFloat("##clip_motion_damping", damping, 0.05f, 0.5f, 12, "%.2f")
                        | NumericFieldReset.apply(damping, 6.0f)) {
                    settings.setMotionDamping(damping[0]); modified = true;
                }
                NumericFieldReset.tip("6.00");
                int[] cycles = {settings.getMotionCycles()};
                PropertyRow.field(wholeText("motion_cycles"));
                if (ImGui.dragInt("##clip_motion_cycles", cycles, 0.1f, 1, 8)
                        | NumericFieldReset.apply(cycles, 3)) {
                    settings.setMotionCycles(cycles[0]); modified = true;
                }
                NumericFieldReset.tip("3");
                if (settings.getMotion() == WholeContainerAnimationConfig.Motion.BOUNCE) {
                    float[] height = {settings.getBounceHeight()};
                    PropertyRow.field(wholeText("bounce_height"));
                    if (ImGui.dragFloat("##clip_bounce_height", height, 0.05f, 0, 100, "%.2f")
                            | NumericFieldReset.apply(height, 1.0f)) {
                        settings.setBounceHeight(height[0]); modified = true;
                    }
                    NumericFieldReset.tip("1.00");
                }
                ImGui.textWrapped(wholeText("motion_hint"));
            }
        }
        if (combined) ImGui.textWrapped(wholeText("transform_hint"));
        if (!instant) {
            float[] duration = {config.getDuration()};
            PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.ANIMATION_DURATION_SECONDS));
            if (ImGui.dragFloat("##clip_animation_duration_seconds",
                    duration, 0.05f, 0.05f, Math.max(0.05f, clip.getLength()), "%.2fs")
                    | NumericFieldReset.apply(duration, Math.min(2.0f, Math.max(0.05f, clip.getLength())))) {
                float oldDuration = config.getDuration();
                config.setDuration(duration[0]);
                modified = true;
                var timeline = DirectorServices.get().containerTimeline().getTimelineModel();
                if (timeline != null && timeline.findTrackForClip(clip) != null) {
                    timeline.setCurrentTime(WholeContainerAnimation.retimePreviewTime(
                            clip.getStartTime(), clip.getEndTime(), config.getDelay(),
                            oldDuration, config.getDuration(), timeline.getCurrentTime()));
                }
                modified = true;
            }
            NumericFieldReset.tip(String.format("%.2fs", Math.min(2.0f, Math.max(0.05f, clip.getLength()))));
        }
        float[] delay = {config.getDelay()};
        PropertyRow.field(wholeText("delay"));
        if (ImGui.dragFloat("##clip_delay", delay, 0.05f, 0, clip.getLength(), "%.2fs")
                | NumericFieldReset.apply(delay, 0.0f)) {
            config.setDelay(delay[0]);
            modified = true;
        }
        NumericFieldReset.tip("0.00s");
        if (!instant) {
            EasingFunction easing = EasingFunction.fromString(config.getEasing());
            easingFunctionIndex.set(easing.ordinal());
            PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.ANIMATION_EASING_HEADER));
            if (ImGui.combo("##WholeEasing", easingFunctionIndex, getEasingFunctionLabels())) {
                easing = EasingFunction.values()[easingFunctionIndex.get()];
                config.setEasing(easing.name());
                modified = true;
            }
            renderEasingCurvePreview(easing);
        }
        return modified;
    }

    private boolean renderWholeChannelToggle(String key, boolean enabled, java.util.function.Consumer<Boolean> setter) {
        ImBoolean value = new ImBoolean(enabled);
        PropertyRow.label(wholeText(key));
        if (!ImGui.checkbox("##clip_whole_" + key, value)) return false;
        setter.accept(value.get());
        return true;
    }

    boolean applySequencePreset(int presetIndex, SequenceParameters params, TimelineClipUiVariant variant) {
        boolean demolition = variant == TimelineClipUiVariant.DEMOLITION;
        OriginType defaultOrigin = demolition ? OriginType.TOP_CENTER : OriginType.BOTTOM_CENTER;
        switch (presetIndex) {
            case 0 -> {
                params.setFlowType(FlowType.PLANAR);
                params.setOriginType(defaultOrigin);
                params.setFillType(FillType.LINEAR_SCAN);
                params.setReverse(demolition);
                params.setAlternating(false);
            }
            case 1 -> {
                params.setFlowType(FlowType.RANDOM);
                params.setFillType(FillType.LINEAR_SCAN);
                params.setReverse(demolition);
                params.setAlternating(false);
            }
            case 2 -> {
                params.setFlowType(FlowType.SPHERICAL);
                params.setOriginType(OriginType.CENTER);
                params.setFillType(FillType.RADIAL);
                params.setReverse(demolition);
                params.setAlternating(false);
            }
            case 3 -> {
                params.setFlowType(FlowType.PLANAR);
                params.setOriginType(OriginType.CENTER);
                params.setFillType(FillType.SPIRAL);
                params.setReverse(demolition);
                params.setAlternating(false);
            }
            case 4 -> {
                params.setFlowType(FlowType.PLANAR);
                params.setOriginType(defaultOrigin);
                params.setFillType(FillType.LINEAR_SCAN);
                params.setPriorityWeight(100.0f);
                params.setLayerStep(1.0f);
                params.setReverse(demolition);
                params.setAlternating(false);
            }
            case 5 -> {
                params.setFlowType(FlowType.PLANAR);
                params.setOriginType(defaultOrigin);
                params.setFillType(FillType.LINEAR_SCAN);
                params.setReverse(demolition);
                params.setAlternating(true);
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    private boolean isSequencePresetActive(int presetIndex, SequenceParameters params, TimelineClipUiVariant variant) {
        if (params == null) {
            return false;
        }
        boolean demolition = variant == TimelineClipUiVariant.DEMOLITION;
        OriginType defaultOrigin = demolition ? OriginType.TOP_CENTER : OriginType.BOTTOM_CENTER;
        boolean strictLayer = params.getPriorityWeight() >= 99.5f && Math.abs(params.getLayerStep() - 1.0f) < 0.01f;
        return switch (presetIndex) {
            case 0 -> params.getFlowType() == FlowType.PLANAR
                    && params.getOriginType() == defaultOrigin
                    && params.getFillType() == FillType.LINEAR_SCAN
                    && params.isReverse() == demolition
                    && !params.isAlternating()
                    && !strictLayer;
            case 1 -> params.getFlowType() == FlowType.RANDOM
                    && params.getFillType() == FillType.LINEAR_SCAN
                    && params.isReverse() == demolition
                    && !params.isAlternating();
            case 2 -> params.getFlowType() == FlowType.SPHERICAL
                    && params.getOriginType() == OriginType.CENTER
                    && params.getFillType() == FillType.RADIAL
                    && params.isReverse() == demolition
                    && !params.isAlternating();
            case 3 -> params.getFlowType() == FlowType.PLANAR
                    && params.getOriginType() == OriginType.CENTER
                    && params.getFillType() == FillType.SPIRAL
                    && params.isReverse() == demolition
                    && !params.isAlternating();
            case 4 -> params.getFlowType() == FlowType.PLANAR
                    && params.getOriginType() == defaultOrigin
                    && params.getFillType() == FillType.LINEAR_SCAN
                    && params.isReverse() == demolition
                    && !params.isAlternating()
                    && strictLayer;
            case 5 -> params.getFlowType() == FlowType.PLANAR
                    && params.getOriginType() == defaultOrigin
                    && params.getFillType() == FillType.LINEAR_SCAN
                    && params.isReverse() == demolition
                    && params.isAlternating();
            default -> false;
        };
    }

    boolean renderSequenceBehavior(TimelineClip clip, TimelineClipUiVariant variant) {
        boolean modified = false;

        ClipAnimationConfig config = clip.getAnimationConfigForEditing();
        if (config == null) {
            ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_CONFIG_EMPTY));
            return false;
        }

        SequenceParameters params = config.getSequenceParameters();
        if (params == null) {
            ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_PARAMS_EMPTY));
            params = new SequenceParameters();
            if (variant == TimelineClipUiVariant.DEMOLITION) {
                params.setOriginType(OriginType.TOP_CENTER);
                params.setReverse(true);
            }
            config.setSequenceParameters(params);
            modified = true;
        }

        // 强制使用 Evaluator 模式（已废弃旧模式）
        if (config.getSequenceMode() != SequenceMode.EVALUATOR_BASED) {
            config.setSequenceMode(SequenceMode.EVALUATOR_BASED);
            modified = true;
        }

        // ✅ 快捷预设：排序策略（Sequence）属于“序列层”，从动画设置面板移到这里
        UITheme.subheading(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_PRESET_HEADER));
        // 定义所有预设按钮的标签和配置
        String[] presetLabels = ClipPropertyUiI18n.sequencePresetLabels();

        // 记录按钮起始位置，用于换行后对齐
        float buttonsStartX = ImGui.getCursorPosX();

        // 渲染所有按钮，支持自动换行
        for (int i = 0; i < presetLabels.length; i++) {
            String label = presetLabels[i];

            // 计算按钮宽度（文本宽度 + 内边距）
            float textWidth = ImGui.calcTextSize(label).x;
            float paddingX = ImGui.getStyle().getFramePadding().x * 2.0f;
            float buttonWidth = textWidth + paddingX;

            // 如果不是第一个按钮，先回到上一项末尾，然后检查是否需要换行
            if (i > 0) {
                ImGui.sameLine();
            }

            // 检查是否需要换行：如果当前行放不下，则换行
            float availWidth = ImGui.getContentRegionAvailX();
            if (buttonWidth > availWidth) {
                ImGui.newLine();
                ImGui.setCursorPosX(buttonsStartX);
            }

            // 渲染按钮并高亮当前匹配的预设
            boolean presetActive = isSequencePresetActive(i, params, variant);
            if (presetActive) {
                float[] fill = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
                ImGui.pushStyleColor(ImGuiCol.Button, fill[0], fill[1], fill[2], fill[3]);
                ImGui.pushStyleColor(ImGuiCol.ButtonHovered, fill[0], fill[1], fill[2], fill[3]);
            }
            try {
                if (ImGui.button(label + "##seq_preset_" + i)) {
                    modified |= applySequencePreset(i, params, variant);
                }
            } finally {
                if (presetActive) {
                    ImGui.popStyleColor(2);
                }
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_PRESET_TOOLTIP));
            }
        }

        // ========================= 主内容区域 =========================
        // ---------- 1. 切分方式 (Flow) ----------
        modified |= renderSequenceFlowSection(params, variant);

        // ---------- 2. 起始锚点 (Origin) ----------
        modified |= renderSequenceOriginSection(params, variant);

        // ---------- 3. 内部填充 (Fill) ----------
        modified |= renderSequenceFillSection(params);

        // ---------- 4. 层级分离度 + 修饰 ----------
        modified |= renderSequenceWeightAndModifiers(params);

        // ---------- 5. 节奏/并发（决定“同时/批次/分组推进”等时间映射） ----------
        modified |= renderSequenceTimingSection(clip, config, params);

        return modified;
    }

    boolean renderSequenceTimingSection(TimelineClip clip, ClipAnimationConfig config,
            SequenceParameters params) {
        boolean modified = false;

        UITheme.subheading(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_TIMING_HEADER));

        // 并发模式
        ConcurrencyMode[] conc = ConcurrencyMode.values();
        int concIdxVal = params.getConcurrencyMode().ordinal();
        ImInt concIdx = new ImInt(Math.max(0, Math.min(concIdxVal, conc.length - 1)));
        PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_CONCURRENCY_MODE));
        if (ImGui.combo("##clip_sequence_concurrency_mode", concIdx, getAllEnumDisplayNames(conc))) {
            params.setConcurrencyMode(conc[concIdx.get()]);
            modified = true;
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(params.getConcurrencyMode().getDescription());
        }

        // 时间映射策略
        TimeMappingStrategy[] maps = TimeMappingStrategy.values();
        int mapIdxVal = params.getTimeMappingStrategy().ordinal();
        ImInt mapIdx = new ImInt(Math.max(0, Math.min(mapIdxVal, maps.length - 1)));
        boolean timeMappingEnabled = TimelineClipAnimationControls.usesTimeMapping(params);
        ImGui.beginDisabled(!timeMappingEnabled);
        PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_TIME_MAPPING));
        if (ImGui.combo("##clip_sequence_time_mapping", mapIdx, getAllEnumDisplayNames(maps))) {
            params.setTimeMappingStrategy(maps[mapIdx.get()]);
            modified = true;
        }
        if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
            ImGui.setTooltip(params.getTimeMappingStrategy().getDescription());
        }
        ImGui.endDisabled();
        if (!timeMappingEnabled) ImGui.textWrapped(wholeText("mapping_inactive"));

        // 全局延迟（叠加到 ClipAnimationConfig.delay 上）
        float[] globalDelay = { params.getGlobalDelay() };
        PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_GLOBAL_DELAY));
        if (ImGui.dragFloat("##clip_sequence_global_delay", globalDelay, 0.05f, 0.0f, 30.0f, "%.2fs")) {
            params.setGlobalDelay(globalDelay[0]);
            modified = true;
        }
        // 松开时也确认最终值。
        if (ImGui.isItemDeactivatedAfterEdit()) {
            modified = true;
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_GLOBAL_DELAY_TOOLTIP));
        }

        // 批次参数：用于 IN_BATCHES / BATCH_MAPPING / GROUP_FIRST 的间隔
        boolean needsBatch = TimelineClipAnimationControls.usesBatch(params);
        boolean needsGroupGap = TimelineClipAnimationControls.usesGroupGap(params);

        if (needsBatch) {
            int[] bs = { params.getBatchSize() };
            PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_BATCH_SIZE));
            if (ImGui.dragInt("##clip_sequence_batch_size", bs, 1, 1, 10_000)) {
                params.setBatchSize(bs[0]);
                modified = true;
            }
            float[] bi = { params.getBatchInterval() };
            PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_BATCH_INTERVAL));
            if (ImGui.dragFloat("##clip_sequence_batch_interval", bi, 0.01f, 0.0f, 10.0f, "%.2fs")) {
                params.setBatchInterval(bi[0]);
                modified = true;
            }
            // 松开时也确认最终值。
            if (ImGui.isItemDeactivatedAfterEdit()) {
                modified = true;
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_BATCH_INTERVAL_TOOLTIP));
            }
        } else if (needsGroupGap) {
            float[] gi = { params.getBatchInterval() };
            PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_GROUP_INTERVAL));
            if (ImGui.dragFloat("##clip_sequence_group_interval", gi, 0.01f, 0.0f, 10.0f, "%.2fs")) {
                // 复用 batchInterval 作为组间隔（避免新增字段破坏存档）
                params.setBatchInterval(gi[0]);
                modified = true;
            }
            // 松开时也确认最终值。
            if (ImGui.isItemDeactivatedAfterEdit()) {
                modified = true;
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_GROUP_INTERVAL_TOOLTIP));
            }
        }

        // 轻提示：这些字段现在已在运行时生效
        ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_TIMING_SUMMARY,
                clip.getLength(),
                config != null ? clip.getAnimationConfigForEditing().getDuration() : 0.0f,
                (config != null ? Math.max(0.0f, config.getDelay()) : 0.0f) + Math.max(0.0f, params.getGlobalDelay())));

        return modified;
    }

    /**
     * 1. 切分方式 Flow（两级选择：切分方式 + 平面方向）
     * <p>
     * NONE - 不切分（整体）
     * PLANAR - 平面切分（X/Y/Z/自定义角度）
     * SPHERICAL - 球形扩散
     * CYLINDRICAL - 柱形扩散
     * RANDOM - 完全随机
     */
    boolean renderSequenceFlowSection(SequenceParameters params, TimelineClipUiVariant variant) {
        boolean modified = false;
        boolean demolition = variant == TimelineClipUiVariant.DEMOLITION;

        FlowType[] flows = FlowType.values();
        ImInt flowIdx = new ImInt(params.getFlowType().ordinal());

        PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_FLOW_HEADER));
        if (ImGui.combo("##SeqFlow", flowIdx, getAllEnumDisplayNames(flows))) {
            params.setFlowType(flows[flowIdx.get()]);
            modified = true;
        }

        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_FLOW_TOOLTIP));
        }

        // 仅在 PLANAR 模式下显示平面方向选择
        if (params.getFlowType() == FlowType.PLANAR) {
            UITheme.subheading(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_PLANE_DIRECTION));

            // 快捷预设：X/Y/Z轴
            ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_QUICK_DIRECTIONS));
            float planeYaw = params.getPlaneYaw();
            float planePitch = params.getPlanePitch();

            boolean xSelected = isAxisSelected(planeYaw, planePitch, 90.0f, 0.0f);
            if (renderAxisButton(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_AXIS_X), xSelected)) {
                params.setPlaneYaw(90.0f);
                params.setPlanePitch(0.0f);
                modified = true;
            }
            ImGui.sameLine();
            float yPitch = demolition ? -90.0f : 90.0f;
            String yLabel = demolition ? ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_AXIS_Y_DOWN) : ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_AXIS_Y);
            boolean ySelected = isAxisSelected(planeYaw, planePitch, 0.0f, yPitch);
            if (renderAxisButton(yLabel, ySelected)) {
                params.setPlaneYaw(0.0f);
                params.setPlanePitch(yPitch);
                modified = true;
            }
            ImGui.sameLine();
            boolean zSelected = isAxisSelected(planeYaw, planePitch, 0.0f, 0.0f);
            if (renderAxisButton(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_AXIS_Z), zSelected)) {
                params.setPlaneYaw(0.0f);
                params.setPlanePitch(0.0f);
                modified = true;
            }

            // 自定义角度开关：非轴对齐时自动展开，避免生效中的自定义角度被隐藏
            boolean isCustomAngle = !xSelected && !ySelected && !zSelected;
            if (isCustomAngle && !showSequenceAdvanced.get()) {
                showSequenceAdvanced.set(true);
            }
            PropertyRow.label(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_CUSTOM_ANGLE));
            ImGui.checkbox("##clip_sequence_custom_angle", showSequenceAdvanced);
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_CUSTOM_ANGLE_TOOLTIP));
            }

            if (showSequenceAdvanced.get()) {
                float[] angles = { params.getPlaneYaw(), params.getPlanePitch() };
                PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_PLANE_ANGLES));
                if (ImGui.dragFloat2("##planeAngles", angles, 1.0f, -180.0f, 180.0f, IMGUI_FMT_FLOAT0)) {
                    params.setPlaneYaw(angles[0]);
                    params.setPlanePitch(angles[1]);
                    modified = true;
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_PLANE_ANGLES_TOOLTIP));
                }
            }

            // Flow 层厚度（量化）：避免自定义角度时”层太碎”，让过程更像”盖一片片”
            float[] layerStep = { params.getLayerStep() };
            PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_LAYER_STEP));
            if (ImGui.dragFloat("##clip_sequence_layer_step", layerStep, 0.1f, 0.1f, 32.0f, "%.1f")) {
                params.setLayerStep(layerStep[0]);
                modified = true;
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_LAYER_STEP_TOOLTIP));
            }

            String cameraButtonLabel = demolition
                    ? ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_ALIGN_CAMERA_NEAR_FAR, Icons.ARROW_RIGHT)
                    : ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_ALIGN_CAMERA_FAR_NEAR, Icons.ARROW_RIGHT);
            if (ImGui.button(cameraButtonLabel)) {
                Vec3d dir = resolveActiveCameraViewDirection();
                if (alignPlaneAnglesToViewDirection(params, dir, demolition)) {
                    modified = true;
                }
            }
            if (ImGui.isItemHovered()) {
                if (demolition) {
                    ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_ALIGN_CAMERA_TOOLTIP_DEMOLITION));
                } else {
                    ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_ALIGN_CAMERA_TOOLTIP_BUILD));
                }
            }
            ImGui.textDisabled(com.director.i18n.DirectorI18n.translate(
                    "gui.director.properties.clip.sequence_plane_summary",
                    params.getPlaneYaw(), params.getPlanePitch()));
        }

        return modified;
    }

    /**
     * 获取当前画面实际使用的摄像机视线方向（优先取 gameRenderer.getCamera()，
     * 兼容自由摄像机与摄像机轨道预览；不可用时再回退到玩家实体朝向）。
     */
    private static Vec3d resolveActiveCameraViewDirection() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) {
            return null;
        }
        if (client.gameRenderer != null && client.gameRenderer.getCamera() != null) {
            var camera = client.gameRenderer.getCamera();
            Vec3d camDir = Vec3d.fromPolar(camera.getPitch(), camera.getYaw());
            if (camDir.lengthSquared() > 1.0e-6) {
                return camDir;
            }
        }
        if (client.player != null) {
            return client.player.getRotationVec(1.0f);
        }
        return null;
    }

    /**
     * 将序列平面角度对齐到指定视线方向，并清除 reverse 标志以保证方向语义一致：
     * 建造片段（!demolition）为远→近，拆除片段（demolition）为近→远。
     */
    static boolean alignPlaneAnglesToViewDirection(SequenceParameters params, Vec3d viewDir, boolean demolition) {
        if (params == null || viewDir == null || viewDir.lengthSquared() <= 1.0e-6) {
            return false;
        }
        Vec3d dir = viewDir.normalize();
        if (!demolition) {
            dir = dir.multiply(-1.0);
        }
        float yaw = (float) Math.toDegrees(Math.atan2(dir.x, dir.z));
        float pitch = (float) Math.toDegrees(Math.asin(Math.clamp(dir.y, -1.0, 1.0)));
        params.setPlaneYaw(yaw);
        params.setPlanePitch(pitch);
        params.setReverse(false);
        return true;
    }

    /**
     * 2. 起始锚点 Origin
     * <p>
     * 决定"第一个方块"从哪里开始出现。
     * 根据FlowType限制选项：
     * - SPHERICAL：强制使用中心
     * - CYLINDRICAL：仅允许中心/底部中心
     * - PLANAR/NONE：允许所有选项
     */
    boolean renderSequenceOriginSection(SequenceParameters params, TimelineClipUiVariant variant) {
        boolean modified = false;
        FlowType flow = params.getFlowType();
        boolean demolition = variant == TimelineClipUiVariant.DEMOLITION;

        String originLabel = demolition
                ? ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_ORIGIN_HEADER_DEMOLITION)
                : ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_ORIGIN_HEADER);

        // 球形扩散：强制使用几何中心
        if (flow == FlowType.SPHERICAL) {
            if (params.getOriginType() != OriginType.CENTER) {
                params.setOriginType(OriginType.CENTER);
                modified = true;
            }
            PropertyRow.value(originLabel, ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_SPHERICAL_ORIGIN_FIXED));
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_SPHERICAL_ORIGIN_TOOLTIP));
            }
            return modified;
        }

        // 柱形扩散：仅允许中心/底部中心
        OriginType[] availableOrigins;
        if (flow == FlowType.CYLINDRICAL) {
            if (demolition) {
                availableOrigins = new OriginType[] { OriginType.TOP_CENTER, OriginType.CENTER };
                if (params.getOriginType() == OriginType.CUSTOM
                        || params.getOriginType() == OriginType.MIN_CORNER
                        || params.getOriginType() == OriginType.BOTTOM_CENTER) {
                    params.setOriginType(OriginType.TOP_CENTER);
                    modified = true;
                }
            } else {
                availableOrigins = new OriginType[] { OriginType.BOTTOM_CENTER, OriginType.CENTER };
                if (params.getOriginType() == OriginType.CUSTOM || params.getOriginType() == OriginType.MIN_CORNER) {
                    params.setOriginType(OriginType.BOTTOM_CENTER);
                    modified = true;
                }
            }
        } else {
            // PLANAR / NONE / RANDOM：允许所有选项
            availableOrigins = OriginType.values();
        }

        String[] originLabels = Arrays.stream(availableOrigins)
                .map(OriginType::getDisplayName)
                .toArray(String[]::new);

        int currentIndex = 0;
        for (int i = 0; i < availableOrigins.length; i++) {
            if (availableOrigins[i] == params.getOriginType()) {
                currentIndex = i;
                break;
            }
        }

        ImInt originIdx = new ImInt(currentIndex);
        PropertyRow.field(originLabel);
        if (ImGui.combo("##SeqOrigin", originIdx, originLabels)) {
            params.setOriginType(availableOrigins[originIdx.get()]);
            modified = true;
        }

        if (ImGui.isItemHovered()) {
            if (flow == FlowType.CYLINDRICAL) {
                if (demolition) {
                    ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_ORIGIN_TOOLTIP_CYLINDRICAL_DEMOLITION));
                } else {
                    ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_ORIGIN_TOOLTIP_CYLINDRICAL_BUILD));
                }
            } else if (demolition) {
                ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_ORIGIN_TOOLTIP_DEMOLITION));
            } else {
                ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_ORIGIN_TOOLTIP_BUILD));
            }
        }

        if (params.getOriginType() == OriginType.CUSTOM) {
            int[] xyz = { params.getCustomX(), params.getCustomY(), params.getCustomZ() };
            PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_CUSTOM_COORDS));
            if (ImGui.dragInt3("##clip_sequence_custom_coords", xyz)) {
                params.setCustomXYZ(xyz[0], xyz[1], xyz[2]);
                modified = true;
            }
        }

        return modified;
    }

    /**
     * 3. 内部填充 Fill
     * <p>
     * 在线条/切片内部，决定"谁先谁后"。
     * 支持 FLOOD（泛洪蔓延）和 FloodSeedMode 选择。
     */
    boolean renderSequenceFillSection(SequenceParameters params) {
        boolean modified = false;

        FillType[] fills = FillType.values();
        ImInt fillIdx = new ImInt(params.getFillType().ordinal());

        PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_FILL_HEADER));
        if (ImGui.combo("##SeqFill", fillIdx, getAllEnumDisplayNames(fills))) {
            params.setFillType(fills[fillIdx.get()]);
            modified = true;
        }

        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_FILL_TOOLTIP));
        }

        // RASTER 专属参数：行内扫描方向 / 换行步长 / 蛇形
        if (params.getFillType() == FillType.RASTER) {
            UITheme.subheading(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_RASTER_SETTINGS));

            // 根据当前 PLANAR 的“层平面”动态给出轴名；非轴对齐时退化为 U/V
            String[] scanAxisLabels = getStrings(params);
            String current = params.getRasterScanAxis(); // U/V
            int scanIdxVal = current.equals("V") ? 1 : 0;
            ImInt scanIdx = new ImInt(scanIdxVal);
            ImGui.pushItemWidth(ImGui.getContentRegionAvailX());
            if (ImGui.combo("##RasterScanAxis", scanIdx, scanAxisLabels)) {
                params.setRasterScanAxis(scanIdx.get() == 1 ? "V" : "U");
                modified = true;
            }
            ImGui.popItemWidth();
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_RASTER_SCAN_TOOLTIP));
            }

            float[] rowStep = { params.getRasterRowStep() };
            PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_ROW_STEP));
            if (ImGui.dragFloat("##clip_sequence_row_step", rowStep, 0.1f, 0.1f, 64.0f, "%.1f")) {
                params.setRasterRowStep(rowStep[0]);
                modified = true;
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_ROW_STEP_TOOLTIP));
            }

            ImBoolean zig = new ImBoolean(params.isRasterZigZag());
            PropertyRow.label(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_RASTER_ZIGZAG));
            if (ImGui.checkbox("##clip_sequence_raster_zigzag", zig)) {
                params.setRasterZigZag(zig.get());
                modified = true;
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_RASTER_ZIGZAG_TOOLTIP));
            }
        }

        // FLOOD 专属参数：FloodSeedMode
        if (params.getFillType() == FillType.FLOOD) {
            FloodSeedMode[] seedModes = FloodSeedMode.values();
            ImInt seedIdx = new ImInt(params.getFloodSeedMode().ordinal());

            PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_FLOOD_SEED_HEADER));
            if (ImGui.combo("##FloodSeed", seedIdx, getAllEnumDisplayNames(seedModes))) {
                params.setFloodSeedMode(seedModes[seedIdx.get()]);
                modified = true;
            }

            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_FLOOD_SEED_TOOLTIP));
            }
        }

        return modified;
    }

    static String @NotNull [] getStrings(SequenceParameters params) {
        String axisU = "U";
        String axisV = "V";
        if (params.getFlowType() == FlowType.PLANAR) {
            // 这里用与 SequenceEvaluator 一致的“是否轴对齐”判断阈值
            float yawDeg = params.getPlaneYaw();
            float pitchDeg = params.getPlanePitch();
            double yaw = Math.toRadians(yawDeg);
            double pitch = Math.toRadians(pitchDeg);
            double ny = Math.sin(pitch);
            double horiz = Math.cos(pitch);
            double nx = horiz * Math.sin(yaw);
            double nz = horiz * Math.cos(yaw);
            double ax = Math.abs(nx), ay = Math.abs(ny), az = Math.abs(nz);

            if (az > 0.999) {
                axisU = "X";
                axisV = "Y";
            } else if (ay > 0.999) {
                axisU = "X";
                axisV = "Z";
            } else if (ax > 0.999) {
                axisU = "Y";
                axisV = "Z";
            }
        }

        return new String[] {
                ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_SCAN_AXIS, axisU),
                ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_SCAN_AXIS, axisV)
        };
    }

    /**
     * 4. 层级分离度 + 修饰
     * <p>
     * priorityWeight 控制 Flow 与 Fill 的"软硬程度"；
     * reverse / alternating 作为全局修饰符。
     */
    boolean renderSequenceWeightAndModifiers(SequenceParameters params) {
        boolean modified = false;

        UITheme.subheading(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_WEIGHT_HEADER));

        // 层级分离度
        float[] weight = { params.getPriorityWeight() };
        PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_WEIGHT_LABEL));
        // 0 = 完全融合，100 = 严格分层
        if (ImGui.sliderFloat("##SeqWeight", weight, 0.0f, 100.0f, "%.0f%%")) {
            params.setPriorityWeight(weight[0]);
            modified = true;
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_WEIGHT_TOOLTIP));
        }

        // 细条可视化指示（替代旧 ASCII 进度条）
        float ratio = Math.clamp(params.getPriorityWeight() / 100.0f, 0.0f, 1.0f);
        float barW = ImGui.getContentRegionAvailX();
        float barH = UITheme.scaled(5.0f);
        ImVec2 barPos = ImGui.getCursorScreenPos();
        ImGui.invisibleButton("##SeqWeightBar", barW, barH);
        ImDrawList barDl = ImGui.getWindowDrawList();
        float barRound = barH * 0.5f;
        barDl.addRectFilled(barPos.x, barPos.y, barPos.x + barW, barPos.y + barH,
                ImGui.getColorU32(ImGuiCol.FrameBg), barRound);
        if (ratio > 0.001f) {
            barDl.addRectFilled(barPos.x, barPos.y, barPos.x + barW * ratio, barPos.y + barH,
                    ImGui.getColorU32(ImGuiCol.PlotHistogram), barRound);
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_WEIGHT_BAR_HINT));
        }

        // 修饰符
        ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_MODIFIERS_LABEL));

        ImBoolean rev = new ImBoolean(params.isReverse());
        PropertyRow.label(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_REVERSE));
        if (ImGui.checkbox("##clip_sequence_reverse", rev)) {
            params.setReverse(rev.get());
            modified = true;
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_REVERSE_TOOLTIP));
        }


        ImBoolean alt = new ImBoolean(params.isAlternating());
        PropertyRow.label(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_ALTERNATING));
        if (ImGui.checkbox("##clip_sequence_alternating", alt)) {
            params.setAlternating(alt.get());
            modified = true;
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.SEQUENCE_ALTERNATING_TOOLTIP));
        }

        return modified;
    }

    /**
     * 渲染「特效系统」面板（新版）
     *
     * <p>
     * 结构：
     * <ul>
     * <li>1. 预设特效包（一键应用组合特效）</li>
     * <li>2. 已添加特效列表（带时间轴可视化）</li>
     * <li>3. 添加新特效按钮</li>
     * </ul>
     */
    private boolean renderWholeEffectsSection(TimelineClip clip, boolean readOnly) {
        var settings = clip.getAnimationConfigForEditing().getWholeContainer();
        ImInt preset = new ImInt(settings.getDustPreset().ordinal());
        boolean modified = false;
        if (readOnly) ImGui.beginDisabled(true);
        try {
            PropertyRow.field(wholeText("visual_preset"));
            if (ImGui.combo("##clip_visual_preset", preset, new String[] {
                    wholeText("visual_none"),
                    wholeText("visual_soft_dust"),
                    wholeText("visual_impact_dust"),
                    wholeText("visual_shockwave"),
                    wholeText("visual_debris"),
                    wholeText("visual_rolling_smoke"),
                    wholeText("visual_colossal_impact"),
                    wholeText("visual_energy_surge")})) {
                settings.setDustPreset(WholeContainerAnimationConfig.DustPreset.values()[preset.get()]);
                modified = true;
            }
            if (settings.getDustPreset() == WholeContainerAnimationConfig.DustPreset.SHOCKWAVE) {
                int[] count = {settings.getShockwaveCount()};
                PropertyRow.field(wholeText("wave_count"));
                if (ImGui.dragInt("##clip_wave_count", count, 0.1f, 1, 6)
                        | (!readOnly && NumericFieldReset.apply(count, 3))) {
                    settings.setShockwaveCount(count[0]); modified = true;
                }
                NumericFieldReset.tip("3");
                float[] decay = {settings.getShockwaveDecay()};
                PropertyRow.field(wholeText("wave_decay"));
                if (ImGui.dragFloat("##clip_wave_decay", decay, 0.01f, 0, 1, "%.2f")
                        | (!readOnly && NumericFieldReset.apply(decay, 0.35f))) {
                    settings.setShockwaveDecay(decay[0]); modified = true;
                }
                NumericFieldReset.tip("0.35");
                float[] startScale = {settings.getShockwaveStartScale()};
                PropertyRow.field(wholeText("wave_start_scale"));
                if (ImGui.dragFloat("##clip_wave_start_scale", startScale, 0.02f, 0.10f, 2.50f, "%.2fx")
                        | (!readOnly && NumericFieldReset.apply(startScale, 1.00f))) {
                    settings.setShockwaveStartScale(startScale[0]); modified = true;
                }
                NumericFieldReset.tip("1.00x");
            }
            String hintKey = switch (settings.getDustPreset()) {
                case SHOCKWAVE -> "shockwave_hint";
                case ROLLING_SMOKE -> "rolling_smoke_hint";
                case COLOSSAL_IMPACT -> "colossal_impact_hint";
                case ENERGY_SURGE -> "energy_surge_hint";
                default -> "dust_hint";
            };
            ImGui.textWrapped(wholeText(hintKey));
            ImBoolean debris3d = new ImBoolean(settings.isDebris3dEnabled());
            PropertyRow.field(wholeText("debris_3d_enabled"));
            if (ImGui.checkbox("##clip_debris_3d_enabled", debris3d)) {
                settings.setDebris3dEnabled(debris3d.get());
                modified = true;
            }
            if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(wholeText("debris_3d_hint"));
            }
            ImBoolean cameraShake = new ImBoolean(settings.isCameraShakeEnabled());
            PropertyRow.field(wholeText("camera_shake_enabled"));
            if (ImGui.checkbox("##clip_camera_shake_enabled", cameraShake)) {
                settings.setCameraShakeEnabled(cameraShake.get());
                modified = true;
            }
            if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(wholeText("camera_shake_hint"));
            }
        } finally {
            if (readOnly) ImGui.endDisabled();
        }
        boolean paramsOpen = Card.beginIf(
                settings.isDustEnabled() || settings.isDebris3dEnabled() || settings.isCameraShakeEnabled(),
                "clip.whole_visual_parameters", wholeText("visual_parameters"), false);
        try {
            if (paramsOpen) {
                if (readOnly) ImGui.beginDisabled(true);
                try {
                    ImInt trigger = new ImInt(settings.getEffectTrigger().ordinal());
                    PropertyRow.field(wholeText("effect_trigger"));
                    if (ImGui.combo("##clip_effect_trigger", trigger, new String[] {
                            wholeText("trigger_auto"),
                            wholeText("trigger_start"),
                            wholeText("trigger_end"),
                            wholeText("trigger_custom")})) {
                        settings.setEffectTrigger(WholeContainerAnimationConfig.EffectTrigger.values()[trigger.get()]);
                        modified = true;
                    }
                    if (settings.getEffectTrigger() == WholeContainerAnimationConfig.EffectTrigger.CUSTOM) {
                        float[] progressPct = {settings.getEffectTriggerProgress() * 100f};
                        PropertyRow.field(wholeText("effect_trigger_progress"));
                        if (ImGui.sliderFloat("##clip_effect_trigger_progress", progressPct, 0f, 100f, "%.0f%%")
                                | (!readOnly && NumericFieldReset.apply(progressPct, 50f))) {
                            settings.setEffectTriggerProgress(progressPct[0] / 100f);
                            modified = true;
                        }
                        NumericFieldReset.tip("50%");
                    }
                    float[] timeOffset = {settings.getEffectTimeOffset()};
                    PropertyRow.field(wholeText("effect_time_offset"));
                    if (ImGui.dragFloat("##clip_effect_time_offset", timeOffset, 0.02f, -2.0f, 2.0f, "%+.2f s")
                            | (!readOnly && NumericFieldReset.apply(timeOffset, 0.0f))) {
                        settings.setEffectTimeOffset(timeOffset[0]);
                        modified = true;
                    }
                    NumericFieldReset.tip("+0.00 s");
                    if (settings.isCameraShakeEnabled()) {
                        float[] shakeInt = {settings.getCameraShakeIntensity()};
                        PropertyRow.field(wholeText("camera_shake_intensity"));
                        if (ImGui.dragFloat("##clip_camera_shake_intensity", shakeInt, 0.03f, 0.0f, 3.0f, "%.2f")
                                | (!readOnly && NumericFieldReset.apply(shakeInt, 0.75f))) {
                            settings.setCameraShakeIntensity(shakeInt[0]);
                            modified = true;
                        }
                        NumericFieldReset.tip("0.75");
                        float[] shakeDur = {settings.getCameraShakeDuration()};
                        PropertyRow.field(wholeText("camera_shake_duration"));
                        if (ImGui.dragFloat("##clip_camera_shake_duration", shakeDur, 0.02f, 0.10f, 2.50f, "%.2f s")
                                | (!readOnly && NumericFieldReset.apply(shakeDur, 0.45f))) {
                            settings.setCameraShakeDuration(shakeDur[0]);
                            modified = true;
                        }
                        NumericFieldReset.tip("0.45 s");
                    }
                    float[] duration = {settings.getEffectDuration()};
                    PropertyRow.field(wholeText("effect_duration"));
                    if (ImGui.dragFloat("##clip_effect_duration", duration, 0.05f, 0.3f, 6.0f, "%.2f s")
                            | (!readOnly && NumericFieldReset.apply(duration, 1.50f))) {
                        settings.setEffectDuration(duration[0]);
                        modified = true;
                    }
                    NumericFieldReset.tip("1.50 s");
                    if (settings.getDustPreset() == WholeContainerAnimationConfig.DustPreset.DEBRIS_CLOUD
                            || settings.getDustPreset() == WholeContainerAnimationConfig.DustPreset.COLOSSAL_IMPACT
                            || settings.isDebris3dEnabled()) {
                        float[] ratio = {settings.getDebrisRatio()};
                        PropertyRow.field(wholeText("debris_ratio"));
                        if (ImGui.dragFloat("##clip_debris_ratio", ratio, 0.01f, 0, 1, "%.2f")
                                | (!readOnly && NumericFieldReset.apply(ratio, 0.80f))) {
                            settings.setDebrisRatio(ratio[0]); modified = true;
                        }
                        NumericFieldReset.tip("0.80");
                    }
                    float defaultIntensity = switch (settings.getDustPreset()) {
                        case COLOSSAL_IMPACT -> 3.0f;
                        case ROLLING_SMOKE, ENERGY_SURGE, IMPACT_DUST, DEBRIS_CLOUD -> 2.5f;
                        default -> 1.0f;
                    };
                    float[] intensity = {settings.getDustIntensity()};
                    PropertyRow.field(wholeText("visual_intensity"));
                    if (ImGui.dragFloat("##clip_visual_intensity", intensity, 0.05f, 0, 5, "%.2f")
                            | (!readOnly && NumericFieldReset.apply(intensity, defaultIntensity))) {
                        settings.setDustIntensity(intensity[0]); modified = true;
                    }
                    NumericFieldReset.tip(String.format("%.2f", defaultIntensity));
                    float defaultSpread = switch (settings.getDustPreset()) {
                        case COLOSSAL_IMPACT -> 2.2f;
                        case ROLLING_SMOKE -> 1.8f;
                        case ENERGY_SURGE -> 1.6f;
                        case IMPACT_DUST, DEBRIS_CLOUD -> 1.2f;
                        case SHOCKWAVE -> 0.8f;
                        default -> 0.6f;
                    };
                    float[] spread = {settings.getDustSpread()};
                    PropertyRow.field(wholeText("visual_spread"));
                    if (ImGui.dragFloat("##clip_visual_spread", spread, 0.05f, 0, 5, "%.2f")
                            | (!readOnly && NumericFieldReset.apply(spread, defaultSpread))) {
                        settings.setDustSpread(spread[0]); modified = true;
                    }
                    NumericFieldReset.tip(String.format("%.2f", defaultSpread));
                } finally {
                    if (readOnly) ImGui.endDisabled();
                }
            }
        } finally {
            Card.end();
        }
        return !readOnly && modified;
    }

    boolean renderEffectsSection(TimelineClip clip) {
        return renderEffectsSection(clip, ClipEffectEditOperations.isClipReadOnly(clip));
    }

    boolean renderEffectsSection(TimelineClip clip, boolean readOnly) {
        if (clip.getAnimationConfigForEditing() != null && clip.getAnimationConfigForEditing().isWholeContainer())
            return renderWholeEffectsSection(clip, readOnly);
        boolean modified = false;

        ClipAnimationConfig config = clip.getAnimationConfigForEditing();
        if (config == null) {
            clearPendingEffectConfirmation();
            ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_CONFIG_EMPTY));
            return false;
        }

        boolean hasEffects = !config.getEffects().isEmpty();
        syncPendingEffectConfirmation(clip, readOnly, hasEffects);

        // ========== 1. 快捷添加 (Quick Add / Shortcuts) ==========
        UITheme.subheading(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_QUICK_ADD_HEADER));

        if (readOnly) ImGui.beginDisabled(true);
        try {
            // 2x3 紧凑快捷开关网格（覆盖全部 6 种方块特效；取消勾选仅禁用，不删除用户调好的参数）
            if (ImGui.beginTable("##clip_effects_quick_grid", 2, imgui.flag.ImGuiTableFlags.SizingStretchSame)) {
                try {
                    ImGui.tableNextRow();
                    ImGui.tableNextColumn();
                    ImBoolean flash = new ImBoolean(hasEffectType(config, EffectType.FLASH_WHITE));
                    if (ImGui.checkbox(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_FLASH) + "##clip_effects_flash", flash)) {
                        if (flash.get()) ensureEffect(config, EffectType.FLASH_WHITE, 0.0f, 0.2f);
                        else disableEffects(config, EffectType.FLASH_WHITE);
                        clearPendingEffectConfirmation();
                        modified = true;
                    }
                    ImGui.tableNextColumn();
                    ImBoolean dust = new ImBoolean(hasEffectType(config, EffectType.DUST_BURST));
                    if (ImGui.checkbox(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_DUST) + "##clip_effects_dust", dust)) {
                        if (dust.get()) ensureEffect(config, EffectType.DUST_BURST, 0.8f, 0.25f);
                        else disableEffects(config, EffectType.DUST_BURST);
                        clearPendingEffectConfirmation();
                        modified = true;
                    }
                    ImGui.tableNextRow();
                    ImGui.tableNextColumn();
                    ImBoolean ripple = new ImBoolean(hasEffectType(config, EffectType.IMPACT_RIPPLE));
                    if (ImGui.checkbox(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_RIPPLE) + "##clip_effects_ripple", ripple)) {
                        if (ripple.get()) ensureEffect(config, EffectType.IMPACT_RIPPLE, 0.85f, 0.3f);
                        else disableEffects(config, EffectType.IMPACT_RIPPLE);
                        clearPendingEffectConfirmation();
                        modified = true;
                    }
                    ImGui.tableNextColumn();
                    ImBoolean trail = new ImBoolean(hasEffectType(config, EffectType.MOTION_TRAIL));
                    if (ImGui.checkbox(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_TRAIL) + "##clip_effects_trail", trail)) {
                        if (trail.get()) ensureEffect(config, EffectType.MOTION_TRAIL, 0.0f, 1.0f);
                        else disableEffects(config, EffectType.MOTION_TRAIL);
                        clearPendingEffectConfirmation();
                        modified = true;
                    }
                    ImGui.tableNextRow();
                    ImGui.tableNextColumn();
                    ImBoolean magic = new ImBoolean(hasEffectType(config, EffectType.MAGIC_FLARE));
                    if (ImGui.checkbox(EffectType.MAGIC_FLARE.getDisplayName() + "##clip_effects_magic", magic)) {
                        if (magic.get()) ensureEffect(config, EffectType.MAGIC_FLARE, 0.05f, 0.8f);
                        else disableEffects(config, EffectType.MAGIC_FLARE);
                        clearPendingEffectConfirmation();
                        modified = true;
                    }
                    ImGui.tableNextColumn();
                    ImBoolean glow = new ImBoolean(hasEffectType(config, EffectType.GLOW_PULSE));
                    if (ImGui.checkbox(EffectType.GLOW_PULSE.getDisplayName() + "##clip_effects_glow", glow)) {
                        if (glow.get()) ensureEffect(config, EffectType.GLOW_PULSE, 0.05f, 0.8f);
                        else disableEffects(config, EffectType.GLOW_PULSE);
                        clearPendingEffectConfirmation();
                        modified = true;
                    }
                } finally {
                    ImGui.endTable();
                }
            }

            UITheme.subheading(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_LIBRARY_HEADER));

            // 功能性按钮行 (清空 & 粘贴)
            hasEffects = !config.getEffects().isEmpty();
            boolean hasCopied = EffectClipboardManager.hasCopiedEffect();

            if (hasEffects || hasCopied) {
                if (hasEffects) {
                    if (ImGui.button(Icons.DELETE + " " + ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_CLEAR_ALL))) {
                        pendingEffectConfirmClip = clip;
                        pendingEffectConfirmModel = DirectorServices.get().containerTimeline().getTimelineModel();
                        pendingPresetToReplace = null;
                        pendingClearAllEffects = true;
                    }
                    if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled))
                        ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_CLEAR_ALL_TOOLTIP));
                }
                if (hasCopied) {
                    if (hasEffects)
                        ImGui.sameLine();
                    if (ImGui.button(Icons.CLIPBOARD + " " + ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_PASTE))) {
                        EffectInstance copied = EffectClipboardManager.getCopiedEffect();
                        if (copied != null) {
                            config.addEffect(copied);
                            clearPendingEffectConfirmation();
                            modified = true;
                        }
                    }
                }
                ImGui.spacing();
            }

            // 清空确认条（保护非空列表不被误清，取消不产生 Dirty）
            if (!readOnly && pendingClearAllEffects && !config.getEffects().isEmpty()) {
                InlineNotice.draw(InlineNotice.Level.WARNING,
                        com.director.i18n.DirectorI18n.translate(
                                "gui.director.properties.adapter.timeline_clip_ui.effects_clear_confirm",
                                config.getEffects().size()));
                float spxConfirm = ImGui.getStyle().getItemSpacing().x;
                float btnWConfirm = Math.max(UITheme.scaled(64f), (ImGui.getContentRegionAvailX() - spxConfirm) * 0.5f);
                if (ImGui.button(com.director.i18n.DirectorI18n.translate(
                        "gui.director.properties.adapter.timeline_clip_ui.effects_clear_confirm_btn") + "##confirm_clear_effects",
                        btnWConfirm, UITheme.Spacing.BUTTON_HEIGHT)) {
                    config.getEffects().clear();
                    clearPendingEffectConfirmation();
                    modified = true;
                }
                ImGui.sameLine();
                if (ImGui.button(com.director.i18n.DirectorI18n.translate(
                        "gui.director.properties.adapter.timeline_clip_ui.effects_confirm_cancel") + "##cancel_clear_effects",
                        btnWConfirm, UITheme.Spacing.BUTTON_HEIGHT)) {
                    clearPendingEffectConfirmation();
                }
                ImGui.spacing();
            }

            // 预设列表
            ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_PRESETS_LABEL));
            boolean presetChildOpen = ImGui.beginChild("##PresetLibrary", 0, UITheme.scaled(84.0f), true);
            try {
                if (presetChildOpen) {
                    float availWidth = ImGui.getContentRegionAvailX();
                    float btnWidth = Math.max(UITheme.scaled(48f), (availWidth - ImGui.getStyle().getItemSpacingX()) * 0.5f);
                    int count = 0;
                    for (EffectPreset preset : EffectPresetRegistry.getPresets()) {
                        if (count % 2 != 0)
                            ImGui.sameLine();
                        if (ImGui.button(preset.getName() + "##" + count, btnWidth, 0)) {
                            if (config.getEffects().isEmpty()) {
                                preset.applyTo(config);
                                clearPendingEffectConfirmation();
                                modified = true;
                            } else {
                                pendingEffectConfirmClip = clip;
                                pendingEffectConfirmModel = DirectorServices.get().containerTimeline().getTimelineModel();
                                pendingClearAllEffects = false;
                                pendingPresetToReplace = preset;
                            }
                        }
                        if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled))
                            ImGui.setTooltip(preset.getDescription());
                        count++;
                    }
                }
            } finally {
                ImGui.endChild();
            }

            // 预设替换确认条（非空列表应用预设前明确提示，取消不修改数据）
            if (!readOnly && pendingPresetToReplace != null && !config.getEffects().isEmpty()) {
                InlineNotice.draw(InlineNotice.Level.WARNING,
                        com.director.i18n.DirectorI18n.translate(
                                "gui.director.properties.adapter.timeline_clip_ui.effects_preset_replace_confirm",
                                pendingPresetToReplace.getName(),
                                config.getEffects().size()));
                float spxConfirm = ImGui.getStyle().getItemSpacing().x;
                float btnWConfirm = Math.max(UITheme.scaled(64f), (ImGui.getContentRegionAvailX() - spxConfirm) * 0.5f);
                if (ImGui.button(com.director.i18n.DirectorI18n.translate(
                        "gui.director.properties.adapter.timeline_clip_ui.effects_preset_replace_btn") + "##confirm_replace_preset",
                        btnWConfirm, UITheme.Spacing.BUTTON_HEIGHT)) {
                    EffectPreset toApply = pendingPresetToReplace;
                    clearPendingEffectConfirmation();
                    config.getEffects().clear();
                    toApply.applyTo(config);
                    modified = true;
                }
                ImGui.sameLine();
                if (ImGui.button(com.director.i18n.DirectorI18n.translate(
                        "gui.director.properties.adapter.timeline_clip_ui.effects_confirm_cancel") + "##cancel_replace_preset",
                        btnWConfirm, UITheme.Spacing.BUTTON_HEIGHT)) {
                    clearPendingEffectConfirmation();
                }
                ImGui.spacing();
            }

            // 单个添加
            ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_INDIVIDUAL_LABEL));
            List<EffectType> allTypes = BlockEffectRegistry.getRegisteredTypes();
            boolean hasRegisteredTypes = allTypes != null && !allTypes.isEmpty();
            if (hasRegisteredTypes) {
                int clampedIdx = Math.max(0, Math.min(addEffectSelectedIndex.get(), allTypes.size() - 1));
                if (clampedIdx != addEffectSelectedIndex.get()) {
                    addEffectSelectedIndex.set(clampedIdx);
                }
            }
            String[] effectLabels = hasRegisteredTypes
                    ? allTypes.stream().map(EffectType::getDisplayName).toArray(String[]::new)
                    : new String[0];
            ImGui.beginDisabled(!hasRegisteredTypes);
            try {
                ImGui.pushItemWidth(Math.max(UITheme.scaled(60f), ImGui.getContentRegionAvailX() * 0.65f));
                try {
                    ImGui.combo("##AddEffectCombo", addEffectSelectedIndex, effectLabels);
                } finally {
                    ImGui.popItemWidth();
                }
                ImGui.sameLine();
                if (ImGui.button(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_ADD), ImGui.getContentRegionAvailX(), 0)
                        && hasRegisteredTypes) {
                    int idx = Math.max(0, Math.min(addEffectSelectedIndex.get(), allTypes.size() - 1));
                    EffectType type = allTypes.get(idx);
                    EffectInstance inst = getEffectInstance(type, config);
                    IBlockEffect impl = BlockEffectRegistry.get(type);
                    if (impl != null)
                        inst.getParams().putAll(impl.getDefaultParams());
                    config.addEffect(inst);
                    clearPendingEffectConfirmation();
                    modified = true;
                }
            } finally {
                ImGui.endDisabled();
            }
        } finally {
            if (readOnly) ImGui.endDisabled();
        }

        UITheme.separator();

        // ========== 2. 已添加特效列表（允许在只读状态下展开与查看参数，但禁止修改） ==========
        List<EffectInstance> effects = config.getEffects();
        if (effects.isEmpty()) {
            ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_NONE));
        } else {
            UITheme.subheading(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_CURRENT));

            float animLen = resolveEffectWindowSeconds(config, clip.getLength());
            float spx = ImGui.getStyle().getItemSpacing().x;
            float framePadX = ImGui.getStyle().getFramePadding().x;
            float chkBoxW = ImGui.getFrameHeight();
            float iconBtnW = ImGui.calcTextSize(Icons.COPY).x + framePadX * 2f;
            float delBtnW = ImGui.calcTextSize(Icons.DELETE).x + framePadX * 2f;
            float rightControlsW = chkBoxW + iconBtnW + delBtnW + spx * 2f;

            for (EffectInstance inst : effects) {
                if (inst == null) {
                    continue;
                }

                String effectId = inst.getId().toString();
                ImGui.pushID("effect_" + effectId);
                try {
                    float availW = ImGui.getContentRegionAvailX();
                    float rowRightX = ImGui.getCursorPosX() + availW;
                    String timeSummary = formatEffectTimingSummary(inst, animLen);
                    String fullTitle = inst.getType().getDisplayName() + "  [" + timeSummary + "]";
                    float maxHeaderW = Math.max(UITheme.scaled(48f), availW - rightControlsW - spx * 2f - ImGui.getFrameHeight());
                    String displayTitle = ellipsizeHeader(fullTitle, maxHeaderW);
                    String headerLabel = displayTitle + "###effect_node_" + effectId;

                    // 折叠头（禁用时文字灰显；只读状态下仍可展开查看参数）
                    ImGui.alignTextToFramePadding();
                    boolean dimHeader = !inst.isEnabled();
                    if (dimHeader) {
                        float[] dis = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TEXT_DISABLED);
                        ImGui.pushStyleColor(ImGuiCol.Text, dis[0], dis[1], dis[2], dis[3]);
                    }
                    boolean open;
                    try {
                        open = ImGui.treeNodeEx(headerLabel, ImGuiTreeNodeFlags.DefaultOpen);
                    } finally {
                        if (dimHeader) {
                            ImGui.popStyleColor();
                        }
                    }
                    if (!displayTitle.equals(fullTitle) && ImGui.isItemHovered()) {
                        ImGui.setTooltip(fullTitle);
                    }

                    // 右对齐操作区：启用开关（只读禁）+ 复制（只读可用，不改数据）+ 删除（只读禁）
                    ImGui.sameLine(Math.max(ImGui.getCursorPosX() + spx, rowRightX - rightControlsW));
                    if (readOnly) ImGui.beginDisabled(true);
                    try {
                        ImBoolean enabled = new ImBoolean(inst.isEnabled());
                        if (ImGui.checkbox("##enable", enabled)) {
                            inst.setEnabled(enabled.get());
                            modified = true;
                        }
                        if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
                            ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_ENABLED));
                        }
                    } finally {
                        if (readOnly) ImGui.endDisabled();
                    }

                    ImGui.sameLine();
                    if (ImGui.smallButton(Icons.COPY + "##copy")) {
                        EffectClipboardManager.setCopiedEffect(inst);
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_COPY_TOOLTIP));
                    }

                    ImGui.sameLine();
                    if (readOnly) ImGui.beginDisabled(true);
                    try {
                        if (ImGui.smallButton(Icons.DELETE + "##del")) {
                            inst.setMarkedForRemoval(true);
                            clearPendingEffectConfirmation();
                            modified = true;
                        }
                        if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
                            ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_DELETE_TOOLTIP));
                        }
                    } finally {
                        if (readOnly) ImGui.endDisabled();
                    }

                    if (open) {
                        try {
                            if (readOnly) ImGui.beginDisabled(true);
                            try {
                                // 2.1 时间轴设置（带可视化）
                                modified |= renderSingleEffectTimingUI(inst, clip);

                                // 2.2 特效自身参数 UI（委托给具体实现类）
                                IBlockEffect effectImpl = BlockEffectRegistry.get(inst.getType());
                                if (effectImpl != null) {
                                    try {
                                        UITheme.subheading(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_PARAMS_HEADER));
                                        modified |= renderEffectParams(inst, inst.getType(), readOnly);
                                    } catch (Exception e) {
                                        LOGGER.error("渲染特效参数 UI 出错: {}", e.getMessage(), e);
                                        InlineNotice.draw(InlineNotice.Level.ERROR, ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.ERROR_EFFECT_PARAMS, e.getMessage()));
                                    }
                                } else {
                                    ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_IMPL_NOT_FOUND, inst.getType().name()));
                                }
                            } finally {
                                if (readOnly) ImGui.endDisabled();
                            }
                        } finally {
                            ImGui.treePop();
                        }
                    }
                } finally {
                    ImGui.popID();
                }
            }

            // 真正删除被标记的特效（安全在遍历结束后执行）
            if (!readOnly) {
                effects.removeIf(EffectInstance::isMarkedForRemoval);
            }
        }

        return !readOnly && modified;
    }

    static @NotNull EffectInstance getEffectInstance(EffectType type, ClipAnimationConfig config) {
        EffectInstance inst = new EffectInstance(type);
        // 默认时间（更克制）：尽量缩短窗口，避免大量方块时“屏幕充满粒子”
        // 注意：特效时间轴相对“单块动画窗口”（0..1）
        float start = 0.15f;
        float dur = 0.22f;
        if (type == EffectType.FLASH_WHITE) {
            start = 0.0f;
            dur = 0.12f;
        } else if (type == EffectType.DUST_BURST) {
            start = 0.85f;
            dur = 0.12f;
        } else if (type == EffectType.MAGIC_FLARE) {
            start = 0.10f;
            dur = 0.25f;
        } else if (type == EffectType.GLOW_PULSE) {
            start = 0.10f;
            dur = 0.25f;
        }
        inst.setStartOffset(start);
        inst.setDuration(dur);
        inst.setEnabled(true);
        inst.setPhase(config.getPhase() == ClipAnimationConfig.AnimationPhase.EXIT
                ? EffectInstance.EffectPhase.EXIT
                : EffectInstance.EffectPhase.ENTER);
        if (type == EffectType.FLASH_WHITE || type == EffectType.DUST_BURST) {
            inst.setTriggerMode(EffectInstance.TriggerMode.ONE_SHOT);
        }
        return inst;
    }

    static boolean hasEffectType(ClipAnimationConfig config, EffectType type) {
        if (config == null || type == null)
            return false;
        List<EffectInstance> effects = config.getEffects();
        for (EffectInstance e : effects) {
            if (e != null && e.getType() == type && e.isEnabled()) {
                return true;
            }
        }
        return false;
    }

    static void ensureEffect(ClipAnimationConfig config, EffectType type, float startOffset, float duration) {
        if (config == null || type == null)
            return;
        boolean foundExisting = false;
        for (EffectInstance e : config.getEffects()) {
            if (e != null && e.getType() == type) {
                e.setEnabled(true);
                foundExisting = true;
            }
        }
        if (foundExisting) {
            return;
        }
        EffectInstance inst = new EffectInstance(type);
        inst.setEnabled(true);
        inst.setPhase(config.getPhase() == com.director.core.animation.ClipAnimationConfig.AnimationPhase.EXIT
                ? EffectInstance.EffectPhase.EXIT
                : EffectInstance.EffectPhase.ENTER);
        // 粒子类特效默认 one-shot，更符合“到点爆一下”的预期
        if (type == EffectType.FLASH_WHITE || type == EffectType.DUST_BURST) {
            inst.setTriggerMode(EffectInstance.TriggerMode.ONE_SHOT);
        }
        inst.setStartOffset(startOffset);
        inst.setDuration(duration);

        IBlockEffect impl = BlockEffectRegistry.get(type);
        if (impl != null) {
            Map<String, Object> defaults = impl.getDefaultParams();
            if (defaults != null) {
                inst.getParams().putAll(defaults);
            }
        }
        config.addEffect(inst);
    }

    static void disableEffects(ClipAnimationConfig config, EffectType type) {
        if (config == null || type == null)
            return;
        for (EffectInstance e : config.getEffects()) {
            if (e != null && e.getType() == type) {
                e.setEnabled(false);
            }
        }
    }

    static void removeEffects(ClipAnimationConfig config, EffectType type) {
        if (config == null || type == null)
            return;
        config.getEffects().removeIf(e -> e != null && e.getType() == type);
    }

    /**
     * 渲染单个特效的时间轴 UI（带可视化预览）
     *
     * @param inst 特效实例
     * @param clip 时间片段
     * @return 是否修改了参数
     */
    /**
     * Resolves the positive per-block animation window in seconds, or {@code 0f} when the clip
     * has no timed per-block window (e.g. {@link AnimationMode#INSTANT}), in which case the UI
     * edits normalized {@code 0%..100%} offsets directly instead of collapsing into {@code 0.00s}.
     */
    static float resolveEffectWindowSeconds(ClipAnimationConfig cfg, float clipLength) {
        if (cfg == null) {
            return 0f;
        }
        if (cfg.isWholeContainer()) {
            float len = Math.min(cfg.getDuration(), Math.max(0f, clipLength));
            return len > 0.005f ? len : 0f;
        }
        if (cfg.getMode() == AnimationMode.INSTANT) {
            return 0f;
        }
        float dur = cfg.getDuration();
        return Float.isFinite(dur) && dur > 0.005f ? dur : 0f;
    }

    static String formatEffectTimingSummary(EffectInstance inst, float animLen) {
        float startNorm = inst.getStartOffset();
        float durNorm = inst.getDuration() > 0.0f ? inst.getDuration() : 1.0f;
        float endNorm = Math.min(1.0f, startNorm + durNorm);
        if (animLen <= 0f) {
            int startPct = Math.round(startNorm * 100f);
            int endPct = Math.round(endNorm * 100f);
            return String.format("%d%%-%d%%", startPct, endPct);
        }
        float startSec = startNorm * animLen;
        float endSec = endNorm * animLen;
        return animLen < 0.1f
                ? String.format("%.3f-%.3fs", startSec, endSec)
                : String.format("%.2f-%.2fs", startSec, endSec);
    }

    boolean renderSingleEffectTimingUI(EffectInstance inst, TimelineClip clip) {
        boolean modified = false;

        UITheme.subheading(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_TIMELINE_HEADER));

        // ✅ 特效时间轴是“相对于单块动画窗口”的归一化（0..1），而不是相对于片段长度
        ClipAnimationConfig cfg = clip.getAnimationConfigForEditing();
        float animLen = resolveEffectWindowSeconds(cfg, clip.getLength());

        // 作用阶段
        EffectInstance.EffectPhase[] phases = EffectInstance.EffectPhase.values();
        String[] phaseLabels = ClipPropertyUiI18n.effectPhaseLabels();
        int phaseIdx = inst.getPhase().ordinal();
        if (phaseIdx >= phases.length)
            phaseIdx = 2;
        ImInt phaseIdxIm = new ImInt(phaseIdx);
        PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_PHASE_LABEL));
        if (ImGui.combo("##clip_effects_phase_label", phaseIdxIm, phaseLabels)) {
            int ni = Math.max(0, Math.min(phaseIdxIm.get(), phases.length - 1));
            inst.setPhase(phases[ni]);
            modified = true;
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_PHASE_TOOLTIP));
        }

        // ✅ 检查阶段是否匹配，如果不匹配则显示警告
        ClipAnimationConfig.AnimationPhase clipPhase = cfg != null ? cfg.getPhase()
                : ClipAnimationConfig.AnimationPhase.ENTER;
        EffectInstance.EffectPhase effectPhase = inst.getPhase();
        boolean phaseMismatch = (effectPhase != EffectInstance.EffectPhase.BOTH)
                && ((clipPhase == ClipAnimationConfig.AnimationPhase.ENTER
                        && effectPhase != EffectInstance.EffectPhase.ENTER)
                        || (clipPhase == ClipAnimationConfig.AnimationPhase.EXIT
                                && effectPhase != EffectInstance.EffectPhase.EXIT));
        if (phaseMismatch) {
            InlineNotice.draw(InlineNotice.Level.WARNING, ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_PHASE_MISMATCH_WARNING));
            if (ImGui.isItemHovered()) {
                String clipPhaseName = clipPhase == ClipAnimationConfig.AnimationPhase.ENTER
                        ? ClipPropertyUiI18n.effectPhaseName(ClipPropertyUiI18n.EffectPhaseKind.ENTER)
                        : ClipPropertyUiI18n.effectPhaseName(ClipPropertyUiI18n.EffectPhaseKind.EXIT);
                String effectPhaseName = switch (effectPhase) {
                    case ENTER -> ClipPropertyUiI18n.effectPhaseName(ClipPropertyUiI18n.EffectPhaseKind.ENTER);
                    case EXIT -> ClipPropertyUiI18n.effectPhaseName(ClipPropertyUiI18n.EffectPhaseKind.EXIT);
                    default -> ClipPropertyUiI18n.effectPhaseName(ClipPropertyUiI18n.EffectPhaseKind.BOTH);
                };
                ImGui.setTooltip(ClipPropertyUiI18n.tr(
                        DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_PHASE_MISMATCH_TOOLTIP,
                        clipPhaseName, effectPhaseName));
            }
        }

        // 触发模式
        EffectInstance.TriggerMode[] triggerModes = EffectInstance.TriggerMode.values();
        String[] triggerLabels = ClipPropertyUiI18n.effectTriggerLabels();
        int trigIdx = inst.getTriggerMode().ordinal();
        if (trigIdx >= triggerModes.length)
            trigIdx = 0;
        ImInt trigIdxIm = new ImInt(trigIdx);
        PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_TRIGGER_LABEL));
        if (ImGui.combo("##clip_effects_trigger_label", trigIdxIm, triggerLabels)) {
            int ni = Math.max(0, Math.min(trigIdxIm.get(), triggerModes.length - 1));
            inst.setTriggerMode(triggerModes[ni]);
            modified = true;
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_TRIGGER_TOOLTIP));
        }

        // startOffset 和 duration 都是归一化的 [0..1]
        float startNorm = inst.getStartOffset();
        float durNorm = inst.getDuration();

        if (animLen <= 0f) {
            float[] startPct = { startNorm * 100f };
            float[] durPct = { (durNorm > 0.0f ? durNorm : 1.0f) * 100f };

            PropertyRow.field(com.director.i18n.DirectorI18n.translate("gui.director.properties.clip_ui.effects.start_percent"));
            if (ImGui.dragFloat("##clip_effects_start_seconds", startPct, 0.5f, 0.0f, 100.0f, "%.0f%%",
                    imgui.flag.ImGuiSliderFlags.AlwaysClamp)) {
                inst.setStartOffset(Math.clamp(startPct[0], 0f, 100f) / 100f);
                modified = true;
            }
            if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(com.director.i18n.DirectorI18n.translate("gui.director.properties.clip_ui.effects.start_percent_tooltip"));
            }

            PropertyRow.field(com.director.i18n.DirectorI18n.translate("gui.director.properties.clip_ui.effects.duration_percent"));
            if (ImGui.dragFloat("##clip_effects_duration_seconds", durPct, 0.5f, 0.0f, 100.0f, "%.0f%%",
                    imgui.flag.ImGuiSliderFlags.AlwaysClamp)) {
                inst.setDuration(Math.clamp(durPct[0], 0f, 100f) / 100f);
                modified = true;
            }
            if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(com.director.i18n.DirectorI18n.translate("gui.director.properties.clip_ui.effects.duration_percent_tooltip"));
            }

            ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_WINDOW_HINT));
        } else {
            float startSec = startNorm * animLen;
            float durSec = durNorm > 0.0f ? durNorm * animLen : animLen;
            float endSec = Math.min(animLen, startSec + durSec);
            float dragSpeed = Math.max(0.002f, animLen * 0.005f);
            String secFmt = animLen < 0.1f ? "%.3fs" : "%.2fs";

            float[] startBuf = { startSec };
            float[] durBuf = { durSec };

            PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_START_SECONDS));
            if (ImGui.dragFloat("##clip_effects_start_seconds", startBuf, dragSpeed, 0.0f, animLen, secFmt,
                    imgui.flag.ImGuiSliderFlags.AlwaysClamp)) {
                startBuf[0] = Math.clamp(startBuf[0], 0f, animLen);
                inst.setStartOffset(startBuf[0] / animLen);
                modified = true;
            }
            if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_START_TOOLTIP));
            }

            PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_DURATION_SECONDS));
            if (ImGui.dragFloat("##clip_effects_duration_seconds", durBuf, dragSpeed, 0.0f, animLen, secFmt,
                    imgui.flag.ImGuiSliderFlags.AlwaysClamp)) {
                durBuf[0] = Math.clamp(durBuf[0], 0f, animLen);
                inst.setDuration(durBuf[0] / animLen);
                modified = true;
            }
            if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_DURATION_TOOLTIP, animLen));
            }

            ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_WINDOW_HINT));
            ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_WINDOW_SUMMARY,
                    animLen, startSec, endSec));
        }

        // 简单的时间条预览 [====effect====]
        float previewWidth = ImGui.getContentRegionAvailX();
        float height = ImGui.getTextLineHeight() * 1.2f;
        ImVec2 cursor = ImGui.getCursorScreenPos();

        ImGui.invisibleButton("##EffectTimelinePreview", previewWidth, height);
        ImDrawList dl = ImGui.getWindowDrawList();

        float x = cursor.x;
        float y = cursor.y;

        int bgColor = ImGui.getColorU32(ImGuiCol.FrameBg);
        int barColor = ImGui.getColorU32(ImGuiCol.PlotHistogram);

        dl.addRectFilled(x, y, x + previewWidth, y + height, bgColor, 4.0f);

        float actualStartNorm = inst.getStartOffset();
        float actualDurNorm = inst.getDuration() > 0.0f ? inst.getDuration() : 1.0f;
        float startX = x + previewWidth * actualStartNorm;
        float endX = x + previewWidth * Math.min(1.0f, actualStartNorm + actualDurNorm);

        dl.addRectFilled(startX, y, endX, y + height, barColor, 3.0f);

        // 边框
        int borderColor = ImGui.getColorU32(ImGuiCol.Border);
        dl.addRect(x, y, x + previewWidth, y + height, borderColor, 4.0f);

        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(ClipPropertyUiI18n.tr(
                    DirectorLang.Properties.AdapterTimelineClipUi.EFFECTS_TIMELINE_PREVIEW,
                    actualStartNorm * animLen,
                    actualStartNorm * 100f,
                    (actualStartNorm + actualDurNorm) * animLen,
                    (actualStartNorm + actualDurNorm) * 100f));
        }

        return modified;
    }

    /**
     * 渲染Easing曲线预览（参考Unity Animator和After Effects的曲线编辑器）
     */
    void renderEasingCurvePreview(EasingFunction easingFunc) {
        if (easingFunc == null) {
            ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EASING_PREVIEW_EMPTY));
            return;
        }

        // 更新缓存（仅在缓动函数改变时）
        if (cachedEasingFunction != easingFunc) {
            for (int i = 0; i < EASING_CURVE_SAMPLES; i++) {
                float t = i / (float) (EASING_CURVE_SAMPLES - 1);
                easingCurveCache[i] = easingFunc.apply(t);
            }
            cachedEasingFunction = easingFunc;
        }

        // 计算曲线的实际范围（可能超出 [0,1]）
        float minValue = easingCurveCache[0];
        float maxValue = easingCurveCache[0];
        for (int i = 1; i < EASING_CURVE_SAMPLES; i++) {
            float value = easingCurveCache[i];
            if (value < minValue)
                minValue = value;
            if (value > maxValue)
                maxValue = value;
        }

        // 确保有合理的范围（避免除以零）
        float valueRange = maxValue - minValue;
        if (valueRange < 0.0001f) {
            valueRange = 1.0f; // 如果值几乎不变，使用默认范围
            minValue = 0.0f;
        }

        // 绘制曲线预览区域
        float totalWidth = ImGui.getContentRegionAvailX();
        float totalHeight = UITheme.scaled(80.0f); // 按 UI 缩放适配曲线预览高度

        // 添加边距（出血区域），缩放0.9，参考 easings.net
        float padding = Math.min(totalWidth, totalHeight) * 0.05f; // 5% 边距
        float chartWidth = totalWidth - padding * 2;
        float chartHeight = totalHeight - padding * 2;

        ImVec2 cursor = ImGui.getCursorScreenPos();
        float x = cursor.x;
        float y = cursor.y;

        // 计算实际的绘制区域坐标
        float chartStartX = x + padding;
        float chartStartY = y + padding;
        float chartEndX = chartStartX + chartWidth;
        float chartEndY = chartStartY + chartHeight;

        // 创建不可见按钮作为交互区域
        ImGui.invisibleButton("##EasingCurvePreview", totalWidth, totalHeight);
        ImDrawList drawList = ImGui.getWindowDrawList();

        // 绘制背景（整个区域）
        int bgColor = ImGui.getColorU32(ImGuiCol.FrameBg);
        drawList.addRectFilled(x, y, x + totalWidth, y + totalHeight, bgColor, 4.0f);

        // 设置裁剪区域，确保所有绘制内容都在边界内
        drawList.pushClipRect(x, y, x + totalWidth, y + totalHeight, true);

        // 绘制网格线（参考 easings.net，更密集的网格）
        // 主要网格线（粗线，4等分）
        int mainGridColor = ImGui.getColorU32(ImGuiCol.Border, 0.3f);
        for (int i = 1; i < 4; i++) {
            float gx = chartStartX + chartWidth * i / 4.0f;
            drawList.addLine(gx, chartStartY, gx, chartEndY, mainGridColor, 1.0f);
        }
        for (int i = 1; i < 4; i++) {
            float gy = chartStartY + chartHeight * i / 4.0f;
            drawList.addLine(chartStartX, gy, chartEndX, gy, mainGridColor, 1.0f);
        }

        // 次要网格线（细线，8等分）
        int minorGridColor = ImGui.getColorU32(ImGuiCol.Border, 0.15f);
        for (int i = 1; i < 8; i++) {
            if (i % 2 != 0) { // 跳过主要网格线的位置
                float gx = chartStartX + chartWidth * i / 8.0f;
                drawList.addLine(gx, chartStartY, gx, chartEndY, minorGridColor, 0.5f);
            }
        }
        for (int i = 1; i < 8; i++) {
            if (i % 2 != 0) { // 跳过主要网格线的位置
                float gy = chartStartY + chartHeight * i / 8.0f;
                drawList.addLine(chartStartX, gy, chartEndX, gy, minorGridColor, 0.5f);
            }
        }

        // 绘制边框（仅绘制图表区域）
        int borderColor = ImGui.getColorU32(ImGuiCol.Border);
        drawList.addRect(chartStartX, chartStartY, chartEndX, chartEndY, borderColor, 0.0f, 0, 1.0f);

        // 绘制参考线（线性，从(0,1)到(1,0)）
        int refColor = ImGui.getColorU32(ImGuiCol.TextDisabled, 0.4f);
        drawList.addLine(chartStartX, chartEndY, chartEndX, chartStartY, refColor, 1.0f);

        // 绘制缓动曲线
        // 关键：根据曲线的实际范围进行归一化和缩放，保持曲线形状不变
        int curveColor = ImGui.getColorU32(ImGuiCol.PlotLines);
        float prevX = chartStartX;
        float prevValue = easingCurveCache[0];
        // 将值从 [minValue, maxValue] 映射到 [0, chartHeight]，然后反转Y轴
        float normalizedPrevValue = (prevValue - minValue) / valueRange; // 归一化到 [0, 1]
        float prevY = chartStartY + chartHeight - normalizedPrevValue * chartHeight;

        for (int i = 1; i < EASING_CURVE_SAMPLES; i++) {
            float t = i / (float) (EASING_CURVE_SAMPLES - 1);
            float currentX = chartStartX + chartWidth * t;
            float currentValue = easingCurveCache[i];
            // 归一化到 [0, 1]，然后映射到图表高度
            float normalizedCurrentValue = (currentValue - minValue) / valueRange;
            float currentY = chartStartY + chartHeight - normalizedCurrentValue * chartHeight;

            drawList.addLine(prevX, prevY, currentX, currentY, curveColor, 2.5f);
            prevX = currentX;
            prevY = currentY;
        }

        // 恢复裁剪区域
        drawList.popClipRect();

        // 绘制外边框（整个预览区域）
        int outerBorderColor = ImGui.getColorU32(ImGuiCol.Border, 0.5f);
        drawList.addRect(x, y, x + totalWidth, y + totalHeight, outerBorderColor, 4.0f, 0, 1.5f);

        // 工具提示
        if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
            ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.EASING_PREVIEW_TOOLTIP));
        }
    }

    /**
     * 绘制帮助提示框（自动换行，避免固定高度子窗口在高缩放或窄面板下裁切）
     */
    void drawHelpBox(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        InlineNotice.draw(InlineNotice.Level.INFO, text);
    }

    /**
     * 将 int 颜色值转换为 float[4] 数组 (RGBA, 0.0-1.0)
     *
     * <p>
     * 注意：TimelineColors.rgba() 返回的格式是 ABGR（Alpha, Blue, Green, Red）
     * 位布局：A(24-31) | B(16-23) | G(8-15) | R(0-7)
     *
     * <p>
     * 转换后的 float 数组是 RGBA 顺序，用于 ImGui.colorEdit4
     */
    float[] colorIntToFloat(int color) {

        // ABGR 格式解析

        int r = (color) & 0xFF; // R 在最低位 (0-7)
        int g = (color >> 8) & 0xFF; // G 在 8-15 位
        int b = (color >> 16) & 0xFF; // B 在 16-23 位
        int a = (color >> 24) & 0xFF; // A 在最高位 (24-31)
        // 返回 RGBA 顺序的 float 数组（ImGui 使用）
        return new float[] {
                r / 255.0f,
                g / 255.0f,
                b / 255.0f,
                a / 255.0f
        };

    }

    /**
     * 将 float[4] 数组 (RGBA, 0.0-1.0) 转换为 int 颜色值
     * <p>
     * 注意：TimelineColors.rgba() 返回的格式是 ABGR（Alpha, Blue, Green, Red）
     * 位布局：A(24-31) | B(16-23) | G(8-15) | R(0-7)
     * <p>
     * 输入的 float 数组是 RGBA 顺序（来自 ImGui.colorEdit4）
     */
    int colorFloatToInt(float[] rgba) {

        int r = (int) (rgba[0] * 255.0f) & 0xFF;
        int g = (int) (rgba[1] * 255.0f) & 0xFF;
        int b = (int) (rgba[2] * 255.0f) & 0xFF;
        int a = (int) (rgba[3] * 255.0f) & 0xFF;
        // 转换为 ABGR 格式：A(24-31) | B(16-23) | G(8-15) | R(0-7)
        return (a << 24) | (b << 16) | (g << 8) | r;

    }

    /**
     * 渲染特效参数 UI：6 种内建方块特效直接使用原生 ImGui + PropertyRow 渲染（零反射、统一对齐），
     * 自定义/扩展特效回退委托给具体实现类的 {@code renderUI} 方法。
     *
     * @param instance 特效实例
     * @param type     特效类型
     * @return 是否修改了参数
     */
    boolean renderEffectParams(EffectInstance instance, EffectType type) {
        return renderEffectParams(instance, type, false);
    }

    boolean renderEffectParams(EffectInstance instance, EffectType type, boolean readOnly) {
        if (instance == null || type == null) {
            return false;
        }
        Map<String, Object> params = instance.getParams();
        boolean modified = false;
        switch (type) {
            case FLASH_WHITE -> {
                float[] intensity = { com.director.core.animation.effect.ui.EffectUIUtils.getFloat(params, "intensity", 1.0f, 0f, 5f) };
                PropertyRow.field(com.director.i18n.EffectUiI18n.intensity());
                if (ImGui.dragFloat("##eff_flash_intensity", intensity, 0.1f, 0.0f, 5.0f, "%.1f")
                        | (!readOnly && NumericFieldReset.apply(intensity, 1.0f))) {
                    params.put("intensity", Math.clamp(intensity[0], 0.0f, 5.0f));
                    modified = true;
                }
                NumericFieldReset.hover(com.director.i18n.EffectUiI18n.flashIntensityTooltip(), "1.0");
                return !readOnly && modified;
            }
            case DUST_BURST -> {
                float[] intensity = { com.director.core.animation.effect.ui.EffectUIUtils.getFloat(params, "intensity", 1.0f, 0f, 5f) };
                PropertyRow.field(com.director.i18n.EffectUiI18n.intensity());
                if (ImGui.dragFloat("##eff_dust_intensity", intensity, 0.1f, 0.0f, 5.0f, "%.1f")
                        | (!readOnly && NumericFieldReset.apply(intensity, 1.0f))) {
                    params.put("intensity", Math.clamp(intensity[0], 0.0f, 5.0f));
                    modified = true;
                }
                NumericFieldReset.hover(com.director.i18n.EffectUiI18n.dustIntensityTooltip(), "1.0");

                float[] radius = { com.director.core.animation.effect.ui.EffectUIUtils.getFloat(params, "radius", 0.6f, 0.1f, 3.0f) };
                PropertyRow.field(com.director.i18n.EffectUiI18n.scatterRadius());
                if (ImGui.dragFloat("##eff_dust_radius", radius, 0.05f, 0.1f, 3.0f, "%.2f")
                        | (!readOnly && NumericFieldReset.apply(radius, 0.6f))) {
                    params.put("radius", Math.clamp(radius[0], 0.1f, 3.0f));
                    modified = true;
                }
                NumericFieldReset.hover(com.director.i18n.EffectUiI18n.dustRadiusTooltip(), "0.60");
                return !readOnly && modified;
            }
            case MAGIC_FLARE -> {
                float[] intensity = { com.director.core.animation.effect.ui.EffectUIUtils.getFloat(params, "intensity", 0.6f, 0f, 5f) };
                PropertyRow.field(com.director.i18n.EffectUiI18n.intensity());
                if (ImGui.dragFloat("##eff_magic_intensity", intensity, 0.1f, 0.0f, 5.0f, "%.1f")
                        | (!readOnly && NumericFieldReset.apply(intensity, 0.6f))) {
                    params.put("intensity", Math.clamp(intensity[0], 0.0f, 5.0f));
                    modified = true;
                }
                NumericFieldReset.tip("0.6");

                float[] radius = { com.director.core.animation.effect.ui.EffectUIUtils.getFloat(params, "radius", 0.5f, 0.05f, 2.0f) };
                PropertyRow.field(com.director.i18n.EffectUiI18n.radius());
                if (ImGui.dragFloat("##eff_magic_radius", radius, 0.02f, 0.05f, 2.0f, "%.2f")
                        | (!readOnly && NumericFieldReset.apply(radius, 0.5f))) {
                    params.put("radius", Math.clamp(radius[0], 0.05f, 2.0f));
                    modified = true;
                }
                NumericFieldReset.tip("0.50");

                float[] height = { com.director.core.animation.effect.ui.EffectUIUtils.getFloat(params, "height", 0.45f, 0f, 2.0f) };
                PropertyRow.field(com.director.i18n.EffectUiI18n.heightJitter());
                if (ImGui.dragFloat("##eff_magic_height", height, 0.02f, 0.0f, 2.0f, "%.2f")
                        | (!readOnly && NumericFieldReset.apply(height, 0.45f))) {
                    params.put("height", Math.clamp(height[0], 0.0f, 2.0f));
                    modified = true;
                }
                NumericFieldReset.tip("0.45");

                float[] spinSpeed = { com.director.core.animation.effect.ui.EffectUIUtils.getFloat(params, "spinSpeed", 1.2f, 0f, 10.0f) };
                PropertyRow.field(com.director.i18n.EffectUiI18n.spinSpeed());
                if (ImGui.dragFloat("##eff_magic_spin", spinSpeed, 0.1f, 0.0f, 10.0f, "%.1f")
                        | (!readOnly && NumericFieldReset.apply(spinSpeed, 1.2f))) {
                    params.put("spinSpeed", Math.clamp(spinSpeed[0], 0.0f, 10.0f));
                    modified = true;
                }
                NumericFieldReset.tip("1.2");
                return !readOnly && modified;
            }
            case GLOW_PULSE -> {
                float[] intensity = { com.director.core.animation.effect.ui.EffectUIUtils.getFloat(params, "intensity", 0.6f, 0f, 5f) };
                PropertyRow.field(com.director.i18n.EffectUiI18n.intensity());
                if (ImGui.dragFloat("##eff_glow_intensity", intensity, 0.1f, 0.0f, 5.0f, "%.1f")
                        | (!readOnly && NumericFieldReset.apply(intensity, 0.6f))) {
                    params.put("intensity", Math.clamp(intensity[0], 0.0f, 5.0f));
                    modified = true;
                }
                NumericFieldReset.tip("0.6");

                float[] radius = { com.director.core.animation.effect.ui.EffectUIUtils.getFloat(params, "radius", 0.45f, 0.05f, 2.0f) };
                PropertyRow.field(com.director.i18n.EffectUiI18n.radius());
                if (ImGui.dragFloat("##eff_glow_radius", radius, 0.02f, 0.05f, 2.0f, "%.2f")
                        | (!readOnly && NumericFieldReset.apply(radius, 0.45f))) {
                    params.put("radius", Math.clamp(radius[0], 0.05f, 2.0f));
                    modified = true;
                }
                NumericFieldReset.tip("0.45");

                int[] pulseCount = { Math.clamp(com.director.core.animation.effect.ui.EffectUIUtils.getInt(params, "pulseCount", 2), 1, 10) };
                PropertyRow.field(com.director.i18n.EffectUiI18n.pulseCount());
                if (ImGui.dragInt("##eff_glow_pulse_count", pulseCount, 0.2f, 1, 10)
                        | (!readOnly && NumericFieldReset.apply(pulseCount, 2))) {
                    params.put("pulseCount", Math.clamp(pulseCount[0], 1, 10));
                    modified = true;
                }
                NumericFieldReset.tip("2");

                ImBoolean cloud = new ImBoolean(com.director.core.animation.effect.ui.EffectUIUtils.getBoolean(params, "cloud", false));
                PropertyRow.field(com.director.i18n.EffectUiI18n.cloud());
                if (ImGui.checkbox("##eff_glow_cloud", cloud)) {
                    params.put("cloud", cloud.get());
                    modified = true;
                }
                return !readOnly && modified;
            }
            case IMPACT_RIPPLE -> {
                float[] radius = { com.director.core.animation.effect.ui.EffectUIUtils.getFloat(params, "radius", 0.8f, 0.1f, 3.0f) };
                PropertyRow.field(com.director.i18n.EffectUiI18n.spreadRadius());
                if (ImGui.dragFloat("##eff_ripple_radius", radius, 0.05f, 0.1f, 3.0f, "%.2f")
                        | (!readOnly && NumericFieldReset.apply(radius, 0.8f))) {
                    params.put("radius", Math.clamp(radius[0], 0.1f, 3.0f));
                    modified = true;
                }
                NumericFieldReset.tip("0.80");

                float[] intensity = { com.director.core.animation.effect.ui.EffectUIUtils.getFloat(params, "intensity", 1.0f, 0f, 5f) };
                PropertyRow.field(com.director.i18n.EffectUiI18n.intensity());
                if (ImGui.dragFloat("##eff_ripple_intensity", intensity, 0.1f, 0.0f, 5.0f, "%.1f")
                        | (!readOnly && NumericFieldReset.apply(intensity, 1.0f))) {
                    params.put("intensity", Math.clamp(intensity[0], 0.0f, 5.0f));
                    modified = true;
                }
                NumericFieldReset.tip("1.0");

                float[] hOffset = { com.director.core.animation.effect.ui.EffectUIUtils.getFloat(params, "heightOffset", 0.05f, -0.5f, 0.5f) };
                PropertyRow.field(com.director.i18n.EffectUiI18n.yOffset());
                if (ImGui.dragFloat("##eff_ripple_yoffset", hOffset, 0.01f, -0.5f, 0.5f, "%.2f")
                        | (!readOnly && NumericFieldReset.apply(hOffset, 0.05f))) {
                    params.put("heightOffset", Math.clamp(hOffset[0], -0.5f, 0.5f));
                    modified = true;
                }
                NumericFieldReset.tip("0.05");
                return !readOnly && modified;
            }
            case MOTION_TRAIL -> {
                float[] intensity = { com.director.core.animation.effect.ui.EffectUIUtils.getFloat(params, "intensity", 1.0f, 0f, 5f) };
                PropertyRow.field(com.director.i18n.EffectUiI18n.intensity());
                if (ImGui.dragFloat("##eff_trail_intensity", intensity, 0.1f, 0.0f, 5.0f, "%.1f")
                        | (!readOnly && NumericFieldReset.apply(intensity, 1.0f))) {
                    params.put("intensity", Math.clamp(intensity[0], 0.0f, 5.0f));
                    modified = true;
                }
                NumericFieldReset.tip("1.0");

                float[] density = { com.director.core.animation.effect.ui.EffectUIUtils.getFloat(params, "density", 1.0f, 0f, 5f) };
                PropertyRow.field(com.director.i18n.EffectUiI18n.density());
                if (ImGui.dragFloat("##eff_trail_density", density, 0.1f, 0.0f, 5.0f, "%.1f")
                        | (!readOnly && NumericFieldReset.apply(density, 1.0f))) {
                    params.put("density", Math.clamp(density[0], 0.0f, 5.0f));
                    modified = true;
                }
                NumericFieldReset.tip("1.0");
                return !readOnly && modified;
            }
        }
        IBlockEffect effectImpl = BlockEffectRegistry.get(type);
        if (effectImpl != null) {
            return !readOnly && effectImpl.renderUI(params);
        }
        ImGui.textDisabled(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.ERROR_EFFECT_IMPL, type.name()));
        return false;
    }

    /**
     * 渲染平面切分轴按钮，支持选中高亮
     */
    boolean renderAxisButton(String label, boolean selected) {
        if (selected) {
            float[] fill = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
            ImGui.pushStyleColor(ImGuiCol.Button, fill[0], fill[1], fill[2], fill[3]);
            ImGui.pushStyleColor(ImGuiCol.ButtonHovered, fill[0], fill[1], fill[2], fill[3]);
            ImGui.pushStyleColor(ImGuiCol.ButtonActive, fill[0], fill[1], fill[2], fill[3]);
        }
        boolean clicked = ImGui.smallButton(label);
        if (selected) {
            ImGui.popStyleColor(3);
        }
        return clicked;
    }

    /**
     * 判断当前平面角度是否匹配指定轴（带容差）
     */
    boolean isAxisSelected(float currentYaw, float currentPitch, float targetYaw, float targetPitch) {
        final float EPSILON = 0.01f;
        return Math.abs(currentYaw - targetYaw) < EPSILON &&
                Math.abs(currentPitch - targetPitch) < EPSILON;
    }

    /**
     * 直接使用 ImGui 渲染动画参数（不依赖 UIHelper 的反射）
     */
    boolean renderAnimationParamsDirectly(AnimationMode mode, Map<String, Object> params) {
        boolean modified = false;
        ImGui.pushID("AnimParams_" + mode.name());
        try {

        switch (mode) {
            case FADE_IN: {
                // 起始透明度
                float startOpacity = getFloatParam(params, "startOpacity", 0.0f);
                float[] opacityArray = { startOpacity };
                PropertyRow.field(TransformerUiI18n.startOpacity());
                if (ImGui.dragFloat("##clip_transformer_fade_in_start_opacity", opacityArray, 0.05f, 0.0f, 1.0f, "%.2f")) {
                    params.put("startOpacity", opacityArray[0]);
                    modified = true;
                }
                break;
            }
            case RISE_UP: {
                // 起始深度
                float riseHeight = getFloatParam(params, "riseHeight", 5.0f);
                float[] heightArray = { riseHeight };
                PropertyRow.field(TransformerUiI18n.startDepth());
                if (ImGui.dragFloat("##clip_transformer_rise_height", heightArray, 0.5f, 0.0f, 20.0f, IMGUI_FMT_FLOAT0)) {
                    params.put("riseHeight", heightArray[0]);
                    modified = true;
                }
                break;
            }
            case FLY_IN:
            case FLY_OUT: {
                // 飞入/飞离方向
                String direction = getStringParam(params, "direction", "X+");
                String[] directions = { "X+", "X-", "Y+", "Y-", "Z+", "Z-" };
                int dirIndex = 0;
                for (int i = 0; i < directions.length; i++) {
                    if (directions[i].equals(direction)) {
                        dirIndex = i;
                        break;
                    }
                }
                ImInt dirIdx = new ImInt(dirIndex);
                PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_FLY_DIRECTION));
                if (ImGui.combo("##clip_transformer_fly_direction", dirIdx, directions)) {
                    params.put("direction", directions[dirIdx.get()]);
                    modified = true;
                }

                // 飞行距离
                float flyDistance = getFloatParam(params, "flyDistance", 10.0f);
                float[] distanceArray = { flyDistance };
                PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_FLY_DISTANCE));
                if (ImGui.dragFloat("##flyDistance", distanceArray, 1.0f, 5.0f, 50.0f, IMGUI_FMT_FLOAT0)) {
                    params.put("flyDistance", distanceArray[0]);
                    modified = true;
                }
                break;
            }
            case FALL_DOWN:
            case GRAVITY_FALL: {
                if (mode == AnimationMode.FALL_DOWN) {
                    // 下落高度
                    float height = getFloatParam(params, "height", 10.0f);
                    float[] heightArray = { height };
                    PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_FALL_HEIGHT));
                    if (ImGui.dragFloat("##fallHeight", heightArray, 0.5f, 0.0f, 50.0f, IMGUI_FMT_FLOAT0)) {
                        params.put("height", heightArray[0]);
                        modified = true;
                    }

                    imgui.type.ImBoolean fade = new imgui.type.ImBoolean(com.director.core.animation.effect.ui.EffectUIUtils.getBoolean(params,"fadeIn",false));
                    PropertyRow.label(ClipPropertyUiI18n.tr("gui.director.animation.fall.fade_in"));
                    if (ImGui.checkbox("##clip_transformer_fall_fade_in", fade)) {
                        params.put("fadeIn", fade.get());
                        modified = true;
                    }
                    // 回弹力度
                    float bounciness = getFloatParam(params, "bounciness", 0.3f);
                    float[] bouncinessArray = { bounciness };
                    PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_BOUNCINESS));
                    if (ImGui.dragFloat("##clip_transformer_bounciness", bouncinessArray, 0.05f, 0.0f, 1.0f, "%.2f")) {
                        params.put("bounciness", bouncinessArray[0]);
                        modified = true;
                    }
                } else {
                    // 重力坍塌：下落速度
                    float fallSpeed = getFloatParam(params, "fallSpeed", 5.0f);
                    float[] speedArray = { fallSpeed };
                    PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_FALL_SPEED));
                    if (ImGui.dragFloat("##fallSpeed", speedArray, 0.5f, 1.0f, 20.0f, IMGUI_FMT_FLOAT1)) {
                        params.put("fallSpeed", speedArray[0]);
                        modified = true;
                    }
                }

                // 翻滚旋转（两个模式都有）
                boolean tumble = getBooleanParam(params, true);
                ImBoolean tumbleBool = new ImBoolean(tumble);
                PropertyRow.label(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_TUMBLE));
                if (ImGui.checkbox("##clip_transformer_tumble", tumbleBool)) {
                    params.put("tumble", tumbleBool.get());
                    modified = true;
                }

                // 旋转强度（仅在启用翻滚时显示）
                if (tumbleBool.get()) {
                    float tumbleIntensity = getFloatParam(params, "tumbleIntensity", 1.0f);
                    float[] intensityArray = { tumbleIntensity };
                    PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_TUMBLE_INTENSITY));
                    if (ImGui.dragFloat("##clip_transformer_tumble_intensity", intensityArray, 0.1f, 0.0f, 3.0f, "%.1f")) {
                        params.put("tumbleIntensity", intensityArray[0]);
                        modified = true;
                    }
                }
                break;
            }
            case GROW_UP: {
                // 生长轴向
                String axis = getStringParam(params, "axis", "Y");
                String[] axes = { "X", "Y", "Z", "XYZ" };
                int axisIndex = 0;
                for (int i = 0; i < axes.length; i++) {
                    if (axes[i].equals(axis)) {
                        axisIndex = i;
                        break;
                    }
                }
                ImInt axisIdx = new ImInt(axisIndex);
                PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_GROW_AXIS));
                if (ImGui.combo("##clip_transformer_grow_axis", axisIdx, axes)) {
                    params.put("axis", axes[axisIdx.get()]);
                    modified = true;
                }

                // 缩放锚点
                String pivot = getStringParam(params, "pivot", "BOTTOM");
                String[] pivots = { "CENTER", "BOTTOM" };
                int pivotIndex = pivot.equals("BOTTOM") ? 1 : 0;
                ImInt pivotIdx = new ImInt(pivotIndex);
                PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_SCALE_PIVOT));
                if (ImGui.combo("##clip_transformer_scale_pivot", pivotIdx, pivots)) {
                    params.put("pivot", pivots[pivotIdx.get()]);
                    modified = true;
                }

                // 升起距离
                float distance = getFloatParam(params, "distance", 0.0f);
                float[] distanceArray = { distance };
                PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_RISE_DISTANCE));
                if (ImGui.dragFloat("##riseDistance", distanceArray, 0.5f, 0.0f, 20.0f, IMGUI_FMT_FLOAT0)) {
                    params.put("distance", distanceArray[0]);
                    modified = true;
                }
                break;
            }
            case SHAKER: {
                // 震动幅度
                float intensity = getFloatParam(params, "intensity", 0.5f);
                float[] intensityArray = { intensity };
                PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_SHAKE_INTENSITY));
                if (ImGui.dragFloat("##clip_transformer_shake_intensity", intensityArray, 0.05f, 0.0f, 2.0f, "%.2f")) {
                    params.put("intensity", intensityArray[0]);
                    modified = true;
                }

                // 衰减速度
                float decay = getFloatParam(params, "decay", 0.8f);
                float[] decayArray = { decay };
                PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_DECAY_SPEED));
                if (ImGui.dragFloat("##clip_transformer_decay_speed", decayArray, 0.05f, 0.1f, 1.0f, "%.2f")) {
                    params.put("decay", decayArray[0]);
                    modified = true;
                }
                break;
            }
            case IMPLODE:
            case SHRINK_OUT: {
                // 目标比例
                String paramKey = mode == AnimationMode.IMPLODE ? "scale" : "targetScale";
                float scale = getFloatParam(params, paramKey, 0.0f);
                float[] scaleArray = { scale };
                String label = ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_TARGET_SCALE);
                PropertyRow.field(label);
                if (ImGui.dragFloat("##targetScale", scaleArray, 0.05f, 0.0f, 1.0f, IMGUI_FMT_FLOAT2)) {
                    params.put(paramKey, scaleArray[0]);
                    modified = true;
                }
                break;
            }
            case EXPAND: {
                // 扩散速度
                float expandSpeed = getFloatParam(params, "expandSpeed", 1.0f);
                float[] speedArray = { expandSpeed };
                PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_EXPAND_SPEED));
                if (ImGui.dragFloat("##clip_transformer_expand_speed", speedArray, 0.1f, 0.1f, 5.0f, "%.1f")) {
                    params.put("expandSpeed", speedArray[0]);
                    modified = true;
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_EXPAND_SPEED_TOOLTIP));
                }

                // 使用距离
                boolean useDistance = true;
                Object udVal = params.get("useDistance");
                if (udVal instanceof Boolean b) useDistance = b;
                else if (udVal instanceof String s) useDistance = Boolean.parseBoolean(s);
                ImBoolean useDistBool = new ImBoolean(useDistance);
                PropertyRow.label(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_USE_DISTANCE_SCALE));
                if (ImGui.checkbox("##clip_transformer_use_distance_scale", useDistBool)) {
                    params.put("useDistance", useDistBool.get());
                    modified = true;
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_USE_DISTANCE_SCALE_TOOLTIP));
                }
                break;
            }
            case ASSEMBLE: {
                // 散开半径（用于 ENTER 阶段的碎片聚合）
                float spread = getFloatParam(params, "spread", 5.0f);
                float[] spreadArray = { spread };
                PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_SPREAD_RADIUS));
                if (ImGui.dragFloat("##spreadRadius", spreadArray, 0.5f, 1.0f, 20.0f, IMGUI_FMT_FLOAT0)) {
                    params.put("spread", spreadArray[0]);
                    modified = true;
                }
                break;
            }
            case EXPLODE: {
                // 爆炸参数（用于 EXIT 阶段的碎片散射）
                // 散射半径
                float radius = getFloatParam(params, "radius", 2.0f);
                float[] radiusArray = { radius };
                PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_SCATTER_RADIUS));
                if (ImGui.dragFloat("##scatterRadius", radiusArray, 0.1f, 0.1f, 20.0f, IMGUI_FMT_FLOAT0)) {
                    params.put("radius", radiusArray[0]);
                    modified = true;
                }

                // 上抛偏置
                float upBias = getFloatParam(params, "upBias", 0.25f);
                float[] upBiasArray = { upBias };
                PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_UP_BIAS));
                if (ImGui.dragFloat("##clip_transformer_up_bias", upBiasArray, 0.05f, -1.0f, 2.0f, "%.2f")) {
                    params.put("upBias", upBiasArray[0]);
                    modified = true;
                }

                // 最小缩放
                float scaleMin = getFloatParam(params, "scaleMin", 0.7f);
                float[] scaleMinArray = { scaleMin };
                PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_SCALE_MIN));
                if (ImGui.dragFloat("##clip_transformer_scale_min", scaleMinArray, 0.05f, 0.0f, 1.0f, "%.2f")) {
                    params.put("scaleMin", scaleMinArray[0]);
                    modified = true;
                }
                break;
            }
            case FADE_OUT: {
                // 起始透明度
                float startOpacity = getFloatParam(params, "startOpacity", 1.0f);
                float[] startArray = { startOpacity };
                PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_START_OPACITY));
                if (ImGui.dragFloat("##clip_transformer_start_opacity", startArray, 0.05f, 0.0f, 1.0f, "%.2f")) {
                    params.put("startOpacity", startArray[0]);
                    modified = true;
                }

                // 结束透明度
                float endOpacity = getFloatParam(params, "endOpacity", 0.0f);
                float[] endArray = { endOpacity };
                PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_END_OPACITY));
                if (ImGui.dragFloat("##clip_transformer_end_opacity", endArray, 0.05f, 0.0f, 1.0f, "%.2f")) {
                    params.put("endOpacity", endArray[0]);
                    modified = true;
                }
                break;
            }
            case POP_IN: {
                // 初始缩放
                float initialScale = getFloatParam(params, "initialScale", 0.0f);
                float[] scaleArray = { initialScale };
                PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_INITIAL_SCALE));
                if (ImGui.dragFloat("##clip_transformer_initial_scale", scaleArray, 0.05f, 0.0f, 1.0f, "%.2f")) {
                    params.put("initialScale", scaleArray[0]);
                    modified = true;
                }

                // 弹性程度
                float elasticity = getFloatParam(params, "elasticity", 1.5f);
                float[] elasticityArray = { elasticity };
                PropertyRow.field(ClipPropertyUiI18n.tr(DirectorLang.Properties.AdapterTimelineClipUi.TRANSFORMER_ELASTICITY));
                if (ImGui.dragFloat("##clip_transformer_elasticity", elasticityArray, 0.1f, 0.5f, 3.0f, "%.1f")) {
                    params.put("elasticity", elasticityArray[0]);
                    modified = true;
                }
                break;
            }
            default:
                // 其他模式可能没有参数或使用默认渲染
                break;
        }
        } finally {
            ImGui.popID();
        }
        return modified;
    }

    /**
     * 从 params Map 中安全获取浮点参数
     */
    float getFloatParam(Map<String, Object> params, String key, float defaultValue) {
        if (params == null || key == null)
            return defaultValue;
        Object val = params.get(key);
        switch (val) {
            case null -> {
                return defaultValue;
            }
            case Number number -> {
                return number.floatValue();
            }
            case String s -> {
                try {
                    return Float.parseFloat(s);
                } catch (NumberFormatException e) {
                    return defaultValue;
                }
            }
            default -> {
            }
        }
        return defaultValue;
    }

    /**
     * 从 params Map 中安全获取布尔参数
     */
    boolean getBooleanParam(Map<String, Object> params, boolean defaultValue) {
        if (params == null)
            return defaultValue;
        Object val = params.get("tumble");
        return switch (val) {
            case Boolean b -> b;
            case String s -> Boolean.parseBoolean(s);
            case null, default -> defaultValue;
        };
    }

    /**
     * 从 params Map 中安全获取字符串参数
     */
    String getStringParam(Map<String, Object> params, String key, String defaultValue) {
        if (params == null || key == null)
            return defaultValue;
        Object val = params.get(key);
        if (val == null)
            return defaultValue;
        return val.toString();
    }
}
