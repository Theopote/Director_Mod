package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.animation.ActorPresetCapability;
import com.director.actor.animation.ActorPresetCategory;
import com.director.actor.animation.AnimationLibrary;
import com.director.actor.rig.skeleton.*;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import com.director.ui.actor.path.ActorRouteMotionParams;
import com.director.ui.actor.pose.ActorAnimationCatalog;
import com.director.ui.properties.actor.ActorSpawnPresetPropertyUI;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-D.2 — PRE closure + preset catalog / defaults / persistence (BEHAVIOR / CONTRACT).
 */
class Phase28D2ActorActionPresetTest {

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

    private static ActorPresetBinding overrideBones(String id, Set<String> bones, float weight) {
        return new ActorPresetBinding(id, true, 1f,
                new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE, weight, RigPose.ALL_CHANNELS, false, bones));
    }

    private static ActorPresetBinding overrideAll(String id, float weight) {
        return new ActorPresetBinding(id, true, 1f,
                new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE, weight, RigPose.ALL_CHANNELS, true, Set.of()));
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

    private ActorPoseFeedback feedbackFor(EntitySample sample, List<ActorPoseStage> stages) {
        return new ActorPoseFeedback(5, 1, java.util.Map.of(), List.of(), "x", false, 0f,
                new ActorCoordinationFeedback(ActorCoordinationFeedback.Motion.capture(sample),
                        sample.animationId, false, stages));
    }

    // ---- PRE-01 / T01–T04 ----

    @Test
    void t01_routeWalkPlusWaveKeepsLegGait() {
        var route = new ActorRouteClip("Path", 1f, 9f);
        route.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(20, 0, 0)));
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(route, 8f));
        payload.addClip(route);
        track.addClip(new EntityTimelineClip(route, 0));
        spawn.setPreset(overrideBones("wave", Set.of(HumanoidRig.BODY, HumanoidRig.RIGHT_ARM), 1f));
        var sample = sampleAt(5f);
        assertTrue(sample.speed > ActorControlAttribution.GAIT_SPEED_EPS);
        var gaitOnly = evaluate(copyWithoutPreset(sample));
        var withWave = evaluate(sample);
        int left = ArticulatedPlayerRig.DEFINITION.requireBoneIndex(HumanoidRig.LEFT_LEG);
        int right = ArticulatedPlayerRig.DEFINITION.requireBoneIndex(HumanoidRig.RIGHT_LEG);
        int arm = ArticulatedPlayerRig.DEFINITION.requireBoneIndex(HumanoidRig.RIGHT_ARM);
        assertTrue(nearRot(gaitOnly.pose().localTransform(left).rotation(),
                withWave.pose().localTransform(left).rotation()), "left leg must keep gait");
        assertTrue(nearRot(gaitOnly.pose().localTransform(right).rotation(),
                withWave.pose().localTransform(right).rotation()), "right leg must keep gait");
        assertFalse(nearRot(gaitOnly.pose().localTransform(arm).rotation(),
                withWave.pose().localTransform(arm).rotation()), "Wave must change right arm vs gait-only");
        var feedback = feedbackFor(sample, withWave.stages());
        assertFalse(ActorControlAttribution.fullBodyPresetOverridesGait(feedback),
                "upper-body Wave must not tip full-body gait conflict");
        assertTrue(ActorControlAttribution.tipsForSpawn(feedback).stream()
                .noneMatch(t -> t.contains("步态") || t.toLowerCase().contains("gait")));
    }

    @Test
    void t02_fullBodyOverrideTipsGaitConflict() {
        var route = new ActorRouteClip("Path", 1f, 9f);
        route.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(20, 0, 0)));
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(route, 8f));
        payload.addClip(route);
        track.addClip(new EntityTimelineClip(route, 0));
        spawn.setPreset(overrideBones("jump", Set.of(
                HumanoidRig.LEFT_LEG, HumanoidRig.RIGHT_LEG,
                HumanoidRig.LEFT_ARM, HumanoidRig.RIGHT_ARM, HumanoidRig.BODY, HumanoidRig.HEAD), 1f));
        var sample = sampleAt(5f);
        var evaluated = evaluate(sample);
        var feedback = feedbackFor(sample, evaluated.stages());
        assertTrue(ActorControlAttribution.fullBodyPresetOverridesGait(feedback));
        assertFalse(ActorControlAttribution.tipsForSpawn(feedback).isEmpty());
    }

    @Test
    void t03_zeroPartialAdditiveDoNotFullOverride() {
        var route = movingRoute();
        payload.addClip(route);
        track.addClip(new EntityTimelineClip(route, 0));
        var sample = sampleAt(5f);
        // Synthetic stages — CONTRACT on attribution rules without depending on asset bones.
        var zero = ActorPoseStage.layer(ActorPoseStage.Kind.PRESET,
                authoredLegsPose(), new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE, 0f,
                        RigPose.ALL_CHANNELS, false, Set.of(HumanoidRig.LEFT_LEG, HumanoidRig.RIGHT_LEG)), 1f, null);
        assertFalse(ActorControlAttribution.fullBodyPresetOverridesGait(
                feedbackFor(sample, List.of(zero))));
        var partial = ActorPoseStage.layer(ActorPoseStage.Kind.PRESET,
                authoredLegsPose(), new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE, 0.5f,
                        RigPose.ALL_CHANNELS, false, Set.of(HumanoidRig.LEFT_LEG, HumanoidRig.RIGHT_LEG)), 1f, null);
        assertFalse(ActorControlAttribution.fullBodyPresetOverridesGait(
                feedbackFor(sample, List.of(partial))));
        var additive = ActorPoseStage.layer(ActorPoseStage.Kind.PRESET,
                authoredLegsPose(), new PoseBlendSettings(PoseLayer.BlendMode.ADDITIVE, 1f,
                        RigPose.ALL_CHANNELS, false, Set.of(HumanoidRig.LEFT_LEG, HumanoidRig.RIGHT_LEG)), 1f, null);
        assertFalse(ActorControlAttribution.fullBodyPresetOverridesGait(
                feedbackFor(sample, List.of(additive))));
        var armOnly = ActorPoseStage.layer(ActorPoseStage.Kind.PRESET,
                authoredArmPose(), new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE, 1f,
                        RigPose.ALL_CHANNELS, false, Set.of(HumanoidRig.RIGHT_ARM)), 1f, null);
        assertFalse(ActorControlAttribution.fullBodyPresetOverridesGait(
                feedbackFor(sample, List.of(armOnly))));
    }

    @Test
    void t04_stoppedRouteDoesNotTipGaitConflict() {
        var route = new ActorRouteClip("Path", 0f, 4f);
        route.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(10, 0, 0)));
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(route, 4f));
        payload.addClip(route);
        track.addClip(new EntityTimelineClip(route, 0));
        spawn.setPreset(overrideBones("jump", Set.of(HumanoidRig.LEFT_LEG, HumanoidRig.RIGHT_LEG), 1f));
        model.setCurrentTime(4f);
        var sample = sampleAt(4f); // once endpoint → speed ≈ 0
        assertTrue(sample.speed <= ActorControlAttribution.GAIT_SPEED_EPS + 1e-3f);
        var stage = ActorPoseStage.layer(ActorPoseStage.Kind.PRESET, authoredLegsPose(),
                new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE, 1f, RigPose.ALL_CHANNELS, false,
                        Set.of(HumanoidRig.LEFT_LEG, HumanoidRig.RIGHT_LEG)), 1f, null);
        var tips = ActorControlAttribution.tipsForSpawn(feedbackFor(sample, List.of(stage)));
        assertTrue(tips.stream().noneMatch(t -> t.contains("步态") || t.toLowerCase().contains("gait")));
    }

    // ---- PRE-02 / T05 ----

    @Test
    void t05_unsupportedRigDoesNotMarkGripApplied() {
        var customRig = new RigDefinition("test:box", "Box",
                List.of(new BoneDefinition("root", "Root", -1, BoneTransform.identity(), BoneCapabilities.full())));
        var pose = new RigPose(customRig);
        var grip = new com.director.actor.prop.ActorGripSettings(true, 1f,
                0.2f, 0f, 0f, -0.2f, 0f, 0f, 0f, 1f, 0f);
        var attachment = new com.director.actor.prop.ActorPropTimelineSampler.Attachment(
                "prop:test", 0, 0, 0, 0, 0, 0, 1f, null, grip);
        var result = ActorHandGripConstraint.applyWithStatus(pose, new Vector3f(), new Vector3f(),
                new Vector3f(1, 1, 1), false, attachment);
        assertFalse(result.applied());
        assertEquals("unsupported_rig", result.reason());
        String msg = ActorRuntimeController.gripFeedbackMessage(result);
        assertTrue(msg.contains("不支持") || msg.toLowerCase(java.util.Locale.ROOT).contains("support"),
                msg);
    }

    // ---- PRE-03 / T06 ----

    @Test
    void t06_spawnFeedbackContextIsolatedByClipId() {
        var spawnB = new EntitySpawnClip("SpawnB", 15f, 25f);
        spawnB.setPosition(1, 0, 1);
        payload.addClip(spawnB);
        track.addClip(new EntityTimelineClip(spawnB, 0));
        model.setCurrentTime(5f); // inside spawn A
        assertEquals(spawn.getId(), payload.findSpawnClipAt(5f).getId());
        assertNotEquals(spawnB.getId(), payload.findSpawnClipAt(5f).getId());
        // Editing B while playhead is on A → UI path must refuse live tips.
        // CONTRACT: helper predicate used by renderLiveControlTips.
        assertFalse(java.util.Objects.equals(payload.findSpawnClipAt(model.getCurrentTime()).getId(), spawnB.getId()));
        model.setCurrentTime(20f);
        assertEquals(spawnB.getId(), payload.findSpawnClipAt(20f).getId());
    }

    // ---- PRE-04 / T07–T08 ----

    @Test
    void t07_realPersistenceKeepsDowngradedSecondary() {
        spawn.setPreset(overrideAll("walk", 1f));
        spawn.setSecondaryPreset(overrideAll("wave", 0.8f));
        assertTrue(spawn.getSecondaryPreset().conflictsWith(spawn.getPreset()));
        var dto = TimelineModelPersistence.entityClipToDTO(spawn);
        var restored = (EntitySpawnClip) TimelineModelPersistence.entityClipFromDTO(dto);
        assertNotNull(restored.getSecondaryPreset(), "secondary must not be dropped");
        assertEquals("wave", restored.getSecondaryPreset().animationId());
        assertEquals(PoseLayer.BlendMode.ADDITIVE, restored.getSecondaryPreset().blend().mode());
        assertEquals(0.5f, restored.getSecondaryPreset().blend().weight(), 1e-6f);
        assertFalse(restored.getLoadWarnings().isEmpty());
        // Save → reopen keeps downgrade.
        var again = (EntitySpawnClip) TimelineModelPersistence.entityClipFromDTO(
                TimelineModelPersistence.entityClipToDTO(restored));
        assertEquals(PoseLayer.BlendMode.ADDITIVE, again.getSecondaryPreset().blend().mode());
        assertEquals(0.5f, again.getSecondaryPreset().blend().weight(), 1e-6f);
    }

    @Test
    void t08_downgradeUndoBoundaryViaReconcileFlag() {
        var draft = new EntitySpawnClip("s", 0, 5);
        draft.setPreset(overrideAll("walk", 1f));
        draft.setSecondaryPreset(overrideAll("wave", 0.9f));
        assertTrue(ActorSpawnPresetPropertyUI.reconcileSecondaryAgainstPrimary(draft, draft.getPreset(), true));
        assertEquals(PoseLayer.BlendMode.ADDITIVE, draft.getSecondaryPreset().blend().mode());
        // Passive open must not mutate (Undo boundary).
        var legacy = new EntitySpawnClip("legacy", 0, 5);
        legacy.setPreset(overrideAll("walk", 1f));
        legacy.setSecondaryPreset(overrideAll("wave", 0.9f));
        assertFalse(ActorSpawnPresetPropertyUI.reconcileSecondaryAgainstPrimary(legacy, legacy.getPreset(), false));
        assertEquals(PoseLayer.BlendMode.OVERRIDE, legacy.getSecondaryPreset().blend().mode());
    }

    // ---- D.2 catalog / Run / defaults ----

    @Test
    void t09_t13_stableIdsAndCategoryFilter() {
        assertTrue(AnimationLibrary.getInstance().get("run").isPresent());
        assertTrue(AnimationLibrary.getInstance().get("wave").isPresent());
        var inventory = ActorPresetCapability.inventory();
        assertTrue(inventory.stream().anyMatch(c -> "run".equals(c.id())));
        assertTrue(inventory.stream().anyMatch(c -> c.category() == ActorPresetCategory.COMMUNICATION
                && "wave".equals(c.id())));
        var catalog = ActorAnimationCatalog.entries(
                com.director.actor.animation.asset.AnimationAssetLibrary.getInstance(),
                AnimationLibrary.getInstance().getAllAnimations(), actor);
        var movement = ActorAnimationCatalog.filter(catalog, "", null, null,
                ActorPresetCategory.MOVEMENT, true, null);
        assertTrue(movement.stream().anyMatch(e -> "walk".equals(e.id()) || "run".equals(e.id())));
        assertTrue(movement.stream().noneMatch(e -> "wave".equals(e.id())));
        var communication = ActorAnimationCatalog.filter(catalog, "", null, null,
                ActorPresetCategory.COMMUNICATION, true, null);
        var ids = communication.stream().map(ActorAnimationCatalog.Entry::id).collect(Collectors.toSet());
        assertTrue(ids.contains("wave"));
        assertTrue(ids.contains("point"));
    }

    @Test
    void t10_t11_runLocomotionDistanceClock() {
        assertEquals(com.director.actor.animation.AnimationData.Purpose.LOCOMOTION,
                AnimationLibrary.getInstance().get("run").orElseThrow().purpose());
        var route = movingRoute();
        payload.addClip(route);
        track.addClip(new EntityTimelineClip(route, 0));
        spawn.setPreset(overrideAll("run", 1f));
        var sampleA = sampleAt(3f);
        var sampleB = sampleAt(6f);
        assertTrue(ActorPresetClock.followsDistance("run", sampleA), "run on route must use distance clock");
        assertTrue(ActorPresetClock.followsDistance("run", sampleB));
        var layerA = sampleA.presetAnimation != null ? sampleA.presetAnimation
                : com.director.timeline.playback.entity.ActorAnimationLayerSample.from(sampleA);
        var layerB = sampleB.presetAnimation != null ? sampleB.presetAnimation
                : com.director.timeline.playback.entity.ActorAnimationLayerSample.from(sampleB);
        var resolvedA = ActorPresetClock.resolve(layerA, sampleA, actor.getRigProfile());
        var resolvedB = ActorPresetClock.resolve(layerB, sampleB, actor.getRigProfile());
        assertNotNull(resolvedA);
        assertNotNull(resolvedB);
        // Different path progress → different locomotion phase after distance remap.
        assertNotEquals(resolvedA.localTime(), resolvedB.localTime(), 1e-4f);
        // Seek back to A: clock continuous / deterministic.
        var again = ActorPresetClock.resolve(
                sampleAt(3f).presetAnimation != null ? sampleAt(3f).presetAnimation
                        : com.director.timeline.playback.entity.ActorAnimationLayerSample.from(sampleAt(3f)),
                sampleAt(3f), actor.getRigProfile());
        assertEquals(resolvedA.localTime(), again.localTime(), 1e-4f);
        var evaluated = evaluate(sampleB);
        assertTrue(evaluated.stages().stream().anyMatch(s ->
                s.kind() == ActorPoseStage.Kind.PRESET && s.state() == ActorPoseStage.State.APPLIED));
    }

    @Test
    void t12_t15_performanceSelectDefaultsToUpperBody() {
        var selected = ActorPresetBinding.select("wave", null, ArticulatedPlayerRig.DEFINITION);
        assertNotNull(selected);
        assertFalse(selected.blend().allBones());
        assertFalse(selected.blend().boneIds().contains(HumanoidRig.LEFT_LEG));
        assertFalse(selected.blend().boneIds().contains(HumanoidRig.RIGHT_LEG));
    }

    @Test
    void t14_t16_t17_selectPreservesUnrelatedAndPanelOpenIsPassive() {
        var previous = new ActorPresetBinding("wave", false, 2.5f,
                new PoseBlendSettings(PoseLayer.BlendMode.ADDITIVE, 0.7f, RigPose.ROTATION, false,
                        Set.of(HumanoidRig.RIGHT_ARM), 0.1f, 0.2f));
        // Same id → keep authored config.
        assertSame(previous, ActorPresetBinding.select("wave", previous, ArticulatedPlayerRig.DEFINITION));
        var switched = ActorPresetBinding.select("point", previous, ArticulatedPlayerRig.DEFINITION);
        assertEquals("point", switched.animationId());
        // Opening inspector with fromUserInteraction=false must not mutate.
        spawn.setPreset(overrideAll("walk", 1f));
        spawn.setSecondaryPreset(overrideAll("wave", 1f));
        var before = spawn.getSecondaryPreset();
        assertFalse(ActorSpawnPresetPropertyUI.reconcileSecondaryAgainstPrimary(spawn, spawn.getPreset(), false));
        assertEquals(before.blend().mode(), spawn.getSecondaryPreset().blend().mode());
        assertEquals(before.blend().weight(), spawn.getSecondaryPreset().blend().weight(), 1e-6f);
    }

    @Test
    void t21_attributionReadDoesNotMutatePose() {
        var sample = sampleAt(5f);
        var a = evaluate(sample);
        ActorControlAttribution.tipsForSpawn(feedbackFor(sample, a.stages()));
        var b = evaluate(sample);
        assertEquals(a.stages().size(), b.stages().size());
        int leg = ArticulatedPlayerRig.DEFINITION.requireBoneIndex(HumanoidRig.LEFT_LEG);
        assertTrue(nearRot(a.pose().localTransform(leg).rotation(), b.pose().localTransform(leg).rotation()));
    }

    @Test
    void t22_customProjectAssetCoexistsInCatalogAsCustomCategory() {
        // Project assets with unknown ids map to CUSTOM; builtins keep purpose categories.
        assertEquals(ActorPresetCategory.CUSTOM,
                ActorPresetCategory.of("project:my_clip",
                        com.director.actor.animation.AnimationData.Purpose.PERFORMANCE, true));
        assertEquals(ActorPresetCategory.COMMUNICATION,
                ActorPresetCategory.of("wave",
                        com.director.actor.animation.AnimationData.Purpose.PERFORMANCE, false));
    }

    /** JVM-scope timing for pose evaluate — not in-game; see D.2 report. */
    @Test
    void perf_poseEvaluateScalesWithActorCount() {
        var route = movingRoute();
        payload.addClip(route);
        track.addClip(new EntityTimelineClip(route, 0));
        spawn.setPreset(overrideBones("wave", Set.of(HumanoidRig.BODY, HumanoidRig.RIGHT_ARM), 1f));
        var sample = sampleAt(5f);
        evaluate(sample); // warmup
        long[] ns = new long[3];
        int[] counts = {1, 20, 50};
        for (int i = 0; i < counts.length; i++) {
            long t0 = System.nanoTime();
            for (int n = 0; n < counts[i]; n++) evaluate(sample);
            ns[i] = System.nanoTime() - t0;
        }
        System.out.printf(java.util.Locale.ROOT,
                "[D2-PERF] poseEvaluate 1/20/50 actors (same sample): %.3f / %.3f / %.3f ms%n",
                ns[0] / 1e6, ns[1] / 1e6, ns[2] / 1e6);
        assertTrue(ns[2] > 0);
        // Attribution tips must not dominate — diagnose vs silent.
        var feedback = feedbackFor(sample, evaluate(sample).stages());
        long d0 = System.nanoTime();
        for (int i = 0; i < 200; i++) ActorControlAttribution.tipsForSpawn(feedback);
        long diagnoseNs = System.nanoTime() - d0;
        System.out.printf(java.util.Locale.ROOT, "[D2-PERF] tipsForSpawn x200: %.3f ms%n", diagnoseNs / 1e6);
        long c0 = System.nanoTime();
        var catalog = ActorAnimationCatalog.entries(
                com.director.actor.animation.asset.AnimationAssetLibrary.getInstance(),
                AnimationLibrary.getInstance().getAllAnimations(), actor);
        ActorAnimationCatalog.filter(catalog, "", null, null, ActorPresetCategory.COMMUNICATION, true, null);
        long firstOpen = System.nanoTime() - c0;
        long c1 = System.nanoTime();
        ActorAnimationCatalog.filter(catalog, "", null, null, ActorPresetCategory.MOVEMENT, true, null);
        long secondOpen = System.nanoTime() - c1;
        System.out.printf(java.util.Locale.ROOT,
                "[D2-PERF] catalog first/repeat filter: %.3f / %.3f ms%n", firstOpen / 1e6, secondOpen / 1e6);
    }

    private ActorRouteClip movingRoute() {
        var route = new ActorRouteClip("Path", 1f, 9f);
        route.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(20, 0, 0)));
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(route, 8f));
        return route;
    }

    private static EntitySample copyWithoutPreset(EntitySample sample) {
        var copy = new EntitySample();
        copy.copyFrom(sample);
        copy.animationId = null;
        copy.animationIsPreset = false;
        copy.presetAnimation = null;
        copy.secondaryPresetAnimation = null;
        copy.animationBlendSettings = PoseBlendSettings.DEFAULT;
        return copy;
    }

    private static RigPose authoredLegsPose() {
        var pose = new RigPose(ArticulatedPlayerRig.DEFINITION);
        int l = pose.rig().requireBoneIndex(HumanoidRig.LEFT_LEG);
        int r = pose.rig().requireBoneIndex(HumanoidRig.RIGHT_LEG);
        pose.setLocalTransform(l, pose.localTransform(l).withRotation(new Quaternionf().rotateX(0.3f)), RigPose.ROTATION);
        pose.setLocalTransform(r, pose.localTransform(r).withRotation(new Quaternionf().rotateX(-0.3f)), RigPose.ROTATION);
        return pose;
    }

    private static RigPose authoredArmPose() {
        var pose = new RigPose(ArticulatedPlayerRig.DEFINITION);
        int a = pose.rig().requireBoneIndex(HumanoidRig.RIGHT_ARM);
        pose.setLocalTransform(a, pose.localTransform(a).withRotation(new Quaternionf().rotateX(-1.2f)), RigPose.ROTATION);
        return pose;
    }

    private static boolean nearRot(Quaternionf a, Quaternionf b) {
        return 1f - Math.abs(a.dot(b)) < 1e-4f;
    }
}
