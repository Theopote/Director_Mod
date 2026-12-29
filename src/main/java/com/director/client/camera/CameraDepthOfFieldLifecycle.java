package com.director.client.camera;

/**
 * Pure-logic GPU resource lifecycle state machine for {@link CameraDepthOfField}.
 * <p>
 * Keeps GPU resources allocated on-demand, reuses them across consecutive frames and short
 * inactive gaps (within {@link #DEFAULT_IDLE_RELEASE_GRACE_NANOS}), resizes on dimension changes,
 * and releases them once idle grace expires or when an Iris shader pack / explicit lifecycle event
 * takes over.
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
        REUSE_AND_RENDER
    }

    public record FrameContext(
            boolean irisBlocked,
            boolean timelineOwner,
            boolean validDoF,
            boolean auxiliaryPass,
            int width,
            int height,
            long nowNanos
    ) {}

    public record Stats(
            int createCount,
            int resizeCount,
            int releaseCount,
            int uniformUploadCount,
            int renderCount,
            int skipCount,
            boolean allocated,
            int allocatedWidth,
            int allocatedHeight
    ) {}

    private final long idleReleaseGraceNanos;

    private boolean allocated;
    private int allocatedWidth;
    private int allocatedHeight;
    private long idleSinceNanos = -1L;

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

    public Action evaluateFrame(FrameContext ctx) {
        if (ctx == null || ctx.auxiliaryPass()) {
            skipCount++;
            return Action.SKIP;
        }
        if (ctx.irisBlocked()) {
            idleSinceNanos = -1L;
            skipCount++;
            return allocated ? Action.RELEASE_AND_SKIP : Action.SKIP;
        }

        boolean active = ctx.timelineOwner() && ctx.validDoF() && ctx.width() > 0 && ctx.height() > 0;
        if (!active) {
            if (!allocated) {
                idleSinceNanos = -1L;
                skipCount++;
                return Action.SKIP;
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

        idleSinceNanos = -1L;
        if (!allocated) {
            return Action.CREATE_AND_RENDER;
        }
        if (ctx.width() != allocatedWidth || ctx.height() != allocatedHeight) {
            return Action.RESIZE_AND_RENDER;
        }
        return Action.REUSE_AND_RENDER;
    }

    public void onCreated(int width, int height) {
        allocated = true;
        allocatedWidth = width;
        allocatedHeight = height;
        idleSinceNanos = -1L;
        lensUploaded = false;
        createCount++;
    }

    public void onResized(int width, int height) {
        allocated = true;
        allocatedWidth = width;
        allocatedHeight = height;
        idleSinceNanos = -1L;
        resizeCount++;
    }

    public void onRendered() {
        renderCount++;
    }

    public void onReleased() {
        if (allocated) {
            releaseCount++;
        }
        allocated = false;
        allocatedWidth = 0;
        allocatedHeight = 0;
        idleSinceNanos = -1L;
        lensUploaded = false;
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

    public Stats stats() {
        return new Stats(
                createCount,
                resizeCount,
                releaseCount,
                uniformUploadCount,
                renderCount,
                skipCount,
                allocated,
                allocatedWidth,
                allocatedHeight
        );
    }

    public void resetStatsForTest() {
        createCount = 0;
        resizeCount = 0;
        releaseCount = 0;
        uniformUploadCount = 0;
        renderCount = 0;
        skipCount = 0;
    }
}
