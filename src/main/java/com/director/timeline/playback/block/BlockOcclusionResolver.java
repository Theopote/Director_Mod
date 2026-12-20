package com.director.timeline.playback.block;

import com.director.core.container.Container;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.Camera;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.lang.ref.WeakReference;
import java.util.*;

/**
 * 遮挡透视解析器。
 *
 * <p>当存在有效摄像机视角 {@link CameraView} 时，按真实摄像机视线判断：
 * 若候选容器（已完成建好的前景容器）在屏幕空间与目标容器（正在播放动画的背景容器）投影重叠，
 * 且从摄像机射向目标容器的视线在到达目标前先穿过候选容器，则判定候选容器遮挡了目标容器。</p>
 *
 * <p>若处于无摄像机的无头测试环境，回退到三维包围盒交集检测。</p>
 */
public class BlockOcclusionResolver {
    private static final int MAX_CACHED_PAIRS = 1024;
    private static final double NEAR_PLANE = 0.05;
    private static final double SAMPLE_INSET = 0.05;

    /**
     * 不可变摄像机视角快照（用于确定性的预览与导出遮挡判断）。
     */
    public record CameraView(
            double posX, double posY, double posZ,
            double forwardX, double forwardY, double forwardZ,
            double rightX, double rightY, double rightZ,
            double upX, double upY, double upZ,
            double tanHalfFovY,
            double aspectRatio) {

        /**
         * 使用 Minecraft 标准的欧拉角约定构建摄像机视角：
         * yaw=0 朝 +Z，yaw=90 朝 -X，pitch=90 朝 -Y。
         */
        public static CameraView fromPolar(
                double x, double y, double z,
                float yawDeg, float pitchDeg,
                double fovYDeg, double aspectRatio) {
            double yawRad = Math.toRadians(yawDeg);
            double pitchRad = Math.toRadians(pitchDeg);
            double cosPitch = Math.cos(pitchRad);
            double fx = -Math.sin(yawRad) * cosPitch;
            double fy = -Math.sin(pitchRad);
            double fz = Math.cos(yawRad) * cosPitch;

            // right = normalize(forward x worldUp(0,1,0)) = (-fz, 0, fx)
            double rx = -fz;
            double ry = 0.0;
            double rz = fx;
            double rLen = Math.hypot(rx, rz);
            if (rLen < 1e-6) {
                rx = -Math.cos(yawRad);
                rz = -Math.sin(yawRad);
                rLen = Math.hypot(rx, rz);
            }
            if (rLen > 1e-6) {
                rx /= rLen;
                rz /= rLen;
            }

            // up = right x forward
            double ux = ry * fz - rz * fy;
            double uy = rz * fx - rx * fz;
            double uz = rx * fy - ry * fx;

            double clampedFov = Math.max(10.0, Math.min(160.0, fovYDeg));
            double tanHalfFov = Math.tan(Math.toRadians(clampedFov * 0.5));
            double safeAspect = aspectRatio > 0.05 ? aspectRatio : (16.0 / 9.0);
            return new CameraView(x, y, z, fx, fy, fz, rx, ry, rz, ux, uy, uz, tanHalfFov, safeAspect);
        }

        /**
         * 从当前 Minecraft 客户端摄像机采样视角；无头环境或未初始化时返回 {@code null}。
         */
        public static CameraView fromMinecraftClient() {
            try {
                MinecraftClient client = MinecraftClient.getInstance();
                if (client == null || client.gameRenderer == null) {
                    return null;
                }
                Camera camera = client.gameRenderer.getCamera();
                if (camera == null) {
                    return null;
                }
                Vec3d pos = camera.getPos();
                if (pos == null) {
                    return null;
                }
                double fov = client.options != null ? client.options.getFov().getValue() : 70.0;
                double aspect = 16.0 / 9.0;
                if (client.getWindow() != null
                        && client.getWindow().getFramebufferHeight() > 0
                        && client.getWindow().getFramebufferWidth() > 0) {
                    aspect = (double) client.getWindow().getFramebufferWidth()
                            / (double) client.getWindow().getFramebufferHeight();
                }
                return fromPolar(pos.x, pos.y, pos.z, camera.getYaw(), camera.getPitch(), fov, aspect);
            } catch (Throwable ignored) {
                return null;
            }
        }

        /**
         * 量化后的视角哈希，用于判断摄像机移动/旋转是否需要重新评估遮挡。
         */
        public long quantizedSignature() {
            long h = 17L;
            h = 31L * h + Math.round(posX * 20.0);
            h = 31L * h + Math.round(posY * 20.0);
            h = 31L * h + Math.round(posZ * 20.0);
            h = 31L * h + Math.round(forwardX * 1000.0);
            h = 31L * h + Math.round(forwardY * 1000.0);
            h = 31L * h + Math.round(forwardZ * 1000.0);
            h = 31L * h + Math.round(tanHalfFovY * 1000.0);
            return h;
        }
    }

