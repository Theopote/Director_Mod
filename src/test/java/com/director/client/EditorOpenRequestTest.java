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
        DirectorClient.EditorOpenRequest request =
                new DirectorClient.EditorOpenRequest("world-a", player, 5L, "minecraft:overworld");
        assertTrue(EditorOpenIdentity.matches(
                request.worldId(),
                request.playerId(),
                request.sessionGeneration(),
                request.dimensionId(),
                "world-a",
                player,
                5L,
                "minecraft:overworld"));
        assertFalse(EditorOpenIdentity.matches(
                request.worldId(),
                request.playerId(),
                request.sessionGeneration(),
                request.dimensionId(),
                "world-a",
                player,
                6L,
                "minecraft:overworld"));
    }
}
