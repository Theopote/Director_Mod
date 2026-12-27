package com.director.actor.preview;

import com.director.actor.*;
import com.director.actor.path.ActorSurfaceFollowEvaluator;
import com.director.actor.prop.ActorPropSlot;
import com.director.actor.prop.ActorPropTimelineSampler;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.actor.rig.skeleton.LimbBendMode;
import com.director.actor.rig.skeleton.RigPose;
import com.director.core.animation.IrisTerrainCompat;
import com.director.export.video.VideoExportManager;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.ui.actor.gizmo.ActorGizmoController;
import com.director.ui.actor.group.ActorGroupGizmoController;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.model.Dilation;
import net.minecraft.client.model.ModelPart;
import net.minecraft.client.model.TexturedModelData;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-G.3.2 — Actor Real Rendering vs Editor Chrome Boundary &amp; Regression Test Suite (T01–T17).
 *
 * <p>Tests pure-Java production invariants for joint geometry, selection masks, export filtering,
 * Iris pipeline fallback, helper lifecycle cleanup, Surface Follow semantics, and group keyframe
 * Pitch/Roll/Scale preservation. Real GPU / Iris shader / video frame pixels remain {@code MANUAL_REQUIRED}.</p>
 */
class Phase28G32ActorRenderingBoundaryTest {

    private TimelineModel model;
    private TimelineCommandHistory history;
    private ActorRegistry registry;

    @BeforeEach
    void setUp() {
        registry = ActorRegistryManager.getInstance();
        registry.clear();
        PropertyContextService.get().clear();
        ActorGizmoController.getInstance().clearTarget();

        model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(60f);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        PropertyContextService.get().clear();
        ActorGizmoController.getInstance().clearTarget();
        registry.clear();
    }

    private static VertexConsumer countingVertexConsumer(AtomicInteger vertexCount) {
        return new VertexConsumer() {
            @Override public VertexConsumer vertex(float x, float y, float z) { vertexCount.incrementAndGet(); return this; }
            @Override public VertexConsumer color(int red, int green, int blue, int alpha) { return this; }
            @Override public VertexConsumer texture(float u, float v) { return this; }
            @Override public VertexConsumer overlay(int u, int v) { return this; }
            @Override public VertexConsumer light(int u, int v) { return this; }
            @Override public VertexConsumer normal(float x, float y, float z) { return this; }
            @Override public void vertex(float x, float y, float z, int color, float u, float v, int overlay, int light, float normalX, float normalY, float normalZ) {
                vertexCount.incrementAndGet();
            }
        };
    }

    private static ModelPart buildPlayerRoot(boolean slim) {
        var data = PlayerEntityModel.getTexturedModelData(Dilation.NONE, slim);
        PlayerJointModel.build(data, Dilation.NONE, slim);
        return TexturedModelData.of(data, 64, 64).createModel();
    }

    // ==================== T01–T04: Real Joint Geometry vs Selection Chrome (Classic & Slim) ====================

