package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.dialogue.DialogueClip;
import com.director.dialogue.DialogueConfig;
import com.director.dialogue.SpeechBubbleStyle;
import com.director.export.video.VideoExportManager;
import com.director.timeline.model.TimelineModel;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.type.ImBoolean;
import imgui.type.ImInt;
import imgui.type.ImString;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 演员头顶对话气泡片段属性编辑器。
 */
public final class DialogueClipPropertyAdapter implements IPropertyAdapter<DialogueClip> {

    private static final SpeechBubbleStyle[] STYLES = SpeechBubbleStyle.values();
    private static final String[] STYLE_LABELS;

    static {
        STYLE_LABELS = new String[STYLES.length];
        for (int i = 0; i < STYLES.length; i++) {
            STYLE_LABELS[i] = STYLES[i].displayName();
        }
    }

    private DialogueClip activeClip;
    private final ImString textBuf = new ImString(512);
    private final ImInt styleIndex = new ImInt(0);
    private final ImInt actorIndex = new ImInt(0);
    private final float[] posBuf = new float[3];
    private final float[] heightBuf = new float[1];
    private final float[] scaleBuf = new float[1];
    private final ImInt maxWidthBuf = new ImInt(150);
    private final ImBoolean typewriterBuf = new ImBoolean(true);
    private final float[] cpsBuf = new float[1];
    private final float[] bgColorBuf = new float[3];
    private final float[] textColorBuf = new float[3];
    private final float[] borderColorBuf = new float[3];
    private final float[] opacityBuf = new float[1];

    private DialogueConfig dragBeforeConfig;
    private String dragDescription;

    @Override
    public Class<DialogueClip> getTargetType() {
        return DialogueClip.class;
    }

    @Override
    public String getAdapterName() {
        return "对话气泡";
    }

    @Override
    public int getPriority() {
        return 115;
    }