    private record Pair(UUID target, UUID candidate) {}
    private record Hit(WeakReference<Container> target, WeakReference<Container> candidate, long targetRevision,
                       long candidateRevision, boolean occluding) {
        boolean matches(Container a, Container b) {
            return target.get() == a && candidate.get() == b && targetRevision == a.getGeometryRevision()
                    && candidateRevision == b.getGeometryRevision();
        }
    }

    // One bounded entry per pair for 3D overlap fallback.
    private final Map<Pair, Hit> cache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Pair, Hit> eldest) {
            return size() > MAX_CACHED_PAIRS;
        }
    };

    public Set<UUID> resolveOccludingContainers(Container target, Collection<Container> candidates) {
        return resolveOccludingContainers(target, candidates, null);
    }

    public Set<UUID> resolveOccludingContainers(Container target, Collection<Container> candidates, CameraView cameraView) {
        Set<UUID> result = new HashSet<>();
        if (target == null || candidates == null || candidates.isEmpty()) return result;
        Container.BoundingBox targetBox = target.getBoundingBox();
        if (targetBox == null) return result;

        if (cameraView != null) {
            ProjectedBounds targetProj = projectBox(targetBox, cameraView);
            if (targetProj == null) {
                return result;
            }
            for (Container candidate : candidates) {
                if (candidate == null || candidate.getId() == null) continue;
                Container.BoundingBox candBox = candidate.getBoundingBox();
                if (candBox == null) continue;
                if (isOccludingFromCamera(targetBox, targetProj, candBox, cameraView)) {
                    result.add(candidate.getId());
                }
            }
            return result;
        }

        for (Container candidate : candidates) {
            if (candidate == null || candidate.getId() == null) continue;
            Pair pair = new Pair(target.getId(), candidate.getId());
            Hit hit = cache.get(pair);
            if (hit == null || !hit.matches(target, candidate)) {
                boolean occluding = intersectsPositions(targetBox, candidate);
                hit = new Hit(new WeakReference<>(target), new WeakReference<>(candidate), target.getGeometryRevision(),
                        candidate.getGeometryRevision(), occluding);
                cache.put(pair, hit);
            }
            if (hit.occluding()) result.add(candidate.getId());
        }
        return result;
    }

    private record ProjectedBounds(double minU, double maxU, double minV, double maxV, double minZ, double maxZ) {}

    private static ProjectedBounds projectBox(Container.BoundingBox box, CameraView cam) {
        double x0 = box.getMin().getX();
        double y0 = box.getMin().getY();
        double z0 = box.getMin().getZ();
        double x1 = box.getMax().getX() + 1.0;
        double y1 = box.getMax().getY() + 1.0;
        double z1 = box.getMax().getZ() + 1.0;

        double minU = Double.POSITIVE_INFINITY, maxU = Double.NEGATIVE_INFINITY;
        double minV = Double.POSITIVE_INFINITY, maxV = Double.NEGATIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;

        double invTanY = 1.0 / cam.tanHalfFovY();
        double invTanX = invTanY / cam.aspectRatio();

        for (int ix = 0; ix < 2; ix++) {
            double wx = (ix == 0 ? x0 : x1) - cam.posX();
            for (int iy = 0; iy < 2; iy++) {
                double wy = (iy == 0 ? y0 : y1) - cam.posY();
                for (int iz = 0; iz < 2; iz++) {
                    double wz = (iz == 0 ? z0 : z1) - cam.posZ();
                    double cz = wx * cam.forwardX() + wy * cam.forwardY() + wz * cam.forwardZ();
                    if (cz < minZ) minZ = cz;
                    if (cz > maxZ) maxZ = cz;

                    double safeZ = Math.max(NEAR_PLANE, cz);
                    double cx = wx * cam.rightX() + wy * cam.rightY() + wz * cam.rightZ();
                    double cy = wx * cam.upX() + wy * cam.upY() + wz * cam.upZ();
                    double u = (cx / safeZ) * invTanX;
                    double v = (cy / safeZ) * invTanY;
                    if (u < minU) minU = u;
                    if (u > maxU) maxU = u;
                    if (v < minV) minV = v;
                    if (v > maxV) maxV = v;
                }
            }
        }

        // 完全在摄像机背后或在视锥之外
        if (maxZ <= NEAR_PLANE || maxU < -1.0 || minU > 1.0 || maxV < -1.0 || minV > 1.0) {
            return null;
        }
        return new ProjectedBounds(minU, maxU, minV, maxV, minZ, maxZ);
    }

    private static boolean isOccludingFromCamera(
            Container.BoundingBox targetBox,
            ProjectedBounds targetProj,
            Container.BoundingBox candBox,
            CameraView cam) {
        ProjectedBounds candProj = projectBox(candBox, cam);
        if (candProj == null) {
            return false;
        }
        // 屏幕空间投影无重叠 -> 候选容器在侧面，不遮挡目标
        if (candProj.maxU() < targetProj.minU() || candProj.minU() > targetProj.maxU()
                || candProj.maxV() < targetProj.minV() || candProj.minV() > targetProj.maxV()) {
            return false;
        }
        // 候选容器整体比目标更远 -> 在目标后方，不遮挡目标
        if (candProj.minZ() >= targetProj.maxZ() - 0.05) {
            return false;
        }

        double cx0 = candBox.getMin().getX();
        double cy0 = candBox.getMin().getY();
        double cz0 = candBox.getMin().getZ();
        double cx1 = candBox.getMax().getX() + 1.0;
        double cy1 = candBox.getMax().getY() + 1.0;
        double cz1 = candBox.getMax().getZ() + 1.0;

        double tx0 = targetBox.getMin().getX();
        double ty0 = targetBox.getMin().getY();
        double tz0 = targetBox.getMin().getZ();
        double tx1 = targetBox.getMax().getX() + 1.0;
        double ty1 = targetBox.getMax().getY() + 1.0;
        double tz1 = targetBox.getMax().getZ() + 1.0;

        double mx = (tx0 + tx1) * 0.5;
        double my = (ty0 + ty1) * 0.5;
        double mz = (tz0 + tz1) * 0.5;

        // 采样目标包围盒上的 3x3x3 网格点（覆盖中心、面、棱、角点，确保局部遮挡也能准确命中）
        double ix0 = Math.min(mx, tx0 + SAMPLE_INSET);
        double iy0 = Math.min(my, ty0 + SAMPLE_INSET);
        double iz0 = Math.min(mz, tz0 + SAMPLE_INSET);
        double ix1 = Math.max(mx, tx1 - SAMPLE_INSET);
        double iy1 = Math.max(my, ty1 - SAMPLE_INSET);
        double iz1 = Math.max(mz, tz1 - SAMPLE_INSET);

        // 先测中心（大多数情况一次命中）
        if (rayEntersBoxBeforeTarget(cam, mx, my, mz, cx0, cy0, cz0, cx1, cy1, cz1)) {
            return true;
        }

        double[] xs = { ix0, mx, ix1 };
        double[] ys = { iy0, my, iy1 };
        double[] zs = { iz0, mz, iz1 };
        for (double sx : xs) {
            for (double sy : ys) {
                for (double sz : zs) {
                    if (rayEntersBoxBeforeTarget(cam, sx, sy, sz, cx0, cy0, cz0, cx1, cy1, cz1)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 判断从摄像机位置射向目标采样点 {@code (tx, ty, tz)} 的线段 {@code t ∈ (0, 1)}
     * 是否在到达目标点之前进入候选包围盒（{@code tEnter ∈ (0.001, 0.9999)}）。
     *
     * <p>注意：要求 {@code tEnter > 0.001}，因此当摄像机已经进入外墙容器内部看向室内家具时，
     * 不会因为摄像机位于外墙包围盒内部而误淡化整个外墙。</p>
     */
    private static boolean rayEntersBoxBeforeTarget(
            CameraView cam,
            double tx, double ty, double tz,
            double bx0, double by0, double bz0,
            double bx1, double by1, double bz1) {
        double dx = tx - cam.posX();
        double dy = ty - cam.posY();
        double dz = tz - cam.posZ();
        // 采样点需位于摄像机前方
        double depth = dx * cam.forwardX() + dy * cam.forwardY() + dz * cam.forwardZ();
        if (depth <= NEAR_PLANE) {
            return false;
        }

        double tMin = 0.0;
        double tMax = 1.0;

        // X slab
        if (Math.abs(dx) < 1e-9) {
            if (cam.posX() < bx0 || cam.posX() > bx1) return false;
        } else {
            double invD = 1.0 / dx;
            double t1 = (bx0 - cam.posX()) * invD;
            double t2 = (bx1 - cam.posX()) * invD;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) return false;
        }

        // Y slab
        if (Math.abs(dy) < 1e-9) {
            if (cam.posY() < by0 || cam.posY() > by1) return false;
        } else {
            double invD = 1.0 / dy;
            double t1 = (by0 - cam.posY()) * invD;
            double t2 = (by1 - cam.posY()) * invD;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) return false;
        }

        // Z slab
        if (Math.abs(dz) < 1e-9) {
            if (cam.posZ() < bz0 || cam.posZ() > bz1) return false;
        } else {
            double invD = 1.0 / dz;
            double t1 = (bz0 - cam.posZ()) * invD;
            double t2 = (bz1 - cam.posZ()) * invD;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) return false;
        }

        return tMin > 0.001 && tMin < 0.9999 && tMax >= tMin;
    }

    private boolean intersectsPositions(Container.BoundingBox target, Container candidate) {
        Container.BoundingBox box = candidate.getBoundingBox();
        if (box == null || !boxesIntersect(target, box)) return false;
        for (BlockPos pos : candidate.getBlocksView()) {
            if (target.contains(pos)) return true;
        }
        return false;
    }

    private boolean boxesIntersect(Container.BoundingBox a, Container.BoundingBox b) {
        return !(a.getMax().getX() < b.getMin().getX() || b.getMax().getX() < a.getMin().getX()
                || a.getMax().getY() < b.getMin().getY() || b.getMax().getY() < a.getMin().getY()
                || a.getMax().getZ() < b.getMin().getZ() || b.getMax().getZ() < a.getMin().getZ());
    }
}