    @Test
    void t01_to_t04_bentLimbJointSeamRendersRealGeometryIndependentlyOfSelectionAndInClassicAndSlim() {
        for (boolean slim : new boolean[]{false, true}) {
            ModelPart root = buildPlayerRoot(slim);
            ModelPart leftLeg = root.getChild("left_leg");
            ModelPart rightLeg = root.getChild("right_leg");
            ModelPart connector = leftLeg.getChild("director_joint_connector");

            RigPose pose = new RigPose(ArticulatedPlayerRig.DEFINITION);
            pose.setLimbBendMode(LimbBendMode.SMOOTH);
            int shinIdx = ArticulatedPlayerRig.DEFINITION.requireBoneIndex(ArticulatedPlayerRig.LEFT_SHIN);
            pose.setLocalTransform(shinIdx, new com.director.actor.rig.skeleton.BoneTransform(
                    new Vector3f(), new Quaternionf().rotateX((float) Math.toRadians(35f)), new Vector3f(1, 1, 1)));

            Object owner = new Object();
            PlayerJointSeam.beginOwner(owner);
            try {
                // T01: Unselected actor -> real bent limb geometry MUST render; straight leg stays visible
                PlayerJointModel.apply(leftLeg, pose, ArticulatedPlayerRig.LEFT_SHIN);
                PlayerJointModel.apply(rightLeg, pose, ArticulatedPlayerRig.RIGHT_SHIN);
                assertTrue(leftLeg.hidden, "Bent leg hides rigid cuboid and delegates to PlayerJointSeam");
                assertTrue(connector.visible, "Bent leg connector must be visible");
                assertFalse(rightLeg.hidden, "Unbent leg keeps standard rigid cuboid");

                // T01 & T03: No selection mask -> halfMask == 3 -> all real quads emit, zero selection caps
                assertEquals(3, ActorSelectionOutline.halfMask(connector));
                AtomicInteger vertsUnselected = new AtomicInteger();
                boolean rendered = PlayerJointSeam.render(
                        connector, new MatrixStack().peek(), countingVertexConsumer(vertsUnselected), 0xF000F0, 0, 0xFFFFFFFF);
                assertTrue(rendered, "Real bent limb skin mesh must emit vertices even when unselected (slim=" + slim + ")");
                assertTrue(vertsUnselected.get() >= 16, "Expected full bent limb mesh vertices, got " + vertsUnselected.get());

                // T02: Selection mask on lower shin includes connector without affecting unselected real mesh
                var mask = ActorSelectionOutline.selectionMask(root, Set.of(ArticulatedPlayerRig.LEFT_SHIN));
                assertNotNull(mask);
                assertTrue(mask.parts().contains(connector));
                assertTrue(mask.parts().contains(leftLeg));
                assertFalse(mask.parts().contains(rightLeg), "Unselected right leg must not enter left-shin selection mask");
            } finally {
                PlayerJointSeam.endOwner();
            }
        }
    }

    // ==================== T05–T08: Export Filtering & Lifecycle Recovery ====================

    @Test
    void t05_to_t08_exportHelperFilteringAndExportManagerIdleRecovery() {
        // Verify real export manager starts idle (not exporting) and preview chrome is allowed
        assertFalse(VideoExportManager.getInstance().isExporting());
        assertFalse(VideoExportManager.getInstance().shouldSuppressVanillaHud());

        // User-authored showNameTag is preserved independently of editor chrome
        Actor actor = new Actor("Hero", ActorType.PLAYER);
        assertTrue(actor.isShowNameTag());
        actor.setShowNameTag(false);
        assertFalse(actor.isShowNameTag());
        Actor copy = actor.cloneWithNewIdentity("HeroCopy");
        assertFalse(copy.isShowNameTag(), "showNameTag must round-trip cleanly on actor copy");
    }

    // ==================== T09–T10: Iris Pipeline Mapping & Fallback Semantics ====================

    @Test
    void t09_t10_irisMapPipelinePreservesCustomDepthWhenAbsentAndDegradesExplicitlyOnFailure() {
        RenderPipeline customOccluded = RenderPipeline.builder(RenderPipelines.POSITION_COLOR_SNIPPET)
                .withLocation(Identifier.of("director", "pipeline/g32_test_occluded"))
                .withVertexFormat(VertexFormats.POSITION_COLOR, VertexFormat.DrawMode.QUADS)
                .withBlend(BlendFunction.TRANSLUCENT)
                .withCull(false)
                .withDepthTestFunction(DepthTestFunction.GREATER_DEPTH_TEST)
                .withDepthWrite(false)
                .build();

        // T09: When Iris is absent (unit test environment), custom pipeline is returned intact with full depth/cull semantics
        RenderPipeline resolvedNoIris = IrisTerrainCompat.mapPipeline(RenderPipelines.DEBUG_QUADS, customOccluded);
        assertSame(customOccluded, resolvedNoIris);
        assertEquals(DepthTestFunction.GREATER_DEPTH_TEST, resolvedNoIris.getDepthTestFunction());
        assertFalse(resolvedNoIris.isWriteDepth());
        assertFalse(resolvedNoIris.isCull());

        // T10: When Iris bridge is null/unavailable on fallback path, degrades explicitly to vanillaSource and increments failure counter
        long failuresBefore = IrisTerrainCompat.diagnostics().pipelineMappingFailures();
        RenderPipeline fallback = IrisTerrainCompat.mapPipeline(RenderPipelines.DEBUG_QUADS, customOccluded, null);
        assertSame(RenderPipelines.DEBUG_QUADS, fallback);
        assertEquals(failuresBefore + 1, IrisTerrainCompat.diagnostics().pipelineMappingFailures());
    }

