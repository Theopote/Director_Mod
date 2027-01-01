package com.director.client.camera;

import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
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

    /** World-space picking ray. */
    public record PickRay(Vec3d origin, Vec3d direction) {}

    /**
     * Compute a world-space picking ray from NDC coordinates ({@code ndcX, ndcY in [-1, 1]}).
     *
     * <p>In perspective mode all rays share {@code cameraPos} as origin and diverge by screen position.
     * In true orthographic mode all rays share the same parallel forward direction while each screen
     * coordinate shifts its world-space ray origin along the camera's near plane.</p>
     */
    public static PickRay computePickRay(
            Vec3d cameraPos,
            Quaternionf cameraRotation,
            Matrix4f projection,
            float ndcX,
            float ndcY,
            boolean orthographic) {
        Vec3d safeCamPos = cameraPos != null ? cameraPos : Vec3d.ZERO;
        Quaternionf q = cameraRotation != null ? cameraRotation : new Quaternionf();
        Matrix4f invProj = new Matrix4f(projection).invert();

        Vector4f nearClip = new Vector4f(ndcX, ndcY, -1.0f, 1.0f).mul(invProj);
        Vector4f farClip = new Vector4f(ndcX, ndcY, 1.0f, 1.0f).mul(invProj);
        if (Math.abs(nearClip.w) > 1e-7f) nearClip.div(nearClip.w);
        if (Math.abs(farClip.w) > 1e-7f) farClip.div(farClip.w);

        Vec3d viewDir = new Vec3d(
                farClip.x - nearClip.x,
                farClip.y - nearClip.y,
                farClip.z - nearClip.z).normalize();
        Vec3d worldDir = rotateByQuaternion(q, viewDir).normalize();

        if (!orthographic) {
            return new PickRay(safeCamPos, worldDir);
        }
        // True orthographic: ray starts on the near plane at the unprojected screen offset
        Vec3d nearOffsetWorld = rotateByQuaternion(q, new Vec3d(nearClip.x, nearClip.y, nearClip.z));
        return new PickRay(safeCamPos.add(nearOffsetWorld), worldDir);
    }

    /**
     * Recover positive camera-space linear depth {@code d in [near, far]} from a standard OpenGL
     * normalized depth buffer sample {@code depth01 in [0, 1]} ({@code NDC z in [-1, 1]}).
     *
     * <p>In true orthographic projection depth is linear: {@code d = n + z * (f - n)}.
     * In perspective projection depth is hyperbolic: {@code d = (n * f) / (f - z * (f - n))}.</p>
     */
    public static float linearizeDepth(float depth01, float nearPlane, float farPlane, boolean orthographic) {
        float safeNear = sanitizeNearPlane(nearPlane);
        float safeFar = sanitizeFarPlane(farPlane, safeNear);
        float z = Float.isFinite(depth01) ? Math.clamp(depth01, 0.0f, 1.0f) : 1.0f;
        float range = safeFar - safeNear;
        if (orthographic) {
            return safeNear + z * range;
        }
        float denom = Math.max(safeFar - z * range, 1e-5f);
        return (safeNear * safeFar) / denom;
    }

    /** Check whether a screen/framebuffer point lies inside the active viewport rectangle (excluding letterbox bars). */
    public static boolean isInsideActiveViewport(double x, double y, float innerX, float innerY, float innerW, float innerH) {
        return x >= innerX && x <= (innerX + innerW) && y >= innerY && y <= (innerY + innerH);
    }

    private static Vec3d rotateByQuaternion(Quaternionf q, Vec3d v) {
        float x = (float) v.x;
        float y = (float) v.y;
        float z = (float) v.z;
        float qx = q.x, qy = q.y, qz = q.z, qw = q.w;
        float cx1 = qy * z - qz * y;
        float cy1 = qz * x - qx * z;
        float cz1 = qx * y - qy * x;
        float rx = x + 2.0f * (qy * cz1 - qz * cy1 + qw * cx1);
        float ry = y + 2.0f * (qz * cx1 - qx * cz1 + qw * cy1);
        float rz = z + 2.0f * (qx * cy1 - qy * cx1 + qw * cz1);
        return new Vec3d(rx, ry, rz);
    }
}
