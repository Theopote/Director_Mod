package com.director.timeline.snapping;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 时间线吸附工具类（Director 风格）
 *
 * <p>功能：
 * <ul>
 *   <li>吸附到网格（时间间隔）</li>
 *   <li>吸附到同一轨道或全局的片段边缘</li>
 *   <li>吸附到关键帧</li>
 * </ul>
 *
 * <p>设计原则：
 * <ul>
 *   <li>只负责计算，不关心配置</li>
 *   <li>配置全部由 TimelineModel → TimelineSnapSettings 统一管理</li>
 *   <li>使用统一的 Snap API（model.snapToGrid()、model.snapToClipEdges() 等）</li>
 * </ul>
 *
 * @author Director Team
 * @version 2.0 - 统一配置系统
 */
public final class TimelineSnapping {

    private TimelineSnapping() {}

    /**
     * 吸附结果
     */
    public static final class Result {
        public final float snappedTime;
        public final boolean snappedToGrid;
        public final boolean snappedToClipEdge;
        public final boolean snappedToKeyframe;

        public Result(float snappedTime,
                      boolean snappedToGrid,
                      boolean snappedToClipEdge,
                      boolean snappedToKeyframe) {
            this.snappedTime = snappedTime;
            this.snappedToGrid = snappedToGrid;
            this.snappedToClipEdge = snappedToClipEdge;
            this.snappedToKeyframe = snappedToKeyframe;
        }
    }

    /**
     * 对时间进行吸附（使用统一配置系统）。
     *
     * <p>使用 TimelineModel 的统一 Snap API：
     * <ul>
     *   <li>model.getSnapSettings() - 获取配置对象</li>
     *   <li>model.snapToGrid() - 网格吸附</li>
     *   <li>model.snapToClipEdges() - 检查是否吸附片段边缘</li>
     *   <li>model.snapToKeyframes() - 检查是否吸附关键帧</li>
     *   <li>model.getSnapPixelThreshold() - 获取像素阈值</li>
     * </ul>
     *
     * @param model           时间线数据模型
     * @param rawTime         原始时间（秒）
     * @param track           当前所在轨道（可为空，为空则只做全局吸附）
     * @param activeClip      当前正在拖动的片段（避免吸附到自身边缘；可为空）
     * @param pixelThreshold 像素阈值（如果为 0 或负数，则使用 model 的默认阈值）
     * @return 吸附结果
     */
    public static Result snapTime(TimelineModel model, float rawTime, TimelineTrack track,
                                  TimelineClip activeClip, float pixelThreshold) {
        return snapTime(model, rawTime, track, activeClip, pixelThreshold, activeClip);
    }

    public static Result snapTime(TimelineModel model, float rawTime, TimelineTrack track,
                                  TimelineClip activeClip, float pixelThreshold, Object excluded) {
        if (model == null || !model.getSnapSettings().isEnabled() || model.getPixelsPerSecond() <= 0.0001f)
            return new Result(rawTime, false, false, false);
        float threshold = (pixelThreshold > 0 ? pixelThreshold : model.getSnapPixelThreshold()) / model.getPixelsPerSecond();
        Candidate best = new Candidate(rawTime, threshold);
        if (track != null) {
            collect(model, track, activeClip, excluded, best);
            if (best.kind != 0) return best.result();
        }
        if (model.isSnapToGridEnabled()) best.offer(model.snapToGrid(rawTime), 1);
        for (TimelineTrack item : model.getAllTracks()) collect(model, item, activeClip, excluded, best);
        return best.result();
    }

    public static Cache createCache(TimelineModel model, Object excluded) {
        return new Cache(model, excluded);
    }

    public static Result snapTimeCached(TimelineModel model, float rawTime, TimelineTrack track,
                                        Cache cache, float pixelThreshold) {
        if (model == null || cache == null || cache.model != model
                || !model.getSnapSettings().isEnabled() || model.getPixelsPerSecond() <= 0.0001f) {
            return new Result(rawTime, false, false, false);
        }
        float threshold = (pixelThreshold > 0 ? pixelThreshold : model.getSnapPixelThreshold()) / model.getPixelsPerSecond();
        if (track != null) {
            Candidate local = new Candidate(rawTime, threshold);
            if (cache.forTrack(track).offerNearest(rawTime, local)) {
                return local.result();
            }
        }
        Candidate best = new Candidate(rawTime, threshold);
        if (model.isSnapToGridEnabled()) best.offer(model.snapToGrid(rawTime), 1);
        Candidate global = new Candidate(rawTime, threshold);
        if (cache.global().offerNearest(rawTime, global) && global.distance < best.distance) {
            best.time = global.time;
            best.distance = global.distance;
            best.kind = global.kind;
        }
        return best.result();
    }

