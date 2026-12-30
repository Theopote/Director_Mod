package com.director.client.camera;

/**
 * Pure-logic GPU resource lifecycle state machine for {@link CameraDepthOfField}.
 * <p>
 * Keeps Director-owned GPU resources ({@code colorCopy} and {@code lensBuffer}) allocated
 * on-demand, reuses them across consecutive frames and short inactive gaps (within
 * {@link #DEFAULT_IDLE_RELEASE_GRACE_NANOS}), resizes on dimension changes, invalidates and
 * recreates on Iris shader-pack switches, guards against duplicate same-frame execution, and
 * releases Director-owned resources once idle grace expires or when Iris compat falls back or an
 * explicit lifecycle event occurs.
 */
public final class CameraDepthOfFieldLifecycle {
    /** Default idle grace period (3.0 seconds) before releasing cached DoF GPU resources. */
    public static final long DEFAULT_IDLE_RELEASE_GRACE_NANOS = 3_000_000_000L;

    public enum Action {
        SKIP,
        KEEP_IDLE_AND_SKIP,
        RELEASE_AND_SKIP,
        CREATE_AND_RENDER,
        RESIZE_AND_RENDER,
        RECREATE_AND_RENDER,
        REUSE_AND_RENDER
    }

    public record FrameContext(
            boolean irisBlocked,
            boolean timelineOwner,
            boolean validDoF,
            boolean auxiliaryPass,
            int width,
            int height,
            long nowNanos,
            IrisDepthOfFieldCompat.BackendMode backendMode,
            IrisDepthOfFieldCompat.FallbackReason fallbackReason,
            long shaderPackRevision,
            long frameId
    ) {
        /** Backwards-compatible constructor for native Vanilla/Sodium lifecycle tests. */
        public FrameContext(
                boolean irisBlocked,
                boolean timelineOwner,
                boolean validDoF,
                boolean auxiliaryPass,
                int width,
                int height,
                long nowNanos
        ) {
            this(irisBlocked, timelineOwner, validDoF, auxiliaryPass, width, height, nowNanos,
                    irisBlocked ? IrisDepthOfFieldCompat.BackendMode.IRIS_FALLBACK
                            : IrisDepthOfFieldCompat.BackendMode.NATIVE,
                    irisBlocked ? IrisDepthOfFieldCompat.FallbackReason.IRIS_BRIDGE_UNAVAILABLE
                            : IrisDepthOfFieldCompat.FallbackReason.NONE,
                    0L, 0L);
        }
    }

    public record Stats(
            int createCount,
            int resizeCount,
            int releaseCount,
            int uniformUploadCount,
            int renderCount,
            int skipCount,
            int colorCopyCount,
            int depthCopyCount,
            int fallbackCount,
            long lastCpuSubmitNanos,
            boolean allocated,
            int allocatedWidth,
            int allocatedHeight,
            long theoreticalColorCopyBytes,
            IrisDepthOfFieldCompat.BackendMode backendMode,
            IrisDepthOfFieldCompat.FallbackReason lastFallbackReason
    ) {
        public double lastCpuSubmitMillis() {
            return lastCpuSubmitNanos / 1_000_000.0;
        }

        /** Theoretical single RGBA8 color-copy texture capacity (NOT measured GPU VRAM). */
        public double theoreticalColorCopyMiB() {
            return theoreticalColorCopyBytes / (1024.0 * 1024.0);
        }
    }

    private final long idleReleaseGraceNanos;

    private boolean allocated;
    private int allocatedWidth;
    private int allocatedHeight;
    private long allocatedShaderPackRevision;
    private long idleSinceNanos = -1L;
    private volatile long lifecycleEpoch = 0L;
    private long lastRenderedFrameId = 0L;

    private int cachedNearPlane;
    private int cachedFarPlane;
    private int cachedFocusDistance;
    private int cachedAperture;
    private boolean lensUploaded;

    private int createCount;
    private int resizeCount;
    private int releaseCount;
    private int uniformUploadCount;
    private int renderCount;
    private int skipCount;
    private int colorCopyCount;
    private int depthCopyCount;
    private int fallbackCount;
    private volatile long lastCpuSubmitNanos;
    private volatile IrisDepthOfFieldCompat.BackendMode currentBackendMode = IrisDepthOfFieldCompat.BackendMode.NATIVE;
    private volatile IrisDepthOfFieldCompat.FallbackReason lastFallbackReason = IrisDepthOfFieldCompat.FallbackReason.NONE;

