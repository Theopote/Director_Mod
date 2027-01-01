package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.dialogue.DialogueConfig;
import com.director.dialogue.SpeechBubbleStyle;
import com.director.export.video.VideoExportManager;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.entity.EntityDialogueClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.type.ImBoolean;
import imgui.type.ImInt;
import imgui.type.ImString;

/**
 * 演员头顶对话气泡子片段属性编辑器（隶属于 {@link EntitySpawnClip}）。
 */
public final class EntityDialogueClipPropertyAdapter implements IPropertyAdapter<EntityDialogueClip> {

    private static final SpeechBubbleStyle[] STYLES = SpeechBubbleStyle.values();
    private static final String[] STYLE_LABELS;

    static {
        STYLE_LABELS = new String[STYLES.length];
        for (int i = 0; i < STYLES.length; i++) {
            STYLE_LABELS[i] = STYLES[i].displayName();
        }
    }

    private EntityDialogueClip activeClip;
    private final ImString textBuf = new ImString(512);
    private final ImInt styleIndex = new ImInt(0);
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
    public Class<EntityDialogueClip> getTargetType() {
        return EntityDialogueClip.class;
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
    public boolean renderProperties(EntityDialogueClip clip) {
        return renderInterval(clip, null);
    }

    public boolean renderInterval(EntityDialogueClip clip, EntitySpawnClip spawnOwner) {
        if (clip == null) return false;
        TimelineModel model = DirectorServices.isInitialized()
                ? DirectorServices.get().containerTimeline().getTimelineModel()
                : null;
        boolean trackLocked = spawnOwner != null
                && spawnOwner.getTimelineClip() != null
                && spawnOwner.getTimelineClip().getParentTrack() != null
                && spawnOwner.getTimelineClip().getParentTrack().isLocked();
        boolean readOnly = VideoExportManager.getInstance().isExporting()
                || (model != null && model.isPlaying())
                || trackLocked;

        DialogueConfig cfg = clip.getConfig();
        if (activeClip != clip) {
            activeClip = clip;
            dragBeforeConfig = null;
            dragDescription = null;
        }
        syncBuffers(cfg);

        boolean modified = false;
        if (readOnly) {
            ImGui.beginDisabled(true);
        }

        boolean contentOpen = Card.begin("actor.dialogue.content", Icons.BOOKMARK + " 对话台词与样式");
        try {
            if (contentOpen) {
                PropertyRow.field("台词内容");
                ImGui.setNextItemWidth(-1);
                if (ImGui.inputTextMultiline("##adlg_text", textBuf, -1, 68f)) {
                    beginDragIfNeeded(cfg, "编辑演员对话台词");
                    String nextText = textBuf.get();
                    clip.setConfig(cfg.withText(nextText));
                    clip.setName(DialogueConfig.summarizeText(nextText, cfg.style()));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, spawnOwner, clip, true);

                PropertyRow.field("气泡样式");
                ImGui.setNextItemWidth(-1);
                if (ImGui.combo("##adlg_style", styleIndex, STYLE_LABELS)) {
                    int idx = Math.clamp(styleIndex.get(), 0, STYLES.length - 1);
                    SpeechBubbleStyle nextStyle = STYLES[idx];
                    if (nextStyle != cfg.style()) {
                        DialogueConfig nextCfg = cfg.withStyle(nextStyle, true);
                        commitConfigChange(model, spawnOwner, clip, cfg, nextCfg, "切换气泡样式", false);
                        cfg = nextCfg;
                        modified = true;
                    }
                }

                float halfW = (ImGui.getContentRegionAvailX() - 6f) * 0.5f;
                if (ImGui.button("深色电影风##adlg_dark", halfW, 0)) {
                    DialogueConfig nextCfg = cfg.withColors(0x1E222C, 0xFFFFFF, 0xDCE3F0, 0.78f);
                    commitConfigChange(model, spawnOwner, clip, cfg, nextCfg, "应用深色气泡配色", false);
                    cfg = nextCfg;
                    modified = true;
                }
                ImGui.sameLine(0, 6f);
                if (ImGui.button("经典白底黑字##adlg_light", halfW, 0)) {
                    DialogueConfig nextCfg = cfg.withColors(0xFAFBFD, 0x1A1D24, 0x3A4150, 0.88f);
                    commitConfigChange(model, spawnOwner, clip, cfg, nextCfg, "应用白底黑字配色", false);
                    cfg = nextCfg;
                    modified = true;
                }
            }
        } finally {
            Card.end();
        }

        boolean lookOpen = Card.begin("actor.dialogue.style", Icons.ANCHOR + " 位置、打字机与外观");
        try {
            if (lookOpen) {
                PropertyRow.field("头顶高度偏移");
                ImGui.setNextItemWidth(-1);
                if (ImGui.sliderFloat("##adlg_height", heightBuf, -0.5f, 4.0f, "%.2f 格")) {
                    beginDragIfNeeded(cfg, "调整气泡高度偏移");
                    clip.setConfig(cfg.withHeightOffset(heightBuf[0]));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, spawnOwner, clip, false);

                PropertyRow.field("气泡缩放");
                ImGui.setNextItemWidth(-1);
                if (ImGui.sliderFloat("##adlg_scale", scaleBuf, 0.5f, 2.5f, "%.2fx")) {
                    beginDragIfNeeded(cfg, "调整气泡缩放");
                    clip.setConfig(cfg.withScale(scaleBuf[0]));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, spawnOwner, clip, false);

                PropertyRow.field("换行宽度");
                ImGui.setNextItemWidth(-1);
                int[] wArr = { maxWidthBuf.get() };
                if (ImGui.sliderInt("##adlg_width", wArr, 80, 260, "%d px")) {
                    beginDragIfNeeded(cfg, "调整气泡换行宽度");
                    maxWidthBuf.set(wArr[0]);
                    clip.setConfig(cfg.withMaxLineWidthPx(wArr[0]));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, spawnOwner, clip, false);

                PropertyRow.field("打字机效果");
                if (ImGui.checkbox("逐字出现##adlg_tw", typewriterBuf)) {
                    DialogueConfig nextCfg = cfg.withTypewriter(typewriterBuf.get(), cfg.charsPerSecond());
                    commitConfigChange(model, spawnOwner, clip, cfg, nextCfg, "切换打字机效果", false);
                    cfg = nextCfg;
                    modified = true;
                }
                if (cfg.typewriter()) {
                    PropertyRow.field("打字速度");
                    ImGui.setNextItemWidth(-1);
                    if (ImGui.sliderFloat("##adlg_cps", cpsBuf, 4.0f, 40.0f, "%.0f 字/秒")) {
                        beginDragIfNeeded(cfg, "调整打字速度");
                        clip.setConfig(cfg.withTypewriter(true, cpsBuf[0]));
                        cfg = clip.getConfig();
                        modified = true;
                    }
                    commitDragOnDeactivate(model, spawnOwner, clip, false);
                }

                PropertyRow.field("背景不透明度");
                ImGui.setNextItemWidth(-1);
                float[] opacityPct = { opacityBuf[0] * 100.0f };
                if (ImGui.sliderFloat("##adlg_alpha", opacityPct, 0.0f, 100.0f, "%.0f%%")) {
                    beginDragIfNeeded(cfg, "调整气泡透明度");
                    opacityBuf[0] = Math.clamp(opacityPct[0] / 100.0f, 0.0f, 1.0f);
                    clip.setConfig(cfg.withColors(cfg.bgColorRgb(), cfg.textColorRgb(), cfg.borderColorRgb(), opacityBuf[0]));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, spawnOwner, clip, false);

                PropertyRow.field("背景颜色");
                ImGui.setNextItemWidth(-1);
                if (ImGui.colorEdit3("##adlg_bg", bgColorBuf)) {
                    beginDragIfNeeded(cfg, "调整气泡背景色");
                    clip.setConfig(cfg.withColors(rgbFromFloat3(bgColorBuf), cfg.textColorRgb(), cfg.borderColorRgb(), cfg.bgOpacity()));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, spawnOwner, clip, false);

                PropertyRow.field("文字颜色");
                ImGui.setNextItemWidth(-1);
                if (ImGui.colorEdit3("##adlg_fg", textColorBuf)) {
                    beginDragIfNeeded(cfg, "调整气泡文字色");
                    clip.setConfig(cfg.withColors(cfg.bgColorRgb(), rgbFromFloat3(textColorBuf), cfg.borderColorRgb(), cfg.bgOpacity()));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, spawnOwner, clip, false);

                PropertyRow.field("描边颜色");
                ImGui.setNextItemWidth(-1);
                if (ImGui.colorEdit3("##adlg_bd", borderColorBuf)) {
                    beginDragIfNeeded(cfg, "调整气泡描边色");
                    clip.setConfig(cfg.withColors(cfg.bgColorRgb(), cfg.textColorRgb(), rgbFromFloat3(borderColorBuf), cfg.bgOpacity()));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, spawnOwner, clip, false);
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

    private void commitDragOnDeactivate(
            TimelineModel model, EntitySpawnClip spawnOwner, EntityDialogueClip clip, boolean syncName) {
        if (ImGui.isItemDeactivatedAfterEdit() && dragBeforeConfig != null) {
            DialogueConfig before = dragBeforeConfig;
            DialogueConfig after = clip.getConfig();
            String desc = dragDescription != null ? dragDescription : "编辑对话气泡";
            dragBeforeConfig = null;
            dragDescription = null;
            if (!before.equals(after)) {
                commitConfigChange(model, spawnOwner, clip, before, after, desc, syncName);
            }
        }
    }

    private static void commitConfigChange(
            TimelineModel model,
            EntitySpawnClip spawnOwner,
            EntityDialogueClip clip,
            DialogueConfig before,
            DialogueConfig after,
            String desc,
            boolean syncName) {
        String nameBefore = syncName ? DialogueConfig.summarizeText(before.text(), before.style()) : clip.getName();
        String nameAfter = syncName ? DialogueConfig.summarizeText(after.text(), after.style()) : clip.getName();
        Runnable applyBefore = () -> {
            if (spawnOwner != null && spawnOwner.getDialogueIntervals().contains(clip)) {
                spawnOwner.editDialogueInterval(clip, ignored -> {
                    clip.setConfig(before);
                    if (syncName) clip.setName(nameBefore);
                });
            } else {
                clip.setConfig(before);
                if (syncName) clip.setName(nameBefore);
            }
        };
        Runnable applyAfter = () -> {
            if (spawnOwner != null && spawnOwner.getDialogueIntervals().contains(clip)) {
                spawnOwner.editDialogueInterval(clip, ignored -> {
                    clip.setConfig(after);
                    if (syncName) clip.setName(nameAfter);
                });
            } else {
                clip.setConfig(after);
                if (syncName) clip.setName(nameAfter);
            }
        };
        if (model != null) {
            TimelineCommandBridge.execute(new StateChangeCommand(model, desc, applyBefore, applyAfter));
        } else {
            applyAfter.run();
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
