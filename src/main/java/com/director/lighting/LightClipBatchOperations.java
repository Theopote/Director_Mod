package com.director.lighting;

import com.director.timeline.model.TimelineModel;
import com.director.ui.lighting.PointLightParameterEditing;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Pure, atomic-Undo batch operations for multi-selected {@link LightTimelineClip} items on the timeline.
 */
public final class LightClipBatchOperations {

    private LightClipBatchOperations() {}

    /** Returns deduplicated existing {@link PointLight} assets referenced by {@code clips}. */
    public static List<PointLight> resolveLinkedLights(TimelineModel model, List<LightTimelineClip> clips) {
        if (model == null || clips == null || clips.isEmpty()) return List.of();
        Set<UUID> seen = new LinkedHashSet<>();
        List<PointLight> result = new ArrayList<>();
        for (LightTimelineClip clip : clips) {
            if (clip == null || !LightLifecycle.containsClip(model, clip)) continue;
            if (seen.add(clip.lightId())) {
                PointLight light = model.getPointLight(clip.lightId());
                if (light != null) result.add(light);
            }
        }
        return List.copyOf(result);
    }

    /** True if any clip in {@code clips} is on a locked track or belongs to a locked light group. */
    public static boolean isAnyClipLocked(TimelineModel model, List<LightTimelineClip> clips) {
        if (model == null || clips == null || clips.isEmpty()) return true;
        for (LightTimelineClip clip : clips) {
            if (clip == null || !LightLifecycle.containsClip(model, clip)) return true;
            if (LightEditContext.isClipEditLocked(model, null, clip)) return true;
        }
        return false;
    }

    /** Atomically sets fade-in / fade-out across all {@code clips} (clamped per clip length). */
    public static boolean applyBatchFade(
            TimelineModel model, List<LightTimelineClip> clips, float fadeIn, float fadeOut) {
        return applyBatchFadeInternal(model, clips, fadeIn, fadeOut,
                com.director.export.video.VideoExportManager.getInstance().isExporting());
    }

    public static boolean applyBatchFadeInternal(
            TimelineModel model, List<LightTimelineClip> clips, float fadeIn, float fadeOut, boolean exporting) {
        if (model == null || clips == null || clips.isEmpty() || exporting) return false;
        if (!Float.isFinite(fadeIn) || !Float.isFinite(fadeOut) || fadeIn < 0f || fadeOut < 0f) return false;
        if (isAnyClipLocked(model, clips)) return false;

        PointLightParameterEditing.finish();
        Map<LightTimelineClip, float[]> beforeMap = new LinkedHashMap<>();
        Map<LightTimelineClip, float[]> afterMap = new LinkedHashMap<>();
        for (LightTimelineClip clip : new LinkedHashSet<>(clips)) {
            if (clip == null || !LightLifecycle.containsClip(model, clip)) continue;
            float maxFade = Math.max(0f, clip.getLength());
            float nextIn = Math.max(0f, Math.min(maxFade, fadeIn));
            float nextOut = Math.max(0f, Math.min(maxFade, fadeOut));
            if (Math.abs(clip.fadeIn() - nextIn) > 1e-5f || Math.abs(clip.fadeOut() - nextOut) > 1e-5f) {
                beforeMap.put(clip, new float[]{clip.fadeIn(), clip.fadeOut()});
                afterMap.put(clip, new float[]{nextIn, nextOut});
            }
        }
        if (beforeMap.isEmpty()) return false;

        TimelineCommandBridge.execute(new StateChangeCommand(model,
                "Batch edit light fade (" + beforeMap.size() + ")",
                () -> {
                    beforeMap.forEach((c, v) -> { c.setFadeIn(v[0]); c.setFadeOut(v[1]); });
                    PointLightRuntime.invalidateLogicCache();
                    PointLightRuntime.update(model);
                },
                () -> {
                    afterMap.forEach((c, v) -> { c.setFadeIn(v[0]); c.setFadeOut(v[1]); });
                    PointLightRuntime.invalidateLogicCache();
                    PointLightRuntime.update(model);
                }));
        return true;
    }

    /** Atomically clears {@link LightEffect} on all {@code clips} that currently have an active effect. */
    public static boolean clearBatchEffects(TimelineModel model, List<LightTimelineClip> clips) {
        return clearBatchEffectsInternal(model, clips,
                com.director.export.video.VideoExportManager.getInstance().isExporting());
    }

    public static boolean clearBatchEffectsInternal(
            TimelineModel model, List<LightTimelineClip> clips, boolean exporting) {
        if (model == null || clips == null || clips.isEmpty() || exporting) return false;
        if (isAnyClipLocked(model, clips)) return false;

        PointLightParameterEditing.finish();
        Map<LightTimelineClip, LightEffect> beforeMap = new LinkedHashMap<>();
        for (LightTimelineClip clip : new LinkedHashSet<>(clips)) {
            if (clip == null || !LightLifecycle.containsClip(model, clip)) continue;
            if (clip.effect().mode() != LightEffect.Mode.NONE) {
                beforeMap.put(clip, clip.effect());
            }
        }
        if (beforeMap.isEmpty()) return false;

        TimelineCommandBridge.execute(new StateChangeCommand(model,
                "Clear light effects (" + beforeMap.size() + ")",
                () -> {
                    beforeMap.forEach(LightTimelineClip::setEffect);
                    PointLightRuntime.invalidateLogicCache();
                    PointLightRuntime.update(model);
                },
                () -> {
                    beforeMap.keySet().forEach(c -> c.setEffect(LightEffect.NONE));
                    PointLightRuntime.invalidateLogicCache();
                    PointLightRuntime.update(model);
                }));
        return true;
    }
}
