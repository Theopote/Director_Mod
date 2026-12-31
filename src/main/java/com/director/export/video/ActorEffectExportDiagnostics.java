package com.director.export.video;

import com.director.timeline.actor.ActorTimelineSource;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.timeline.model.entity.EntityActionClip.ActionType;

/** Fail explicitly instead of silently omitting live-only actor particles from an export. */
public final class ActorEffectExportDiagnostics {
    private ActorEffectExportDiagnostics() {}
    public static void requireSupported(ActorTimelineSource source,VideoExportSettings settings) {
        boolean still=settings.format==VideoExportSettings.FORMAT_PNG_STILL;
        float from=still?settings.stillTime:settings.rangeMode==VideoExportSettings.RANGE_CUSTOM?settings.customStartTime:0;
        float to=still?from:settings.rangeMode==VideoExportSettings.RANGE_CUSTOM?settings.customEndTime:
                source instanceof com.director.timeline.model.TimelineModel model?model.getDuration():from;
        // Multi-frame video exports (MP4 / PNG sequence) step block & whole-container particles
        // deterministically via VideoRenderPipeline + BlockParticleBudget; single-frame PNG stills
        // normally diagnose live-only vanilla block particles, EXCEPT architectural blueprint /
        // orthographic camera PNG exports which capture clean geometry without relying on live particle history.
        boolean rejectBlockParticles = still
                && !settings.skipBlockParticleDiagnostics
                && settings.blueprintOverlayLayout == null
                && !hasActiveOrthoCamera(source, from);
        requireSupported(source, from, to, rejectBlockParticles);
    }

    private static boolean hasActiveOrthoCamera(ActorTimelineSource source, float timeSeconds) {
        if (source == null) {
            return false;
        }
        for (var track : source.getTracks()) {
            if (track == null || track.isMuted() || !track.isVisible()) {
                continue;
            }
            for (var pathClip : track.getCameraPathClips()) {
                if (pathClip instanceof com.director.timeline.model.camera.path.OrthoPathClip ortho
                        && ortho.isEnabled()
                        && timeSeconds >= ortho.getStartTime()
                        && timeSeconds <= ortho.getEndTime()) {
                    return true;
                }
            }
        }
        return false;
    }
    public static void requireSupported(ActorTimelineSource source,float from,float to) {
        requireSupported(source,from,to,true);
    }
    public static void requireSupported(ActorTimelineSource source,float from,float to,boolean rejectBlockParticles) {
        if(source==null) return;
        for(var owner:source.getTracks()) {
            if (rejectBlockParticles && !owner.isMuted() && owner.isVisible()) {
                for (var clip : owner.getClips()) {
                    if (clip.getBoundContainerId() == null) continue;
                    var config = clip.getAnimationConfig();
                    float end = clip.getEndTime() + config.getDuration();
                    if (clip.getStartTime() > to || end < from) continue;
                    boolean particles = config.isWholeContainer()
                            ? config.getWholeContainer().isDustEnabled()
                            : config.getEffectsView().stream().anyMatch(e -> e != null && e.isEnabled());
                    if (particles) throw new IllegalStateException(com.director.i18n.DirectorI18n.translate(
                            "gui.director.video_export.error.block_particles", owner.getName(), clip.getLabel()));
                }
            }
            var track=owner.getActorTrackPayload();
            if(owner.isMuted() || track==null) continue;
            if(!ActorEventSources.collect(track,Math.max(0,from-10),to,t->t==ActionType.SPAWN_PARTICLE, true).isEmpty())
                throw new IllegalStateException("演员轨道「"+owner.getName()+"」包含尚不支持离线重建的粒子事件。请静音该事件或轨道后导出。");
        }
    }
}
