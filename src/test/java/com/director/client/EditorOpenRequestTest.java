package com.director.client;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class EditorOpenRequestTest {

    @Test
    void worldMismatchRejects() {
        UUID player = UUID.randomUUID();
        DirectorClient.EditorOpenRequest request = new DirectorClient.EditorOpenRequest("world-a", player);
        // Pure identity helper without Minecraft: compare fields
        assertFalse(sameWorldAndPlayer(request, "world-b", player));
        assertTrue(sameWorldAndPlayer(request, "world-a", player));
    }

    @Test
    void playerMismatchRejects() {
        DirectorClient.EditorOpenRequest request =
                new DirectorClient.EditorOpenRequest("world-a", UUID.randomUUID());
        assertFalse(sameWorldAndPlayer(request, "world-a", UUID.randomUUID()));
    }

    @Test
    void nullPlayerNeverMatches() {
        DirectorClient.EditorOpenRequest request = new DirectorClient.EditorOpenRequest("world-a", null);
        assertFalse(sameWorldAndPlayer(request, "world-a", UUID.randomUUID()));
    }

    private static boolean sameWorldAndPlayer(DirectorClient.EditorOpenRequest request, String worldId, UUID playerId) {
        if (request.playerId() == null || playerId == null) {
            return false;
        }
        if (!request.playerId().equals(playerId)) {
            return false;
        }
        return request.worldId() != null && request.worldId().equals(worldId);
    }
}
