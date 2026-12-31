package com.director.client.camera;

import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.Optional;

/**
 * Pure, headless-testable orthographic auto-framing calculator (Phase 2.12-B).
 *
 * <p>Projects any world-space bounding box into the camera's rotated & rolled view basis
 * and computes the minimal vertical viewport height {@code H} (blocks) + framing center
 * needed to fit the entire target with configurable per-side margin (default 5%).</p>
 */
public final class OrthoAutoFraming {

    public static final float DEFAULT_MARGIN_RATIO = 0.05f;

    public record FitResult(
            Vec3d targetCenter,
            float orthoVerticalHeight,
            float orthoHalfHeight,
            float projectedWidth,
            float projectedHeight
    ) {}

    private OrthoAutoFraming() {}

    /** Merge multiple world-space bounding boxes, safely ignoring nulls and invalid/NaN boxes. */
    public static Optional<Box> mergeBounds(Iterable<Box> boxes) {
        if (boxes == null) return Optional.empty();
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        boolean found = false;
        for (Box b : boxes) {
            if (!isValidBox(b)) continue;
            if (b.minX < minX) minX = b.minX;
            if (b.minY < minY) minY = b.minY;
            if (b.minZ < minZ) minZ = b.minZ;
            if (b.maxX > maxX) maxX = b.maxX;
            if (b.maxY > maxY) maxY = b.maxY;
            if (b.maxZ > maxZ) maxZ = b.maxZ;
            found = true;
        }
        if (!found) return Optional.empty();
        Box merged = new Box(minX, minY, minZ, maxX, maxY, maxZ);
        return isNonDegenerate(merged) ? Optional.of(merged) : Optional.empty();
    }

    /**
     * Compute one-shot orthographic auto-framing for {@code worldBounds} keeping current
     * {@code yawDeg}, {@code pitchDeg}, and {@code rollDeg}.
     */
    public static Optional<FitResult> computeFit(
            Box worldBounds,
            float yawDeg,
            float pitchDeg,
            float rollDeg,
            float aspect,
            float marginRatio) {
        if (!isValidBox(worldBounds) || !isNonDegenerate(worldBounds)) {
            return Optional.empty();
        }
        float safeAspect = CameraProjectionMath.sanitizeAspect(aspect);
        float safeMargin = Float.isFinite(marginRatio) ? Math.clamp(marginRatio, 0.0f, 0.45f) : DEFAULT_MARGIN_RATIO;

        double yawRad = Math.toRadians(Float.isFinite(yawDeg) ? yawDeg : 0.0f);
        double pitchRad = Math.toRadians(Float.isFinite(pitchDeg) ? Math.clamp(pitchDeg, -89.9f, 89.9f) : 0.0f);
        double rollRad = Math.toRadians(Float.isFinite(rollDeg) ? rollDeg : 0.0f);

        Vec3d forward = new Vec3d(
                -Math.sin(yawRad) * Math.cos(pitchRad),
                -Math.sin(pitchRad),
                Math.cos(yawRad) * Math.cos(pitchRad)).normalize();
        Vec3d right0 = new Vec3d(-Math.cos(yawRad), 0.0, -Math.sin(yawRad)).normalize();
        Vec3d up0 = right0.crossProduct(forward).normalize();

        double cosR = Math.cos(rollRad);
        double sinR = Math.sin(rollRad);
        Vec3d right = right0.multiply(cosR).add(up0.multiply(sinR)).normalize();
        Vec3d up = up0.multiply(cosR).subtract(right0.multiply(sinR)).normalize();

        double minR = Double.POSITIVE_INFINITY, maxR = Double.NEGATIVE_INFINITY;
        double minU = Double.POSITIVE_INFINITY, maxU = Double.NEGATIVE_INFINITY;
        double minF = Double.POSITIVE_INFINITY, maxF = Double.NEGATIVE_INFINITY;

        double[] xs = { worldBounds.minX, worldBounds.maxX };
        double[] ys = { worldBounds.minY, worldBounds.maxY };
        double[] zs = { worldBounds.minZ, worldBounds.maxZ };
        for (double x : xs) {
            for (double y : ys) {
                for (double z : zs) {
                    Vec3d p = new Vec3d(x, y, z);
                    double pr = p.dotProduct(right);
                    double pu = p.dotProduct(up);
                    double pf = p.dotProduct(forward);
                    if (pr < minR) minR = pr;
                    if (pr > maxR) maxR = pr;
                    if (pu < minU) minU = pu;
                    if (pu > maxU) maxU = pu;
                    if (pf < minF) minF = pf;
                    if (pf > maxF) maxF = pf;
                }
            }
        }

        double projW = Math.max(0.0, maxR - minR);
        double projH = Math.max(0.0, maxU - minU);
        if (projW < 1e-5 && projH < 1e-5) {
            return Optional.empty();
        }

        double marginScale = 1.0 + 2.0 * safeMargin;
        double requiredH = Math.max(projH, projW / safeAspect) * marginScale;
        float verticalH = CameraProjectionMath.sanitizeVerticalHeight((float) requiredH);
        float halfH = verticalH * 0.5f;

        Vec3d center = right.multiply((minR + maxR) * 0.5)
                .add(up.multiply((minU + maxU) * 0.5))
                .add(forward.multiply((minF + maxF) * 0.5));

        return Optional.of(new FitResult(center, verticalH, halfH, (float) projW, (float) projH));
    }

    private static boolean isValidBox(Box b) {
        if (b == null) return false;
        return Double.isFinite(b.minX) && Double.isFinite(b.minY) && Double.isFinite(b.minZ)
                && Double.isFinite(b.maxX) && Double.isFinite(b.maxY) && Double.isFinite(b.maxZ)
                && b.maxX >= b.minX && b.maxY >= b.minY && b.maxZ >= b.minZ;
    }

    private static boolean isNonDegenerate(Box b) {
        return (b.maxX - b.minX) > 1e-5 || (b.maxY - b.minY) > 1e-5 || (b.maxZ - b.minZ) > 1e-5;
    }
}
