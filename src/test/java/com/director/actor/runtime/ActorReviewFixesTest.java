package com.director.actor.runtime;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ActorReviewFixesTest {

    @Test
    void actorPosePassIsolatesFailuresAndHandlesSingleUseIterable() {
        List<String> log = new ArrayList<>();
        ActorPosePass failing = new ActorPosePass() {
            @Override public void restoreAnimation() { log.add("bad:restore"); }
            @Override public void resolveGaze() { throw new IllegalStateException("despawned target"); }
            @Override public void updateGaze() { log.add("bad:update"); }
            @Override public void syncVisualsAfterGaze() { log.add("bad:sync"); }
        };
        ActorPosePass healthy = new ActorPosePass() {
            @Override public void restoreAnimation() { log.add("ok:restore"); }
            @Override public void resolveGaze() { log.add("ok:resolve"); }
            @Override public void updateGaze() { log.add("ok:update"); }
            @Override public void syncVisualsAfterGaze() { log.add("ok:sync"); }
        };

        AtomicInteger iterations = new AtomicInteger();
        Iterable<ActorPosePass> oneShot = () -> {
            if (iterations.incrementAndGet() > 1) {
                throw new IllegalStateException("Iterable iterated more than once");
            }
            Iterator<ActorPosePass> it = List.of(failing, healthy).iterator();
            return it;
        };

        assertDoesNotThrow(() -> ActorPosePass.run(oneShot));
        assertEquals(1, iterations.get());
        assertEquals(List.of(
                "bad:restore", "ok:restore",
                "ok:resolve",
                "bad:update", "ok:update",
                "bad:sync", "ok:sync"
        ), log);
    }

    @Test
    void expandedBuiltInAnimationsAreRegisteredAndSampleable() {
        var library = com.director.actor.animation.AnimationLibrary.getInstance();
        for (String id : List.of("idle", "walk", "run", "wave", "attack",
                "point", "nod", "shake_head", "bow", "jump", "cheer", "hold_item_idle")) {
            var anim = library.get(id).orElse(null);
            assertNotNull(anim, "Missing built-in animation: " + id);
            assertTrue(anim.getDuration() > 0f, "Invalid duration for: " + id);
            assertFalse(anim.getKeyframes().isEmpty(), "No keyframes for: " + id);
            assertFalse(anim.controlledBones().isEmpty(), "No bones for: " + id);
        }
    }
}
