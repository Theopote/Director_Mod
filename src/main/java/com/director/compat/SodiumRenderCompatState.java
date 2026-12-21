package com.director.compat;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runtime status and version contract for optional Sodium rendering compatibility mixins
 * (Phase 2.6.5.3-B.3-A, DIR-061-01 / DIR-061-08).
 *
 * <p>Distinguishes mod presence, target class loading, verified bytecode injection, and
 * actual runtime callback execution. Safe to load when Sodium is absent (zero Sodium
 * class references).</p>
 */
public final class SodiumRenderCompatState {
    private static final Logger LOGGER = LoggerFactory.getLogger(SodiumRenderCompatState.class);
    /** Validated Sodium version prefix for Minecraft 1.21.10 (Sodium 0.7.3+mc1.21.10). */
    public static final String SUPPORTED_SODIUM_VERSION_PREFIX = "0.7.";

    public enum CompatStatus {
        /** Sodium mod is not installed (Vanilla rendering path). */
        NOT_PRESENT,
        /** Sodium is installed; target meshing classes have not been loaded yet. */
        PENDING,
        /** All required Sodium hooks injected into target bytecode; awaiting first execution. */
        APPLIED,
        /** All required Sodium hooks injected AND confirmed executing at runtime. */
        HOOK_CONFIRMED,
        /** Only a subset of Sodium hooks applied or one or more hooks failed injection. */
        DEGRADED,
        /** Detected Sodium version is outside the validated contract and hooks did not apply. */
        UNSUPPORTED
    }

    private static volatile Boolean sodiumLoadedOverride;
    private static volatile String sodiumVersionOverride;

    private static volatile boolean blockRendererApplied;
    private static volatile boolean occlusionCacheApplied;
    private static volatile boolean fluidRendererApplied;
    private static volatile boolean lightDataAccessApplied;
    private static volatile boolean levelSliceApplied;
    private static volatile boolean sectionManagerApplied;
    private static volatile boolean uploadAckApplied;

    private static volatile boolean blockRendererConfirmed;
    private static volatile boolean occlusionCacheConfirmed;
    private static volatile boolean fluidRendererConfirmed;
    private static volatile boolean lightDataAccessConfirmed;
    private static volatile boolean levelSliceConfirmed;
    private static volatile boolean sectionManagerConfirmed;
    private static volatile boolean uploadAckConfirmed;

    private static volatile boolean anyHookInjectionFailed;
    private static final AtomicBoolean confirmedSummaryLogged = new AtomicBoolean(false);
    private static final AtomicBoolean fluidConfirmedLogged = new AtomicBoolean(false);
    private static final AtomicInteger summaryLogCount = new AtomicInteger(0);
    private static final AtomicInteger fluidLogCount = new AtomicInteger(0);

    private SodiumRenderCompatState() {}

