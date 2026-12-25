package com.director.actor.animation.pack;

import com.director.actor.animation.AnimationData;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationAssetPersistence;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.animation.asset.AnimationMarker;
import com.director.actor.animation.asset.InterpolationMode;
import com.director.actor.prop.ActorPropSlot;
import com.director.actor.prop.ActorPropSocketResolver;
import com.director.actor.prop.ActorPropTimelineSampler;
import com.director.actor.prop.PropRegistry;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.actor.rig.skeleton.BoneTransform;
import com.director.actor.rig.skeleton.PlayerRenderWorldPose;
import com.director.actor.rig.skeleton.RigPose;
import com.director.actor.rig.skeleton.RigWorldPose;
import com.director.timeline.model.entity.ActorPresetBinding;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.timeline.playback.entity.EntityActionEvent;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class AnimationPackAndPropBoneTest {

    @Test
    void markerGeneralActionAndAssetMetadataRoundTripThroughJson() {
        AnimationAsset asset = new AnimationAsset(
                "pack:axe_warmup", "Axe Twirl Warmup", ArticulatedPlayerRig.DEFINITION, 2.0f, AnimationLoopMode.ONCE);
        asset.setPurpose(AnimationData.Purpose.PERFORMANCE);
        asset.setCategory("martial_arts");
        asset.setAuthor("DirectorCommunity");
        asset.setDescription("Twirls an axe in main hand and slaps it twice on the off hand.");
        asset.setTags(List.of("combat", "axe", "twirl"));

        var rotTrack = asset.getOrCreateBoneTrack(ArticulatedPlayerRig.PROP_MAIN_HAND).rotation();
        rotTrack.put(0.0f, new Quaternionf(), InterpolationMode.LINEAR);
        rotTrack.put(0.5f, new Quaternionf().rotateX((float) Math.toRadians(180.0)), InterpolationMode.LINEAR);

        EntityActionEvent attachAxe = new EntityActionEvent(
                EntityActionClip.ActionType.ATTACH_PROP,
                Map.of("propId", "iron_sword", "slot", ActorPropSlot.MAIN_HAND.name()));
        EntityActionEvent slapParticle = new EntityActionEvent(
                EntityActionClip.ActionType.SPAWN_PARTICLE,
                Map.of("particleId", "minecraft:crit", "count", "6"));

        asset.addMarker(AnimationMarker.event(0.05f, "grab_axe", attachAxe));
        asset.addMarker(new AnimationMarker(0.8f, "slap_sound",
                new AnimationMarker.Sound("minecraft:entity.player.attack.strong", 0.9f, 1.1f)));
        asset.addMarker(AnimationMarker.event(0.8f, "slap_spark", slapParticle));

        var json = AnimationAssetPersistence.toJsonObject(asset);
        AnimationAsset restored = AnimationAssetPersistence.fromJsonObject(json);

        assertEquals("pack:axe_warmup", restored.id());
        assertEquals("martial_arts", restored.category());
        assertEquals("DirectorCommunity", restored.author());
        assertEquals("Twirls an axe in main hand and slaps it twice on the off hand.", restored.description());
        assertEquals(List.of("combat", "axe", "twirl"), restored.tags());
        assertEquals(3, restored.markers().size());

        AnimationMarker m0 = restored.markers().get(0);
        assertNotNull(m0.action());
        assertEquals(EntityActionClip.ActionType.ATTACH_PROP, m0.action().type());
        assertEquals("iron_sword", m0.action().params().get("propId"));

        AnimationMarker m1 = restored.markers().get(1);
        assertNotNull(m1.sound());
        assertNull(m1.action());
        assertEquals(EntityActionClip.ActionType.PLAY_SOUND, m1.resolvedAction().type());

        AnimationMarker m2 = restored.markers().get(2);
        assertNotNull(m2.action());
        assertEquals(EntityActionClip.ActionType.SPAWN_PARTICLE, m2.action().type());
        assertEquals("minecraft:crit", m2.action().params().get("particleId"));
    }

    @Test
    void presetAssetEmbeddedPropAndParticleMarkersFireDuringPlaybackAndPropSampling() {
        String propId = "iron_sword";

        String id = "pack:juggle_test_" + System.nanoTime();
        AnimationAsset asset = new AnimationAsset(
                id, "Juggle Toss", ArticulatedPlayerRig.DEFINITION, 2.0f, AnimationLoopMode.ONCE);
        asset.addMarker(AnimationMarker.event(0.1f, "grab_ball", new EntityActionEvent(
                EntityActionClip.ActionType.ATTACH_PROP,
                Map.of("propId", propId, "slot", ActorPropSlot.MAIN_HAND.name()))));
        asset.addMarker(AnimationMarker.event(0.6f, "toss_ball", new EntityActionEvent(
                EntityActionClip.ActionType.THROW_PROP,
                Map.of(
                        "slot", ActorPropSlot.MAIN_HAND.name(),
                        "targetX", 1.0f,
                        "targetY", 0.5f,
                        "targetZ", 0.0f,
                        "arcHeight", 2.0f,
                        "flightTime", 1.2f))));
        asset.addMarker(AnimationMarker.event(0.6f, "toss_spark", new EntityActionEvent(
                EntityActionClip.ActionType.SPAWN_PARTICLE,
                Map.of("particleId", "minecraft:poof"))));

        AnimationAssetLibrary library = AnimationAssetLibrary.getInstance();
        library.addIfAbsent(asset);
        try {
            ActorTrack track = new ActorTrack("Juggler");
            EntitySpawnClip spawn = new EntitySpawnClip("Spawn", 0.0f, 3.0f);
            spawn.setPreset(new ActorPresetBinding(
                    id, false, 1.0f, com.director.actor.rig.skeleton.PoseBlendSettings.DEFAULT));
            track.addClip(spawn);

            var allEvents = ActorEventSources.collect(track, 0.0f, 2.0f, type -> true, true);
            assertEquals(3, allEvents.size(), "All 3 asset-embedded markers (attach, throw, particle) should fire");

            var beforeThrow = ActorPropTimelineSampler.sample(track, 0.3f, t -> Vec3d.ZERO);
            assertTrue(beforeThrow.held().containsKey(ActorPropSlot.MAIN_HAND));
            assertEquals(propId, beforeThrow.held().get(ActorPropSlot.MAIN_HAND).propId());

            var afterThrow = ActorPropTimelineSampler.sample(track, 0.8f, t -> Vec3d.ZERO);
            assertFalse(afterThrow.held().containsKey(ActorPropSlot.MAIN_HAND),
                    "Embedded THROW_PROP marker should release the held prop");
            assertEquals(1, afterThrow.flights().size(),
                    "Embedded THROW_PROP marker should spawn an active airborne flight");
        } finally {
            library.remove(id);
        }
    }

    @Test
    void dirpackExportInspectAndImportPoliciesWorkSafely(@TempDir Path tempDir) throws IOException {
        AnimationAsset a1 = new AnimationAsset(
                "pack:heavy_lift", "Heavy Crate Lift", ArticulatedPlayerRig.DEFINITION, 1.8f, AnimationLoopMode.ONCE);
        a1.setCategory("props");
        a1.setAuthor("Alice");
        a1.setTags(List.of("heavy", "crate"));
        a1.addMarker(AnimationMarker.event(0.4f, "grab_crate", new EntityActionEvent(
                EntityActionClip.ActionType.ATTACH_PROP,
                Map.of("propId", "barrel", "slot", ActorPropSlot.BOTH_HANDS.name()))));

        AnimationAsset a2 = new AnimationAsset(
                "pack:kick_combo", "Roundhouse Kick", ArticulatedPlayerRig.DEFINITION, 1.2f, AnimationLoopMode.ONCE);
        a2.setCategory("martial_arts");
        a2.setAuthor("Alice");

        Path packFile = tempDir.resolve("combat_and_props.dirpack");
        AnimationPackManifest exported = AnimationPackIO.exportPack(
                packFile,
                "pack:combat_and_props",
                "Combat & Props Pack",
                "Alice",
                "1.0.0",
                "martial_arts",
                "Reusable martial arts & heavy prop animations",
                List.of("combat", "props"),
                List.of(a1, a2));

        assertTrue(Files.isRegularFile(packFile));
        assertEquals(2, exported.entries().size());

        AnimationPackIO.InspectedPack inspected = AnimationPackIO.inspectPack(packFile);
        assertEquals("Combat & Props Pack", inspected.manifest().name());
        assertEquals("Alice", inspected.manifest().author());
        assertEquals(2, inspected.manifest().entries().size());
        assertEquals(2, inspected.assets().size());

        // First import into empty library
        AnimationAssetLibrary target = new AnimationAssetLibrary();
        var first = AnimationPackIO.importPack(packFile, target, AnimationPackIO.ConflictPolicy.SKIP);
        assertEquals(2, first.importedIds().size());
        assertTrue(first.skippedIds().isEmpty());
        assertEquals(1, target.find("pack:heavy_lift").orElseThrow().markers().size());

        // Second import with SKIP
        var skipped = AnimationPackIO.importPack(packFile, target, AnimationPackIO.ConflictPolicy.SKIP);
        assertTrue(skipped.importedIds().isEmpty());
        assertEquals(2, skipped.skippedIds().size());

        // Third import with RENAME
        var renamed = AnimationPackIO.importPack(packFile, target, AnimationPackIO.ConflictPolicy.RENAME);
        assertEquals(2, renamed.importedIds().size());
        assertEquals(2, renamed.renamedIds().size());
        assertEquals(4, target.all().size());

        // Fourth import with OVERWRITE
        var overwritten = AnimationPackIO.importPack(packFile, target, AnimationPackIO.ConflictPolicy.OVERWRITE);
        assertEquals(2, overwritten.importedIds().size());
        assertEquals(4, target.all().size());
    }

    @Test
    void dirpackRejectsZipSlipPathTraversal(@TempDir Path tempDir) throws IOException {
        Path malicious = tempDir.resolve("evil.dirpack");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(malicious))) {
            zos.putNextEntry(new ZipEntry("../escape.json"));
            zos.write("{}".getBytes());
            zos.closeEntry();
        }
        assertThrows(IOException.class, () -> AnimationPackIO.inspectPack(malicious));
    }

    @Test
    void propHandVirtualBonesPreserveRestSocketAndPropagateAnimatedTwirl() {
        var rig = ArticulatedPlayerRig.DEFINITION;
        int mainPropIdx = rig.findBoneIndex(ArticulatedPlayerRig.PROP_MAIN_HAND);
        int offPropIdx = rig.findBoneIndex(ArticulatedPlayerRig.PROP_OFF_HAND);
        int rightForearmIdx = rig.findBoneIndex(ArticulatedPlayerRig.RIGHT_FOREARM);
        assertTrue(mainPropIdx >= 0 && offPropIdx >= 0);

        // Rest pose: prop_main_hand world position should equal right_forearm translated by (0, -0.375, 0)
        RigPose restPose = new RigPose(rig);
        Matrix4f actorWorld = new Matrix4f().identity();
        RigWorldPose worldRest = RigWorldPose.resolve(restPose, actorWorld);
        Vector3f propRestPos = worldRest.transform(mainPropIdx).getTranslation(new Vector3f());
        Vector3f expectedForearmHandPos = worldRest.transform(rightForearmIdx)
                .translate(0f, -0.375f, 0f)
                .getTranslation(new Vector3f());
        assertEquals(expectedForearmHandPos.x, propRestPos.x, 1e-4f);
        assertEquals(expectedForearmHandPos.y, propRestPos.y, 1e-4f);
        assertEquals(expectedForearmHandPos.z, propRestPos.z, 1e-4f);

        // Animated twirl & bounce on prop_main_hand (e.g. spinning axe or tossing/bouncing heavy box)
        RigPose twirlPose = new RigPose(rig);
        Quaternionf spin90 = new Quaternionf().rotateX((float) Math.toRadians(90.0));
        Vector3f liftedLocal = new Vector3f(rig.bone(mainPropIdx).restLocal().translation()).add(0f, 0.25f, 0f);
        twirlPose.setLocalTransform(mainPropIdx, new BoneTransform(liftedLocal, spin90, new Vector3f(1f, 1f, 1f)));

        Matrix4f restSocket = ActorPropSocketResolver.resolve(
                restPose, actorWorld, ActorPropSlot.MAIN_HAND, new Vector3f(), new Vector3f()).orElseThrow();
        Matrix4f twirlSocket = ActorPropSocketResolver.resolve(
                twirlPose, actorWorld, ActorPropSlot.MAIN_HAND, new Vector3f(), new Vector3f()).orElseThrow();

        Vector3f restOrigin = restSocket.getTranslation(new Vector3f());
        Vector3f twirlOrigin = twirlSocket.getTranslation(new Vector3f());
        assertEquals(0.25f, twirlOrigin.y - restOrigin.y, 1e-4f,
                "Animated prop_main_hand Y translation should lift the prop socket by +0.25 blocks");

        // PlayerRenderWorldPose also resolves prop_main_hand cleanly without crashing
        RigWorldPose playerWorldRest = PlayerRenderWorldPose.resolve(restPose, new Vector3f(), 0f, new Vector3f(1f, 1f, 1f));
        RigWorldPose playerWorldTwirl = PlayerRenderWorldPose.resolve(twirlPose, new Vector3f(), 0f, new Vector3f(1f, 1f, 1f));
        Matrix4f playerRestSocket = ActorPropSocketResolver.resolve(
                playerWorldRest, true, ActorPropSlot.MAIN_HAND, new Vector3f(), new Vector3f()).orElseThrow();
        Matrix4f playerTwirlSocket = ActorPropSocketResolver.resolve(
                playerWorldTwirl, true, ActorPropSlot.MAIN_HAND, new Vector3f(), new Vector3f()).orElseThrow();
        assertNotEquals(
                playerRestSocket.getUnnormalizedRotation(new Quaternionf()),
                playerTwirlSocket.getUnnormalizedRotation(new Quaternionf()),
                "Animated prop_main_hand rotation should rotate the player-rendered prop socket");
    }
}
