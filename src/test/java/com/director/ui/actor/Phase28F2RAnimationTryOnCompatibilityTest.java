package com.director.ui.actor;

import com.director.actor.Actor;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.animation.asset.InterpolationMode;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.rig.skeleton.*;
import com.director.actor.runtime.ActorEditorOverrides;
import com.director.actor.runtime.ActorRuntimeController;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.ui.actor.pose.ActorAnimationTryOnSession;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-F.2-R regression suite for animation try-on startup validation, unified bone-ID pose
 * mapping (rotation/translation/scale/authoredChannels/limbBendMode across multiple sample times),
 * same-ID/different-layout custom rigs, and complete try-on lifecycle termination.
 */
class Phase28F2RAnimationTryOnCompatibilityTest {

    private TimelineModel model;
    private AtomicLong clockNanos;
    private ActorAnimationTryOnSession tryOn;

    @BeforeEach
    void setUp() {
        ActorRegistryManager.getInstance().clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        CustomRigLibrary.getEditorInstance().clear();
        ActorRuntimeController.getInstance().setExportSessionActive(false, false);
        ActorEditorOverrides.install(new UiActorEditorOverrideProvider());

        model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(20f);
        model.setCurrentTime(1.0f);
        clockNanos = new AtomicLong(1_000_000_000L);
        tryOn = ActorAnimationTryOnSession.withClock(clockNanos::get);
    }

    @AfterEach
    void tearDown() {
        tryOn.stop();
        ActorAnimationTryOnSession.getInstance().stop();
        ActorRuntimeController.getInstance().setExportSessionActive(false, false);
        CustomRigLibrary.getEditorInstance().clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        ActorRegistryManager.getInstance().clear();
    }

    private AnimationAsset createKeyframedAsset(String id, RigDefinition rig) {
        var asset = new AnimationAsset(id, id, rig, 2.0f, AnimationLoopMode.LOOP);
        // Keyframe head rotation + translation + scale at t=0 and t=1.0
        var head = asset.getOrCreateBoneTrack("head");
        head.rotation().put(0.0f, new Quaternionf().rotateY(0.25f), InterpolationMode.LINEAR);
        head.rotation().put(1.0f, new Quaternionf().rotateY(0.85f), InterpolationMode.LINEAR);
        head.translation().put(0.0f, new Vector3f(0.1f, 0.2f, 0.3f), InterpolationMode.LINEAR);
        head.translation().put(1.0f, new Vector3f(0.4f, 0.5f, 0.6f), InterpolationMode.LINEAR);
        head.scale().put(0.0f, new Vector3f(1.1f, 1.2f, 1.3f), InterpolationMode.LINEAR);
        head.scale().put(1.0f, new Vector3f(1.4f, 1.5f, 1.6f), InterpolationMode.LINEAR);

        // Keyframe left_leg rotation only (to verify authoredChannels selectivity)
        if (rig.findBoneIndex("left_leg") >= 0) {
            var leg = asset.getOrCreateBoneTrack("left_leg");
            leg.rotation().put(0.0f, new Quaternionf().rotateX(0.3f), InterpolationMode.LINEAR);
            leg.rotation().put(1.0f, new Quaternionf().rotateX(-0.3f), InterpolationMode.LINEAR);
        }
        // Keyframe player-only forearm bone when present (to verify source-only bones are safely ignored)
        if (rig.findBoneIndex("right_forearm") >= 0) {
            var forearm = asset.getOrCreateBoneTrack("right_forearm");
            forearm.rotation().put(0.0f, new Quaternionf().rotateX(-0.9f), InterpolationMode.LINEAR);
        }
        AnimationAssetLibrary.getEditorInstance().register(asset);
        return asset;
    }

    private static void assertVec3Near(Vector3f expected, Vector3f actual, float eps) {
        assertEquals(expected.x, actual.x, eps);
        assertEquals(expected.y, actual.y, eps);
        assertEquals(expected.z, actual.z, eps);
    }

    private static void assertQuatNear(Quaternionf expected, Quaternionf actual, float eps) {
        float dot = Math.abs(expected.x * actual.x + expected.y * actual.y
                + expected.z * actual.z + expected.w * actual.w);
        assertTrue(dot > 1.0f - eps, "Quaternion mismatch: expected=" + expected + ", actual=" + actual);
    }