    @Override
    public boolean renderProperties(DialogueClip clip) {
        if (clip == null) return false;
        TimelineModel model = DirectorServices.isInitialized()
                ? DirectorServices.get().containerTimeline().getTimelineModel()
                : null;
        boolean readOnly = VideoExportManager.getInstance().isExporting()
                || (model != null && model.isPlaying())
                || (clip.getParentTrack() != null && clip.getParentTrack().isLocked());

        DialogueConfig cfg = clip.getConfig();
        if (activeClip != clip) {
            activeClip = clip;
            dragBeforeConfig = null;
            dragDescription = null;
        }
        syncBuffers(cfg);

        UITheme.title(Icons.BOOKMARK + " " + (clip.getLabel() != null ? clip.getLabel() : "对话气泡"));
        boolean modified = false;
        if (readOnly) {
            ImGui.beginDisabled(true);
        }

        boolean contentOpen = Card.begin("dialogue.clip.content", Icons.BOOKMARK + " 台词与发言演员");
        try {
            if (contentOpen) {
                // 绑定演员下拉
                List<UUID> actorIds = new ArrayList<>();
                List<String> actorLabels = new ArrayList<>();
                actorIds.add(null);
                actorLabels.add("固定世界坐标（无绑定演员）");
                if (model != null) {
                    for (var track : model.getTracks()) {
                        var actor = track != null ? track.getActorTrackPayload() : null;
                        if (actor == null || actor.getActorRef() == null) continue;
                        UUID id = actor.getActorRef().getActorId();
                        if (!actorIds.contains(id)) {
                            actorIds.add(id);
                            actorLabels.add(actor.getDisplayName());
                        }
                    }
                }
                int selIdx = 0;
                if (cfg.actorId() != null) {
                    int found = actorIds.indexOf(cfg.actorId());
                    if (found >= 0) {
                        selIdx = found;
                    } else {
                        actorIds.add(cfg.actorId());
                        actorLabels.add("已移除演员");
                        selIdx = actorIds.size() - 1;
                    }
                }
                actorIndex.set(selIdx);

                PropertyRow.field("发言演员");
                ImGui.setNextItemWidth(-1);
                if (ImGui.combo("##dlg_actor", actorIndex, actorLabels.toArray(String[]::new))) {
                    int idx = Math.clamp(actorIndex.get(), 0, actorIds.size() - 1);
                    UUID nextActorId = actorIds.get(idx);
                    if (!Objects.equals(nextActorId, cfg.actorId())) {
                        DialogueConfig nextCfg = cfg.withActorId(nextActorId);
                        commitConfigChange(model, clip, cfg, nextCfg, "切换对话气泡绑定演员", false);
                        cfg = nextCfg;
                        modified = true;
                    }
                }

                // 台词多行输入
                PropertyRow.field("台词内容");
                ImGui.setNextItemWidth(-1);
                if (ImGui.inputTextMultiline("##dlg_text", textBuf, -1, 68f)) {
                    beginDragIfNeeded(cfg, "编辑对话台词");
                    String nextText = textBuf.get();
                    clip.setConfig(cfg.withText(nextText));
                    clip.setLabel(DialogueClip.summarizeText(nextText, cfg.style()));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, clip, true);

                // 气泡样式
                PropertyRow.field("气泡样式");
                ImGui.setNextItemWidth(-1);
                if (ImGui.combo("##dlg_style", styleIndex, STYLE_LABELS)) {
                    int idx = Math.clamp(styleIndex.get(), 0, STYLES.length - 1);
                    SpeechBubbleStyle nextStyle = STYLES[idx];
                    if (nextStyle != cfg.style()) {
                        DialogueConfig nextCfg = cfg.withStyle(nextStyle, true);
                        commitConfigChange(model, clip, cfg, nextCfg, "切换气泡样式", false);
                        cfg = nextCfg;
                        modified = true;
                    }
                }

                // 快捷配色预设
                float halfW = (ImGui.getContentRegionAvailX() - 6f) * 0.5f;
                if (ImGui.button("深色电影风##dlg_dark", halfW, 0)) {
                    DialogueConfig nextCfg = cfg.withColors(0x1E222C, 0xFFFFFF, 0xDCE3F0, 0.86f);
                    commitConfigChange(model, clip, cfg, nextCfg, "应用深色气泡配色", false);
                    cfg = nextCfg;
                    modified = true;
                }
                ImGui.sameLine(0, 6f);
                if (ImGui.button("经典白底黑字##dlg_light", halfW, 0)) {
                    DialogueConfig nextCfg = cfg.withColors(0xFAFBFD, 0x1A1D24, 0x3A4150, 0.94f);
                    commitConfigChange(model, clip, cfg, nextCfg, "应用白底黑字配色", false);
                    cfg = nextCfg;
                    modified = true;
                }

                PropertyRow.field("显示区间");
                float dur = Math.max(0f, clip.getEndTime() - clip.getStartTime());
                ImGui.textDisabled(String.format("%.2fs ~ %.2fs（时长 %.2fs）",
                        clip.getStartTime(), clip.getEndTime(), dur));
            }
        } finally {
            Card.end();
        }

        boolean layoutOpen = Card.begin("dialogue.clip.layout", Icons.ANCHOR + " 位置、打字机与外观");
        try {
            if (layoutOpen) {
                if (cfg.actorId() == null) {
                    PropertyRow.field("固定坐标");
                    ImGui.setNextItemWidth(-1);
                    if (ImGui.dragFloat3("##dlg_pos", posBuf, 0.1f, -30_000_000f, 30_000_000f, "%.2f")) {
                        beginDragIfNeeded(cfg, "调整气泡坐标");
                        clip.setConfig(cfg.withPosition(posBuf[0], posBuf[1], posBuf[2]));
                        cfg = clip.getConfig();
                        modified = true;
                    }
                    commitDragOnDeactivate(model, clip, false);

                    float halfW = (ImGui.getContentRegionAvailX() - 6f) * 0.5f;
                    if (ImGui.button("设为相机位置##dlg_cam", halfW, 0)) {
                        Vec3d p = ParticleEmitterClipPropertyAdapter.resolveCameraPos();
                        if (p != null) {
                            commitConfigChange(model, clip, cfg, cfg.withPosition(p.x, p.y, p.z), "设为相机位置", false);
                            cfg = clip.getConfig();
                            modified = true;
                        }
                    }
                    ImGui.sameLine(0, 6f);
                    if (ImGui.button("设为准星落点##dlg_ray", halfW, 0)) {
                        Vec3d p = ParticleEmitterClipPropertyAdapter.resolveCrosshairOrFrontPos();
                        if (p != null) {
                            commitConfigChange(model, clip, cfg, cfg.withPosition(p.x, p.y, p.z), "设为准星落点", false);
                            cfg = clip.getConfig();
                            modified = true;
                        }
                    }
                }

                PropertyRow.field("头顶高度偏移");
                ImGui.setNextItemWidth(-1);
                if (ImGui.sliderFloat("##dlg_height", heightBuf, -0.5f, 4.0f, "%.2f 格")) {
                    beginDragIfNeeded(cfg, "调整气泡高度偏移");
                    clip.setConfig(cfg.withHeightOffset(heightBuf[0]));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, clip, false);

                PropertyRow.field("气泡缩放");
                ImGui.setNextItemWidth(-1);
                if (ImGui.sliderFloat("##dlg_scale", scaleBuf, 0.5f, 2.5f, "%.2fx")) {
                    beginDragIfNeeded(cfg, "调整气泡缩放");
                    clip.setConfig(cfg.withScale(scaleBuf[0]));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, clip, false);

                PropertyRow.field("换行宽度");
                ImGui.setNextItemWidth(-1);
                int[] wArr = { maxWidthBuf.get() };
                if (ImGui.sliderInt("##dlg_width", wArr, 80, 260, "%d px")) {
                    beginDragIfNeeded(cfg, "调整气泡换行宽度");
                    maxWidthBuf.set(wArr[0]);
                    clip.setConfig(cfg.withMaxLineWidthPx(wArr[0]));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, clip, false);

                PropertyRow.field("打字机效果");
                if (ImGui.checkbox("逐字出现##dlg_tw", typewriterBuf)) {
                    DialogueConfig nextCfg = cfg.withTypewriter(typewriterBuf.get(), cfg.charsPerSecond());
                    commitConfigChange(model, clip, cfg, nextCfg, "切换打字机效果", false);
                    cfg = nextCfg;
                    modified = true;
                }
                if (cfg.typewriter()) {
                    PropertyRow.field("打字速度");
                    ImGui.setNextItemWidth(-1);
                    if (ImGui.sliderFloat("##dlg_cps", cpsBuf, 4.0f, 40.0f, "%.0f 字/秒")) {
                        beginDragIfNeeded(cfg, "调整打字速度");
                        clip.setConfig(cfg.withTypewriter(true, cpsBuf[0]));
                        cfg = clip.getConfig();
                        modified = true;
                    }
                    commitDragOnDeactivate(model, clip, false);
                }

                PropertyRow.field("背景不透明度");
                ImGui.setNextItemWidth(-1);
                if (ImGui.sliderFloat("##dlg_alpha", opacityBuf, 0.2f, 1.0f, "%.0f%%")) {
                    beginDragIfNeeded(cfg, "调整气泡透明度");
                    clip.setConfig(cfg.withColors(cfg.bgColorRgb(), cfg.textColorRgb(), cfg.borderColorRgb(), opacityBuf[0]));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, clip, false);

                PropertyRow.field("背景颜色");
                ImGui.setNextItemWidth(-1);
                if (ImGui.colorEdit3("##dlg_bg", bgColorBuf)) {
                    beginDragIfNeeded(cfg, "调整气泡背景色");
                    clip.setConfig(cfg.withColors(rgbFromFloat3(bgColorBuf), cfg.textColorRgb(), cfg.borderColorRgb(), cfg.bgOpacity()));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, clip, false);

                PropertyRow.field("文字颜色");
                ImGui.setNextItemWidth(-1);
                if (ImGui.colorEdit3("##dlg_fg", textColorBuf)) {
                    beginDragIfNeeded(cfg, "调整气泡文字色");
                    clip.setConfig(cfg.withColors(cfg.bgColorRgb(), rgbFromFloat3(textColorBuf), cfg.borderColorRgb(), cfg.bgOpacity()));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, clip, false);

                PropertyRow.field("描边颜色");
                ImGui.setNextItemWidth(-1);
                if (ImGui.colorEdit3("##dlg_bd", borderColorBuf)) {
                    beginDragIfNeeded(cfg, "调整气泡描边色");
                    clip.setConfig(cfg.withColors(cfg.bgColorRgb(), cfg.textColorRgb(), rgbFromFloat3(borderColorBuf), cfg.bgOpacity()));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, clip, false);
            }
        } finally {
            Card.end();
        }

        if (readOnly) {
            ImGui.endDisabled();
            ImGui.textColored(ImGui.getColorU32(ImGuiCol.TextDisabled), "播放、导出或轨道锁定时不可编辑");
        }
        return modified;
    }