    public static boolean isSodiumLoaded() {
        Boolean override = sodiumLoadedOverride;
        if (override != null) return override;
        try {
            return FabricLoader.getInstance().isModLoaded("sodium");
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String sodiumVersion() {
        String override = sodiumVersionOverride;
        if (override != null) return override;
        try {
            return FabricLoader.getInstance().getModContainer("sodium")
                    .map(c -> c.getMetadata().getVersion().getFriendlyString())
                    .orElse("absent");
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    public static boolean isSupportedSodiumVersion() {
        if (!isSodiumLoaded()) return true;
        String ver = sodiumVersion();
        return ver != null && ver.startsWith(SUPPORTED_SODIUM_VERSION_PREFIX);
    }

    public static void markBlockRendererApplied() { blockRendererApplied = true; }
    public static void markOcclusionCacheApplied() { occlusionCacheApplied = true; }
    public static void markFluidRendererApplied() { fluidRendererApplied = true; }
    public static void markLightDataAccessApplied() { lightDataAccessApplied = true; }
    public static void markLevelSliceApplied() { levelSliceApplied = true; }
    public static void markSectionManagerApplied() { sectionManagerApplied = true; }
    public static void markUploadAckApplied() { uploadAckApplied = true; }
    public static void markHookInjectionFailed() { anyHookInjectionFailed = true; }

    public static void confirmBlockRendererExecuted() {
        if (!blockRendererConfirmed) {
            blockRendererConfirmed = true;
            maybeLogConfirmedSummary();
        }
    }

    public static void confirmOcclusionCacheExecuted() {
        if (!occlusionCacheConfirmed) {
            occlusionCacheConfirmed = true;
            maybeLogConfirmedSummary();
        }
    }

    public static void confirmFluidRendererExecuted() {
        if (!fluidRendererConfirmed) {
            fluidRendererConfirmed = true;
            maybeLogConfirmedSummary();
            // DIR-065-03 / DIR-066-02: if the initial terrain hook summary already ran before
            // the first fluid chunk was meshed, emit exactly one confirmation log atomically.
            if (confirmedSummaryLogged.get()) {
                maybeLogFluidConfirmed();
            }
        }
    }

    public static void confirmLightDataAccessExecuted() {
        if (!lightDataAccessConfirmed) {
            lightDataAccessConfirmed = true;
            maybeLogConfirmedSummary();
        }
    }

    public static void confirmLevelSliceExecuted() {
        if (!levelSliceConfirmed) {
            levelSliceConfirmed = true;
            maybeLogConfirmedSummary();
        }
    }

    public static void confirmSectionManagerExecuted() {
        if (!sectionManagerConfirmed) {
            sectionManagerConfirmed = true;
            maybeLogConfirmedSummary();
        }
    }

    public static void confirmUploadAckExecuted() {
        if (!uploadAckConfirmed) {
            uploadAckConfirmed = true;
            maybeLogConfirmedSummary();
        }
    }

    private static void maybeLogConfirmedSummary() {
        if (blockRendererConfirmed && occlusionCacheConfirmed
                && lightDataAccessConfirmed && levelSliceConfirmed
                && confirmedSummaryLogged.compareAndSet(false, true)) {
            boolean fluidIncluded = fluidRendererConfirmed;
            if (fluidIncluded) {
                fluidConfirmedLogged.set(true);
            }
            summaryLogCount.incrementAndGet();
            LOGGER.info("[SodiumRenderCompat] Runtime hooks confirmed: status={} version={} applied={} confirmed={}",
                    status(), sodiumVersion(), adapterSummary(), confirmedSummary());
            // Linearization guard (DIR-066-02): if fluid confirmed concurrently right after
            // we read fluidIncluded=false, ensure the late fluid confirmation still logs once.
            if (!fluidIncluded && fluidRendererConfirmed) {
                maybeLogFluidConfirmed();
            }
        }
    }

    private static void maybeLogFluidConfirmed() {
        if (fluidConfirmedLogged.compareAndSet(false, true)) {
            fluidLogCount.incrementAndGet();
            LOGGER.info("[SodiumRenderCompat] Fluid suppression hook confirmed at runtime: "
                            + "status={} version={} applied={} confirmed={}",
                    status(), sodiumVersion(), adapterSummary(), confirmedSummary());
        }
    }

    /** Test-only observability counters for concurrent exact-once logging verification (DIR-066-02). */
    public static int summaryLogCountForTest() { return summaryLogCount.get(); }
    public static int fluidLogCountForTest() { return fluidLogCount.get(); }

    public static boolean isBlockRendererApplied() { return blockRendererApplied; }
    public static boolean isOcclusionCacheApplied() { return occlusionCacheApplied; }
    public static boolean isFluidRendererApplied() { return fluidRendererApplied; }
    public static boolean isLightDataAccessApplied() { return lightDataAccessApplied; }
    public static boolean isLevelSliceApplied() { return levelSliceApplied; }
    public static boolean isSectionManagerApplied() { return sectionManagerApplied; }
    public static boolean isUploadAckApplied() { return uploadAckApplied; }

    public static boolean isBlockRendererConfirmed() { return blockRendererConfirmed; }
    public static boolean isOcclusionCacheConfirmed() { return occlusionCacheConfirmed; }
    public static boolean isFluidRendererConfirmed() { return fluidRendererConfirmed; }
    public static boolean isLightDataAccessConfirmed() { return lightDataAccessConfirmed; }
    public static boolean isLevelSliceConfirmed() { return levelSliceConfirmed; }
    public static boolean isSectionManagerConfirmed() { return sectionManagerConfirmed; }
    public static boolean isUploadAckConfirmed() { return uploadAckConfirmed; }

    /** True when both Sodium task-creation and upload-ack hooks are applied and confirmed. */
    public static boolean isRealUploadAckAvailable() {
        return sectionManagerApplied && uploadAckApplied;
    }

    public static boolean isAnyAdapterApplied() {
        return blockRendererApplied || occlusionCacheApplied || fluidRendererApplied
                || lightDataAccessApplied || levelSliceApplied;
    }

    public static boolean areAllCoreAdaptersApplied() {
        return blockRendererApplied && occlusionCacheApplied && fluidRendererApplied
                && lightDataAccessApplied && levelSliceApplied;
    }

    public static boolean areAllCoreAdaptersConfirmed() {
        return blockRendererConfirmed && occlusionCacheConfirmed && fluidRendererConfirmed
                && lightDataAccessConfirmed && levelSliceConfirmed;
    }

    public static CompatStatus status() {
        if (!isSodiumLoaded()) {
            return CompatStatus.NOT_PRESENT;
        }
        if (anyHookInjectionFailed) {
            return isSupportedSodiumVersion() ? CompatStatus.DEGRADED : CompatStatus.UNSUPPORTED;
        }
        if (!isAnyAdapterApplied()) {
            return isSupportedSodiumVersion() ? CompatStatus.PENDING : CompatStatus.UNSUPPORTED;
        }
        if (areAllCoreAdaptersConfirmed()) {
            return CompatStatus.HOOK_CONFIRMED;
        }
        if (areAllCoreAdaptersApplied()) {
            return CompatStatus.APPLIED;
        }
        return CompatStatus.DEGRADED;
    }

    public static String adapterSummary() {
        return formatFlags(blockRendererApplied, occlusionCacheApplied, fluidRendererApplied,
                lightDataAccessApplied, levelSliceApplied, sectionManagerApplied, uploadAckApplied);
    }

    public static String confirmedSummary() {
        return formatFlags(blockRendererConfirmed, occlusionCacheConfirmed, fluidRendererConfirmed,
                lightDataAccessConfirmed, levelSliceConfirmed, sectionManagerConfirmed, uploadAckConfirmed);
    }

    private static String formatFlags(boolean block, boolean occlusion, boolean fluid, boolean light,
                                      boolean slice, boolean sectionMgr, boolean uploadAck) {
        if (!block && !occlusion && !fluid && !light && !slice && !sectionMgr && !uploadAck) {
            return "none";
        }
        StringBuilder sb = new StringBuilder();
        appendFlag(sb, block, "block");
        appendFlag(sb, occlusion, "occlusion");
        appendFlag(sb, fluid, "fluid");
        appendFlag(sb, light, "light");
        appendFlag(sb, slice, "slice");
        appendFlag(sb, sectionMgr, "sectionMgr");
        appendFlag(sb, uploadAck, "uploadAck");
        return sb.toString();
    }

    private static void appendFlag(StringBuilder sb, boolean flag, String name) {
        if (!flag) return;
        if (!sb.isEmpty()) sb.append('+');
        sb.append(name);
    }

    /** Test-only overrides. */
    public static void setSodiumEnvironmentForTest(Boolean loaded, String version) {
        sodiumLoadedOverride = loaded;
        sodiumVersionOverride = version;
    }

    /** Test-only reset helper. */
    public static void resetForTest() {
        sodiumLoadedOverride = null;
        sodiumVersionOverride = null;
        blockRendererApplied = false;
        occlusionCacheApplied = false;
        fluidRendererApplied = false;
        lightDataAccessApplied = false;
        levelSliceApplied = false;
        sectionManagerApplied = false;
        uploadAckApplied = false;
        blockRendererConfirmed = false;
        occlusionCacheConfirmed = false;
        fluidRendererConfirmed = false;
        lightDataAccessConfirmed = false;
        levelSliceConfirmed = false;
        sectionManagerConfirmed = false;
        uploadAckConfirmed = false;
        anyHookInjectionFailed = false;
        confirmedSummaryLogged.set(false);
        fluidConfirmedLogged.set(false);
        summaryLogCount.set(0);
        fluidLogCount.set(0);
    }
}
