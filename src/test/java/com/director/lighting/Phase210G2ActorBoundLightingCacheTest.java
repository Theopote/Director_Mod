package com.director.lighting;

import com.director.client.WorldPlaySession;
import com.director.client.debug.DirectorPerformanceDiagnostics;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-G.2 behavioral regression tests for two-stage actor-bound lighting caching,
 * exact pose change invalidation, context isolation, and diagnostics wiring (G2-B, G2-C, G2-F, G2-G).
 */
class Phase210G2ActorBoundLightingCacheTest {

    @AfterEach
    void tearDown() {
        PointLightRuntime.clear();
        DirectorPerformanceDiagnostics.get().setEnabled(false);
        DirectorPerformanceDiagnostics.get().reset();
    }

    private static TimelineModel buildBoundLightModel(int lightCount, List<UUID> actorIds) {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        TimelineTrack track = new TimelineTrack("Lights", TrackType.LIGHT);
        model.addTrack(track);
        for (int i = 0; i < lightCount; i++) {
            UUID actorId = actorIds.get(i % actorIds.size());
            LightRig rig = new LightRig(i % 2 == 0, 50f, 0.3f, 0f, actorId);
            PointLight light = new PointLight(
                    UUID.randomUUID(), "L" + i,
                    0.5 * (i % 4), 1.5, -0.5,
                    14f, 10f, 1.0f, true,
                    LightType.POINT, List.of(), 2f, 2f, 15f, -10f, "", rig);
            model.replacePointLight(light.id(), light);
            track.addClip(new LightTimelineClip(light.name(), 0f, 20f, light.id()));
        }
        model.setCurrentTime(2.0f);
        return model;
    }

    @Test
    void sixtyLightsBoundToSingleActorResolvePoseOnceAndSkipRebuildWhenStationary() {
        UUID actor = UUID.randomUUID();
        TimelineModel model = buildBoundLightModel(60, List.of(actor));
        AtomicInteger resolverCalls = new AtomicInteger();
        LightAttachments.ResolvedPose[] currentPose = {
                new LightAttachments.ResolvedPose(true, 10.0, 64.0, 20.0, 30.0f, 5.0f)
        };
        LightAttachments.PoseResolver resolver = (m, target, exportCov) -> {
            resolverCalls.incrementAndGet();
            return target.equals(actor) ? currentPose[0] : LightAttachments.ResolvedPose.ABSENT;
        };

        DirectorPerformanceDiagnostics diag = DirectorPerformanceDiagnostics.get();
        diag.setEnabled(true);

        long rebuildsBefore = PointLightRuntime.lightCacheRebuildCount();
        long transformsBefore = PointLightRuntime.attachmentTransformCount();

        // Pass 1: 60 lights -> 1 pose resolution (59 reuses), 60 transforms, 1 cache rebuild
        List<PointLight> first = PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false);
        assertEquals(60, first.size());
        assertEquals(1, resolverCalls.get(), "60 lights bound to 1 actor must resolve pose only once per pass");
        assertEquals(rebuildsBefore + 1, PointLightRuntime.lightCacheRebuildCount());
        assertEquals(transformsBefore + 60, PointLightRuntime.attachmentTransformCount());

