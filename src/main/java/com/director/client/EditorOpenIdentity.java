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
}