    public static final class Cache {
        private final TimelineModel model;
        private final Object excluded;
        private final TimelineClip activeClip;
        private final boolean snapToClipEdges;
        private final boolean snapToKeyframes;
        private final Map<TimelineTrack, CandidateSet> candidatesByTrack = new IdentityHashMap<>();
        private CandidateSet globalCandidates;

        private Cache(TimelineModel model, Object excluded) {
            this.model = model;
            this.excluded = excluded;
            this.activeClip = excluded instanceof TimelineClip clip ? clip : null;
            this.snapToClipEdges = model.snapToClipEdges();
            this.snapToKeyframes = model.snapToKeyframes();
        }

        public boolean isCompatible(TimelineModel model) {
            return this.model == model && this.snapToClipEdges == model.snapToClipEdges()
                    && this.snapToKeyframes == model.snapToKeyframes();
        }

        private CandidateSet forTrack(TimelineTrack track) {
            return candidatesByTrack.computeIfAbsent(track, item -> collect(List.of(item)));
        }

        private CandidateSet global() {
            if (globalCandidates == null) {
                globalCandidates = collect(model.getAllTracks());
            }
            return globalCandidates;
        }

        private CandidateSet collect(List<TimelineTrack> tracks) {
            List<SnapCandidate> candidates = new ArrayList<>();
            for (TimelineTrack track : tracks) {
                for (TimelineClip clip : track.getClips()) {
                    if (clip == null) continue;
                    boolean clipExcluded = clip == activeClip || isExcluded(clip, excluded);
                    if (snapToClipEdges && !clipExcluded) {
                        offer(candidates, clip.getStartTime(), 2);
                        offer(candidates, clip.getEndTime(), 2);
                    }
                    if (snapToKeyframes && !isExcluded(clip, excluded)) {
                        for (var key : clip.getClipKeyframes()) {
                            if (!isExcluded(key, excluded)) offer(candidates, key.getTime(), 3);
                        }
                    }
                    if (snapToClipEdges && !clipExcluded
                            && clip instanceof com.director.timeline.model.entity.EntityTimelineClip actor
                            && actor.getEntityClip() instanceof com.director.timeline.model.entity.EntitySpawnClip spawn
                            && !spawn.isMuted()) {
                        for (var intervals : java.util.List.of(spawn.getActionIntervals(), spawn.getPoseIntervals(),
                                spawn.getLookTargets(), spawn.getStateIntervals(), spawn.getDialogueIntervals())) {
                            for (var interval : intervals) {
                                if (isExcluded(interval, excluded) || interval.isMuted()) continue;
                                float start = Math.max(interval.getStartTime(), spawn.getStartTime());
                                float end = Math.min(interval.getEndTime(), spawn.getEndTime());
                                if (end > start) {
                                    offer(candidates, start, 2);
                                    offer(candidates, end, 2);
                                }
                            }
                        }
                    }
                }
                if (snapToKeyframes) {
                    for (var key : track.getAutomationKeyframes()) {
                        if (!isExcluded(key, excluded)) offer(candidates, key.getStartTime(), 3);
                    }
                }
                for (var path : track.getCameraPathClips()) {
                    if (path == null || !path.isEnabled() || isExcluded(path, excluded)) continue;
                    if (snapToClipEdges) {
                        offer(candidates, path.getStartTime(), 2);
                        offer(candidates, path.getEndTime(), 2);
                    }
                    if (snapToKeyframes && path instanceof com.director.timeline.model.camera.path.CustomPathClip custom) {
                        for (var key : custom.getKeyframes()) {
                            if (!isExcluded(key, excluded)) offer(candidates, key.getTime(), 3);
                        }
                    }
                }
            }
            return freeze(candidates);
        }
    }

    private static boolean isExcluded(Object candidate, Object excluded) {
        if (candidate == null || excluded == null) return false;
        if (candidate == excluded) return true;
        return excluded instanceof java.util.Collection<?> collection && collection.contains(candidate);
    }

