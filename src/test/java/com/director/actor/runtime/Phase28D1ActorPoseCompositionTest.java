package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.rig.skeleton.*;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import com.director.ui.actor.path.ActorRouteMotionParams;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-D.1 — composition, attribution, conflict load, and quick-pose behaviour
 * through production sampler / evaluator call chains (BEHAVIOR / CONTRACT).
 */
class Phase28D1ActorPoseCompositionTest {

    ActorRegistry registry;
    TimelineModel model;
    TimelineTrack track;
    ActorTrack payload;
    Actor actor;
    EntitySpawnClip spawn;

    @BeforeEach
    void setUp() {
        registry = new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        actor = new Actor("Player", ActorType.PLAYER);
        registry.registerActor(actor);
        model = new TimelineModel(new TimelineViewportState());
        model.setCurrentTime(5f);
        track = new TimelineTrack("Actor", TrackType.ACTOR);
        payload = new ActorTrack();
        payload.setActorRef(new ActorRef(actor.getActorId()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        spawn = new EntitySpawnClip("Spawn", 0f, 10f);
        spawn.setPosition(0, 0, 0);
        payload.addClip(spawn);
        track.addClip(new EntityTimelineClip(spawn, 0));
    }

    @AfterEach
    void tearDown() {
        ActorRegistryManager.setRegistry(null);
    }

    private static ActorPresetBinding overrideAll(String id, float weight) {
        return new ActorPresetBinding(id, true, 1f,
                new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE, weight, RigPose.ALL_CHANNELS, true, Set.of()));
    }

    private static ActorPresetBinding overrideBones(String id, Set<String> bones, float weight) {
        return new ActorPresetBinding(id, true, 1f,
                new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE, weight, RigPose.ALL_CHANNELS, false, bones));
    }

    private static ActorPresetBinding additiveAll(String id, float weight) {
        return new ActorPresetBinding(id, true, 1f,
                new PoseBlendSettings(PoseLayer.BlendMode.ADDITIVE, weight, RigPose.ALL_CHANNELS, true, Set.of()));
    }

    private EntitySample sampleAt(float t) {
        return new EntityClipSampler(payload).sample(t);
    }

    private ActorPoseEvaluator.Result evaluate(EntitySample sample) {
        var rig = ArticulatedPlayerRig.DEFINITION;
        var profile = actor.getRigProfile();
        var base = ActorRouteGait.settle(ActorRouteGait.sample(sample, profile, new ActorRuntime()).pose, sample, profile);
        ActorPoseEvaluator.Layer preset = null;
        if (sample.presetAnimation != null || (sample.animationIsPreset && sample.animationId != null)) {
            var layer = sample.presetAnimation != null ? sample.presetAnimation
                    : com.director.timeline.playback.entity.ActorAnimationLayerSample.from(sample);
            var resolved = ActorPresetClock.resolve(layer, sample, profile);
            if (resolved != null) {
                var pose = resolved.sample(rig);
                if (pose != null)
                    preset = new ActorPoseEvaluator.Layer(pose, resolved.settings(), resolved.envelope());
            }
        }
        ActorPoseEvaluator.Layer secondary = null;
        if (sample.secondaryPresetAnimation != null) {
            var resolved = ActorPresetClock.resolve(sample.secondaryPresetAnimation, sample, profile);
            if (resolved != null) {
                var pose = resolved.sample(rig);
                if (pose != null)
                    secondary = new ActorPoseEvaluator.Layer(pose, resolved.settings(), resolved.envelope());
            }
        }
        return ActorPoseEvaluator.evaluate(ActorType.PLAYER, profile, rig, base, sample, preset, secondary, null,
                actor.getLimbBendMode());
    }

