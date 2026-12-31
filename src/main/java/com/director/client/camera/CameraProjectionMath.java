package com.director.client.camera;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * Pure, headless-testable orthographic projection matrix math (Phase 2.12-A).
 *
 * <p>Uses Minecraft world units (1 block = 1 m): vertical viewport height {@code H} yields
 * {@code halfH = H / 2} and {@code halfW = (H * aspect) / 2}, constructing a standard OpenGL
 * right-handed orthographic projection matrix ({@code NDC z in [-1, 1]}) via JOML
 * {@link Matrix4f#setOrtho(float, float, float, float, float, float)}.</p>
 */
public final class CameraProjectionMath {

    public static final float MIN_ORTHO_HALF_HEIGHT = 1.0f;
    public static final float MAX_ORTHO_HALF_HEIGHT = 1024.0f;
    public static final float DEFAULT_ORTHO_HALF_HEIGHT = 16.0f;
    public static final float DEFAULT_ORTHO_VERTICAL_HEIGHT = DEFAULT_ORTHO_HALF_HEIGHT * 2.0f;

    public static final float MIN_ASPECT = 0.05f;
    public static final float MAX_ASPECT = 20.0f;
    public static final float DEFAULT_ASPECT = 16.0f / 9.0f;

    public static final float MIN_NEAR_PLANE = 0.05f;
    public static final float MAX_NEAR_PLANE = 2048.0f;
    public static final float DEFAULT_NEAR_PLANE = 0.1f;
    public static final float MAX_FAR_PLANE = 16384.0f;
    public static final float DEFAULT_FAR_PLANE = 1000.0f;

    private CameraProjectionMath() {}

    public static float sanitizeHalfHeight(float halfHeightBlocks) {
        if (!Float.isFinite(halfHeightBlocks) || halfHeightBlocks <= 0.0f) {
            return DEFAULT_ORTHO_HALF_HEIGHT;
        }
        return Math.clamp(halfHeightBlocks, MIN_ORTHO_HALF_HEIGHT, MAX_ORTHO_HALF_HEIGHT);
    }

    public static float sanitizeVerticalHeight(float verticalHeightBlocks) {
        if (!Float.isFinite(verticalHeightBlocks) || verticalHeightBlocks <= 0.0f) {
            return DEFAULT_ORTHO_VERTICAL_HEIGHT;
        }
        return sanitizeHalfHeight(verticalHeightBlocks * 0.5f) * 2.0f;
    }

    public static float sanitizeAspect(float aspect) {
        if (!Float.isFinite(aspect) || aspect <= 1e-4f) {
            return DEFAULT_ASPECT;
        }
        return Math.clamp(aspect, MIN_ASPECT, MAX_ASPECT);
    }

    public static float sanitizeNearPlane(float nearPlane) {
        if (!Float.isFinite(nearPlane) || nearPlane <= 0.0f) {
            return DEFAULT_NEAR_PLANE;
        }
        return Math.clamp(nearPlane, MIN_NEAR_PLANE, MAX_NEAR_PLANE);
    }

    public static float sanitizeFarPlane(float farPlane, float safeNearPlane) {
        float minFar = safeNearPlane + 1.0f;
        if (!Float.isFinite(farPlane) || farPlane <= safeNearPlane) {
            return Math.max(minFar, DEFAULT_FAR_PLANE);
        }
        return Math.clamp(Math.max(farPlane, minFar), minFar, MAX_FAR_PLANE);
    }

    /**
     * Build a true orthographic projection matrix from vertical viewport height {@code H} (blocks).
     */
    public static Matrix4f buildOrthographicProjection(
            Matrix4f dst,
            float verticalHeightBlocks,
            float aspect,
            float nearPlane,
            float farPlane) {
        return buildOrthographicProjectionFromHalfHeight(
                dst,
                sanitizeVerticalHeight(verticalHeightBlocks) * 0.5f,
                aspect,
                nearPlane,
                farPlane);
    }

    /**
     * Build a true orthographic projection matrix from vertical half-height {@code halfH = H / 2} (blocks).
     */
    public static Matrix4f buildOrthographicProjectionFromHalfHeight(
            Matrix4f dst,
            float halfHeightBlocks,
            float aspect,
            float nearPlane,
            float farPlane) {
        Matrix4f out = dst != null ? dst : new Matrix4f();
        float halfH = sanitizeHalfHeight(halfHeightBlocks);
        float safeAspect = sanitizeAspect(aspect);
        float halfW = halfH * safeAspect;
        float safeNear = sanitizeNearPlane(nearPlane);
        float safeFar = sanitizeFarPlane(farPlane, safeNear);
        return out.setOrtho(-halfW, halfW, -halfH, halfH, safeNear, safeFar);
    }

    /** Project a view-space 3D point into NDC coordinates ({@code [-1, 1]^3}). */
    public static Vector3f projectPoint(Matrix4f projection, Vector3f viewSpacePos) {
        Vector4f clip = new Vector4f(viewSpacePos.x, viewSpacePos.y, viewSpacePos.z, 1.0f).mul(projection);
        float invW = Math.abs(clip.w) > 1e-7f ? (1.0f / clip.w) : 1.0f;
        return new Vector3f(clip.x * invW, clip.y * invW, clip.z * invW);
    }

    /** Unproject an NDC coordinate back to view space via the inverse projection matrix. */
    public static Vector3f unprojectNdc(Matrix4f projection, float ndcX, float ndcY, float ndcZ) {
        Matrix4f inv = new Matrix4f(projection).invert();
        Vector4f view = new Vector4f(ndcX, ndcY, ndcZ, 1.0f).mul(inv);
        float invW = Math.abs(view.w) > 1e-7f ? (1.0f / view.w) : 1.0f;
        return new Vector3f(view.x * invW, view.y * invW, view.z * invW);
    }
}
