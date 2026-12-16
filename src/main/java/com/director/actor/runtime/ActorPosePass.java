package com.director.actor.runtime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Finish all sampled roots before reading targets, including mutual actor-to-actor gaze. */
interface ActorPosePass {
    Logger LOGGER = LoggerFactory.getLogger(ActorPosePass.class);

    void restoreAnimation();
    void resolveGaze();
    void updateGaze();
    void syncVisualsAfterGaze();

    static void run(Iterable<? extends ActorPosePass> actors) {
        if (actors == null) return;
        List<ActorPosePass> snapshot;
        if (actors instanceof Collection<? extends ActorPosePass> col) {
            if (col.isEmpty()) return;
            snapshot = new ArrayList<>(col);
        } else {
            snapshot = new ArrayList<>();
            for (var actor : actors) {
                if (actor != null) snapshot.add(actor);
            }
            if (snapshot.isEmpty()) return;
        }

        int failures = 0;
        RuntimeException firstError = null;
        for (var actor : snapshot) {
            if (actor == null) continue;
            try { actor.restoreAnimation(); } catch (RuntimeException e) { failures++; if (firstError == null) firstError = e; }
        }
        for (var actor : snapshot) {
            if (actor == null) continue;
            try { actor.resolveGaze(); } catch (RuntimeException e) { failures++; if (firstError == null) firstError = e; }
        }
        for (var actor : snapshot) {
            if (actor == null) continue;
            try { actor.updateGaze(); } catch (RuntimeException e) { failures++; if (firstError == null) firstError = e; }
        }
        for (var actor : snapshot) {
            if (actor == null) continue;
            try { actor.syncVisualsAfterGaze(); } catch (RuntimeException e) { failures++; if (firstError == null) firstError = e; }
        }
        if (failures > 0) {
            LOGGER.warn("[ActorPosePass] {} actor pose pass step(s) failed in this frame (first error: {})",
                    failures, firstError.getMessage(), firstError);
        }
    }
}