    private void syncBuffers(DialogueConfig cfg) {
        if (!ImGui.isAnyItemActive()) {
            textBuf.set(cfg.text());
            styleIndex.set(cfg.style().ordinal());
            posBuf[0] = (float) cfg.x();
            posBuf[1] = (float) cfg.y();
            posBuf[2] = (float) cfg.z();
            heightBuf[0] = cfg.heightOffset();
            scaleBuf[0] = cfg.scale();
            maxWidthBuf.set(cfg.maxLineWidthPx());
            typewriterBuf.set(cfg.typewriter());
            cpsBuf[0] = cfg.charsPerSecond();
            float3FromRgb(cfg.bgColorRgb(), bgColorBuf);
            float3FromRgb(cfg.textColorRgb(), textColorBuf);
            float3FromRgb(cfg.borderColorRgb(), borderColorBuf);
            opacityBuf[0] = cfg.bgOpacity();
        }
    }

    private void beginDragIfNeeded(DialogueConfig before, String desc) {
        if (dragBeforeConfig == null) {
            dragBeforeConfig = before;
            dragDescription = desc;
        }
    }

    private void commitDragOnDeactivate(TimelineModel model, DialogueClip clip, boolean syncLabel) {
        if (ImGui.isItemDeactivatedAfterEdit() && dragBeforeConfig != null) {
            DialogueConfig before = dragBeforeConfig;
            DialogueConfig after = clip.getConfig();
            String desc = dragDescription != null ? dragDescription : "编辑对话气泡";
            dragBeforeConfig = null;
            dragDescription = null;
            if (!before.equals(after)) {
                commitConfigChange(model, clip, before, after, desc, syncLabel);
            }
        }
    }

