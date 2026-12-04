package com.director.timeline.playback.block;

/** A forward playback interval. Paused property edits and scrubbing never replay bursts. */
public final class WholeContainerEffectCursor {
    private float previousTime = Float.NaN;
    private boolean previousPlaying, previousScrubbing;
    private float from, to;
    private boolean forward, starting, pendingStart, hasAdvanced;

    private java.util.List<com.director.timeline.playback.entity.ActorEventSources.PlaybackWindow> windows = java.util.List.of();
    public void beginFrame(float time, boolean playing, boolean scrubbing,
            java.util.List<com.director.timeline.playback.entity.ActorEventSources.PlaybackWindow> traversed) {
        boolean advancedBefore = hasAdvanced;
        beginFrame(time, playing, scrubbing);
        if (!scrubbing && !traversed.isEmpty()) {
            windows = java.util.List.copyOf(traversed);
            // Explicit loop windows own their left boundary; the tail was already sampled.
            starting = starting && !advancedBefore;
            pendingStart = false;
            hasAdvanced = true;
        }
    }
    public void reset() { windows = java.util.List.of(); previousTime = Float.NaN; previousPlaying = previousScrubbing = forward = starting = pendingStart = hasAdvanced = false; }
    public void beginFrame(float time, boolean playing, boolean scrubbing) {
        windows = java.util.List.of();
        from = previousTime; to = time;
        if (playing && ((!hasAdvanced && !previousPlaying) || !scrubbing && time < from)) pendingStart = true;
        starting = pendingStart;
        // Include the final advancing frame if the player just reached its stop time.
        forward = Float.isFinite(from) && Float.isFinite(to) && to > from
                && (playing || previousPlaying) && !scrubbing && !previousScrubbing;
        if (forward) hasAdvanced = true;
        if (forward || !playing || scrubbing) pendingStart = false;
        previousTime = time; previousPlaying = playing; previousScrubbing = scrubbing;
    }
    public boolean shouldClearEffects(boolean scrubbing) {
        return scrubbing || Float.isFinite(from) && Float.isFinite(to) && to < from;
    }
    public boolean crosses(float eventTime) {
        if (!windows.isEmpty() && Float.isFinite(eventTime)) {
            for (int i=0;i<windows.size();i++) {
                var w=windows.get(i);
                if (eventTime <= w.to() && (eventTime > w.from()
                        || (w.loopStart() || i==0 && starting) && eventTime == w.from())) return true;
            }
            return false;
        }
        return forward && Float.isFinite(eventTime) && eventTime <= to
                && (eventTime > from || starting && eventTime == from);
    }
}
