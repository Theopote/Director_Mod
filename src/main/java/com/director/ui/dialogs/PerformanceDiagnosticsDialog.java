package com.director.ui.dialogs;

import com.director.client.debug.DirectorPerformanceDiagnostics;
import com.director.export.video.VideoExportManager;
import com.director.i18n.DirectorI18n;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImBoolean;

import java.util.Locale;

/**
 * Compact, opt-in floating performance diagnostics window (Phase 2.10-G.0).
 * <p>
 * Never docks into the main layout, never renders during offline video export, and throttles
 * snapshot percentile computation to ~4 Hz so it adds negligible overhead while open.
 */
public final class PerformanceDiagnosticsDialog {

    private static final long REFRESH_INTERVAL_NANOS = 250_000_000L;

    private final ImBoolean visible = new ImBoolean(false);
    private DirectorPerformanceDiagnostics.Snapshot cachedSnapshot;
    private long lastSnapshotNanos = 0L;

    public boolean isVisible() {
        return visible.get();
    }

    public void setVisible(boolean show) {
        visible.set(show);
        DirectorPerformanceDiagnostics.get().setEnabled(show);
        if (show) {
            cachedSnapshot = DirectorPerformanceDiagnostics.get().snapshot();
            lastSnapshotNanos = System.nanoTime();
        }
    }

    public void toggle() {
        setVisible(!visible.get());
    }

    public void render() {
        if (!visible.get()) {
            return;
        }
        // Never draw diagnostics UI into exported video frames.
        if (VideoExportManager.getInstance().isExporting()) {
            return;
        }

        long now = System.nanoTime();
        if (cachedSnapshot == null || now - lastSnapshotNanos >= REFRESH_INTERVAL_NANOS) {
            cachedSnapshot = DirectorPerformanceDiagnostics.get().snapshot();
            lastSnapshotNanos = now;
        }

        ImGui.setNextWindowSize(UITheme.scaled(360f), UITheme.scaled(330f), ImGuiCond.FirstUseEver);
        int flags = ImGuiWindowFlags.NoCollapse | ImGuiWindowFlags.NoDocking;
        String title = DirectorI18n.translate("gui.director.perf.title") + "###director_perf_diag";
        boolean open = ImGui.begin(title, visible, flags);
        try {
            if (open && cachedSnapshot != null) {
                var s = cachedSnapshot;

                ImGui.text(DirectorI18n.translate("gui.director.perf.frame_header"));
                ImGui.text(String.format(Locale.ROOT,
                        "FPS: %.1f  |  Frame: %.2f ms  (avg %.2f / P95 %.2f / P99 %.2f ms)",
                        s.fps(), s.lastFrameMs(), s.avgFrameMs(), s.p95FrameMs(), s.p99FrameMs()));
                ImGui.separator();

                ImGui.text(DirectorI18n.translate("gui.director.perf.scene_header"));
                ImGui.text(String.format(Locale.ROOT,
                        "%s: %d  |  %s: %d  |  %s: %d",
                        DirectorI18n.translate("gui.director.perf.actors"), s.activeActors(),
                        DirectorI18n.translate("gui.director.perf.lights"), s.activeLights(),
                        DirectorI18n.translate("gui.director.perf.containers"), s.activeContainers()));
                ImGui.text(String.format(Locale.ROOT,
                        "%s: %d (%s %d / %s %d)",
                        DirectorI18n.translate("gui.director.perf.particles"),
                        s.particleRequested(),
                        DirectorI18n.translate("gui.director.perf.accepted"), s.particleAccepted(),
                        DirectorI18n.translate("gui.director.perf.rejected"), s.particleRejected()));
                ImGui.text(String.format(Locale.ROOT,
                        "Effects: exec=%d | fastSkip=%d",
                        s.effectExecutions(), s.effectBudgetFastSkips()));
                ImGui.text(String.format(Locale.ROOT,
                        "Lights: bound=%d | pose=%d (reuse %d) | rebuild=%d | spatial=%d",
                        s.attachedLights(), s.actorPoseSamples(), s.actorPoseReuses(),
                        s.lightCacheRebuilds(), s.lightSpatialSamples()));
                ImGui.separator();

                ImGui.text(DirectorI18n.translate("gui.director.perf.cpu_header"));
                ImGui.text(String.format(Locale.ROOT,
                        "Actor %.2f ms | Light %.2f ms | Effects %.2f ms",
                        s.actorSampleMs(), s.lightSampleMs(), s.effectsMs()));
                ImGui.separator();

                ImGui.text(DirectorI18n.translate("gui.director.perf.resources_header"));
                ImGui.text(String.format(Locale.ROOT,
                        "Java Heap: %.1f / %.1f MiB | Timeline: %d tracks / %d clips",
                        s.heapUsedMiB(), s.heapMaxMiB(), s.trackCount(), s.clipCount()));
                ImGui.text(String.format(Locale.ROOT,
                        "Sections: pending=%d (peak=%d) | staleDropped=%d",
                        s.containerPendingSections(), s.containerMaxPendingSections(), s.containerStaleDiscarded()));
                var dof = s.dofStats();
                ImGui.text(String.format(Locale.ROOT,
                        "DoF: %s [%s] (%dx%d, ~%.1f MiB est.) | c=%d r=%d rel=%d",
                        dof.allocated() ? "ACTIVE" : "IDLE",
                        dof.backendMode() != null ? dof.backendMode().name() : "NATIVE",
                        dof.allocatedWidth(), dof.allocatedHeight(),
                        dof.theoreticalColorCopyMiB(),
                        dof.createCount(), dof.resizeCount(), dof.releaseCount()));
                ImGui.text(String.format(Locale.ROOT,
                        "DoF Pass: %d | skip=%d fb=%d ccopy=%d dcopy=%d ubo=%d | submit=%.2f ms | GPU: N/A",
                        dof.renderCount(), dof.skipCount(), dof.fallbackCount(),
                        dof.colorCopyCount(), dof.depthCopyCount(),
                        dof.uniformUploadCount(), dof.lastCpuSubmitMillis()));
                if (dof.lastFallbackReason() != null
                        && dof.lastFallbackReason() != com.director.client.camera.IrisDepthOfFieldCompat.FallbackReason.NONE) {
                    ImGui.text(String.format(Locale.ROOT,
                            "DoF Fallback: %s", dof.lastFallbackReason().name()));
                }

                ImGui.spacing();
                if (ImGui.button(DirectorI18n.translate("gui.director.perf.reset") + "##perf_reset")) {
                    DirectorPerformanceDiagnostics.get().reset();
                    cachedSnapshot = DirectorPerformanceDiagnostics.get().snapshot();
                    lastSnapshotNanos = now;
                }
            }
        } finally {
            ImGui.end();
        }

        // If user closed the window via the X button, disable collection immediately (zero overhead).
        if (!visible.get() && DirectorPerformanceDiagnostics.get().isEnabled()) {
            DirectorPerformanceDiagnostics.get().setEnabled(false);
        }
    }
}