    private static void commitConfigChange(
            TimelineModel model,
            DialogueClip clip,
            DialogueConfig before,
            DialogueConfig after,
            String desc,
            boolean syncLabel) {
        String labelBefore = syncLabel ? DialogueClip.summarizeText(before.text(), before.style()) : clip.getLabel();
        String labelAfter = syncLabel ? DialogueClip.summarizeText(after.text(), after.style()) : clip.getLabel();
        if (model != null) {
            TimelineCommandBridge.execute(new StateChangeCommand(
                    model,
                    desc,
                    () -> {
                        clip.setConfig(before);
                        if (syncLabel) clip.setLabel(labelBefore);
                    },
                    () -> {
                        clip.setConfig(after);
                        if (syncLabel) clip.setLabel(labelAfter);
                    }));
        } else {
            clip.setConfig(after);
            if (syncLabel) clip.setLabel(labelAfter);
        }
    }

    private static void float3FromRgb(int rgb, float[] out) {
        out[0] = ((rgb >> 16) & 0xFF) / 255.0f;
        out[1] = ((rgb >> 8) & 0xFF) / 255.0f;
        out[2] = (rgb & 0xFF) / 255.0f;
    }

    private static int rgbFromFloat3(float[] rgb) {
        int r = Math.clamp(Math.round(rgb[0] * 255.0f), 0, 255);
        int g = Math.clamp(Math.round(rgb[1] * 255.0f), 0, 255);
        int b = Math.clamp(Math.round(rgb[2] * 255.0f), 0, 255);
        return (r << 16) | (g << 8) | b;
    }
}
