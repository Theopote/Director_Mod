package com.director.actor.runtime;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.playback.camera.CameraSample;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-032-05: bound-timeline camera shake is time-keyed and non-accumulating. */
class ActorCameraShakeDeterminismTest {

    private static TimelineModel modelWithShake(float start, float duration, float intensity) {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        var track = new TimelineTrack("actor", TrackType.ACTOR);
        var payload = track.getOrCreateActorTrackPayload();
        payload.addClip(new EntitySpawnClip("Spawn", 0, 20));
        var shake = new EntityActionClip("shake", start, start + Math.max(0.05f, duration));
        shake.setActionType(EntityActionClip.ActionType.CAMERA_SHAKE);
        shake.setParams(Map.of(
                "duration", duration,
                "intensity", intensity,
                "frequency", 12f));
        payload.addClip(shake);
        model.addTrack(track);
        return model;
    }

    private static CameraSample base() {
        return new CameraSample(new Vec3d(1, 2, 3), 10f, -5f, 2f, 70f,
                0.1f, 1000f, false, 10f, 2.8f);
    }

    private static void assertSampleClose(CameraSample a, CameraSample b) {
        assertEquals(a.position(), b.position());
        assertEquals(a.yaw(), b.yaw(), 1e-5f);
        assertEquals(a.pitch(), b.pitch(), 1e-5f);
        assertEquals(a.roll(), b.roll(), 1e-5f);
        assertEquals(a.fov(), b.fov(), 1e-5f);
    }

    @Test
    void repeatSamplingDoesNotAccumulate() {
        var model = modelWithShake(1f, 2f, 0.8f);
        var b = base();
        var first = ActorCameraShakeSampler.sample(model, b, 1.4f);
        assertNotEquals(b.yaw(), first.yaw());
        for (int i = 0; i < 30; i++) {
            assertSampleClose(first, ActorCameraShakeSampler.sample(model, b, 1.4f));
        }
    }

    @Test
    void sequentialAndRandomAccessAgree() {
        var model = modelWithShake(0.5f, 3f, 1.2f);
        var b = base();
        var forward = ActorCameraShakeSampler.sample(model, b, 1.2f);
        ActorCameraShakeSampler.sample(model, b, 2.5f);
        ActorCameraShakeSampler.sample(model, b, 0.6f);
        var again = ActorCameraShakeSampler.sample(model, b, 1.2f);
        assertSampleClose(forward, again);
    }

    @Test
    void seekBackIntoShakeWindowRestoresEffect() {
        var model = modelWithShake(1f, 1f, 1f);
        var b = base();
        var inside = ActorCameraShakeSampler.sample(model, b, 1.4f);
        assertNotEquals(b.yaw(), inside.yaw());
        var after = ActorCameraShakeSampler.sample(model, b, 3f);
        assertSampleClose(b, after);
        assertSampleClose(inside, ActorCameraShakeSampler.sample(model, b, 1.4f));
    }

    @Test
    void mutedActorTrackProducesNoShake() {
        var model = modelWithShake(1f, 2f, 1f);
        var b = base();
        // Avoid phase multiples of π where yaw delta can be ~0 by construction.
        var active = ActorCameraShakeSampler.sample(model, b, 1.37f);
        assertNotEquals(b.yaw(), active.yaw());
        model.getTracks().getFirst().setMuted(true);
        assertSampleClose(b, ActorCameraShakeSampler.sample(model, b, 1.37f));
    }

    @Test
    void decorateWithBoundSourceMatchesSampler() {
        var model = modelWithShake(1f, 2f, 0.6f);
        var effects = ActorAnimationEventEffects.getInstance();
        effects.bind(model);
        try {
            var b = base();
            var expected = ActorCameraShakeSampler.sample(model, b, 1.7f);
            assertSampleClose(expected, effects.decorate(b, 1.7f));
            assertSampleClose(expected, effects.decorate(b, 1.7f));
        } finally {
            effects.bind(null);
        }
    }
}
