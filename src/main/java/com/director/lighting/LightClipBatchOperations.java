package com.director.lighting;

import com.director.timeline.model.TimelineModel;
import com.director.ui.lighting.PointLightParameterEditing;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Pure, atomic-Undo batch operations for multi-selected {@link LightTimelineClip} items on the timeline.
 * <p>
 * Phase 2.10-E.R hardening:
 * <ul>
 *   <li>ER-01: Preserves user-requested fade durations without per-clip truncation, matching D.1 proportional sampling.</li>
 *   <li>ER-02 / ER-06: Provides identity-based selection & fade summary helpers for draft lifecycle and mixed-value display.</li>
 *   <li>ER-05: Flushes pending edits BEFORE re-verifying project ownership, clip/light liveness, locks, and export state.</li>
 * </ul>
 */
public final class LightClipBatchOperations {

    public record FadeSummary(
            boolean mixedFadeIn,
            boolean mixedFadeOut,
            float initialFadeIn,
            float initialFadeOut
    ) {
        public boolean isMixed() {
            return mixedFadeIn || mixedFadeOut;
        }
    }

    /**
     * ER-02: Tracks exact `(TimelineModel, clip identity set, clip fade signature)` so switching A+B -> A+C,
     * multi -> single -> multi, deletion, Undo/Redo, project switch, or Director close cleanly re-syncs draft inputs
     * without re-initializing every frame while the user edits.
     */
    public static final class BatchDraftTracker {
        private TimelineModel model;
        private Set<LightTimelineClip> clipSet;
        private long fadeSignature;

        public boolean shouldSync(TimelineModel currentModel, List<LightTimelineClip> clips) {
            if (currentModel == null || clips == null || clips.isEmpty()) {
                clear();
                return false;
            }
            Set<LightTimelineClip> currentSet = identitySet(clips);
            long currentSig = computeFadeSignature(clips);
            if (this.model != currentModel
                    || this.clipSet == null
                    || !this.clipSet.equals(currentSet)
                    || this.fadeSignature != currentSig) {
                this.model = currentModel;
                this.clipSet = currentSet;
                this.fadeSignature = currentSig;
                return true;
            }
            return false;
        }

        public void clear() {
            this.model = null;
            this.clipSet = null;
            this.fadeSignature = 0L;
        }

        private static Set<LightTimelineClip> identitySet(List<LightTimelineClip> clips) {
            Set<LightTimelineClip> set = Collections.newSetFromMap(new IdentityHashMap<>());
            for (LightTimelineClip c : clips) {
                if (c != null) set.add(c);
            }
            return set;
        }

        private static long computeFadeSignature(List<LightTimelineClip> clips) {
            long sig = 1469598103934665603L;
            for (LightTimelineClip c : clips) {
                if (c == null) continue;
                sig = (sig ^ System.identityHashCode(c)) * 1099511628211L;
                sig = (sig ^ Float.floatToIntBits(c.fadeIn())) * 1099511628211L;
                sig = (sig ^ Float.floatToIntBits(c.fadeOut())) * 1099511628211L;
            }
            return sig;
        }
    }

    private LightClipBatchOperations() {}

    /** ER-06: Summarizes whether fade-in / fade-out differ across {@code clips}. */
    public static FadeSummary summarizeFade(List<LightTimelineClip> clips) {
        if (clips == null || clips.isEmpty()) {
            return new FadeSummary(false, false, 0f, 0f);
        }
        float firstIn = clips.getFirst().fadeIn();
        float firstOut = clips.getFirst().fadeOut();
        boolean mixedIn = false;
        boolean mixedOut = false;
        for (int i = 1; i < clips.size(); i++) {
            LightTimelineClip c = clips.get(i);
            if (c == null) continue;
            if (Math.abs(c.fadeIn() - firstIn) > 1e-5f) mixedIn = true;
            if (Math.abs(c.fadeOut() - firstOut) > 1e-5f) mixedOut = true;
        }
        return new FadeSummary(mixedIn, mixedOut, firstIn, firstOut);
    }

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

