package com.director.actor.runtime;

/** Finish all sampled roots before reading targets, including mutual actor-to-actor gaze. */
interface ActorPosePass {
    void restoreAnimation();
    void resolveGaze();
    void updateGaze();
    void syncVisualsAfterGaze();

    static void run(Iterable<? extends ActorPosePass> actors) {
        for (var actor : actors) actor.restoreAnimation();
        for (var actor : actors) actor.resolveGaze();
        for (var actor : actors) actor.updateGaze();
        for (var actor : actors) actor.syncVisualsAfterGaze();
    }
}
