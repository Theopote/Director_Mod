package com.director.client;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class EditorOpenRequestTest {

    @Test
    void differentWorldRejected() {
        UUID player = UUID.randomUUID();
        assertFalse(EditorOpenIdentity.matches(
                "world-a", player, 1L, "minecraft:overworld",
                "world-b", player, 1L, "minecraft:overworld"));
    }

    @Test
    void differentPlayerRejected() {
        assertFalse(EditorOpenIdentity.matches(
                "world-a", UUID.randomUUID(), 1L, "minecraft:overworld",
                "world-a", UUID.randomUUID(), 1L, "minecraft:overworld"));
    }

    @Test
    void differentSessionRejectedEvenIfSameWorldAndPlayer() {
        UUID player = UUID.randomUUID();
        assertFalse(EditorOpenIdentity.matches(
                "world-a", player, 1L, "minecraft:overworld",
                "world-a", player, 2L, "minecraft:overworld"));
    }

    @Test
    void dimensionChangeRejected() {
        UUID player = UUID.randomUUID();
        assertFalse(EditorOpenIdentity.matches(
                "world-a", player, 1L, "minecraft:overworld",
                "world-a", player, 1L, "minecraft:the_nether"));
    }

    @Test
    void matchingIdentityAccepted() {
        UUID player = UUID.randomUUID();
        assertTrue(EditorOpenIdentity.matches(
                "world-a", player, 3L, "minecraft:overworld",
                "world-a", player, 3L, "minecraft:overworld"));
    }

    @Test
    void requestRecordUsesSharedIdentity() {
        UUID player = UUID.randomUUID();
        Object world = new Object();
        Object playerObj = new Object();
        DirectorClient.EditorOpenRequest request =
                new DirectorClient.EditorOpenRequest(
                        "world-a", player, 5L, "minecraft:overworld", world, playerObj);
        assertTrue(EditorOpenIdentity.matchesFull(
                request.worldId(),
                request.playerId(),
                request.sessionGeneration(),
                request.dimensionId(),
                request.worldRef(),
                request.playerRef(),
                "world-a",
                player,
                5L,
                "minecraft:overworld",
                world,
                playerObj));
        assertFalse(EditorOpenIdentity.matchesFull(
                request.worldId(),
                request.playerId(),
                request.sessionGeneration(),
                request.dimensionId(),
                request.worldRef(),
                request.playerRef(),
                "world-a",
                player,
                6L,
                "minecraft:overworld",
                world,
                playerObj));
    }

    @Test
    void replacedPlayerObjectRejectedEvenIfUuidMatches() {
        UUID player = UUID.randomUUID();
        Object world = new Object();
        Object playerA = new Object();
        Object playerB = new Object();
        assertFalse(EditorOpenIdentity.matchesFull(
                "world-a", player, 1L, "minecraft:overworld", world, playerA,
                "world-a", player, 1L, "minecraft:overworld", world, playerB));
    }

    @Test
    void replacedWorldObjectRejectedEvenIfDimensionMatches() {
        UUID player = UUID.randomUUID();
        Object worldA = new Object();
        Object worldB = new Object();
        Object playerObj = new Object();
        assertFalse(EditorOpenIdentity.matchesFull(
                "world-a", player, 1L, "minecraft:overworld", worldA, playerObj,
                "world-a", player, 1L, "minecraft:overworld", worldB, playerObj));
    }

    @Test
    void dimensionRoundTripWithSameIdsStillNeedsSameLiveObjects() {
        UUID player = UUID.randomUUID();
        Object overworld1 = new Object();
        Object overworld2 = new Object();
        Object playerObj = new Object();
        // A → B → A: dimension id matches again, but ClientWorld instance differs
        assertFalse(EditorOpenIdentity.matchesFull(
                "world-a", player, 1L, "minecraft:overworld", overworld1, playerObj,
                "world-a", player, 1L, "minecraft:overworld", overworld2, playerObj));
    }

    @Test
    void nullLiveObjectsRejected() {
        UUID player = UUID.randomUUID();
        Object world = new Object();
        Object playerObj = new Object();
        assertFalse(EditorOpenIdentity.matchesLiveObjects(null, playerObj, world, playerObj));
        assertFalse(EditorOpenIdentity.matchesLiveObjects(world, null, world, playerObj));
        assertFalse(EditorOpenIdentity.matchesLiveObjects(world, playerObj, null, playerObj));
        assertFalse(EditorOpenIdentity.matchesLiveObjects(world, playerObj, world, null));
        assertTrue(EditorOpenIdentity.matchesLiveObjects(world, playerObj, world, playerObj));
    }
}
