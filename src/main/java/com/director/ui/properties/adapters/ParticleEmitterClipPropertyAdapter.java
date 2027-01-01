package com.director.ui.properties.adapters;

import com.director.atmosphere.ParticleClipKeyframe;
import com.director.atmosphere.ParticleEmitterClip;
import com.director.atmosphere.ParticleEmitterConfig;
import com.director.atmosphere.ParticleEmitterPreset;
import com.director.core.DirectorServices;
import com.director.export.video.VideoExportManager;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.commands.AddClipKeyframeCommand;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.type.ImInt;
import imgui.type.ImString;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;

import java.util.concurrent.ThreadLocalRandom;

/**
 * 定点粒子发生器片段属性编辑器（烟花、喷泉、爆炸尘、定向火花、持续烟柱）。
 */
public final class ParticleEmitterClipPropertyAdapter implements IPropertyAdapter<ParticleEmitterClip> {

    private static final ParticleEmitterPreset[] PRESETS = ParticleEmitterPreset.values();
    private static final String[] PRESET_LABELS;

    static {
        PRESET_LABELS = new String[PRESETS.length];
        for (int i = 0; i < PRESETS.length; i++) {
            PRESET_LABELS[i] = PRESETS[i].displayName();
        }
    }

    private ParticleEmitterClip activeClip;
    private final ImString labelBuf = new ImString(64);
    private final ImInt presetIndex = new ImInt(0);
    private final float[] posBuf = new float[3];
    private final float[] yawBuf = new float[1];
    private final float[] pitchBuf = new float[1];
    private final float[] scaleBuf = new float[1];
    private final float[] intensityBuf = new float[1];
    private final float[] launchBuf = new float[1];
    private final float[] primaryColorBuf = new float[3];
    private final float[] secondaryColorBuf = new float[3];
    private final ImInt seedBuf = new ImInt(1);

    private ParticleEmitterConfig dragBeforeConfig;
    private String dragDescription;

    @Override
    public Class<ParticleEmitterClip> getTargetType() {
        return ParticleEmitterClip.class;
    }

    @Override
    public String getAdapterName() {
        return "粒子发生器";
    }

    @Override
    public int getPriority() {
        return 115;
    }

