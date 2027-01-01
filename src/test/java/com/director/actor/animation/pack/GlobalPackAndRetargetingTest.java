package com.director.actor.animation.pack;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorType;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.actor.rig.skeleton.BoneTransform;
import com.director.actor.rig.skeleton.HumanoidRig;
import com.director.actor.rig.skeleton.QuadrupedRig;
import com.director.actor.rig.skeleton.RigPose;
import com.director.actor.rig.skeleton.RigPoseComposer;
import com.director.actor.rig.skeleton.VillagerRig;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.model.entity.EntityAnimationClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.entity.EntityTimelineClip;
import com.director.ui.actor.pose.ActorActionPackExporter;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class GlobalPackAndRetargetingTest {

    @Test
    void humanoidActorsAcceptCrossHumanoidPacksWhileQuadrupedsRemainIsolated() {
        Actor player = new Actor("Steve", ActorType.PLAYER);
        Actor zombie = new Actor("Zombie", ActorType.ZOMBIE);
        Actor skeleton = new Actor("Skeleton", ActorType.SKELETON);
        Actor villager = new Actor("Villager", ActorType.VILLAGER);
        Actor cow = new Actor("Cow", ActorType.COW);

        // ArticulatedPlayerRig asset (13 bones) can play on ALL humanoid-family actors
        assertTrue(ActorRigCompatibility.acceptsForPlayback(player, ArticulatedPlayerRig.DEFINITION));
        assertTrue(ActorRigCompatibility.acceptsForPlayback(zombie, ArticulatedPlayerRig.DEFINITION));
        assertTrue(ActorRigCompatibility.acceptsForPlayback(skeleton, ArticulatedPlayerRig.DEFINITION));
        assertTrue(ActorRigCompatibility.acceptsForPlayback(villager, ArticulatedPlayerRig.DEFINITION));
        assertFalse(ActorRigCompatibility.acceptsForPlayback(cow, ArticulatedPlayerRig.DEFINITION));

        // HumanoidRig asset (7 bones) can play on PLAYER, ZOMBIE, SKELETON, VILLAGER — not COW
        assertTrue(ActorRigCompatibility.acceptsForPlayback(player, HumanoidRig.DEFINITION));
        assertTrue(ActorRigCompatibility.acceptsForPlayback(villager, HumanoidRig.DEFINITION));
        assertFalse(ActorRigCompatibility.acceptsForPlayback(cow, HumanoidRig.DEFINITION));

        // Quadruped asset only plays on quadrupeds
        assertTrue(ActorRigCompatibility.acceptsForPlayback(cow, QuadrupedRig.DEFINITION));
        assertFalse(ActorRigCompatibility.acceptsForPlayback(player, QuadrupedRig.DEFINITION));

        // Verify actual pose retargeting from 13-bone player rig down to 7-bone humanoid rig
        RigPose playerPose = new RigPose(ArticulatedPlayerRig.DEFINITION);
        int armIdx = ArticulatedPlayerRig.DEFINITION.findBoneIndex(HumanoidRig.RIGHT_ARM);
        Quaternionf swing = new Quaternionf().rotateX((float) Math.toRadians(-65));
        playerPose.setLocalTransform(armIdx, new BoneTransform(new Vector3f(), swing, new Vector3f(1, 1, 1)), RigPose.ROTATION);
        RigPose zombiePose = RigPoseComposer.promoteByBoneId(playerPose, HumanoidRig.DEFINITION);
        int zArmIdx = HumanoidRig.DEFINITION.findBoneIndex(HumanoidRig.RIGHT_ARM);
        assertTrue(zombiePose.isAuthored(zArmIdx));
        assertEquals(swing.x, zombiePose.localTransform(zArmIdx).rotation().x, 1e-4f);
    }

    @Test
    void globalAnimationPackStorePersistsAndSyncsAcrossProjects(@TempDir Path tempDir) throws Exception {
        var store = GlobalAnimationPackStore.forDirectory(tempDir);
        var asset = new AnimationAsset("pack:axe_spin", "Axe Spin", ArticulatedPlayerRig.DEFINITION, 2.0f, AnimationLoopMode.ONCE);
        asset.setCategory("combat");
        asset.setAuthor("DirectorUser");
        asset.setTags(List.of("martial", "axe"));

        Path saved = store.saveAssetAsGlobalPack("Axe Spin", "combat", "DirectorUser", "Warmup spin",
                List.of("martial", "axe"), asset, null);
        assertTrue(saved.toFile().isFile());
        assertEquals(1, store.getCachedPackCount());

        // Simulate opening a brand-new empty world/project library
        var freshProjectLib = new AnimationAssetLibrary();
        int synced = store.syncInto(freshProjectLib);
        assertEquals(1, synced);
        var loaded = freshProjectLib.find("pack:axe_spin").orElseThrow();
        assertEquals("Axe Spin", loaded.name());
        assertEquals("combat", loaded.category());
        assertEquals("DirectorUser", loaded.author());

        // Calling syncInto again does not overwrite project-local modifications
        loaded.setName("Local Custom Spin");
        assertEquals(0, store.syncInto(freshProjectLib));
        assertEquals("Local Custom Spin", freshProjectLib.find("pack:axe_spin").orElseThrow().name());
    }

    @Test
    void actionPackExporterCapturesActorAnimationAndOverlappingPropEvents() {
        var model = new TimelineModel(new TimelineViewportState());
        var library = new AnimationAssetLibrary();
        UUID actorId = UUID.randomUUID();

        var sourceAsset = new AnimationAsset("project:warmup", "Warmup", ArticulatedPlayerRig.DEFINITION, 3.0f, AnimationLoopMode.ONCE);
        library.register(sourceAsset);

        var track = new TimelineTrack("Fighter", TrackType.ACTOR);
        var payload = new ActorTrack("Fighter");
        payload.setActorRef(new ActorRef(actorId));
        track.setActorTrackPayload(payload);

        var spawn = new EntitySpawnClip("Spawn", 1.0f, 6.0f);
        payload.addClip(spawn);
        track.addClip(new EntityTimelineClip(spawn, ActorTrack.DEFAULT_CLIP_COLOR_ABGR));

        var anim = new EntityAnimationClip("Warmup", 1.5f, 4.5f);
        anim.setAnimationId("project:warmup");
        payload.addClip(anim);
        track.addClip(new EntityTimelineClip(anim, ActorTrack.DEFAULT_CLIP_COLOR_ABGR));

        var prop = new EntityActionClip("EquipAxe", 2.0f, 2.2f);
        prop.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
        prop.setParam("propId", "iron_axe");
        prop.setParam("slot", "MAIN_HAND");
        payload.addClip(prop);
        track.addClip(new EntityTimelineClip(prop, ActorTrack.DEFAULT_CLIP_COLOR_ABGR));

        model.addTrack(track);
        model.setCurrentTime(2.5f);

        var extracted = ActorActionPackExporter.extractCurrentActorAction(
                model, library, actorId, "Axe Warmup", "combat", "Alice", List.of("axe", "fight"));
        assertEquals("Axe Warmup", extracted.asset().name());
        assertEquals("combat", extracted.asset().category());
        assertEquals("Alice", extracted.asset().author());
        assertEquals(1, extracted.propEventCount());
        assertEquals(1, extracted.asset().markers().size());
        var marker = extracted.asset().markers().getFirst();
        assertEquals(0.5f, marker.time(), 1e-4f); // 2.0s - 1.5s clipStart
        assertEquals(EntityActionClip.ActionType.ATTACH_PROP, marker.action().type());
        assertEquals("iron_axe", marker.action().params().get("propId"));

        anim.setSourceClock(.25f, 4f);
        anim.setSpeed(2);
        var trimmed = ActorActionPackExporter.extractCurrentActorAction(
                model, library, actorId, "Trim", "", "", List.of());
        assertEquals(1.5f, trimmed.asset().markers().getFirst().time());

        anim.setSourceClock(1.25f, 5f);
        anim.setLoop(true);
        sourceAsset.setLoopMode(AnimationLoopMode.LOOP);
        var looped = ActorActionPackExporter.extractCurrentActorAction(
                model, library, actorId, "Loop", "", "", List.of());
        assertEquals(.5f, looped.asset().markers().getFirst().time());
        sourceAsset.setLoopMode(AnimationLoopMode.PING_PONG);
        var returning = ActorActionPackExporter.extractCurrentActorAction(
                model, library, actorId, "Return", "", "", List.of());
        assertEquals(2.5f, returning.asset().markers().getFirst().time());

        model.setCurrentTime(1.25f);
        spawn.setSourceClock(.5f, 6f);
        spawn.setPreset(new com.director.timeline.model.entity.ActorPresetBinding(sourceAsset.id(), false, .5f,
                com.director.actor.rig.skeleton.PoseBlendSettings.DEFAULT));
        var preset = ActorActionPackExporter.extractCurrentActorAction(
                model, library, actorId, "Preset", "", "", List.of());
        assertEquals(.75f, preset.asset().markers().getFirst().time());
        assertTrue(sourceAsset.markers().isEmpty());
    }
}