    private static void collect(TimelineModel model, TimelineTrack track, TimelineClip activeClip,
                                Object excluded, Candidate best) {
        for (TimelineClip clip : track.getClips()) {
            if (clip == null) continue;
            boolean clipExcluded = clip == activeClip || isExcluded(clip, excluded);
            if (model.snapToClipEdges() && !clipExcluded) {
                best.offer(clip.getStartTime(), 2); best.offer(clip.getEndTime(), 2);
            }
            if (model.snapToKeyframes() && !isExcluded(clip, excluded)) {
                for (var key : clip.getClipKeyframes()) if (!isExcluded(key, excluded)) best.offer(key.getTime(), 3);
            }
            if (model.snapToClipEdges() && !clipExcluded
                    && clip instanceof com.director.timeline.model.entity.EntityTimelineClip actor
                    && actor.getEntityClip() instanceof com.director.timeline.model.entity.EntitySpawnClip spawn
                    && !spawn.isMuted()) {
                for (var intervals : java.util.List.of(spawn.getActionIntervals(), spawn.getPoseIntervals(),
                        spawn.getLookTargets(), spawn.getStateIntervals(), spawn.getDialogueIntervals())) {
                    for (var interval : intervals) {
                        if (isExcluded(interval, excluded) || interval.isMuted()) continue;
                        float start = Math.max(interval.getStartTime(), spawn.getStartTime());
                        float end = Math.min(interval.getEndTime(), spawn.getEndTime());
                        if (end > start) { best.offer(start, 2); best.offer(end, 2); }
                    }
                }
            }
        }
        if (model.snapToKeyframes())
            for (var key : track.getAutomationKeyframes()) if (!isExcluded(key, excluded)) best.offer(key.getStartTime(), 3);
        for (var path : track.getCameraPathClips()) {
            if (path == null || !path.isEnabled() || isExcluded(path, excluded)) continue;
            if (model.snapToClipEdges()) { best.offer(path.getStartTime(), 2); best.offer(path.getEndTime(), 2); }
            if (model.snapToKeyframes() && path instanceof com.director.timeline.model.camera.path.CustomPathClip custom)
                for (var key : custom.getKeyframes()) if (!isExcluded(key, excluded)) best.offer(key.getTime(), 3);
        }
    }

    private static void offer(List<SnapCandidate> candidates, float time, int kind) {
        candidates.add(new SnapCandidate(time, kind, candidates.size()));
    }

    private static CandidateSet freeze(List<SnapCandidate> candidates) {
        candidates.sort((left, right) -> {
            int timeOrder = left.time == right.time ? 0 : Float.compare(left.time, right.time);
            return timeOrder != 0 ? timeOrder : Integer.compare(left.order, right.order);
        });
        float[] times = new float[candidates.size()];
        int[] kinds = new int[candidates.size()];
        int[] orders = new int[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            SnapCandidate candidate = candidates.get(i);
            times[i] = candidate.time;
            kinds[i] = candidate.kind;
            orders[i] = candidate.order;
        }
        return new CandidateSet(times, kinds, orders);
    }

    private static final class SnapCandidate {
        final float time;
        final int kind;
        final int order;

        SnapCandidate(float time, int kind, int order) {
            this.time = time;
            this.kind = kind;
            this.order = order;
        }
    }

    private static final class CandidateSet {
        final float[] times;
        final int[] kinds;
        final int[] orders;

        CandidateSet(float[] times, int[] kinds, int[] orders) {
            this.times = times;
            this.kinds = kinds;
            this.orders = orders;
        }

        boolean offerNearest(float raw, Candidate best) {
            int upper = lowerBound(raw);
            int lower = upper - 1;
            if (lower >= 0) {
                lower = lowerBound(times[lower]);
            }
            int chosen = -1;
            float chosenDistance = Float.POSITIVE_INFINITY;
            if (lower >= 0) {
                float distance = Math.abs(times[lower] - raw);
                if (distance <= best.threshold) {
                    chosen = lower;
                    chosenDistance = distance;
                }
            }
            if (upper < times.length && upper != lower) {
                float distance = Math.abs(times[upper] - raw);
                if (distance <= best.threshold && (chosen < 0 || distance < chosenDistance
                        || distance == chosenDistance && orders[upper] < orders[chosen])) {
                    chosen = upper;
                    chosenDistance = distance;
                }
            }
            if (chosen < 0) return false;
            best.time = times[chosen];
            best.distance = chosenDistance;
            best.kind = kinds[chosen];
            best.order = orders[chosen];
            return true;
        }

        private int lowerBound(float raw) {
            int low = 0;
            int high = times.length;
            while (low < high) {
                int mid = (low + high) >>> 1;
                if (times[mid] < raw) low = mid + 1;
                else high = mid;
            }
            return low;
        }
    }

    private static final class Candidate {
        final float raw;
        final float threshold;
        float time;
        float distance = Float.POSITIVE_INFINITY;
        int kind;
        int order = Integer.MAX_VALUE;
        Candidate(float raw, float threshold) { this.raw = raw; this.time = raw; this.threshold = threshold; }
        void offer(float candidate, int type) {
            float delta = Math.abs(candidate - raw);
            if (delta <= threshold && delta < distance) { time = candidate; distance = delta; kind = type; }
        }
        Result result() { return new Result(time, kind == 1, kind == 2, kind == 3); }
    }
}