    @Override
    public boolean renderProperties(ParticleEmitterClip clip) {
        if (clip == null) return false;
        TimelineModel model = DirectorServices.isInitialized()
                ? DirectorServices.get().containerTimeline().getTimelineModel()
                : null;
        boolean readOnly = VideoExportManager.getInstance().isExporting()
                || (model != null && model.isPlaying())
                || (clip.getParentTrack() != null && clip.getParentTrack().isLocked());

        ParticleEmitterConfig cfg = clip.getConfig();
        if (activeClip != clip) {
            activeClip = clip;
            dragBeforeConfig = null;
            dragDescription = null;
        }
        syncBuffers(clip, cfg);

        UITheme.title(Icons.ANIMATION + " " + (clip.getLabel() != null ? clip.getLabel() : "粒子发生器"));

        boolean modified = false;
        if (readOnly) {
            ImGui.beginDisabled(true);
        }

        boolean basicOpen = Card.begin("particle.emitter.basic", Icons.ANIMATION + " 粒子发生器");
        try {
            if (basicOpen) {
                PropertyRow.field("名称");
                ImGui.setNextItemWidth(-1);
                ImGui.inputText("##emitter_label", labelBuf);
                if (ImGui.isItemDeactivatedAfterEdit()) {
                    String nextLabel = labelBuf.get().strip();
                    String prevLabel = clip.getLabel();
                    if (!nextLabel.isEmpty() && !nextLabel.equals(prevLabel)) {
                        commitLabelChange(model, clip, prevLabel, nextLabel);
                        modified = true;
                    }
                }

                PropertyRow.field("特效预设");
                ImGui.setNextItemWidth(-1);
                if (ImGui.combo("##emitter_preset", presetIndex, PRESET_LABELS)) {
                    int idx = Math.clamp(presetIndex.get(), 0, PRESETS.length - 1);
                    ParticleEmitterPreset nextPreset = PRESETS[idx];
                    if (nextPreset != cfg.preset()) {
                        ParticleEmitterConfig nextCfg = cfg.withPreset(nextPreset, true);
                        commitConfigChange(model, clip, cfg, nextCfg, "切换粒子预设");
                        cfg = nextCfg;
                        modified = true;
                    }
                }

                PropertyRow.field("触发区间");
                float dur = Math.max(0f, clip.getEndTime() - clip.getStartTime());
                ImGui.textDisabled(String.format("%.2fs ~ %.2fs（时长 %.2fs）",
                        clip.getStartTime(), clip.getEndTime(), dur));
            }
        } finally {
            Card.end();
        }

        boolean paramsOpen = Card.begin("particle.emitter.params", Icons.ANCHOR + " 世界位置与参数");
        try {
            if (paramsOpen) {
                PropertyRow.field("发射坐标");
                ImGui.setNextItemWidth(-1);
                if (ImGui.dragFloat3("##emitter_pos", posBuf, 0.1f, -30_000_000f, 30_000_000f, "%.2f")) {
                    beginDragIfNeeded(cfg, "调整粒子位置");
                    clip.setConfig(cfg.withPosition(posBuf[0], posBuf[1], posBuf[2]));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, clip);

                float halfW = (ImGui.getContentRegionAvailX() - 6f) * 0.5f;
                if (ImGui.button("设为相机位置##emitter_cam", halfW, 0)) {
                    Vec3d p = resolveCameraPos();
                    if (p != null) {
                        commitConfigChange(model, clip, cfg, cfg.withPosition(p.x, p.y, p.z), "设为相机位置");
                        cfg = clip.getConfig();
                        modified = true;
                    }
                }
                ImGui.sameLine(0, 6f);
                if (ImGui.button("设为准星落点##emitter_ray", halfW, 0)) {
                    Vec3d p = resolveCrosshairOrFrontPos();
                    if (p != null) {
                        commitConfigChange(model, clip, cfg, cfg.withPosition(p.x, p.y, p.z), "设为准星落点");
                        cfg = clip.getConfig();
                        modified = true;
                    }
                }

                PropertyRow.field("整体规模");
                ImGui.setNextItemWidth(-1);
                if (ImGui.sliderFloat("##emitter_scale", scaleBuf, 0.25f, 4.0f, "%.2fx")) {
                    beginDragIfNeeded(cfg, "调整粒子规模");
                    clip.setConfig(cfg.withScale(scaleBuf[0]));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, clip);

                PropertyRow.field("粒子强度");
                ImGui.setNextItemWidth(-1);
                float curTime = model != null ? model.getCurrentTime() : clip.getStartTime();
                boolean hasKeyframes = !clip.getClipKeyframes().isEmpty();
                if (!ImGui.isAnyItemActive() && hasKeyframes) {
                    intensityBuf[0] = clip.sampleIntensity(curTime);
                }
                if (ImGui.sliderFloat("##emitter_intensity", intensityBuf,
                        ParticleClipKeyframe.MIN_INTENSITY, ParticleClipKeyframe.MAX_INTENSITY, "%.2fx")) {
                    if (hasKeyframes && clip.containsTime(curTime)) {
                        var existing = clip.findKeyframeAt(curTime, 0.02f);
                        if (existing instanceof ParticleClipKeyframe pk) {
                            pk.setIntensity(intensityBuf[0]);
                            modified = true;
                        } else {
                            beginDragIfNeeded(cfg, "调整粒子强度");
                            clip.setConfig(cfg.withIntensity(intensityBuf[0]));
                            cfg = clip.getConfig();
                            modified = true;
                        }
                    } else {
                        beginDragIfNeeded(cfg, "调整粒子强度");
                        clip.setConfig(cfg.withIntensity(intensityBuf[0]));
                        cfg = clip.getConfig();
                        modified = true;
                    }
                }
                commitDragOnDeactivate(model, clip);

                // 强度关键帧快捷操作（0.05x .. 2.00x，支持渐显/渐隐动画）
                boolean inRange = clip.containsTime(curTime);
                var existingAtPlayhead = inRange ? clip.findKeyframeAt(curTime, 0.02f) : null;
                boolean hasKeyHere = existingAtPlayhead instanceof ParticleClipKeyframe;
                float kfBtnW = hasKeyHere ? (ImGui.getContentRegionAvailX() - 6f) * 0.5f : ImGui.getContentRegionAvailX();
                if (!inRange) ImGui.beginDisabled(true);
                String kfLabel = hasKeyHere ? "更新当前关键帧##emitter_kf" : "在播放头打强度关键帧##emitter_kf";
                if (ImGui.button(kfLabel, kfBtnW, 0)) {
                    TimelineTrack parentTrack = clip.getParentTrack();
                    if (model != null && parentTrack != null) {
                        float val = Math.clamp(intensityBuf[0],
                                ParticleClipKeyframe.MIN_INTENSITY, ParticleClipKeyframe.MAX_INTENSITY);
                        TimelineInterpolation interp = existingAtPlayhead != null
                                ? existingAtPlayhead.getInterpolation()
                                : TimelineInterpolation.SMOOTH;
                        ParticleClipKeyframe nextKf = new ParticleClipKeyframe(curTime, interp, val);
                        TimelineCommandBridge.execute(new AddClipKeyframeCommand(model, parentTrack, clip, nextKf));
                        modified = true;
                    }
                }
                if (hasKeyHere) {
                    ImGui.sameLine(0, 6f);
                    if (ImGui.button("删除此处关键帧##emitter_kf_del", kfBtnW, 0)) {
                        ParticleClipKeyframe toRemove = (ParticleClipKeyframe) existingAtPlayhead;
                        if (model != null) {
                            TimelineCommandBridge.execute(new StateChangeCommand(
                                    model,
                                    "删除粒子强度关键帧",
                                    () -> clip.addKeyframe(toRemove),
                                    () -> clip.removeKeyframe(toRemove.getId())));
                        } else {
                            clip.removeKeyframe(toRemove.getId());
                        }
                        modified = true;
                    }
                }
                if (!inRange) ImGui.endDisabled();
                if (hasKeyframes) {
                    ImGui.textDisabled(String.format("已设 %d 个强度关键帧（当前 %.2fx，点击轨道菱形可单独编辑）",
                            clip.getClipKeyframes().size(), clip.sampleIntensity(curTime)));
                }

                if (cfg.preset() == ParticleEmitterPreset.FIREWORK) {
                    PropertyRow.field("升空高度");
                    ImGui.setNextItemWidth(-1);
                    if (ImGui.sliderFloat("##emitter_launch", launchBuf, 0.0f, 32.0f, "%.1f 格（0=原地绽放）")) {
                        beginDragIfNeeded(cfg, "调整烟花升空高度");
                        clip.setConfig(cfg.withLaunchHeight(launchBuf[0]));
                        cfg = clip.getConfig();
                        modified = true;
                    }
                    commitDragOnDeactivate(model, clip);
                }

                if (cfg.preset() == ParticleEmitterPreset.SPARK_BURST) {
                    PropertyRow.field("水平朝向");
                    ImGui.setNextItemWidth(-1);
                    if (ImGui.sliderFloat("##emitter_yaw", yawBuf, -180f, 180f, "%.0f°")) {
                        beginDragIfNeeded(cfg, "调整火花朝向");
                        clip.setConfig(cfg.withDirection(yawBuf[0], cfg.pitch()));
                        cfg = clip.getConfig();
                        modified = true;
                    }
                    commitDragOnDeactivate(model, clip);

                    PropertyRow.field("仰俯角度");
                    ImGui.setNextItemWidth(-1);
                    if (ImGui.sliderFloat("##emitter_pitch", pitchBuf, -90f, 90f, "%.0f°（-90=朝上）")) {
                        beginDragIfNeeded(cfg, "调整火花仰俯角");
                        clip.setConfig(cfg.withDirection(cfg.yaw(), pitchBuf[0]));
                        cfg = clip.getConfig();
                        modified = true;
                    }
                    commitDragOnDeactivate(model, clip);
                }

                PropertyRow.field("主颜色");
                ImGui.setNextItemWidth(-1);
                if (ImGui.colorEdit3("##emitter_color1", primaryColorBuf)) {
                    beginDragIfNeeded(cfg, "调整粒子主色");
                    clip.setConfig(cfg.withColors(rgbFromFloat3(primaryColorBuf), cfg.secondaryColorRgb()));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, clip);

                PropertyRow.field("副颜色");
                ImGui.setNextItemWidth(-1);
                if (ImGui.colorEdit3("##emitter_color2", secondaryColorBuf)) {
                    beginDragIfNeeded(cfg, "调整粒子副色");
                    clip.setConfig(cfg.withColors(cfg.primaryColorRgb(), rgbFromFloat3(secondaryColorBuf)));
                    cfg = clip.getConfig();
                    modified = true;
                }
                commitDragOnDeactivate(model, clip);

                PropertyRow.field("随机种子");
                float seedInputW = Math.max(60f, ImGui.getContentRegionAvailX() - 74f);
                ImGui.setNextItemWidth(seedInputW);
                ImGui.inputInt("##emitter_seed", seedBuf);
                if (ImGui.isItemDeactivatedAfterEdit() && seedBuf.get() != cfg.seed()) {
                    commitConfigChange(model, clip, cfg, cfg.withSeed(seedBuf.get()), "修改粒子种子");
                    modified = true;
                }
                ImGui.sameLine(0, 6f);
                if (ImGui.button("换一粒##emitter_reseed", 68f, 0)) {
                    int nextSeed = ThreadLocalRandom.current().nextInt(1, 999_999);
                    commitConfigChange(model, clip, cfg, cfg.withSeed(nextSeed), "随机粒子形态");
                    modified = true;
                }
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

    private void syncBuffers(ParticleEmitterClip clip, ParticleEmitterConfig cfg) {
        if (!ImGui.isAnyItemActive()) {
            labelBuf.set(clip.getLabel() != null ? clip.getLabel() : "");
            presetIndex.set(cfg.preset().ordinal());
            posBuf[0] = (float) cfg.x();
            posBuf[1] = (float) cfg.y();
            posBuf[2] = (float) cfg.z();
            yawBuf[0] = cfg.yaw();
            pitchBuf[0] = cfg.pitch();
            scaleBuf[0] = cfg.scale();
            intensityBuf[0] = cfg.intensity();
            launchBuf[0] = cfg.launchHeight();
            float3FromRgb(cfg.primaryColorRgb(), primaryColorBuf);
            float3FromRgb(cfg.secondaryColorRgb(), secondaryColorBuf);
            seedBuf.set(cfg.seed());
        }
    }

    private void beginDragIfNeeded(ParticleEmitterConfig before, String desc) {
        if (dragBeforeConfig == null) {
            dragBeforeConfig = before;
            dragDescription = desc;
        }
    }

    private void commitDragOnDeactivate(TimelineModel model, ParticleEmitterClip clip) {
        if (ImGui.isItemDeactivatedAfterEdit() && dragBeforeConfig != null) {
            ParticleEmitterConfig before = dragBeforeConfig;
            ParticleEmitterConfig after = clip.getConfig();
            String desc = dragDescription != null ? dragDescription : "编辑粒子发生器";
            dragBeforeConfig = null;
            dragDescription = null;
            if (!before.equals(after)) {
                commitConfigChange(model, clip, before, after, desc);
            }
        }
    }

    private static void commitConfigChange(
            TimelineModel model,
            ParticleEmitterClip clip,
            ParticleEmitterConfig before,
            ParticleEmitterConfig after,
            String desc) {
        if (model != null) {
            TimelineCommandBridge.execute(new StateChangeCommand(
                    model,
                    desc,
                    () -> clip.setConfig(before),
                    () -> clip.setConfig(after)));
        } else {
            clip.setConfig(after);
        }
    }

    private static void commitLabelChange(
            TimelineModel model,
            ParticleEmitterClip clip,
            String before,
            String after) {
        if (model != null) {
            TimelineCommandBridge.execute(new StateChangeCommand(
                    model,
                    "重命名粒子发生器",
                    () -> clip.setLabel(before),
                    () -> clip.setLabel(after)));
        } else {
            clip.setLabel(after);
        }
    }

    public static Vec3d resolveCameraPos() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.gameRenderer == null || client.gameRenderer.getCamera() == null) return null;
        return client.gameRenderer.getCamera().getPos();
    }

    public static Vec3d resolveCrosshairOrFrontPos() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) return new Vec3d(0, 64, 0);
        if (client.crosshairTarget != null && client.crosshairTarget.getType() != HitResult.Type.MISS) {
            return client.crosshairTarget.getPos();
        }
        if (client.gameRenderer != null && client.gameRenderer.getCamera() != null) {
            var cam = client.gameRenderer.getCamera();
            Vec3d pos = cam.getPos();
            var look = cam.getHorizontalPlane();
            return pos.add(look.x * 6.0, look.y * 6.0, look.z * 6.0);
        }
        return client.player != null ? client.player.getEntityPos() : new Vec3d(0, 64, 0);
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
