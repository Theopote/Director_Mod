package com.director.lighting;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Phase 2.10-B: Single authoritative resolver for lighting edit state (LT-01 .. LT-04).
 * <p>
 * Unifies:
 * <ul>
 *   <li>Effective light pose across world markers, mouse picking, Gizmo, spotlight aim, and inspector</li>
 *   <li>Unambiguous auto-keying target resolution when multiple clips reference the same light</li>
 *   <li>Track lock and group lock protection checks</li>
 * </ul>
 */
public final class LightEditContext {

    public enum AutoKeyStatus {
        /** Unambiguous unlocked animated clip target found. */
        TARGET,
        /** Multiple active animated clips reference this light and none is explicitly selected. */
        AMBIGUOUS,
        /** Resolved clip's owning track (or light's group) is locked. */
        LOCKED,
        /** No active animated clip for this light at the current playhead time. */
        NONE
    }

    public record AutoKeyResolution(
            AutoKeyStatus status,
            TimelineTrack track,
            LightTimelineClip clip,
            int candidateCount
    ) {
        public static AutoKeyResolution none() { return new AutoKeyResolution(AutoKeyStatus.NONE, null, null, 0); }
        public static AutoKeyResolution locked(TimelineTrack t, LightTimelineClip c) {
            return new AutoKeyResolution(AutoKeyStatus.LOCKED, t, c, 1);
        }
        public static AutoKeyResolution ambiguous(int count) {
            return new AutoKeyResolution(AutoKeyStatus.AMBIGUOUS, null, null, count);
        }
        public static AutoKeyResolution target(TimelineTrack t, LightTimelineClip c) {
            return new AutoKeyResolution(AutoKeyStatus.TARGET, t, c, 1);
        }
    }

    public record ClipRef(TimelineTrack track, LightTimelineClip clip) {}

    /**
     * Phase 2.10-E.1 (E1-03): Authoritative edit context classification for inspector display & write routing.
     * Driven directly by {@link LightEditContext} rules so UI never maintains a divergent interval check.
     */
    public enum EditContext {
        /** Editing the scene-level base {@link PointLight} asset directly. */
        BASE_OBJECT,
        /** Selected {@link LightTimelineClip} has no keyframes; parameter edits modify the base {@link PointLight}. */
        UNKEYED_CLIP_BASE,
        /** Selected keyed {@link LightTimelineClip} with playhead inside {@code [start, end]}; edits auto-key at playhead. */
        ANIMATED_CLIP_AUTO_KEY,
        /** Selected keyed {@link LightTimelineClip} with playhead outside {@code [start, end]}; animated params blocked. */
        ANIMATED_CLIP_OUTSIDE,
        /** Editing a specific selected {@link LightKeyframe}. */
        KEYFRAME,
        /** Multiple lights selected; only safe batch management actions are available. */
        MULTI_SELECT
    }

    public record EditContextInfo(
            EditContext context,
            float timestamp,
            int selectionCount,
            boolean animatableEditable
    ) {
        public static EditContextInfo baseObject() {
            return new EditContextInfo(EditContext.BASE_OBJECT, Float.NaN, 1, true);
        }

        public static EditContextInfo unkeyedClipBase() {
            return new EditContextInfo(EditContext.UNKEYED_CLIP_BASE, Float.NaN, 1, true);
        }

        public static EditContextInfo animatedClipAutoKey(float time) {
            return new EditContextInfo(EditContext.ANIMATED_CLIP_AUTO_KEY, time, 1, true);
        }

        public static EditContextInfo animatedClipOutside() {
            return new EditContextInfo(EditContext.ANIMATED_CLIP_OUTSIDE, Float.NaN, 1, false);
        }

        public static EditContextInfo keyframe(float keyTime) {
            return new EditContextInfo(EditContext.KEYFRAME, keyTime, 1, true);
        }

        public static EditContextInfo multiSelect(int count) {
            return new EditContextInfo(EditContext.MULTI_SELECT, Float.NaN, Math.max(2, count), false);
        }
    }