    // ==================== Cross-rig matrix & transform/channel fidelity ====================

    @Test void scrubbingHoldsFinalPoseAndResumingRestoresLoop() {
        var actor=new Actor("Player",ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(actor);
        var id=actor.getActorId();
        var asset=createKeyframedAsset("test:hold_end",ArticulatedPlayerRig.DEFINITION);
        assertTrue(tryOn.start(model,id,asset.id()));
        clockNanos.addAndGet(5_000_000_000L);
        tryOn.transport(1,true);
        assertEquals(1f,tryOn.cursor(asset.duration()));
        tryOn.transport(1,false);
        tryOn.seek(asset.duration());
        assertTrue(tryOn.paused());
        tryOn.transport(2,true);
        clockNanos.addAndGet(1_000_000_000L);
        assertEquals(asset.duration(),tryOn.cursor(asset.duration()));
        assertEquals(asset.sample(2,AnimationLoopMode.ONCE).localTransform("head").translation(),
                tryOn.previewDraft(id).authoredPose().localTransform("head").translation());
        tryOn.transport(2,false);
        assertEquals(0f,tryOn.cursor(asset.duration()));
        assertEquals(asset.sample(0).localTransform("head").translation(),
                tryOn.previewDraft(id).authoredPose().localTransform("head").translation());
        clockNanos.addAndGet(250_000_000);
        assertEquals(.5f,tryOn.cursor(asset.duration()));
        assertEquals(1f,model.getCurrentTime());
    }

    @Test void changingSpeedPauseAndSeekDoNotMoveTheTimeline() {
        var player=new Actor("P1",ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(player);
        var asset=createKeyframedAsset("test:transport",ArticulatedPlayerRig.DEFINITION);
        assertTrue(tryOn.start(model,player.getActorId(),asset.id()));
        clockNanos.addAndGet(500_000_000);
        tryOn.transport(2,false);
        assertEquals(.5f,tryOn.seconds());
        clockNanos.addAndGet(250_000_000);
        tryOn.transport(2,true);
        clockNanos.addAndGet(5_000_000_000L);
        assertEquals(1f,tryOn.seconds());
        tryOn.seek(.25f);
        tryOn.transport(.5f,false);
        clockNanos.addAndGet(500_000_000);
        assertEquals(.5f,tryOn.seconds());
        assertEquals(1f,model.getCurrentTime());
        tryOn.stop();
        assertEquals(0f,tryOn.seconds());
    }

    @Test
    void playerToPlayerPreservesTransformsChannelsAndZeroCopySameRig() {
        var player = new Actor("P1", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(player);
        var asset = createKeyframedAsset("f2r:player_anim", ArticulatedPlayerRig.DEFINITION);

        assertTrue(tryOn.start(model, player.getActorId(), asset.id()));
        for (float sampleTime : new float[]{0.0f, 0.5f, 1.0f}) {
            clockNanos.set(1_000_000_000L + (long) (sampleTime * 1_000_000_000L));
            var expected = asset.sampleScaled(sampleTime, 1.0f, AnimationLoopMode.LOOP);
            var draft = tryOn.previewDraft(player.getActorId());
            assertNotNull(draft);
            assertSame(ArticulatedPlayerRig.DEFINITION, draft.rig());
            assertSame(ArticulatedPlayerRig.DEFINITION, draft.authoredPose().rig());

            int headIdx = draft.rig().requireBoneIndex("head");
            assertEquals(expected.authoredChannels(headIdx), draft.authoredPose().authoredChannels(headIdx));
            assertQuatNear(expected.localTransform(headIdx).rotation(), draft.authoredPose().localTransform(headIdx).rotation(), 1e-4f);
            assertVec3Near(expected.localTransform(headIdx).translation(), draft.authoredPose().localTransform(headIdx).translation(), 1e-4f);
            assertVec3Near(expected.localTransform(headIdx).scale(), draft.authoredPose().localTransform(headIdx).scale(), 1e-4f);
        }
    }

    @Test
    void playerToVillagerMapsSharedBonesPreservesChannelsAndIgnoresPlayerOnlyJoints() {
        var villager = new Actor("V1", ActorType.VILLAGER);
        ActorRegistryManager.getInstance().registerActor(villager);
        var asset = createKeyframedAsset("f2r:player_for_villager", ArticulatedPlayerRig.DEFINITION);

        assertTrue(tryOn.start(model, villager.getActorId(), asset.id()));
        for (float sampleTime : new float[]{0.0f, 0.5f, 1.0f}) {
            clockNanos.set(1_000_000_000L + (long) (sampleTime * 1_000_000_000L));
            var expected = asset.sampleScaled(sampleTime, 1.0f, AnimationLoopMode.LOOP);
            var draft = tryOn.previewDraft(villager.getActorId());
            assertNotNull(draft);
            assertSame(VillagerRig.DEFINITION, draft.rig());
            assertSame(VillagerRig.DEFINITION, draft.authoredPose().rig());

            int srcHead = ArticulatedPlayerRig.DEFINITION.requireBoneIndex("head");
            int dstHead = VillagerRig.DEFINITION.requireBoneIndex("head");
            assertEquals(RigPose.ALL_CHANNELS, draft.authoredPose().authoredChannels(dstHead));
            assertQuatNear(expected.localTransform(srcHead).rotation(), draft.authoredPose().localTransform(dstHead).rotation(), 1e-4f);
            assertVec3Near(expected.localTransform(srcHead).translation(), draft.authoredPose().localTransform(dstHead).translation(), 1e-4f);
            assertVec3Near(expected.localTransform(srcHead).scale(), draft.authoredPose().localTransform(dstHead).scale(), 1e-4f);

            // left_leg only authored ROTATION -> channels must remain ROTATION only
            int dstLeg = VillagerRig.DEFINITION.requireBoneIndex("left_leg");
            assertEquals(RigPose.ROTATION, draft.authoredPose().authoredChannels(dstLeg));

            // Target-only / unauthored bone (e.g. arms on villager) stays default & unauthored
            int dstArms = VillagerRig.DEFINITION.requireBoneIndex("arms");
            assertFalse(draft.authoredPose().isAuthored(dstArms));
        }
        // Source asset was not mutated
        assertSame(ArticulatedPlayerRig.DEFINITION, asset.rig());
    }

    @Test
    void villagerToPlayerAndPlayerToZombieMapSharedBonesAndLeaveExtraJointsDefault() {
        var player = new Actor("P2", ActorType.PLAYER);
        var zombie = new Actor("Z1", ActorType.ZOMBIE);
        ActorRegistryManager.getInstance().registerActor(player);
        ActorRegistryManager.getInstance().registerActor(zombie);

        // VILLAGER -> PLAYER
        var villagerAsset = createKeyframedAsset("f2r:villager_anim", VillagerRig.DEFINITION);
        assertTrue(tryOn.start(model, player.getActorId(), villagerAsset.id()));
        clockNanos.set(1_500_000_000L);
        var playerDraft = tryOn.previewDraft(player.getActorId());
        assertNotNull(playerDraft);
        assertSame(ArticulatedPlayerRig.DEFINITION, playerDraft.authoredPose().rig());
        int pHead = ArticulatedPlayerRig.DEFINITION.requireBoneIndex("head");
        assertTrue(playerDraft.authoredPose().isAuthored(pHead));
        int pForearm = ArticulatedPlayerRig.DEFINITION.requireBoneIndex("right_forearm");
        assertFalse(playerDraft.authoredPose().isAuthored(pForearm), "Target-only joint must remain default");
        tryOn.stop();

        // PLAYER -> ZOMBIE
        var playerAsset = createKeyframedAsset("f2r:player_for_zombie", ArticulatedPlayerRig.DEFINITION);
        assertTrue(tryOn.start(model, zombie.getActorId(), playerAsset.id()));
        clockNanos.set(1_500_000_000L);
        var zombieDraft = tryOn.previewDraft(zombie.getActorId());
        assertNotNull(zombieDraft);
        assertSame(HumanoidRig.DEFINITION, zombieDraft.authoredPose().rig());
        int zHead = HumanoidRig.DEFINITION.requireBoneIndex("head");
        int zLeg = HumanoidRig.DEFINITION.requireBoneIndex("left_leg");
        assertEquals(RigPose.ALL_CHANNELS, zombieDraft.authoredPose().authoredChannels(zHead));
        assertEquals(RigPose.ROTATION, zombieDraft.authoredPose().authoredChannels(zLeg));
    }

    @Test
    void playerToCowAndInvalidInputsRejectedUpFrontAtStart() {
        var cow = new Actor("Cow1", ActorType.COW);
        var unboundCustom = new Actor("CustomUnbound", ActorType.CUSTOM);
        var player = new Actor("P3", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(cow);
        ActorRegistryManager.getInstance().registerActor(unboundCustom);
        ActorRegistryManager.getInstance().registerActor(player);

        var playerAsset = createKeyframedAsset("f2r:player_only", ArticulatedPlayerRig.DEFINITION);
        long revBefore = model.getEditRevision();

        // Incompatible family: PLAYER -> COW
        assertFalse(tryOn.start(model, cow.getActorId(), playerAsset.id()));
        assertFalse(tryOn.isActive());

        // Non-existent actor
        assertFalse(tryOn.start(model, UUID.randomUUID(), playerAsset.id()));
        assertFalse(tryOn.isActive());

        // Non-existent animation
        assertFalse(tryOn.start(model, player.getActorId(), "f2r:does_not_exist"));
        assertFalse(tryOn.isActive());

        // Unbound CUSTOM actor (no customRigId)
        assertFalse(tryOn.start(model, unboundCustom.getActorId(), playerAsset.id()));
        assertFalse(tryOn.isActive());

        assertEquals(revBefore, model.getEditRevision());
    }

    // ==================== Same rig ID, different layout & limbBendMode ====================

    @Test
    void promoteByBoneIdHandlesSameIdDifferentLayoutAndDistinctSameLayoutInstances() {
        var fullCaps = new BoneCapabilities(true, true, true);
        var rigA = new RigDefinition("custom:shared_id", "Rig A", List.of(
                new BoneDefinition("root", "Root", -1, new BoneTransform(new Vector3f(), new Quaternionf(), new Vector3f(1, 1, 1)), fullCaps),
                new BoneDefinition("head", "Head", 0, new BoneTransform(new Vector3f(0, 1, 0), new Quaternionf(), new Vector3f(1, 1, 1)), fullCaps),
                new BoneDefinition("tail", "Tail", 0, new BoneTransform(new Vector3f(0, 0, 1), new Quaternionf(), new Vector3f(1, 1, 1)), fullCaps)
        ));
        // Same ID ("custom:shared_id"), DIFFERENT layout (extra bone "wing", no "tail")
        var rigB = new RigDefinition("custom:shared_id", "Rig B", List.of(
                new BoneDefinition("root", "Root", -1, new BoneTransform(new Vector3f(), new Quaternionf(), new Vector3f(1, 1, 1)), fullCaps),
                new BoneDefinition("head", "Head", 0, new BoneTransform(new Vector3f(0, 1, 0), new Quaternionf(), new Vector3f(1, 1, 1)), fullCaps),
                new BoneDefinition("wing", "Wing", 0, new BoneTransform(new Vector3f(1, 0, 0), new Quaternionf(), new Vector3f(1, 1, 1)), fullCaps)
        ));
        // Distinct instance with IDENTICAL layout to rigA
        var rigAClone = new RigDefinition("custom:shared_id", "Rig A Clone", List.of(
                new BoneDefinition("root", "Root", -1, new BoneTransform(new Vector3f(), new Quaternionf(), new Vector3f(1, 1, 1)), fullCaps),
                new BoneDefinition("head", "Head", 0, new BoneTransform(new Vector3f(0, 1, 0), new Quaternionf(), new Vector3f(1, 1, 1)), fullCaps),
                new BoneDefinition("tail", "Tail", 0, new BoneTransform(new Vector3f(0, 0, 1), new Quaternionf(), new Vector3f(1, 1, 1)), fullCaps)
        ));

        assertFalse(RigPoseComposer.sameLayout(rigA, rigB));
        assertTrue(RigPoseComposer.sameLayout(rigA, rigAClone));

        var srcPose = new RigPose(rigA);
        srcPose.setLimbBendMode(LimbBendMode.SHARP);
        var headRot = new Quaternionf().rotateY(0.7f);
        srcPose.setLocalTransform(1, new BoneTransform(new Vector3f(0.2f, 0.3f, 0.4f), headRot, new Vector3f(1.2f, 1.2f, 1.2f)),
                RigPose.TRANSLATION | RigPose.ROTATION);
        srcPose.setLocalTransform(2, new BoneTransform(new Vector3f(), new Quaternionf().rotateX(0.5f), new Vector3f(1, 1, 1)),
                RigPose.ROTATION);

        // 1. Same ID, different layout -> maps head onto rigB, preserves limbBendMode & channels, ignores tail, wing stays default
        var mappedDiff = RigPoseComposer.promoteByBoneId(srcPose, rigB);
        assertSame(rigB, mappedDiff.rig());
        assertEquals(LimbBendMode.SHARP, mappedDiff.limbBendMode());
        assertEquals(RigPose.TRANSLATION | RigPose.ROTATION, mappedDiff.authoredChannels(1));
        assertQuatNear(headRot, mappedDiff.localTransform(1).rotation(), 1e-4f);
        assertFalse(mappedDiff.isAuthored(2));

        // 2. Same layout, distinct RigDefinition instance -> output pose must be bound to target rigAClone
        var mappedClone = RigPoseComposer.promoteByBoneId(srcPose, rigAClone);
        assertSame(rigAClone, mappedClone.rig());
        assertEquals(LimbBendMode.SHARP, mappedClone.limbBendMode());
        assertQuatNear(headRot, mappedClone.localTransform(1).rotation(), 1e-4f);

        // 3. Exact same RigDefinition instance -> zero-copy fast path
        assertSame(srcPose, RigPoseComposer.promoteByBoneId(srcPose, rigA));
    }

    // ==================== Lifecycle termination ====================

    @Test
    void tryOnTerminatesCleanlyOnAssetDeleteActorDeleteRigChangeScrubAndStop() {
        var player = new Actor("P4", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(player);
        var asset = createKeyframedAsset("f2r:lifecycle_anim", ArticulatedPlayerRig.DEFINITION);

        // 1. Deleting animation asset while trying on terminates session
        assertTrue(tryOn.start(model, player.getActorId(), asset.id()));
        assertTrue(tryOn.isActive());
        AnimationAssetLibrary.getEditorInstance().remove(asset.id());
        assertFalse(tryOn.isActive());
        assertNull(tryOn.previewDraft(player.getActorId()));

        // Re-register asset
        AnimationAssetLibrary.getEditorInstance().register(asset);

        // 2. Scrubbing terminates try-on and does NOT resurrect after scrubbing ends
        assertTrue(tryOn.start(model, player.getActorId(), asset.id()));
        model.setScrubbing(true);
        model.setScrubbing(false);
        assertFalse(tryOn.isActive());
        assertNull(tryOn.previewDraft(player.getActorId()));

        // 3. Changing actor type to incompatible COW terminates try-on
        assertTrue(tryOn.start(model, player.getActorId(), asset.id()));
        player.setType(ActorType.COW);
        assertFalse(tryOn.isActive());
        assertNull(tryOn.previewDraft(player.getActorId()));
        player.setType(ActorType.PLAYER);

        // 4. Deleting actor terminates try-on
        assertTrue(tryOn.start(model, player.getActorId(), asset.id()));
        ActorRegistryManager.getInstance().removeActor(player.getActorId());
        assertFalse(tryOn.isActive());
        assertNull(tryOn.previewDraft(player.getActorId()));

        // 5. Explicit stop clears draft so timeline original pose resumes cleanly
        ActorRegistryManager.getInstance().registerActor(player);
        assertTrue(tryOn.start(model, player.getActorId(), asset.id()));
        assertNotNull(tryOn.previewDraft(player.getActorId()));
        tryOn.stop();
        assertFalse(tryOn.isActive());
        assertNull(tryOn.previewDraft(player.getActorId()));

        // 6. Single-click timeline seek (setCurrentTime) also terminates try-on
        assertTrue(tryOn.start(model, player.getActorId(), asset.id()));
        model.setCurrentTime(4.5f);
        assertFalse(tryOn.isActive());
        assertNull(tryOn.previewDraft(player.getActorId()));

        // 7. Switching actor via ActorAnimationEditingLifecycle.cancelTransientWork() stops global try-on
        assertTrue(ActorAnimationTryOnSession.getInstance().start(model, player.getActorId(), asset.id()));
        assertTrue(ActorAnimationTryOnSession.getInstance().isActive());
        com.director.ui.actor.pose.ActorAnimationEditingLifecycle.cancelTransientWork();
        assertFalse(ActorAnimationTryOnSession.getInstance().isActive());
    }
}
