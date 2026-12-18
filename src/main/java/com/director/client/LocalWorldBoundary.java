package com.director.client;

import net.minecraft.client.MinecraftClient;

/**
 * Layer-1 environment facts for Director — <b>not</b> final write authorization.
 * <ul>
 *   <li>Layer 1 — editor availability: {@link #canOpenEditorUi} / {@link #hasIntegratedServer}</li>
 *   <li>Layer 2 — operation prerequisites: checked at call sites (integrated server, target world)</li>
 *   <li>Layer 3 — final write authority: {@code LocalWorldEdit.run} (host+creative+dimension),
 *       {@code DirectorCommands} (host), server authority for remote commands</li>
 * </ul>
 * {@code getServer() != null} alone never means write permission.
 */
final class LocalWorldBoundary {
    private LocalWorldBoundary() {}

    /** Integrated server present (singleplayer or LAN host process). Not write permission. */
    static boolean hasIntegratedServer(MinecraftClient client) {
        return client != null && client.getServer() != null;
    }

    /** Layer 1: editor UI may open with a valid client player + world (including remote). */
    static boolean canOpenEditorUi(MinecraftClient client) {
        return client != null && client.player != null && client.world != null;
    }
}