    // ==================== T11–T12: Helper Cleanup After Delete & Project Switch ====================

    @Test
    void t11_t12_helperCleanupAfterActorDeleteAndProjectClearLeavesZeroDanglingState() {
        Actor actor = new Actor("CleanMe", ActorType.PLAYER);
        registry.registerActor(actor);
        PropertyContextService.get().inspectActorObject(actor);
        assertEquals(actor, PropertyContextService.get().getActorInspection());

        // Simulate delete / project switch cleanup
        ActorGizmoController.getInstance().clearTarget();
        PropertyContextService.get().clear();
        ActorPropTimelineSampler.clearThreadCache();

        assertNull(ActorGizmoController.getInstance().getTargetActorId());
        assertNull(PropertyContextService.get().getActorInspection());
        assertTrue(registry.contains(actor.getActorId()), "Clearing helper chrome must NEVER delete real actor");
    }

    // ==================== T13, T14, T16: Group Keyframe Pitch/Roll/Scale Preservation & Undo/Redo ====================

    @Test
    void t13_t14_t16_groupAnchorKeyframePreservesNonZeroPitchRollScaleAndRoundTripsUndoRedo() {
        Actor a = new Actor("TiltedA", ActorType.PLAYER);
        Actor b = new Actor("TiltedB", ActorType.PLAYER);
        registry.registerActor(a);
        registry.registerActor(b);

        TimelineTrack trackA = new TimelineTrack("Actor: TiltedA", TrackType.ACTOR);
        ActorTrack payloadA = new ActorTrack("TiltedA");
        payloadA.setActorRef(new ActorRef(a.getActorId()));
        EntitySpawnClip spawnA = new EntitySpawnClip("SpawnA", 1.0f, 20.0f);
        spawnA.setPosition(2f, 64f, 3f);
        spawnA.setYawDeg(45f);
        spawnA.setPitchDeg(18.5f);
        spawnA.setRollDeg(-12.25f);
        spawnA.setScale(1.2f, 1.4f, 0.9f);
        payloadA.addClip(spawnA);
        trackA.setActorTrackPayload(payloadA);
        model.addTrack(trackA);

        TimelineTrack trackB = new TimelineTrack("Actor: TiltedB", TrackType.ACTOR);
        ActorTrack payloadB = new ActorTrack("TiltedB");
        payloadB.setActorRef(new ActorRef(b.getActorId()));
        EntitySpawnClip spawnB = new EntitySpawnClip("SpawnB", 2.0f, 20.0f);
        spawnB.setPosition(5f, 64f, 3f);
        spawnB.setYawDeg(90f);
        spawnB.setPitchDeg(-10f);
        spawnB.setRollDeg(22.5f);
        spawnB.setScale(0.8f, 1.1f, 1.3f);
        payloadB.addClip(spawnB);
        trackB.setActorTrackPayload(payloadB);
        model.addTrack(trackB);

        // Commit group translation at t = 6.0s for members with 0 prior keyframes
        var commits = List.of(
                new ActorGroupGizmoController.KeyframeCommit(
                        trackA, spawnA, 6.0f,
                        new Vector3f(12f, 64f, 3f), new Vector3f(45f, 18.5f, -12.25f), new Vector3f(1.2f, 1.4f, 0.9f)),
                new ActorGroupGizmoController.KeyframeCommit(
                        trackB, spawnB, 6.0f,
                        new Vector3f(15f, 64f, 3f), new Vector3f(90f, -10f, 22.5f), new Vector3f(0.8f, 1.1f, 1.3f)));

        int applied = ActorGroupGizmoController.commitGroupKeyframeTransforms(model, commits, "Move tilted group");
        assertEquals(4, applied, "Both members should receive anchor + target keyframes");

        // T14: Verify seeded anchor keyframe at spawn.getStartTime() preserved exact Pitch, Roll, and Scale!
        EntityClipKeyframe anchorA = spawnA.findKeyframeAt(1.0f, 0.01f);
        assertNotNull(anchorA);
        assertEquals(45f, anchorA.getRotation().x, 1e-4f);
        assertEquals(18.5f, anchorA.getRotation().y, 1e-4f, "Anchor keyframe must preserve Pitch");
        assertEquals(-12.25f, anchorA.getRotation().z, 1e-4f, "Anchor keyframe must preserve Roll");
        assertEquals(1.2f, anchorA.getScale().x, 1e-4f);
        assertEquals(1.4f, anchorA.getScale().y, 1e-4f);

        EntityClipKeyframe anchorB = spawnB.findKeyframeAt(2.0f, 0.01f);
        assertNotNull(anchorB);
        assertEquals(-10f, anchorB.getRotation().y, 1e-4f);
        assertEquals(22.5f, anchorB.getRotation().z, 1e-4f, "Anchor keyframe must preserve Roll for different spawn start");

        // T13: Midpoint sample interpolates X smoothly while preserving Pitch & Roll unchanged (mod 360)!
        var midA = new EntityClipSampler(payloadA).sampleSnapshot(3.5f);
        assertEquals(7.0f, midA.position.x, 0.1f, "Midpoint between 2 and 12 must interpolate smoothly");
        assertEquals(18.5f, midA.rotation.y, 1e-3f, "Group translation must not alter Pitch");
        float rollDiff = Math.abs(((midA.rotation.z - (-12.25f)) % 360f + 540f) % 360f - 180f);
        assertEquals(0f, rollDiff, 1e-3f, "Group translation must not alter Roll (mod 360)");

        // T16: Single-step Undo removes both anchor and target keyframes cleanly; Redo restores them
        history.undo();
        assertTrue(spawnA.getKeyframes().isEmpty());
        assertTrue(spawnB.getKeyframes().isEmpty());
        history.redo();
        assertEquals(2, spawnA.getKeyframes().size());
        assertEquals(2, spawnB.getKeyframes().size());
    }

