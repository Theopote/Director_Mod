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
    private ParticleClipKeyframe dragTargetKey;
    private Float dragBeforeKeyIntensity;
    private boolean dragAutoCreatedKey;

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
            dragTargetKey = null;
            dragBeforeKeyIntensity = null;
            dragAutoCreatedKey = false;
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
                var allKeys = clip.getClipKeyframes();
                boolean hasKeyframes = !allKeys.isEmpty();
                if (!ImGui.isAnyItemActive() && hasKeyframes) {
                    intensityBuf[0] = clip.sampleIntensity(curTime);
                }
                if (ImGui.sliderFloat("##emitter_intensity", intensityBuf,
                        ParticleClipKeyframe.MIN_INTENSITY, ParticleClipKeyframe.MAX_INTENSITY, "%.2fx")) {
                    if (!hasKeyframes) {
                        // 0 个关键帧：直接调整整体固定强度
                        beginDragIfNeeded(cfg, "调整粒子强度");
                        clip.setConfig(cfg.withIntensity(intensityBuf[0]));
                        cfg = clip.getConfig();
                        modified = true;
                    } else {
                        // 已有关键帧时的智能联动
                        if (dragTargetKey == null) {
                            var existing = clip.containsTime(curTime) ? clip.findKeyframeAt(curTime, 0.02f) : null;
                            if (existing instanceof ParticleClipKeyframe pk) {
                                dragTargetKey = pk;
                                dragBeforeKeyIntensity = pk.getIntensity();
                                dragAutoCreatedKey = false;
                            } else if (allKeys.size() == 1 && allKeys.getFirst() instanceof ParticleClipKeyframe onlyKey) {
                                // 只有 1 个关键帧时直接联动该唯一帧，避免拖动滑块画面无变化
                                dragTargetKey = onlyKey;
                                dragBeforeKeyIntensity = onlyKey.getIntensity();
                                dragAutoCreatedKey = false;
                            } else if (clip.containsTime(curTime)) {
                                // >=2 个关键帧且播放头在片段内：自动在播放头插入新关键帧并实时预览
                                ParticleClipKeyframe created = new ParticleClipKeyframe(
                                        curTime, TimelineInterpolation.SMOOTH, intensityBuf[0]);
                                clip.addKeyframe(created);
                                dragTargetKey = created;
                                dragBeforeKeyIntensity = null;
                                dragAutoCreatedKey = true;
                            } else {
                                beginDragIfNeeded(cfg, "调整粒子强度");
                                clip.setConfig(cfg.withIntensity(intensityBuf[0]));
                                cfg = clip.getConfig();
                            }
                        }
                        if (dragTargetKey != null) {
                            dragTargetKey.setIntensity(intensityBuf[0]);
                        }
                        modified = true;
                    }
                }
                commitKeyIntensityDragOnDeactivate(model, clip);
                commitDragOnDeactivate(model, clip);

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

        boolean kfOpen = Card.begin("particle.emitter.keyframes", Icons.CLOCK + " 强度关键帧（0.05x ~ 2.00x）");
        try {
            if (kfOpen) {
                modified |= renderIntensityKeyframesSection(model, clip);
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

    private boolean renderIntensityKeyframesSection(TimelineModel model, ParticleEmitterClip clip) {
        boolean modified = false;
        float curTime = model != null ? model.getCurrentTime() : clip.getStartTime();
        boolean inRange = clip.containsTime(curTime);
        var existingAtPlayhead = inRange ? clip.findKeyframeAt(curTime, 0.02f) : null;
        boolean hasKeyHere = existingAtPlayhead instanceof ParticleClipKeyframe;

        // 顶部：在播放头打关键帧
        if (!inRange) ImGui.beginDisabled(true);
        String addLabel = hasKeyHere ? "更新当前播放头关键帧##pkf_add" : "+ 在播放头添加关键帧##pkf_add";
        if (ImGui.button(addLabel, -1, 0)) {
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
        if (!inRange) ImGui.endDisabled();

        // 一键渐显 / 渐隐 / 先强后弱快捷预设
        float thirdW = (ImGui.getContentRegionAvailX() - 8f) / 3f;
        if (ImGui.button("渐显##pkf_fadein", thirdW, 0)) {
            applyIntensityPreset(model, clip, new float[][]{
                    {0.0f, 0.05f}, {1.0f, 1.50f}
            }, "应用粒子渐显关键帧");
            modified = true;
        }
        ImGui.sameLine(0, 4f);
        if (ImGui.button("渐隐##pkf_fadeout", thirdW, 0)) {
            applyIntensityPreset(model, clip, new float[][]{
                    {0.0f, 1.50f}, {1.0f, 0.05f}
            }, "应用粒子渐隐关键帧");
            modified = true;
        }
        ImGui.sameLine(0, 4f);
        if (ImGui.button("先强后弱##pkf_arc", thirdW, 0)) {
            applyIntensityPreset(model, clip, new float[][]{
                    {0.0f, 0.15f}, {0.35f, 1.80f}, {1.0f, 0.05f}
            }, "应用粒子先强后弱关键帧");
            modified = true;
        }

        // 关键帧列表（类似正交相机，直接列出、可点选跳转与删除）
        var keys = new java.util.ArrayList<>(clip.getClipKeyframes());
        keys.sort(java.util.Comparator.comparingDouble(com.director.timeline.model.clip.ClipKeyframe::getTime));
        if (keys.isEmpty()) {
            ImGui.textDisabled("暂无关键帧（使用上方固定粒子强度）");
            return modified;
        }

        ImGui.separator();
        ImGui.textDisabled(String.format("共 %d 个关键帧（当前时刻 %.2fx）", keys.size(), clip.sampleIntensity(curTime)));

        for (int i = 0; i < keys.size(); i++) {
            var rawKey = keys.get(i);
            if (!(rawKey instanceof ParticleClipKeyframe pk)) continue;
            ImGui.pushID(pk.getId().toString());
            boolean isNearPlayhead = Math.abs(pk.getTime() - curTime) <= 0.03f;

            // 时间点跳转/选中按钮
            String timeLabel = String.format("%s%.2fs", isNearPlayhead ? "● " : "", pk.getTime());
            if (ImGui.button(timeLabel, 64f, 0)) {
                if (model != null) {
                    model.setCurrentTime(pk.getTime());
                }
                DirectorServices.get().uiSelection().setSelection(
                        com.director.ui.selection.SelectionType.KEYFRAME, pk);
            }
            ImGui.sameLine(0, 4f);

            // 直接在本行微调强度滑块（带单步 Undo/Redo）
            float[] rowVal = { pk.getIntensity() };
            float sliderW = Math.max(60f, ImGui.getContentRegionAvailX() - 32f);
            ImGui.setNextItemWidth(sliderW);
            if (ImGui.sliderFloat("##row_int", rowVal,
                    ParticleClipKeyframe.MIN_INTENSITY, ParticleClipKeyframe.MAX_INTENSITY, "%.2fx")) {
                if (dragTargetKey == null) {
                    dragTargetKey = pk;
                    dragBeforeKeyIntensity = pk.getIntensity();
                    dragAutoCreatedKey = false;
                }
                pk.setIntensity(rowVal[0]);
                modified = true;
            }
            commitKeyIntensityDragOnDeactivate(model, clip);
            ImGui.sameLine(0, 4f);

            // 删除按钮
            if (ImGui.button("×##row_del", 24f, 0)) {
                if (model != null) {
                    TimelineCommandBridge.execute(new StateChangeCommand(
                            model,
                            "删除粒子强度关键帧",
                            () -> clip.addKeyframe(pk),
                            () -> clip.removeKeyframe(pk.getId())));
                } else {
                    clip.removeKeyframe(pk.getId());
                }
                modified = true;
            }
            ImGui.popID();
        }
        return modified;
    }

    private static void applyIntensityPreset(
            TimelineModel model,
            ParticleEmitterClip clip,
            float[][] normPoints,
            String desc) {
        float start = clip.getStartTime();
        float dur = Math.max(0.05f, clip.getEndTime() - start);
        var before = new java.util.ArrayList<>(clip.getClipKeyframes());
        var after = new java.util.ArrayList<ParticleClipKeyframe>();
        for (float[] pt : normPoints) {
            float t = start + dur * Math.clamp(pt[0], 0f, 1f);
            after.add(new ParticleClipKeyframe(t, TimelineInterpolation.SMOOTH, pt[1]));
        }
        Runnable applyBefore = () -> {
            for (var k : new java.util.ArrayList<>(clip.getClipKeyframes())) clip.removeKeyframe(k.getId());
            for (var k : before) clip.addKeyframe(k);
        };
        Runnable applyAfter = () -> {
            for (var k : new java.util.ArrayList<>(clip.getClipKeyframes())) clip.removeKeyframe(k.getId());
            for (var k : after) clip.addKeyframe(k);
        };
        if (model != null) {
            TimelineCommandBridge.execute(new StateChangeCommand(model, desc, applyBefore, applyAfter));
        } else {
            applyAfter.run();
        }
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

    private void commitKeyIntensityDragOnDeactivate(TimelineModel model, ParticleEmitterClip clip) {
        if (!ImGui.isItemDeactivatedAfterEdit() || dragTargetKey == null) {
            return;
        }
        ParticleClipKeyframe target = dragTargetKey;
        Float before = dragBeforeKeyIntensity;
        boolean autoCreated = dragAutoCreatedKey;
        dragTargetKey = null;
        dragBeforeKeyIntensity = null;
        dragAutoCreatedKey = false;

        if (autoCreated) {
            if (model != null) {
                TimelineCommandBridge.execute(new StateChangeCommand(
                        model,
                        "添加粒子强度关键帧",
                        () -> clip.removeKeyframe(target.getId()),
                        () -> clip.addKeyframe(target)));
            }
        } else if (before != null) {
            float after = target.getIntensity();
            if (Math.abs(before - after) > 1e-5f && model != null) {
                TimelineCommandBridge.execute(new StateChangeCommand(
                        model,
                        "调整粒子关键帧强度",
                        () -> target.setIntensity(before),
                        () -> target.setIntensity(after)));
            }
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
