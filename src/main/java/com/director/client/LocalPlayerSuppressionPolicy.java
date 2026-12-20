package com.director.client;

import java.util.Set;

/**
 * Pure render-thread policy backing {@code VideoExportEntitiesMixin} local-player and shadow
 * suppression during Director mode and video export (DIR-062-10).
 */
public final class LocalPlayerSuppressionPolicy {
    private LocalPlayerSuppressionPolicy() {}

    public static boolean shouldSuppressLocalPlayer(boolean exportWorldPass, boolean hideVanillaHud) {
        return exportWorldPass || hideVanillaHud;
    }

    public static <T> boolean updateSuppressedRenderState(
            Set<T> suppressedStates, T state, boolean suppressActive, boolean isLocalPlayer) {
        if (suppressedStates == null || state == null) {
            return false;
        }
        if (suppressActive && isLocalPlayer) {
            suppressedStates.add(state);
            return true;
        }
        suppressedStates.remove(state);
        return false;
    }

    public static <T> boolean shouldCancelEntityRender(
            Set<T> suppressedStates, T state, boolean suppressActive) {
        return suppressActive && state != null && suppressedStates != null && suppressedStates.contains(state);
    }
}