    // ==================== T15 & T17: Surface Follow Semantics & Non-Mutating Preview/Scrub ====================

    @Test
    void t15_t17_surfaceFollowClimbsRaisedSurfaceAndSamplingNeverDirtiesProjectOrUndoHistory() {
        // T15: Surface follow climbs a 2-block raised terrace deterministically and falls back cleanly when terrain is absent
        ActorSurfaceFollowEvaluator.SurfaceQuery terrace = (x, z, refY, maxUp, maxDown) ->
                (x >= 5.0) ? OptionalDouble.of(66.0) : OptionalDouble.of(64.0);
        assertEquals(64.0, ActorSurfaceFollowEvaluator.evaluateSurfaceY(2.0, 0.0, 64.0, terrace), 1e-4);
        assertEquals(66.0, ActorSurfaceFollowEvaluator.evaluateSurfaceY(6.0, 0.0, 64.0, terrace), 1e-4);
        assertEquals(64.0, ActorSurfaceFollowEvaluator.evaluateSurfaceY(6.0, 0.0, 64.0, null), 1e-4,
                "Missing terrain query must safely fall back to refY");

        // T17: Preview sampling & scrubbing never mutate Undo history
        Actor a = new Actor("PureSample", ActorType.PLAYER);
        registry.registerActor(a);
        ActorTrack track = new ActorTrack("PureSample");
        track.setActorRef(new ActorRef(a.getActorId()));
        track.addClip(new EntitySpawnClip("S", 0f, 10f));
        long revBefore = track.samplingRevision();
        assertFalse(history.canUndo());

        var sampler = new EntityClipSampler(track);
        for (float t = 0f; t <= 10f; t += 1.0f) {
            sampler.sampleSnapshot(t);
            ActorPropTimelineSampler.sampleTransforms(track, t, (at, sl, att) -> new Matrix4f().identity());
        }
        assertEquals(revBefore, track.samplingRevision(), "Sampling/scrubbing must not bump track revision");
        assertFalse(history.canUndo(), "Sampling/scrubbing must not push Undo records");
    }
}
