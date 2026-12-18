package com.director.client;

import net.minecraft.client.MinecraftClient;

/**
 * Phase 0.3.1 inventory of local-world vs remote boundaries.
 * Full permission framework belongs to Phase 0.3.2 — this only exposes existing facts.
 */
final class LocalWorldBoundary {
    private LocalWorldBoundary() {}

    /** True when an integrated server is present (singleplayer / LAN host). */
    static boolean hasIntegratedServer(MinecraftClient client) {
        return client != null && client.getServer() != null;
    }

    /**
     * Opening the editor UI is currently allowed whenever player+world exist (Phase 0.2 gate).
     * World-mutating commands still use package-local LocalWorldEdit / host checks.
     */
    static boolean canOpenEditorUi(MinecraftClient client) {
        return client != null && client.player != null && client.world != null;
    }

    /**
     * Candidate Phase 0.3.2 write gate: integrated server present.
     * Host/permission checks remain in LocalWorldEdit / DirectorCommands.
     */
    static boolean suggestsLocalWorldMutation(MinecraftClient client) {
        return hasIntegratedServer(client) && client.player != null && client.world != null;
    }
}
