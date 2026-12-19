package com.director.export.video;

import net.minecraft.client.MinecraftClient;

/**
 * Pins {@code GameOptions.hudHidden} for the export lifetime — the same switch F1 uses.
 * Vanilla first-person hands already gate on this flag inside {@code GameRenderer.renderHand}.
 */
public final class ExportVanillaHudLock {
    private static boolean held;
    private static boolean previousHudHidden;

    private ExportVanillaHudLock() {}

    /** Client thread only. Idempotent while held; always forces {@code hudHidden = true}. */
    public static void acquire() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.options == null) {
            return;
        }
        if (!held) {
            previousHudHidden = client.options.hudHidden;
            held = true;
        }
        client.options.hudHidden = true;
    }

    /** Client thread only. Restores the pre-export value. */
    public static void release() {
        if (!held) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client != null && client.options != null) {
            client.options.hudHidden = previousHudHidden;
        }
        held = false;
    }

    public static boolean isHeld() {
        return held;
    }

    /** Re-assert while held so nothing mid-export can clear F1 hide. */
    public static void reassert() {
        if (!held) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client != null && client.options != null) {
            client.options.hudHidden = true;
        }
    }
}
