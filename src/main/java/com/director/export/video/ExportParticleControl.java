package com.director.export.video;

/**
 * Mixin duck-interface implemented by {@code ParticleManager} via {@code VideoExportParticleMixin}
 * so video export can promote newly spawned effect particles into the render map on the exact
 * export frame without aging existing particles or letting real-time client ticks kill them.
 */
public interface ExportParticleControl {
    /** Drains pending newly-added particles into the active render map without advancing particle age. */
    void director$flushNewParticles();
}
