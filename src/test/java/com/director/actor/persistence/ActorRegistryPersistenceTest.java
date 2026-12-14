package com.director.actor.persistence;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.util.WorldIdentifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ActorRegistryPersistenceTest {
    @Test void partialRegistryPreservesSourceAndRecoversAfterRepair(@TempDir Path world) throws Exception {
        var original = new ActorRegistry();
        var actor = original.createActor("Valid", ActorType.PLAYER);
        var group = original.createGroup("Cast");
        group.addActor(actor.getActorId());
        var root = ActorRegistryPersistence.getJsonObject(original);
        var actors = root.getAsJsonArray("actors");
        var duplicate = actors.get(0).getAsJsonObject().deepCopy();
        duplicate.addProperty("name", "Duplicate");
        actors.add(duplicate);
        actors.add(new com.google.gson.JsonObject());
        var file = Files.writeString(world.resolve("actors.json"), root.toString());
        var recovered = new ActorRegistry();
        for (int i = 0; i < 2; i++) {
            ActorRegistryPersistence.loadFromFile(recovered, file);
            assertEquals("Valid", recovered.getActor(actor.getActorId()).orElseThrow().getName());
            assertTrue(recovered.getGroup(group.getGroupId()).orElseThrow().containsActor(actor.getActorId()));
            assertFalse(ActorRegistryPersistence.saveToFile(recovered, file));
            assertEquals(root.toString(), Files.readString(file));
        }
        try (var files = Files.list(world)) {
            var copies = files.filter(path -> path.toString().contains(".recovered-")).toList();
            assertEquals(1, copies.size());
            assertEquals(root.toString(), Files.readString(copies.getFirst()));
        }
        Files.writeString(file, ActorRegistryPersistence.snapshot(original));
        ActorRegistryPersistence.loadFromFile(recovered, file);
        assertTrue(ActorRegistryPersistence.saveToFile(recovered, file));
    }

    @Test
    void reopeningBeforeRetryPreservesUnsavedRegistry(@TempDir Path world) throws Exception {
        WorldIdentifier.overrideWorldSavePathForTesting(world);
        var file = Files.createDirectories(world.resolve("director")).resolve("actor_registry.json");
        try {
            var current = ActorRegistryManager.createNewRegistry();
            var actor = current.createActor("Pending", ActorType.PLAYER);
            Files.createDirectory(file); // force the atomic file replacement to fail
            Files.writeString(file.resolve("marker"), "occupied");
            assertFalse(ActorRegistryManager.saveImmediately());
            var reopened = ActorRegistryManager.createNewRegistry();
            assertTrue(reopened.getActor(actor.getActorId()).isPresent());
            Files.move(file, world.resolve("blocked"));
            assertTrue(ActorRegistryManager.saveImmediately());
            var disk = new ActorRegistry();
            ActorRegistryPersistence.loadFromFile(disk, file);
            assertTrue(disk.getActor(actor.getActorId()).isPresent());
        } finally {
            ActorRegistryManager.setRegistry(null);
            WorldIdentifier.overrideWorldSavePathForTesting(null);
        }
    }

    @Test
    void invalidLimbBendModeKeepsActorAndGroupMembership(@TempDir Path world) throws Exception {
        var registry = new ActorRegistry();
        var actor = registry.createActor("A", ActorType.PLAYER);
        var group = registry.createGroup("Cast");
        group.addActor(actor.getActorId());
        var json = ActorRegistryPersistence.getJsonObject(registry);
        json.getAsJsonArray("actors").get(0).getAsJsonObject().addProperty("limbBendMode", "invalid");
        var file = Files.createDirectories(world.resolve("director")).resolve("actor_registry.json");
        Files.writeString(file, json.toString());
        WorldIdentifier.overrideWorldSavePathForTesting(world);
        try {
            var restored = new ActorRegistry();
            ActorRegistryPersistence.loadFromFile(restored);
            assertEquals(actor.getLimbBendMode(), restored.getActor(actor.getActorId()).orElseThrow().getLimbBendMode());
            assertEquals(group.getActorIds(), restored.getGroup(group.getGroupId()).orElseThrow().getActorIds());
            assertTrue(ActorRegistryPersistence.saveToFile(restored));
        } finally {
            WorldIdentifier.overrideWorldSavePathForTesting(null);
        }
    }
    @Test
    void deletingLastActorPersistsEmptyMembershipAndRetainsGroup(@TempDir Path world) {
        WorldIdentifier.overrideWorldSavePathForTesting(world);
        try {
            var registry = ActorRegistryManager.createNewRegistry();
            var actor = registry.createActor("A", ActorType.PLAYER);
            var group = registry.createGroup("Cast");
            group.addActor(actor.getActorId());
            assertTrue(ActorRegistryManager.saveImmediately());

            assertTrue(registry.removeActor(actor.getActorId()));
            assertTrue(ActorRegistryManager.saveImmediately());
            var restored = new ActorRegistry();
            ActorRegistryPersistence.loadFromFile(restored);

            assertEquals(0, restored.size());
            assertTrue(restored.getGroup(group.getGroupId()).orElseThrow().getActorIds().isEmpty());
        } finally {
            ActorRegistryManager.setRegistry(null);
            WorldIdentifier.overrideWorldSavePathForTesting(null);
        }
    }

    @Test
    void failedRegistryLoadPreventsEmptyOverwrite(@TempDir Path world) throws Exception {
        var file = Files.createDirectories(world.resolve("director")).resolve("actor_registry.json");
        String invalid = "{\"actors\":[{}],\"groups\":[]}";
        Files.writeString(file, invalid);
        WorldIdentifier.overrideWorldSavePathForTesting(world);
        try {
            ActorRegistryManager.createNewRegistry();
            assertFalse(ActorRegistryManager.save());
            assertFalse(ActorRegistryManager.saveImmediately());
            assertEquals(invalid, Files.readString(file));
        } finally {
            ActorRegistryManager.setRegistry(null);
            WorldIdentifier.overrideWorldSavePathForTesting(null);
        }
    }

    @Test
    void legacyFileWithoutGroupsStillLoads(@TempDir Path world) throws Exception {
        var file = Files.createDirectories(world.resolve("director")).resolve("actor_registry.json");
        Files.writeString(file, "{\"version\":\"1.0\",\"actors\":[{\"actorId\":\""
                + java.util.UUID.randomUUID() + "\",\"name\":\"Legacy\",\"type\":\"PLAYER\"}]}");
        WorldIdentifier.overrideWorldSavePathForTesting(world);
        try {
            var restored = new ActorRegistry();
            ActorRegistryPersistence.loadFromFile(restored);
            assertEquals(1, restored.size());
            assertEquals(0, restored.groupSize());
            assertTrue(ActorRegistryPersistence.saveToFile(restored));
        } finally {
            WorldIdentifier.overrideWorldSavePathForTesting(null);
        }
    }

    @Test
    void rigProfileStyleSurvivesRoundTrip() {
        var registry = new ActorRegistry();
        var actor = registry.createActor("Expressive", ActorType.PLAYER);
        var style = actor.getRigProfile().getStyle();
        style.motionScale = 1.4f;
        style.tempo = 1.2f;
        style.leanBias = 0.6f;
        style.armExpressiveness = 1.5f;
        style.legExpressiveness = 0.4f;
        var restored = new ActorRegistry();
        ActorRegistryPersistence.loadFromJson(restored, ActorRegistryPersistence.getJsonObject(registry));
        var loaded = restored.getActor(actor.getActorId()).orElseThrow().getRigProfile().getStyle();
        assertEquals(1.4f, loaded.motionScale, 1e-5f);
        assertEquals(1.2f, loaded.tempo, 1e-5f);
        assertEquals(0.6f, loaded.leanBias, 1e-5f);
        assertEquals(1.5f, loaded.armExpressiveness, 1e-5f);
        assertEquals(0.4f, loaded.legExpressiveness, 1e-5f);
    }

    @Test void groupRandomSeedAndDelayScheduleSurviveRoundTrip() {
        var registry = new ActorRegistry(); var group = registry.createGroup("Cast");
        group.addActor(registry.createActor("A", ActorType.PLAYER).getActorId());
        group.addActor(registry.createActor("B", ActorType.PLAYER).getActorId());
        group.setDelayPolicy(com.director.actor.ActorGroup.DelayPolicy.RANDOM); group.setDelayStepSeconds(.7f);
        group.setRandomSeed(Long.MIN_VALUE + 123);
        var restored = new ActorRegistry();
        ActorRegistryPersistence.loadFromJson(restored, ActorRegistryPersistence.getJsonObject(registry));
        var loaded = restored.getGroup(group.getGroupId()).orElseThrow();
        assertEquals(group.getRandomSeed(), loaded.getRandomSeed());
        var controller = com.director.actor.group.ActorGroupController.getInstance();
        assertEquals(controller.applyDelayPolicy(group, com.director.actor.action.ActorActionType.IDLE, 2),
                controller.applyDelayPolicy(loaded, com.director.actor.action.ActorActionType.IDLE, 2));
        var legacy = ActorRegistryPersistence.getJsonObject(registry);
        legacy.getAsJsonArray("groups").get(0).getAsJsonObject().remove("randomSeed");
        ActorRegistryPersistence.loadFromJson(restored, legacy);
        assertEquals(group.getGroupId().getMostSignificantBits() ^ group.getGroupId().getLeastSignificantBits(),
                restored.getGroup(group.getGroupId()).orElseThrow().getRandomSeed());
    }
    @Test
    void skinAndAllPlayerModelsSurviveRoundTrip() {
        ActorRegistry registry = new ActorRegistry();
        for (Actor.PlayerModel model : Actor.PlayerModel.values()) {
            Actor actor = registry.createActor(model.name(), ActorType.PLAYER);
            actor.setPlayerModel(model);
            actor.setLimbBendMode(model==Actor.PlayerModel.DEFAULT ? com.director.actor.rig.skeleton.LimbBendMode.SMOOTH : com.director.actor.rig.skeleton.LimbBendMode.SHARP);
            actor.setSkinFileName("skins/" + actor.getActorId() + ".png");
        }
        ActorRegistry restored = new ActorRegistry();
        ActorRegistryPersistence.loadFromJson(restored, ActorRegistryPersistence.getJsonObject(registry));
        assertEquals(registry.size(), restored.size());
        for (Actor actor : registry.getAllActors()) {
            Actor loaded = restored.getActor(actor.getActorId()).orElseThrow();
            assertEquals(actor.getPlayerModel(), loaded.getPlayerModel());
            assertEquals(actor.getLimbBendMode(), loaded.getLimbBendMode());
            assertEquals(actor.getSkinFileName(), loaded.getSkinFileName());
        }
    }

    @Test
    void missingUnknownAndNullModelsDoNotDropActors() {
        for (String value : new String[]{null, "FUTURE_MODEL", "NULL_FIELD"}) {
            ActorRegistry registry = new ActorRegistry();
            Actor actor = registry.createActor("Legacy", ActorType.PLAYER);
            var json = ActorRegistryPersistence.getJsonObject(registry);
            var entry = json.getAsJsonArray("actors").get(0).getAsJsonObject();
            if (value == null) entry.remove("playerModel");
            else if (value.equals("NULL_FIELD")) entry.add("playerModel", com.google.gson.JsonNull.INSTANCE);
            else entry.addProperty("playerModel", value);
            ActorRegistry restored = new ActorRegistry();
            ActorRegistryPersistence.loadFromJson(restored, json);
            assertEquals(Actor.PlayerModel.DEFAULT, restored.getActor(actor.getActorId()).orElseThrow().getPlayerModel());
        }
    }
}
