package com.director.actor.animation.asset;

import com.director.actor.rig.skeleton.HumanoidRig;
import com.director.actor.rig.skeleton.QuadrupedRig;
import com.director.actor.rig.skeleton.VillagerRig;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnimationAssetPersistenceTest {
    @TempDir Path tempDir;
    private final AnimationAssetLibrary library = AnimationAssetLibrary.getInstance();

    @AfterEach void cleanUp() { library.clear(); }

    @Test void roundTripsBezierHandlesAndUsesThemToSample() throws Exception {
        var asset = asset("project:ease", "Ease");
        var track = asset.getOrCreateBoneTrack(HumanoidRig.LEFT_ARM).translation();
        var ease = new BezierEase(1f / 3f, 0f, 2f / 3f, 0f);
        track.put(0f, new Vector3f(), InterpolationMode.BEZIER, ease);
        track.put(1f, new Vector3f(8f), InterpolationMode.LINEAR);
        library.register(asset);
        Path file = tempDir.resolve("bezier.json");
        AnimationAssetPersistence.save(file, library);
        library.clear();
        AnimationAssetPersistence.load(file, library);
        var restored = library.find(asset.id()).orElseThrow().findBoneTrack(HumanoidRig.LEFT_ARM).orElseThrow().translation();
        assertEquals(ease, restored.findAt(0f).orElseThrow().ease());
        assertEquals(1f, restored.sample(.5f, new Vector3f()).x, 1e-5f);
        assertEquals(8f, restored.sample(1f, new Vector3f()).x);
    }

    @Test void invalidOptionalPurposeDoesNotDiscardAssetsOrTheirKeys() throws Exception {
        var first=asset("project:a","A");
        first.getOrCreateBoneTrack("head").rotation().put(0,new Quaternionf().rotateY(.4f),InterpolationMode.LINEAR);
        library.register(first);library.register(asset("project:b","B"));
        Path file=tempDir.resolve("purpose.json");AnimationAssetPersistence.save(file,library);
        String original=Files.readString(file);
        for(String raw:new String[]{"\"UNKNOWN\"","null","1","true","{}","[]"}) {
            var root=com.google.gson.JsonParser.parseString(original).getAsJsonObject();
            root.getAsJsonArray("assets").get(0).getAsJsonObject().add("purpose",com.google.gson.JsonParser.parseString(raw));
            Files.writeString(file,root.toString());library.clear();AnimationAssetPersistence.load(file,library);
            assertEquals(2,library.size());
            var restored=library.find("project:a").orElseThrow();
            assertEquals(com.director.actor.animation.AnimationData.Purpose.PERFORMANCE,restored.purpose());
            assertEquals(.4f,restored.sample(0).localTransform("head").rotation().getEulerAnglesXYZ(new Vector3f()).y,1e-5f);
        }
    }

    @Test
    void roundTripsSparseChannelsMarkersAndInterpolation() throws Exception {
        AnimationAsset asset = asset("project:wave", "Wave");
        asset.setPurpose(com.director.actor.animation.AnimationData.Purpose.LOCOMOTION);
        BoneTrack arm = asset.getOrCreateBoneTrack(HumanoidRig.LEFT_ARM);
        arm.translation().put(0f, new Vector3f(1f, 2f, 3f), InterpolationMode.STEP);
        arm.rotation().put(0.5f, new Quaternionf().rotateXYZ(0.1f, 0.2f, 0.3f), InterpolationMode.SMOOTH);
        arm.scale().put(1f, new Vector3f(1.1f, 1.2f, 1.3f), InterpolationMode.LINEAR);
        asset.addMarker(new AnimationMarker(0.75f, "sound:whoosh"));
        library.register(asset);
        Path file = tempDir.resolve("animation_assets.json");

        AnimationAssetPersistence.save(file, library);
        library.clear();
        AnimationAssetPersistence.load(file, library);

        AnimationAsset restored = library.find("project:wave").orElseThrow();
        assertEquals(com.director.actor.animation.AnimationData.Purpose.LOCOMOTION,restored.purpose());
        BoneTrack restoredArm = restored.findBoneTrack(HumanoidRig.LEFT_ARM).orElseThrow();
        assertEquals(InterpolationMode.STEP, restoredArm.translation().keyframes().getFirst().interpolation());
        assertEquals(0.2f, restoredArm.rotation().keyframes().getFirst().value()
                .getEulerAnglesXYZ(new Vector3f()).y, 1.0e-4f);
        assertEquals(1.3f, restoredArm.scale().keyframes().getFirst().value().z, 1.0e-5f);
        assertEquals("sound:whoosh", restored.markers().getFirst().name());
    }

    @Test
    void fallsBackToLastCommittedBackupWhenMainFileIsCorrupt() throws Exception {
        Path file = tempDir.resolve("animation_assets.json");
        library.register(asset("project:first", "First"));
        AnimationAssetPersistence.save(file, library);
        library.clear();
        library.register(asset("project:second", "Second"));
        AnimationAssetPersistence.save(file, library);
        Files.writeString(file, "{ broken json");

        library.clear();
        AnimationAssetPersistence.load(file, library);

        assertTrue(library.contains("project:first"));
        assertEquals(1, library.size());
    }

    @Test
    void blocksSaveAfterUnrecoverableLoadFailure() throws Exception {
        Path file = tempDir.resolve("poison.json");
        Files.writeString(file, "{ broken json");
        assertThrows(Exception.class, () -> AnimationAssetPersistence.load(file, library));
        library.register(asset("project:empty-overwrite", "Empty"));
        var blocked = assertThrows(IOException.class, () -> AnimationAssetPersistence.save(file, library));
        assertTrue(blocked.getMessage().contains("加载失败"));
        assertTrue(Files.readString(file).contains("broken"));
    }

    @Test
    void roundTripsNativeMobRigs() throws Exception {
        var villager = new AnimationAsset("project:villager-wave", "Villager Wave",
                VillagerRig.DEFINITION, 1, AnimationLoopMode.ONCE);
        villager.getOrCreateBoneTrack(VillagerRig.HEAD).rotation()
                .put(.5f, new Quaternionf().rotateY(.3f), InterpolationMode.LINEAR);
        var quadruped = new AnimationAsset("project:quad-step", "Quadruped Step",
                QuadrupedRig.DEFINITION, 1, AnimationLoopMode.LOOP);
        quadruped.getOrCreateBoneTrack(QuadrupedRig.LEFT_FRONT_LEG).rotation()
                .put(0, new Quaternionf().rotateX(.4f), InterpolationMode.LINEAR);
        library.register(villager);
        library.register(quadruped);
        Path file = tempDir.resolve("native-rigs.json");
        AnimationAssetPersistence.save(file, library);
        library.clear();
        AnimationAssetPersistence.load(file, library);

        assertEquals(VillagerRig.DEFINITION, library.find(villager.id()).orElseThrow().rig());
        assertEquals(QuadrupedRig.DEFINITION, library.find(quadruped.id()).orElseThrow().rig());
    }

    private static AnimationAsset asset(String id, String name) {
        return new AnimationAsset(id, name, HumanoidRig.DEFINITION, 1f, AnimationLoopMode.LOOP);
    }
    @Test void unavailableRecoveryCopiesLoadValidAssetsReadOnlyWithoutTouchingSource() throws Exception {
        library.register(asset("project:valid", "Valid"));
        Path file=tempDir.resolve("readonly.json");AnimationAssetPersistence.save(file,library);
        var root=com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        root.getAsJsonArray("assets").add(new com.google.gson.JsonObject());
        String source=root.toString();Files.writeString(file,source);
        var hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(source.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        Path recovery=file.resolveSibling(file.getFileName()+".recovered-"+hash+".json");
        Path alternate=recovery.resolveSibling(recovery.getFileName()+".source.json");
        Files.createDirectory(recovery);Files.createDirectory(alternate);
        library.clear();AnimationAssetPersistence.load(file,library);
        assertTrue(library.contains("project:valid"));assertEquals(1,library.size());
        assertThrows(IOException.class,()->AnimationAssetPersistence.save(file,library));
        assertEquals(source,Files.readString(file));
        // Fixing the preservation path and reloading explicitly releases the save guard.
        Files.delete(alternate);AnimationAssetPersistence.load(file,library);
        assertEquals(source,Files.readString(alternate));
        AnimationAssetPersistence.save(file,library);
    }

    @Test void anomalousRecoveryUsesOneStableAlternateAcrossRepeatedLoads() throws Exception {
        library.register(asset("project:valid", "Valid"));
        Path file=tempDir.resolve("stable.json");AnimationAssetPersistence.save(file,library);
        var root=com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        root.getAsJsonArray("assets").add(new com.google.gson.JsonObject());
        String source=root.toString();Files.writeString(file,source);
        AnimationAssetPersistence.load(file,library);
        Path recovery;
        try(var paths=Files.list(tempDir)) { recovery=paths.filter(f->f.getFileName().toString().contains(".recovered-")).findFirst().orElseThrow(); }
        Files.writeString(recovery,"keep anomalous evidence");
        for(int n=0;n<3;n++) AnimationAssetPersistence.load(file,library);
        assertEquals("keep anomalous evidence",Files.readString(recovery));
        Path alternate=recovery.resolveSibling(recovery.getFileName()+".source.json");
        assertEquals(source,Files.readString(alternate));
        try(var paths=Files.list(tempDir)) { assertEquals(2,paths.filter(f->f.getFileName().toString().contains(".recovered-")).count()); }
    }
}