    /**
     * Phase 2.10-E.1 (E1-03): Resolves the authoritative {@link EditContextInfo} for the current selection & playhead.
     * Preserves Phase 2.10-D.1's exact closed {@code [start, end]} interval rule for explicitly selected clips
     * without epsilon shifting.
     */
    public static EditContextInfo resolveEditContext(
            TimelineModel model, UUID lightId, Object selectionPayload, float time, int selectedCount) {
        if (selectedCount > 1) {
            return EditContextInfo.multiSelect(selectedCount);
        }
        if (model == null) {
            return EditContextInfo.baseObject();
        }
        if (selectionPayload instanceof LightKeyframe kf) {
            for (TimelineTrack track : model.getTracks()) {
                for (var clip : track.getClips()) {
                    if (clip instanceof LightTimelineClip lc && lc.getClipKeyframes().contains(kf)) {
                        return EditContextInfo.keyframe(kf.getTime());
                    }
                }
            }
            return EditContextInfo.baseObject();
        }
        if (selectionPayload instanceof LightTimelineClip clip
                && LightLifecycle.containsClip(model, clip)
                && (lightId == null || lightId.equals(clip.lightId()))) {
            if (clip.getClipKeyframes().isEmpty()) {
                return EditContextInfo.unkeyedClipBase();
            }
            if (Float.isFinite(time) && time >= clip.getStartTime() && time <= clip.getEndTime()) {
                return EditContextInfo.animatedClipAutoKey(time);
            }
            return EditContextInfo.animatedClipOutside();
        }
        return EditContextInfo.baseObject();
    }

    private LightEditContext() {}

    /**
     * Resolves the single authoritative light pose for editing & visualization at {@code time}:
     * <ol>
     *   <li>Explicitly selected {@link LightKeyframe} for this light</li>
     *   <li>Explicitly selected {@link LightTimelineClip} for this light (sampled at {@code time} if inside interval)</li>
     *   <li>Active timeline clip for this light at {@code time} (sampled)</li>
     *   <li>Scene default {@link PointLight} asset</li>
     * </ol>
     */
    /**
     * Phase 2.10-C (LS-03): True iff {@code selectionPayload} is a {@link LightKeyframe} for {@code lightId}
     * AND the timeline is paused at that keyframe's timestamp. When playing or when the playhead has moved
     * away from {@code kf.getTime()}, returns {@code false} so both visualization ({@link #resolveEffectiveLight})
     * and editing ({@link #resolveAutoKeyTarget}) follow the live sampled state at {@code time}.
     */
    public static boolean isPinnedToSelectedKeyframe(
            TimelineModel model, UUID lightId, Object selectionPayload, float time) {
        if (model == null || lightId == null || model.isPlaying()) return false;
        if (!(selectionPayload instanceof LightKeyframe kf) || !lightId.equals(kf.value().id())) {
            return false;
        }
        return !Float.isFinite(time) || Math.abs(time - kf.getTime()) <= 1e-3f;
    }

    public static PointLight resolveEffectiveLight(
            TimelineModel model, UUID lightId, Object selectionPayload, float time) {
        if (model == null || lightId == null) return null;
        PointLight base = model.getPointLight(lightId);
        if (base == null) return null;

        // Pin to selected LightKeyframe ONLY when paused at that keyframe's timestamp;
        // when playing or scrubbing away from the keyframe, follow live timeline sampling at `time`
        // so range rings, markers, and Gizmo always move smoothly with the animated light.
        if (isPinnedToSelectedKeyframe(model, lightId, selectionPayload, time)) {
            LightKeyframe kf = (LightKeyframe) selectionPayload;
            LightRig rig = base.rig().withCone(kf.value().rig().angle(), kf.value().rig().softness());
            return kf.value().withRig(rig).inGroup(base.group());
        }
        if (Float.isFinite(time)) {
            if (selectionPayload instanceof LightTimelineClip selClip
                    && lightId.equals(selClip.lightId())
                    && LightLifecycle.containsClip(model, selClip)
                    && time >= selClip.getStartTime() && time <= selClip.getEndTime()) {
                PointLight sampled = selClip.sample(base, time);
                LightRig rig = base.rig().withCone(sampled.rig().angle(), sampled.rig().softness());
                return sampled.withRig(rig).inGroup(base.group());
            }
            for (var activeClip : LightTimelineSampler.activeClips(model, time)) {
                if (lightId.equals(activeClip.lightId())) {
                    PointLight sampled = activeClip.sample(base, time);
                    LightRig rig = base.rig().withCone(sampled.rig().angle(), sampled.rig().softness());
                    return sampled.withRig(rig).inGroup(base.group());
                }
            }
        }
        return base;
    }