    /** ER-03: True if any linked light is also referenced by at least one clip outside {@code selectedClips}. */
    public static boolean hasExternalClipReferences(TimelineModel model, List<LightTimelineClip> selectedClips) {
        if (model == null || selectedClips == null || selectedClips.isEmpty()) return false;
        Set<LightTimelineClip> selectedSet = Collections.newSetFromMap(new IdentityHashMap<>());
        selectedSet.addAll(selectedClips);
        for (PointLight light : resolveLinkedLights(model, selectedClips)) {
            for (var ref : LightEditContext.findReferencingClips(model, light.id())) {
                if (!selectedSet.contains(ref.clip())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** True if any clip in {@code clips} is invalid, missing its base light, on a locked track, or in a locked group. */
    public static boolean isAnyClipLocked(TimelineModel model, List<LightTimelineClip> clips) {
        if (model == null || clips == null || clips.isEmpty()) return true;
        for (LightTimelineClip clip : clips) {
            if (clip == null || !LightLifecycle.containsClip(model, clip)) return true;
            if (model.getPointLight(clip.lightId()) == null) return true;
            if (LightEditContext.isClipEditLocked(model, null, clip)) return true;
        }
        return false;
    }

    /**
     * ER-01 & ER-05: Atomically sets user-requested fade-in / fade-out across all {@code clips} without
     * truncating to each clip's current length (preserving D.1 proportional normalization at sample time).
     */
    public static boolean applyBatchFade(
            TimelineModel model, List<LightTimelineClip> clips, float fadeIn, float fadeOut) {
        return applyBatchFadeInternal(model, clips, fadeIn, fadeOut,
                com.director.export.video.VideoExportManager.getInstance().isExporting());
    }

    public static boolean applyBatchFadeInternal(
            TimelineModel model, List<LightTimelineClip> clips, float fadeIn, float fadeOut, boolean exporting) {
        if (model == null || clips == null || clips.isEmpty() || exporting) return false;
        if (!Float.isFinite(fadeIn) || !Float.isFinite(fadeOut) || fadeIn < 0f || fadeOut < 0f) return false;

        // ER-05: Flush any in-flight parameter edits FIRST, then re-verify all targets & locks atomically.
        PointLightParameterEditing.finish();
        if (isAnyClipLocked(model, clips)) return false;

        Map<LightTimelineClip, float[]> beforeMap = new LinkedHashMap<>();
        Map<LightTimelineClip, float[]> afterMap = new LinkedHashMap<>();
        for (LightTimelineClip clip : new LinkedHashSet<>(clips)) {
            if (clip == null || !LightLifecycle.containsClip(model, clip)
                    || model.getPointLight(clip.lightId()) == null) {
                return false;
            }
            if (Math.abs(clip.fadeIn() - fadeIn) > 1e-5f || Math.abs(clip.fadeOut() - fadeOut) > 1e-5f) {
                beforeMap.put(clip, new float[]{clip.fadeIn(), clip.fadeOut()});
                afterMap.put(clip, new float[]{fadeIn, fadeOut});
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

    /** ER-05: Atomically clears {@link LightEffect} on all {@code clips} that currently have an active effect. */
    public static boolean clearBatchEffects(TimelineModel model, List<LightTimelineClip> clips) {
        return clearBatchEffectsInternal(model, clips,
                com.director.export.video.VideoExportManager.getInstance().isExporting());
    }

    public static boolean clearBatchEffectsInternal(
            TimelineModel model, List<LightTimelineClip> clips, boolean exporting) {
        if (model == null || clips == null || clips.isEmpty() || exporting) return false;

        PointLightParameterEditing.finish();
        if (isAnyClipLocked(model, clips)) return false;

        Map<LightTimelineClip, LightEffect> beforeMap = new LinkedHashMap<>();
        for (LightTimelineClip clip : new LinkedHashSet<>(clips)) {
            if (clip == null || !LightLifecycle.containsClip(model, clip)
                    || model.getPointLight(clip.lightId()) == null) {
                return false;
            }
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
