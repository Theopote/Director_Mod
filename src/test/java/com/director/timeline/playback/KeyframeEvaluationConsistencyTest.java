package com.director.timeline.playback;

import com.director.actor.animation.asset.ChannelValueAdapters;
import com.director.actor.animation.asset.InterpolationMode;
import com.director.actor.animation.asset.KeyframeTrack;
import com.director.core.voxel.VoxelGraphic;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.VisibilityKeyframe;
import com.director.timeline.model.clip.ClipKeyframe;
import com.director.timeline.model.time.TimeKeyframe;
import com.director.timeline.playback.time.TimeTrackSampler;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.4: keyframe boundary / interpolation / same-time determinism against production code. */
class KeyframeEvaluationConsistencyTest {

    @Test
    void emptyAndSingleVisibilityKeyframeBoundaries() {
        var clip = new TimelineClip("vis", 0f, 10f, 0);
        assertEquals(1f, clip.computeAlphaAt(0f), 1e-5f);
        assertEquals(1f, clip.computeAlphaAt(5f), 1e-5f);

        assertTrue(clip.addVisibilityKeyframe(VisibilityKeyframe.ghost(4f, 0.25f)));
        assertEquals(0.25f, clip.computeAlphaAt(0f), 1e-5f);
        assertEquals(0.25f, clip.computeAlphaAt(4f), 1e-5f);
        assertEquals(0.25f, clip.computeAlphaAt(9f), 1e-5f);
    }

    @Test
    void visibilitySameTimeReplaceIsDeterministic() {
        var clip = new TimelineClip("vis", 0f, 10f, 0);
        assertTrue(clip.addVisibilityKeyframe(VisibilityKeyframe.ghost(2f, 0.2f)));
        assertTrue(clip.addVisibilityKeyframe(VisibilityKeyframe.ghost(2f, 0.8f)));
        assertEquals(1, clip.getVisibilityKeyframes().size());
        assertEquals(0.8f, clip.computeAlphaAt(2f), 1e-5f);
    }

    @Test
    void visibilityLinearBetweenKeysAndExactHit() {
        var clip = new TimelineClip("vis", 0f, 10f, 0);
        assertTrue(clip.addVisibilityKeyframe(new VisibilityKeyframe(0f, 0f, VisibilityKeyframe.VisibilityMode.NORMAL)));
        assertTrue(clip.addVisibilityKeyframe(new VisibilityKeyframe(4f, 1f, VisibilityKeyframe.VisibilityMode.NORMAL)));
        assertEquals(0f, clip.computeAlphaAt(0f), 1e-5f);
        assertEquals(0.5f, clip.computeAlphaAt(2f), 1e-5f);
        assertEquals(1f, clip.computeAlphaAt(4f), 1e-5f);
    }

    @Test
    void keyframeTrackStepLinearSmoothEndpointsAndSameTimeReplace() {
        var track = new KeyframeTrack<>(ChannelValueAdapters.VECTOR3);
        track.put(0f, new Vector3f(0f, 0f, 0f), InterpolationMode.LINEAR);
        track.put(2f, new Vector3f(10f, 0f, 0f), InterpolationMode.LINEAR);
        assertEquals(0f, track.sample(0f, new Vector3f()).x, 1e-5f);
        assertEquals(10f, track.sample(2f, new Vector3f()).x, 1e-5f);
        assertEquals(5f, track.sample(1f, new Vector3f()).x, 1e-5f);

        track.put(0f, new Vector3f(0f, 0f, 0f), InterpolationMode.STEP);
        assertEquals(0f, track.sample(1.9f, new Vector3f()).x, 1e-5f);

        track.put(0f, new Vector3f(0f, 0f, 0f), InterpolationMode.SMOOTH);
        track.put(2f, new Vector3f(10f, 0f, 0f), InterpolationMode.SMOOTH);
        float mid = track.sample(1f, new Vector3f()).x;
        assertTrue(mid > 4f && mid < 6f, "smoothstep mid should stay near linear mid");

        track.put(1f, new Vector3f(3f, 0f, 0f), InterpolationMode.LINEAR);
        track.put(1f, new Vector3f(7f, 0f, 0f), InterpolationMode.LINEAR);
        assertEquals(1, track.keyframes().stream().filter(k -> Math.abs(k.time() - 1f) < 1e-5f).count());
        assertEquals(7f, track.findAt(1f).orElseThrow().value().x, 1e-5f);
    }