    public CameraDepthOfFieldLifecycle() {
        this(DEFAULT_IDLE_RELEASE_GRACE_NANOS);
    }

    public CameraDepthOfFieldLifecycle(long idleReleaseGraceNanos) {
        if (idleReleaseGraceNanos < 0L) {
            throw new IllegalArgumentException("idleReleaseGraceNanos must be >= 0");
        }
        this.idleReleaseGraceNanos = idleReleaseGraceNanos;
    }

    public long idleReleaseGraceNanos() {
        return idleReleaseGraceNanos;
    }

    public long lastRenderedFrameId() {
        return lastRenderedFrameId;
    }

    public Action evaluateFrame(FrameContext ctx) {
        if (ctx == null || ctx.auxiliaryPass()) {
            skipCount++;
            return Action.SKIP;
        }

        IrisDepthOfFieldCompat.BackendMode mode = ctx.backendMode() != null
                ? ctx.backendMode()
                : (ctx.irisBlocked() ? IrisDepthOfFieldCompat.BackendMode.IRIS_FALLBACK
                        : IrisDepthOfFieldCompat.BackendMode.NATIVE);
        IrisDepthOfFieldCompat.FallbackReason reason = ctx.fallbackReason() != null
                ? ctx.fallbackReason()
                : IrisDepthOfFieldCompat.FallbackReason.NONE;

        currentBackendMode = mode;

        if (ctx.irisBlocked()) {
            idleSinceNanos = -1L;
            skipCount++;
            if (reason != IrisDepthOfFieldCompat.FallbackReason.DUPLICATE_FRAME_PASS
                    && reason != IrisDepthOfFieldCompat.FallbackReason.AUXILIARY_PASS) {
                fallbackCount++;
                lastFallbackReason = reason;
            }
            return allocated ? Action.RELEASE_AND_SKIP : Action.SKIP;
        }

        if (ctx.frameId() > 0L && ctx.frameId() == lastRenderedFrameId) {
            skipCount++;
            return Action.SKIP;
        }

        boolean active = ctx.timelineOwner() && ctx.validDoF() && ctx.width() > 0 && ctx.height() > 0;
        if (!active) {
            if (!allocated) {
                idleSinceNanos = -1L;
                skipCount++;
                return Action.SKIP;
            }
            if (ctx.shaderPackRevision() != allocatedShaderPackRevision) {
                idleSinceNanos = -1L;
                skipCount++;
                return Action.RELEASE_AND_SKIP;
            }
            if (idleSinceNanos < 0L) {
                idleSinceNanos = ctx.nowNanos();
                skipCount++;
                return idleReleaseGraceNanos == 0L ? Action.RELEASE_AND_SKIP : Action.KEEP_IDLE_AND_SKIP;
            }
            long elapsed = ctx.nowNanos() - idleSinceNanos;
            skipCount++;
            if (elapsed >= idleReleaseGraceNanos) {
                return Action.RELEASE_AND_SKIP;
            }
            return Action.KEEP_IDLE_AND_SKIP;
        }

        lastFallbackReason = IrisDepthOfFieldCompat.FallbackReason.NONE;
        idleSinceNanos = -1L;
        if (!allocated) {
            return Action.CREATE_AND_RENDER;
        }
        if (ctx.shaderPackRevision() != allocatedShaderPackRevision) {
            return Action.RECREATE_AND_RENDER;
        }
        if (ctx.width() != allocatedWidth || ctx.height() != allocatedHeight) {
            return Action.RESIZE_AND_RENDER;
        }
        return Action.REUSE_AND_RENDER;
    }

    public void onCreated(int width, int height) {
        onCreated(width, height, 0L);
    }

    public void onCreated(int width, int height, long shaderPackRevision) {
        allocated = true;
        allocatedWidth = width;
        allocatedHeight = height;
        allocatedShaderPackRevision = shaderPackRevision;
        idleSinceNanos = -1L;
        lensUploaded = false;
        lifecycleEpoch++;
        createCount++;
    }

