package com.director.client;

import java.util.Objects;
import java.util.UUID;

/**
 * Pure identity checks for delayed editor-open requests.
 * Shared by production {@link DirectorClient.EditorOpenRequest} and unit tests.
 */
final class EditorOpenIdentity {
    private EditorOpenIdentity() {}

    static boolean matches(
            String requestWorldId,
            UUID requestPlayerId,
            long requestSessionGeneration,
            String requestDimensionId,
            String currentWorldId,
            UUID currentPlayerId,
            long currentSessionGeneration,
            String currentDimensionId) {
        if (requestPlayerId == null || currentPlayerId == null) {
            return false;
        }
        if (!requestPlayerId.equals(currentPlayerId)) {
            return false;
        }
        if (requestWorldId == null || !requestWorldId.equals(currentWorldId)) {
            return false;
        }
        if (requestSessionGeneration != currentSessionGeneration) {
            return false;
        }
        return Objects.equals(requestDimensionId, currentDimensionId);
    }

    /** Short-lived object identity for ClientWorld / player instances within one play session. */
    static boolean matchesLiveObjects(
            Object requestWorld,
            Object requestPlayer,
            Object currentWorld,
            Object currentPlayer) {
        return requestWorld != null
                && requestPlayer != null
                && requestWorld == currentWorld
                && requestPlayer == currentPlayer;
    }

    static boolean matchesFull(
            String requestWorldId,
            UUID requestPlayerId,
            long requestSessionGeneration,
            String requestDimensionId,
            Object requestWorld,
            Object requestPlayer,
            String currentWorldId,
            UUID currentPlayerId,
            long currentSessionGeneration,
            String currentDimensionId,
            Object currentWorld,
            Object currentPlayer) {
        return matches(
                requestWorldId,
                requestPlayerId,
                requestSessionGeneration,
                requestDimensionId,
                currentWorldId,
                currentPlayerId,
                currentSessionGeneration,
                currentDimensionId)
                && matchesLiveObjects(requestWorld, requestPlayer, currentWorld, currentPlayer);
    }
}