    @Test
    void keyframeTrackRejectsNonFiniteTimeAndIsDeterministic() {
        var track = new KeyframeTrack<>(ChannelValueAdapters.VECTOR3);
        track.put(0f, new Vector3f(1f, 0f, 0f), InterpolationMode.LINEAR);
        track.put(1f, new Vector3f(3f, 0f, 0f), InterpolationMode.LINEAR);
        assertThrows(IllegalArgumentException.class,
                () -> track.put(Float.NaN, new Vector3f(), InterpolationMode.LINEAR));
        assertThrows(IllegalArgumentException.class,
                () -> track.put(-1f, new Vector3f(), InterpolationMode.LINEAR));
        float a = track.sample(0.5f, new Vector3f()).x;
        float b = track.sample(0.5f, new Vector3f()).x;
        assertEquals(a, b, 0f);
    }

    @Test
    void clipKeyframeSameTimeKeepsDistinctIds() {
        var clip = new TimelineClip("clip", 0f, 5f, 0);
        var a = new ClipKeyframe(1f, TimelineInterpolation.LINEAR);
        var b = new ClipKeyframe(1f, TimelineInterpolation.STEP);
        clip.addKeyframe(a);
        clip.addKeyframe(b);
        assertEquals(2, clip.getClipKeyframes().size());
        assertNotEquals(a.getId(), b.getId());
    }

    @Test
    void timeTrackSamplerCatmullRomLabelUsesSmoothstepEndpoints() {
        var k0 = new TimeKeyframe("a", 0f);
        k0.setWorldTimeTicks(0L);
        k0.setPathInterpolation(TimeKeyframe.TimeInterpolation.CATMULL_ROM);
        var k1 = new TimeKeyframe("b", 10f);
        k1.setWorldTimeTicks(1000L);
        k1.setPathInterpolation(TimeKeyframe.TimeInterpolation.CATMULL_ROM);

        var sampler = new TimeTrackSampler();
        sampler.setKeyframes(List.of(k0, k1));

        var atStart = sampler.sample(0f).orElseThrow();
        var atEnd = sampler.sample(10f).orElseThrow();
        var atMid = sampler.sample(5f).orElseThrow();
        assertEquals(atStart.getWorldTimeOfDay(), sampler.sample(0f).orElseThrow().getWorldTimeOfDay(), 1e-4);
        assertEquals(atEnd.getWorldTimeOfDay(), sampler.sample(10f).orElseThrow().getWorldTimeOfDay(), 1e-4);
        // smoothstep(0.5)=0.5, so mid matches linear mid for this easing
        assertEquals((atStart.getWorldTimeOfDay() + atEnd.getWorldTimeOfDay()) * 0.5,
                atMid.getWorldTimeOfDay(), 1e-3);
    }

    @Test
    void timeTrackBezierLabelUsesSmootherstepNotLinear() {
        var k0 = new TimeKeyframe("a", 0f);
        k0.setWorldTimeTicks(0L);
        k0.setPathInterpolation(TimeKeyframe.TimeInterpolation.BEZIER);
        var k1 = new TimeKeyframe("b", 10f);
        k1.setWorldTimeTicks(1000L);

        var sampler = new TimeTrackSampler();
        sampler.setKeyframes(List.of(k0, k1));
        // smootherstep(0.25)=0.103515625 — below linear 0.25
        double atQuarter = sampler.sample(2.5f).orElseThrow().getWorldTimeOfDay();
        assertTrue(atQuarter < 250.0, "smootherstep should lag linear early in the segment: " + atQuarter);
        assertTrue(atQuarter > 50.0);
    }

    @Test
    void voxelPoseInterpolationPreservesMultiTurnYaw() {
        var a = new VoxelGraphic.Pose(0, 0, 0, 0f, 1f);
        var b = new VoxelGraphic.Pose(0, 0, 0, 720f, 1f);
        assertEquals(360f, a.interpolate(b, 0.5).yaw(), 1e-3f);
        assertEquals(0f, a.interpolate(b, 0).yaw(), 1e-3f);
        assertEquals(720f, a.interpolate(b, 1).yaw(), 1e-3f);
    }
}