    public void onResized(int width, int height) {
        allocated = true;
        allocatedWidth = width;
        allocatedHeight = height;
        idleSinceNanos = -1L;
        lifecycleEpoch++;
        resizeCount++;
    }

    public void onColorCopied() {
        colorCopyCount++;
    }

    public void onDepthCopied() {
        depthCopyCount++;
    }

    public void onRendered() {
        onRendered(-1L, 0L);
    }

    public void onRendered(long cpuSubmitNanos) {
        onRendered(cpuSubmitNanos, 0L);
    }

    public void onRendered(long cpuSubmitNanos, long frameId) {
        renderCount++;
        if (frameId > 0L) {
            lastRenderedFrameId = frameId;
        }
        if (cpuSubmitNanos >= 0L) {
            lastCpuSubmitNanos = cpuSubmitNanos;
        }
    }

    public void onFallback(IrisDepthOfFieldCompat.FallbackReason reason) {
        currentBackendMode = IrisDepthOfFieldCompat.BackendMode.IRIS_FALLBACK;
        if (reason != null) {
            lastFallbackReason = reason;
        }
        fallbackCount++;
    }

    public void onReleased() {
        if (allocated) {
            releaseCount++;
        }
        allocated = false;
        allocatedWidth = 0;
        allocatedHeight = 0;
        allocatedShaderPackRevision = 0L;
        idleSinceNanos = -1L;
        lensUploaded = false;
        lastCpuSubmitNanos = 0L;
        lifecycleEpoch++;
    }

    /** Monotonic epoch incremented on create, resize, and release to guard async close tasks. */
    public long lifecycleEpoch() {
        return lifecycleEpoch;
    }

    /** Returns {@code true} only if no newer create/resize/release happened since {@code expectedEpoch}. */
    public boolean matchesEpoch(long expectedEpoch) {
        return lifecycleEpoch == expectedEpoch;
    }

    public boolean needsLensUpload(float nearPlane, float farPlane, float focusDistance, float aperture) {
        if (!lensUploaded) {
            return true;
        }
        return Float.floatToRawIntBits(nearPlane) != cachedNearPlane
                || Float.floatToRawIntBits(farPlane) != cachedFarPlane
                || Float.floatToRawIntBits(focusDistance) != cachedFocusDistance
                || Float.floatToRawIntBits(aperture) != cachedAperture;
    }

    public void markLensUploaded(float nearPlane, float farPlane, float focusDistance, float aperture) {
        cachedNearPlane = Float.floatToRawIntBits(nearPlane);
        cachedFarPlane = Float.floatToRawIntBits(farPlane);
        cachedFocusDistance = Float.floatToRawIntBits(focusDistance);
        cachedAperture = Float.floatToRawIntBits(aperture);
        lensUploaded = true;
        uniformUploadCount++;
    }

    public boolean isAllocated() {
        return allocated;
    }

    public boolean isLensUploaded() {
        return lensUploaded;
    }

    public IrisDepthOfFieldCompat.BackendMode currentBackendMode() {
        return currentBackendMode;
    }

    public IrisDepthOfFieldCompat.FallbackReason lastFallbackReason() {
        return lastFallbackReason;
    }

    public Stats stats() {
        long theoreticalBytes = allocated && allocatedWidth > 0 && allocatedHeight > 0
                ? (long) allocatedWidth * allocatedHeight * 4L
                : 0L;
        return new Stats(
                createCount,
                resizeCount,
                releaseCount,
                uniformUploadCount,
                renderCount,
                skipCount,
                colorCopyCount,
                depthCopyCount,
                fallbackCount,
                lastCpuSubmitNanos,
                allocated,
                allocatedWidth,
                allocatedHeight,
                theoreticalBytes,
                currentBackendMode,
                lastFallbackReason
        );
    }

    public void resetStatsForTest() {
        createCount = 0;
        resizeCount = 0;
        releaseCount = 0;
        uniformUploadCount = 0;
        renderCount = 0;
        skipCount = 0;
        colorCopyCount = 0;
        depthCopyCount = 0;
        fallbackCount = 0;
        lastCpuSubmitNanos = 0L;
        lastRenderedFrameId = 0L;
        currentBackendMode = IrisDepthOfFieldCompat.BackendMode.NATIVE;
        lastFallbackReason = IrisDepthOfFieldCompat.FallbackReason.NONE;
    }
}
