package com.director.timeline.model.camera;

/**
 * 摄像机投影模式（Phase 3.0 正交相机专项）。
 *
 * <ul>
 *   <li>{@link #PERSPECTIVE} — 默认透视投影（兼容全部既有工程与镜头）。</li>
 *   <li>{@link #TRUE_ORTHO} — 真正交投影（{@code Matrix4f.setOrtho}，推荐 Vanilla / Sodium 建筑图纸）。</li>
 *   <li>{@link #SHADER_COMPAT_TELEPHOTO} — 光影兼容超长焦伪正交（保持透视矩阵 + 极小 FOV 自动拉远，兼容 Iris / BSL 光影）。</li>
 * </ul>
 */
public enum CameraProjectionMode {
    PERSPECTIVE,
    TRUE_ORTHO,
    SHADER_COMPAT_TELEPHOTO;

    public boolean isOrthographicLike() {
        return this == TRUE_ORTHO || this == SHADER_COMPAT_TELEPHOTO;
    }
}