        // Pass 2 & 3: stationary paused actor -> 0 transforms, 0 cache rebuilds, exact same snapshot reference
        List<PointLight> second = PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false);
        List<PointLight> third = PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false);
        assertSame(first, second, "Stationary actor must reuse cached resolved lights");
        assertSame(first, third);
        assertEquals(3, resolverCalls.get(), "Each pass checks the unique actor pose once");
        assertEquals(rebuildsBefore + 1, PointLightRuntime.lightCacheRebuildCount(), "No rebuild when stationary");
        assertEquals(transformsBefore + 60, PointLightRuntime.attachmentTransformCount(), "No transforms when stationary");

        var snap = diag.snapshot();
        assertEquals(60, snap.attachedLights());
        assertEquals(3, snap.actorPoseSamples());
        assertEquals(59 * 3, snap.actorPoseReuses());
        assertEquals(60, snap.lightTransformUpdates());
        assertEquals(1, snap.lightCacheRebuilds());

        // Pass 4: 1-ULP movement on actor while paused -> immediate invalidation & rebuild (no rounding!)
        currentPose[0] = new LightAttachments.ResolvedPose(true, Math.nextUp(10.0), 64.0, 20.0, 30.0f, 5.0f);
        List<PointLight> moved = PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false);
        assertNotSame(first, moved, "Even 1-ULP actor movement must invalidate cache immediately");
        assertEquals(rebuildsBefore + 2, PointLightRuntime.lightCacheRebuildCount());
        assertEquals(transformsBefore + 120, PointLightRuntime.attachmentTransformCount());
    }

    @Test
    void multipleActorsAndRotatingLineLightFollowAccurately() {
        List<UUID> actors = new ArrayList<>();
        for (int i = 0; i < 8; i++) actors.add(UUID.randomUUID());
        TimelineModel model = buildBoundLightModel(60, actors);

        Map<UUID, LightAttachments.ResolvedPose> poses = new HashMap<>();
        for (int i = 0; i < actors.size(); i++) {
            poses.put(actors.get(i), new LightAttachments.ResolvedPose(true, i * 5.0, 64.0, i * 3.0, i * 45f, -5f));
        }
        AtomicInteger resolverCalls = new AtomicInteger();
        LightAttachments.PoseResolver resolver = (m, target, exp) -> {
            resolverCalls.incrementAndGet();
            return poses.getOrDefault(target, LightAttachments.ResolvedPose.ABSENT);
        };

        List<PointLight> r1 = PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false);
        assertEquals(60, r1.size());
        assertEquals(8, resolverCalls.get(), "60 lights across 8 actors must resolve each actor once (8 calls)");

        // Rotate actor 0 -> lights bound to actor 0 rotate immediately
        poses.put(actors.get(0), new LightAttachments.ResolvedPose(true, 0.0, 64.0, 0.0, 90f, 20f));
        List<PointLight> r2 = PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false);
        assertNotSame(r1, r2);
        assertEquals(15f + 90f, r2.get(0).yaw(), 1e-5f);
        assertEquals(-10f + 20f, r2.get(0).pitch(), 1e-5f);

        // Verify hoisted LINE light transform matches legacy per-anchor formula bit-for-bit
        PointLight line = PointLight.createLine(List.of(
                new LightPoint(0, 0, 0), new LightPoint(2, 1, -1), new LightPoint(4, -0.5, 2)));
        Vec3d actorPos = new Vec3d(12.5, 65.0, -7.25);
        PointLight transformed = LightAttachments.transform(line, actorPos, 37.5f, -14.25f);
        assertEquals(3, transformed.anchors().size());
        double yRad = Math.toRadians(37.5f), pRad = Math.toRadians(-14.25f);
        for (int i = 0; i < line.anchors().size(); i++) {
            LightPoint src = line.anchors().get(i);
            double ay = src.y() * Math.cos(pRad) - src.z() * Math.sin(pRad);
            double az = src.y() * Math.sin(pRad) + src.z() * Math.cos(pRad);
            double ex = src.x() * Math.cos(yRad) + az * Math.sin(yRad);
            double ez = -src.x() * Math.sin(yRad) + az * Math.cos(yRad);
            assertEquals(ex, transformed.anchors().get(i).x(), 1e-12);
            assertEquals(ay, transformed.anchors().get(i).y(), 1e-12);
            assertEquals(ez, transformed.anchors().get(i).z(), 1e-12);
        }
    }

    @Test
    void lightParamEditUnbindRebindActorDeleteRestoreSeekAndContextIsolation() {
        UUID actorA = UUID.randomUUID();
        UUID actorB = UUID.randomUUID();
        TimelineModel model = buildBoundLightModel(1, List.of(actorA));
        UUID lightId = model.getPointLights().get(0).id();

        Map<UUID, LightAttachments.ResolvedPose> poses = new HashMap<>();
        poses.put(actorA, new LightAttachments.ResolvedPose(true, 10.0, 64.0, 0.0, 0f, 0f));
        poses.put(actorB, new LightAttachments.ResolvedPose(true, 50.0, 70.0, 0.0, 0f, 0f));
        LightAttachments.PoseResolver resolver = (m, target, exp) ->
                exp ? new LightAttachments.ResolvedPose(true, 99.0, 64.0, 0.0, 0f, 0f)
                        : poses.getOrDefault(target, LightAttachments.ResolvedPose.ABSENT);

        // 1. Initial sample bound to actorA
        List<PointLight> s1 = PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false);
        assertEquals(10.0, s1.get(0).x(), 1e-9);

        // 2. Modify light parameter at same timestamp -> invalidates Stage 1 & updates brightness
        PointLight updated = model.getPointLight(lightId).settings(6.5f, 12f, 1.5f, true);
        model.replacePointLight(lightId, updated);
        List<PointLight> s2 = PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false);
        assertEquals(6.5f, s2.get(0).brightness(), 1e-5f);
        assertEquals(10.0, s2.get(0).x(), 1e-9);

        // 3. Delete actorA (ABSENT) -> light disappears; restore actorA -> light reappears
        poses.remove(actorA);
        List<PointLight> sAbsent = PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false);
        assertTrue(sAbsent.isEmpty(), "Deleted/absent actor must suppress attached light");
        poses.put(actorA, new LightAttachments.ResolvedPose(true, 10.0, 64.0, 0.0, 0f, 0f));
        List<PointLight> sRestored = PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false);
        assertEquals(1, sRestored.size());

        // 4. Unbind then rebind to actorB
        model.replacePointLight(lightId, model.getPointLight(lightId).withRig(LightRig.DEFAULT));
        List<PointLight> sUnbound = PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false);
        assertEquals(0.0, sUnbound.get(0).x(), 1e-9, "Unbound light must return to its own world coordinates");

        model.replacePointLight(lightId, model.getPointLight(lightId).withRig(new LightRig(false, 45f, 0.3f, 0f, actorB)));
        List<PointLight> sRebound = PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false);
        assertEquals(50.0, sRebound.get(0).x(), 1e-9, "Rebound light must follow actorB immediately");

        // 5. Preview vs Export context isolation at identical timestamp
        List<PointLight> sExport = PointLightRuntime.evaluateLightsIncremental(model, true, resolver, true);
        assertEquals(99.0, sExport.get(0).x(), 1e-9, "Export coverage switch must invalidate attachment cache");
        List<PointLight> sPreviewAgain = PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false);
        assertEquals(50.0, sPreviewAgain.get(0).x(), 1e-9);

        // 6. Forward, reverse, and random seeks
        model.setCurrentTime(5.0f);
        assertEquals(1, PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false).size());
        model.setCurrentTime(25.0f); // outside [0, 20)
        assertTrue(PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false).isEmpty());
        model.setCurrentTime(1.0f); // reverse seek back inside [0, 20)
        assertEquals(1, PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false).size());

        // 7. Project switch & World session generation isolation + clear() cleanup
        TimelineModel otherProject = new TimelineModel(new TimelineViewportState(), false);
        otherProject.setCurrentTime(1.0f);
        assertTrue(PointLightRuntime.evaluateLightsIncremental(otherProject, true, resolver, false).isEmpty());
        assertSame(otherProject, PointLightRuntime.cachedModelForTest());

        WorldPlaySession.bump();
        assertEquals(1, PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false).size());

        PointLightRuntime.clear();
        assertNull(PointLightRuntime.cachedModelForTest(), "clear() must detach TimelineModel listener");
    }
}