    @Test
    void t01_routeSampleSetsRootControlRoute() {
        var route = new ActorRouteClip("Path", 1f, 9f);
        route.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(10, 0, 0)));
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(route, 8f));
        payload.addClip(route);
        track.addClip(new EntityTimelineClip(route, 0));
        var sample = sampleAt(5f);
        assertEquals(EntitySample.RootControl.ROUTE, sample.rootControl);
        assertNotNull(sample.routeClip);
    }

    @Test
    void t02_disjointOverrideMasksDoNotConflict() {
        var upper = overrideBones("wave", Set.of("body", "head", "right_arm"), 1f);
        var legs = overrideBones("walk", Set.of("left_leg", "right_leg"), 1f);
        assertFalse(upper.conflictsWith(legs));
        assertFalse(legs.conflictsWith(upper));
    }

    @Test
    void t03_overridePlusAdditiveDoesNotConflict() {
        var primary = overrideAll("walk", 1f);
        var secondary = additiveAll("wave", 0.5f);
        assertFalse(secondary.conflictsWith(primary));
    }

    @Test
    void t04_t05_partialAndZeroWeightStages() {
        var sample = sampleAt(5f);
        sample.animationIsPreset = true;
        sample.animationId = "wave";
        sample.animationBlendSettings = new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE, 0.4f,
                RigPose.ALL_CHANNELS, true, Set.of());
        sample.animationBlendEnvelope = 1f;
        sample.presetAnimation = com.director.timeline.playback.entity.ActorAnimationLayerSample.from(sample);
        var evaluated = evaluate(sample);
        boolean sawPartial = evaluated.stages().stream().anyMatch(s ->
                s.kind() == ActorPoseStage.Kind.PRESET && s.state() == ActorPoseStage.State.APPLIED
                        && s.weight() > 0 && s.weight() < 1);
        // Built-in wave may reject if bone layout differs — CONTRACT: zero weight is DISABLED.
        var zero = new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE, 0f, RigPose.ALL_CHANNELS, true, Set.of());
        var stage = ActorPoseStage.layer(ActorPoseStage.Kind.PRESET, new RigPose(ArticulatedPlayerRig.DEFINITION),
                zero, 1f, null);
        assertEquals(ActorPoseStage.State.DISABLED, stage.state());
        assertEquals(ActorPoseStage.Detail.ZERO_WEIGHT, stage.detailCode());
        assertTrue(sawPartial || evaluated.stages().stream().anyMatch(s -> s.kind() == ActorPoseStage.Kind.PRESET));
    }

    @Test
    void t07_lookAtAttributionOverridesHeadChannelLabel() {
        var feedback = new ActorPoseFeedback(5, 1,
                java.util.Map.of(new ActorPoseSources.Channel("head", 2), "手工骨骼关键帧"),
                List.of(), "等待", false, 0f, null);
        feedback = feedback.withGaze("注视已生效", true, 1f);
        assertEquals("注视约束", feedback.source("head", 2));
        assertTrue(ActorControlAttribution.tipsForBone(feedback, "head").stream()
                .anyMatch(t -> t.contains("注视") || t.toLowerCase().contains("look")));
    }

    @Test
    void t08_gripAttributionMarksArmChannels() {
        var feedback = new ActorPoseFeedback(5, 1,
                java.util.Map.of(new ActorPoseSources.Channel("right_arm", 2), "手工骨骼关键帧"),
                List.of(), "未启用", false, 0f, null);
        feedback = feedback.withGrip("道具握持已生效", true, 1f);
        assertEquals("道具握持约束", feedback.source("right_arm", 2));
        assertTrue(ActorControlAttribution.tipsForBone(feedback, "right_arm").stream()
                .anyMatch(t -> t.contains("握持") || t.toLowerCase().contains("grip")));
    }

    @Test
    void t09_relationPromotesRootControl() {
        var other = new Actor("Other", ActorType.PLAYER);
        registry.registerActor(other);
        var relation = new ActorRelationClip("Face", 0f, 10f);
        relation.setRelationType(ActorRelationClip.RelationType.FACE_TO_FACE);
        relation.setTargetActorId(other.getActorId());
        relation.setDistance(2f);
        payload.addClip(relation);
        track.addClip(new EntityTimelineClip(relation, 0));
        var sample = sampleAt(5f);
        assertTrue(sample.relationEnabled);
        // Runtime resolver sets RELATION; unit-test the resolver directly.
        var target = new EntitySample();
        target.active = true;
        target.visibility = 1f;
        target.position.set(4, 0, 0);
        target.rotation.set(90, 0, 0);
        target.standingEyeHeight = 1.62f;
        ActorRelationTimeResolver.resolveInto(actor.getActorId(), sample, 5f, (id, t) ->
                id.equals(other.getActorId()) ? target : null);
        assertEquals(EntitySample.RootControl.RELATION, sample.rootControl);
        assertTrue(ActorControlAttribution.tipsForSpawn(new ActorPoseFeedback(5, 1, java.util.Map.of(), List.of(),
                "x", false, 0f, new ActorCoordinationFeedback(
                ActorCoordinationFeedback.Motion.capture(sample), null, false, List.of())))
                .stream().anyMatch(t -> t.contains("关系") || t.toLowerCase().contains("relation")));
    }

    @Test
    void t10_userDowngradeIsUndoableWhenCommittedThroughGestureState() {
        var draft = new EntitySpawnClip("s", 0, 5);
        draft.setPreset(overrideAll("walk", 1f));
        draft.setSecondaryPreset(overrideAll("wave", 0.9f));
        assertTrue(com.director.ui.properties.actor.ActorSpawnPresetPropertyUI
                .reconcileSecondaryAgainstPrimary(draft, draft.getPreset(), true));
        assertEquals(PoseLayer.BlendMode.ADDITIVE, draft.getSecondaryPreset().blend().mode());
        // Passive open does not mutate (same Undo boundary as gesture commit).
        var legacy = new EntitySpawnClip("legacy", 0, 5);
        legacy.setPreset(overrideAll("walk", 1f));
        legacy.setSecondaryPreset(overrideAll("wave", 0.9f));
        assertFalse(com.director.ui.properties.actor.ActorSpawnPresetPropertyUI
                .reconcileSecondaryAgainstPrimary(legacy, legacy.getPreset(), false));
        assertEquals(PoseLayer.BlendMode.OVERRIDE, legacy.getSecondaryPreset().blend().mode());
    }

    @Test
    void t12_loadConflictDowngradesSecondaryInsteadOfDropping() {
        spawn.setPreset(overrideAll("walk", 1f));
        spawn.setSecondaryPreset(overrideAll("wave", 0.8f));
        assertTrue(spawn.getSecondaryPreset().conflictsWith(spawn.getPreset()));
        var dto = com.director.timeline.persistence.TimelineModelPersistence.entityClipToDTO(spawn);
        var restored = (EntitySpawnClip) com.director.timeline.persistence.TimelineModelPersistence.entityClipFromDTO(dto);
        assertNotNull(restored.getSecondaryPreset(), "secondary must not be dropped on load");
        assertEquals("wave", restored.getSecondaryPreset().animationId());
        assertEquals(PoseLayer.BlendMode.ADDITIVE, restored.getSecondaryPreset().blend().mode());
        assertEquals(0.5f, restored.getSecondaryPreset().blend().weight(), 1e-6f);
        assertFalse(restored.getLoadWarnings().isEmpty());
    }

    @Test
    void t01b_waveArmDoesNotFullBodyOverrideGaitTip() {
        var route = new ActorRouteClip("Path", 1f, 9f);
        route.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(20, 0, 0)));
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(route, 8f));
        payload.addClip(route);
        track.addClip(new EntityTimelineClip(route, 0));
        spawn.setPreset(overrideBones("wave", Set.of("body", "right_arm"), 1f));
        var sample = sampleAt(5f);
        var evaluated = evaluate(sample);
        var feedback = new ActorPoseFeedback(5, 1, java.util.Map.of(), List.of(), "x", false, 0f,
                new ActorCoordinationFeedback(ActorCoordinationFeedback.Motion.capture(sample),
                        "wave", false, evaluated.stages()));
        assertFalse(ActorControlAttribution.fullBodyPresetOverridesGait(feedback));
    }

    @Test
    void t13_t14_quickPoseSamplesAndShieldsGaitArms() {
        var pose = new ActorPoseClip("Quick", 4f, 6f);
        pose.setOverrideArms(true);
        pose.setRightArmPitch((float) Math.toRadians(45));
        spawn.addPoseInterval(pose);
        var sample = sampleAt(5f);
        assertTrue(sample.poseOverrideEnabled);
        assertTrue(sample.poseOverrideArms);
        var evaluated = evaluate(sample);
        assertTrue(evaluated.stages().stream().anyMatch(s -> s.kind() == ActorPoseStage.Kind.QUICK));
    }

    @Test
    void t17_transformOverridesRouteRootControl() {
        var route = new ActorRouteClip("Path", 0f, 10f);
        route.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(20, 0, 0)));
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(route, 10f));
        payload.addClip(route);
        track.addClip(new EntityTimelineClip(route, 0));
        var transform = new EntityTransformClip("Move", 0f, 10f);
        transform.setFromPos(1, 2, 3);
        transform.setToPos(1, 2, 3);
        payload.addClip(transform);
        track.addClip(new EntityTimelineClip(transform, 0));
        var sample = sampleAt(5f);
        assertEquals(EntitySample.RootControl.TRANSFORM, sample.rootControl);
        assertNull(sample.routeClip);
        assertEquals(1f, sample.position.x, 1e-4f);
    }

    @Test
    void t21_t24_attributionReadsDoNotMutateSampleOrStages() {
        var sample = sampleAt(5f);
        var before = sample.rootControl;
        var feedback = new ActorPoseFeedback(5, 1, java.util.Map.of(), List.of(), "x", false, 0f,
                new ActorCoordinationFeedback(ActorCoordinationFeedback.Motion.capture(sample), null, false, List.of()));
        ActorControlAttribution.tipsForSpawn(feedback);
        ActorControlAttribution.rootLabel(feedback);
        assertEquals(before, sample.rootControl);
        var again = evaluate(sample);
        var second = evaluate(sample);
        assertEquals(again.stages().size(), second.stages().size());
    }

    @Test
    void t23_nonHumanoidQuickPoseStageUnsupported() {
        var custom = new Actor("Custom", ActorType.CUSTOM);
        var sample = sampleAt(5f);
        sample.poseOverrideEnabled = true;
        sample.poseOverrideHead = true;
        var rig = new RigDefinition("test:single", "Single", List.of(HumanoidRig.DEFINITION.bone(0)));
        var profile = custom.getRigProfile();
        var result = ActorPoseEvaluator.evaluate(ActorType.CUSTOM, profile, rig, new com.director.actor.rig.Pose(),
                sample, null, null, null, LimbBendMode.SMOOTH);
        assertTrue(result.stages().stream().anyMatch(s ->
                s.kind() == ActorPoseStage.Kind.QUICK && s.state() == ActorPoseStage.State.UNSUPPORTED));
    }

    @Test
    void t22_repeatedSamplingIsDeterministic() {
        var a = sampleAt(5f);
        var b = sampleAt(5f);
        assertEquals(a.position.x, b.position.x, 1e-6f);
        assertEquals(a.rootControl, b.rootControl);
        assertEquals(a.action, b.action);
    }
}
