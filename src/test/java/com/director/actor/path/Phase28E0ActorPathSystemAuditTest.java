package com.director.actor.path;

import com.director.actor.action.ActorActionType;
import com.director.actor.runtime.ActorRouteGait;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.playback.entity.ActorRouteMotion;
import com.director.timeline.playback.entity.ActorRouteSampler;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-E.0 audit contracts — locks documented runtime vs UI authority split.
 * Production code must remain unchanged by this audit phase.
 */
class Phase28E0ActorPathSystemAuditTest {

    private static ActorRouteClip linearOnce(float start, float end) {
        ActorRouteClip route = new ActorRouteClip("Route", start, end);
        route.setWaypoints(List.of(new Vector3f(0f, 0f, 0f), new Vector3f(40f, 0f, 0f)));
        route.setLoopMode(ActorRouteClip.LoopMode.ONCE);
        route.setSmoothTravel(false);
        return route;
    }

    @Test
    void onceMotionAndSamplerUseSourceLengthNotVisibleLengthAfterTrim() {
        ActorTrack track = new ActorTrack("Hero");
        track.addClip(new EntitySpawnClip("Spawn", 0f, 30f));
        ActorRouteClip route = linearOnce(0f, 10f);
        track.addClip(route);
        route.trimTimeRange(2f, 8f); // visible length 6; sourceLength remains 10

        assertEquals(6f, route.getLength(), 1e-4f);
        assertEquals(10f, route.getSourceLength(), 1e-4f);

        float curve = ActorRouteSampler.lengthOf(route);
        float uiEffectiveSpeed = curve / Math.max(0.0001f, route.getLength());
        float runtimeEffectiveSpeed = curve / Math.max(0.0001f, route.getSourceLength());
        assertTrue(uiEffectiveSpeed > runtimeEffectiveSpeed + 0.1f,
                "E0 audit: UI formula using getLength() diverges from runtime sourceLength after trim");

        ActorRouteMotion.Motion motion = ActorRouteMotion.once(route, 5f);
        assertEquals(curve * 0.5f, motion.distance(), 1e-3f,
                "ONCE progress must use sourceLength (t=5/10)");

        EntitySample sample = new EntityClipSampler(track).sampleSnapshot(5f);
        assertEquals(20f, sample.position.x, 1e-2f);
        assertEquals(runtimeEffectiveSpeed, sample.speed, 1e-2f);
    }

    @Test
    void gaitMotionWeightUsesSourceLengthAfterTrim() {
        ActorRouteClip route = linearOnce(0f, 10f);
        route.trimTimeRange(2f, 8f); // visible 6s window into 10s source

        EntitySample sample = new EntitySample();
        sample.routeClip = route;
        sample.action = ActorActionType.WALK;
        sample.routeLocalTime = 7f; // inside source travel; outside visible length 6

        assertTrue(ActorRouteGait.followsDistance(sample));
        // E.3: ONCE gait release uses sourceLength — mid-source time after trim stays active.
        assertTrue(ActorRouteGait.motionWeight(sample) > 0.5f,
                "motionWeight must use sourceLength so trimmed clips keep mid-travel gait");
        sample.routeLocalTime = 10f;
        assertEquals(0f, ActorRouteGait.motionWeight(sample), 1e-4f,
                "at/after source end gait weight is zero");
    }
}