    /**
     * Resolves which animated clip should receive an auto-key edit at {@code time} (LT-02 / LT-03).
     * Never writes to multiple clips and blocks ambiguous edits when >= 2 active animated clips exist
     * without an explicitly selected clip.
     */
    public static AutoKeyResolution resolveAutoKeyTarget(
            TimelineModel model, UUID lightId, Object selectionPayload, float time) {
        if (model == null || lightId == null || !Float.isFinite(time)) return AutoKeyResolution.none();
        PointLight base = model.getPointLight(lightId);
        if (base == null) return AutoKeyResolution.none();
        if (isLightGroupLocked(model, base)) {
            return AutoKeyResolution.locked(null, null);
        }

        // Collect all visible, non-muted (honoring solo) clips covering `time` that already have keyframes.
        // D-01: Half-open [start, end) for implicit candidates (matching playback ownership),
        // while allowing closed [start, end] for an explicitly selected clip or keyframe's owning clip.
        boolean hasSolo = model.getTracks().stream()
                .anyMatch(t -> t.getType() == TrackType.LIGHT && t.isSolo() && t.isVisible() && !t.isMuted());
        List<ClipRef> candidates = new ArrayList<>();
        ClipRef explicitMatch = null;
        for (TimelineTrack track : model.getTracks()) {
            if (track.getType() != TrackType.LIGHT || !track.isVisible() || track.isMuted()
                    || (hasSolo && !track.isSolo())) {
                continue;
            }
            for (var clip : track.getClips()) {
                if (clip instanceof LightTimelineClip lc
                        && lightId.equals(lc.lightId())
                        && !lc.getClipKeyframes().isEmpty()) {
                    boolean isExplicitClip = (selectionPayload instanceof LightTimelineClip selClip && lc == selClip)
                            || (selectionPayload instanceof LightKeyframe selKey && lc.getClipKeyframes().contains(selKey));
                    if (isExplicitClip && time >= lc.getStartTime() && time <= lc.getEndTime()) {
                        explicitMatch = new ClipRef(track, lc);
                    }
                    if (time >= lc.getStartTime() && time < lc.getEndTime()) {
                        candidates.add(new ClipRef(track, lc));
                    }
                }
            }
        }
        if (explicitMatch != null) {
            return explicitMatch.track().isLocked()
                    ? AutoKeyResolution.locked(explicitMatch.track(), explicitMatch.clip())
                    : AutoKeyResolution.target(explicitMatch.track(), explicitMatch.clip());
        }
        if (candidates.isEmpty()) {
            return AutoKeyResolution.none();
        }
        if (candidates.size() == 1) {
            ClipRef only = candidates.getFirst();
            return only.track().isLocked()
                    ? AutoKeyResolution.locked(only.track(), only.clip())
                    : AutoKeyResolution.target(only.track(), only.clip());
        }
        return AutoKeyResolution.ambiguous(candidates.size());
    }

    /** D-04: True if editing a clip or its keyframes is blocked by either track lock or light group lock. */
    public static boolean isClipEditLocked(TimelineModel model, TimelineTrack track, LightTimelineClip clip) {
        if (model == null || clip == null) return true;
        TimelineTrack ownerTrack = track != null ? track : model.findTrackForClip(clip);
        if (ownerTrack != null && ownerTrack.isLocked()) return true;
        PointLight base = model.getPointLight(clip.lightId());
        return base != null && isLightGroupLocked(model, base);
    }

    public static boolean isLightGroupLocked(TimelineModel model, PointLight light) {
        if (model == null || light == null || light.group().isEmpty()) return false;
        return model.getLightGroup(light.group()).locked();
    }

    public static boolean isGroupLocked(TimelineModel model, String groupName) {
        if (model == null || groupName == null || groupName.isBlank()) return false;
        return model.getLightGroup(groupName).locked();
    }

    /** Returns every timeline clip referencing {@code lightId} across all LIGHT tracks. */
    public static List<ClipRef> findReferencingClips(TimelineModel model, UUID lightId) {
        if (model == null || lightId == null) return List.of();
        List<ClipRef> refs = new ArrayList<>();
        for (TimelineTrack track : model.getTracks()) {
            if (track.getType() != TrackType.LIGHT) continue;
            for (var clip : track.getClips()) {
                if (clip instanceof LightTimelineClip lc && lightId.equals(lc.lightId())) {
                    refs.add(new ClipRef(track, lc));
                }
            }
        }
        return List.copyOf(refs);
    }

    /** True if any timeline clip referencing {@code lightId} lives on a locked track. */
    public static boolean hasLockedReference(TimelineModel model, UUID lightId) {
        for (ClipRef ref : findReferencingClips(model, lightId)) {
            if (ref.track().isLocked()) return true;
        }
        return false;
    }

    /** True if {@code lightId} cannot be deleted due to a locked referencing track or locked group. */
    public static boolean isDeletionBlocked(TimelineModel model, UUID lightId) {
        if (model == null || lightId == null) return false;
        PointLight light = model.getPointLight(lightId);
        if (light != null && isLightGroupLocked(model, light)) return true;
        return hasLockedReference(model, lightId);
    }
}
