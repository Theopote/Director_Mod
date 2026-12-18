package com.director.client;

import net.minecraft.client.MinecraftClient;

/**
 * Documents and exposes local-world vs remote capability boundaries for Director.
 * <p>
 * Product policy (Phase 0.3.2):
 * <ul>
 *   <li>Open editor UI — any valid client world (singleplayer or remote)</li>
 *   <li>Local project / camera / preview / export — client-side OK</li>
 *   <li>Mutate blocks/entities/time via integrated server — host + creative (see LocalWorldEdit)</li>
 *   <li>Never treat {@code getServer() != null} alone as full write permission</li>
 * </ul>
 * Actual block writes still go through {@code LocalWorldEdit} / command gates.
 */
final class LocalWorldBoundary {
    private LocalWorldBoundary() {}

    /** Integrated server present (singleplayer or LAN host process). */
    static boolean hasIntegratedServer(MinecraftClient client) {
        return client != null && client.getServer() != null;
    }

    /** Editor UI may open whenever a player is in a client world. */
    static boolean canOpenEditorUi(MinecraftClient client) {
        return client != null && client.player != null && client.world != null;
    }

    /**
     * Necessary but not sufficient for world mutation: integrated server + in-world player.
     * Final host/creative checks remain in LocalWorldEdit.run / DirectorCommands.
     */
    static boolean hasLocalMutationPrerequisites(MinecraftClient client) {
        return hasIntegratedServer(client) && client.player != null && client.world != null;
    }

    enum Capability {
        OPEN_EDITOR,
        LOCAL_PROJECT_EDIT,
        CAMERA_EDIT,
        CLIENT_PREVIEW,
        VIDEO_EXPORT,
        MUTATE_WORLD_BLOCKS,
        MUTATE_ENTITIES,
        MUTATE_TIME_WEATHER,
        SERVER_COMMANDS
    }

    /**
     * Policy matrix for documentation and UI gating. Not a substitute for server-side final checks.
     */
    static boolean allows(Capability capability, MinecraftClient client) {
        return switch (capability) {
            case OPEN_EDITOR, LOCAL_PROJECT_EDIT, CAMERA_EDIT, CLIENT_PREVIEW, VIDEO_EXPORT
                    -> canOpenEditorUi(client);
            case MUTATE_WORLD_BLOCKS, MUTATE_ENTITIES, MUTATE_TIME_WEATHER, SERVER_COMMANDS
                    -> hasLocalMutationPrerequisites(client);
        };
    }
}
