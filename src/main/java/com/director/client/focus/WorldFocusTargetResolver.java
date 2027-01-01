package com.director.client.focus;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelGraphic;
import com.director.lighting.LightPoint;
import com.director.lighting.LightTimelineClip;
import com.director.lighting.LightType;
import com.director.lighting.PointLight;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioTimelineClip;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.model.entity.EntityClipKeyframe;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.entity.EntityTimelineClip;
import com.director.timeline.model.entity.EntityTransformClip;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4d;
import org.joml.Vector3d;
import org.joml.Vector3f;

import java.util.UUID;

/**
 * 统一的空间定位目标解析器（纯只读）：
 * 支持 Container、Voxel、Light、Actor 四类时间线片段，不修改任何模型/实体/世界状态。
 */
public final class WorldFocusTargetResolver {

    private static final double POINT_LIGHT_GIZMO_HALF_EXTENT = 0.65;
    private static final double MAX_LIGHT_BODY_HALF_EXTENT = 8.0;
    private static final double ACTOR_HALF_WIDTH = 0.45;
    private static final double ACTOR_HEIGHT = 1.9;

    private WorldFocusTargetResolver() {}

    public record Resolution(WorldFocusTarget target, String failureReason) {
        public boolean isSuccess() {
            return target != null;
        }

        public static Resolution ok(WorldFocusTarget target) {
            return new Resolution(target, null);
        }

        public static Resolution fail(String reason) {
            return new Resolution(null, reason);
        }
    }

    /**
     * 判断给定片段是否属于支持「在世界中定位」的四类空间片段。
     */
    public static boolean supportsClip(TimelineClip clip, TimelineTrack track) {
        if (clip == null || track == null || clip instanceof AudioTimelineClip || track.getType() == TrackType.AUDIO) {
            return false;
        }
        if (clip instanceof VoxelClip || track.getType() == TrackType.VOXEL) {
            return true;
        }
        if (clip instanceof LightTimelineClip || track.getType() == TrackType.LIGHT) {
            return true;
        }
        if (clip instanceof com.director.atmosphere.ParticleEmitterClip || track.getType() == TrackType.PARTICLE) {
            return true;
        }
        if (clip instanceof com.director.dialogue.DialogueClip || track.getType() == TrackType.DIALOGUE) {
            return true;
        }
        if (clip instanceof EntityTimelineClip || track.getType() == TrackType.ACTOR) {
            return true;
        }
        return track.getType() == TrackType.CONTAINER || clip.getBoundContainerId() != null;
    }

    /**
     * 按统一时间采样规则（clamp(playheadTime, start, end)）只读解析目标空间信息。
     */
    public static Resolution resolve(TimelineModel model, TimelineClip clip, TimelineTrack track, float playheadTime) {
        if (clip == null || track == null) {
            return Resolution.fail("未选择有效的时间线片段");
        }
        if (!supportsClip(clip, track)) {
            return Resolution.fail("该片段类型不支持世界空间定位");
        }

        float sampleTime = WorldFocusCameraFraming.computeSampleTime(
                playheadTime, clip.getStartTime(), clip.getEndTime());

        if (clip instanceof VoxelClip voxelClip) {
            return resolveVoxel(voxelClip, sampleTime);
        }
        if (clip instanceof LightTimelineClip lightClip) {
            return resolveLight(model, lightClip, sampleTime);
        }
        if (clip instanceof com.director.dialogue.DialogueClip dialogueClip) {
            Vec3d anchor = com.director.dialogue.DialogueBubbleRenderer.resolveAnchorPosition(dialogueClip.getConfig());
            if (anchor == null) {
                var cfg = dialogueClip.getConfig();
                anchor = new Vec3d(cfg.x(), cfg.y(), cfg.z());
            }
            Box box = new Box(anchor.x - 1.2, anchor.y - 1.2, anchor.z - 1.2,
                    anchor.x + 1.2, anchor.y + 1.2, anchor.z + 1.2);
            return Resolution.ok(new WorldFocusTarget(
                    WorldFocusTarget.ObjectType.LIGHT,
                    dialogueClip.getClipId(),
                    dialogueClip.getLabel(),
                    null,
                    anchor,
                    box,
                    null,
                    sampleTime
            ));
        }
        if (clip instanceof com.director.atmosphere.ParticleEmitterClip emitterClip) {
            var cfg = emitterClip.getConfig();
            Vec3d center = new Vec3d(cfg.x(), cfg.y(), cfg.z());
            Box box = new Box(center.x - 1.5, center.y - 1.5, center.z - 1.5,
                    center.x + 1.5, center.y + 1.5, center.z + 1.5);
            return Resolution.ok(new WorldFocusTarget(
                    WorldFocusTarget.ObjectType.LIGHT,
                    emitterClip.getClipId(),
                    emitterClip.getLabel(),
                    null,
                    center,
                    box,
                    null,
                    sampleTime
            ));
        }
        if (clip instanceof EntityTimelineClip entityTimelineClip) {
            return resolveActor(entityTimelineClip, track, sampleTime);
        }
        if (track.getType() == TrackType.CONTAINER || clip.getBoundContainerId() != null) {
            return resolveContainer(clip, sampleTime);
        }
        return Resolution.fail("该片段缺少可解析的空间目标");
    }

    // ==================== 1. Container ====================

    private static Resolution resolveContainer(TimelineClip clip, float sampleTime) {
        UUID containerId = clip.getBoundContainerId();
        if (containerId == null) {
            return Resolution.fail("该容器片段尚未绑定任何容器");
        }
        var containerManager = DirectorServices.get().containers();
        if (containerManager == null) {
            return Resolution.fail("容器服务尚未初始化");
        }
        Container container = containerManager.getContainer(containerId);
        if (container == null) {
            return Resolution.fail("绑定的容器已不存在或已被删除");
        }
        return resolveContainer(container, sampleTime);
    }

    /**
     * 直接解析容器对象在世界中的包围盒目标（供容器管理面板与容器片段共用）。
     */
    public static Resolution resolveContainer(Container container, float sampleTime) {
        if (container == null) {
            return Resolution.fail("未选择有效的容器");
        }
        if (container.getTotalBlockCount() <= 0) {
            return Resolution.fail("容器「" + container.getName() + "」不包含任何方块");
        }

        // 复用容器自带包围盒缓存，不遍历完整方块集合，不依赖当前动画可见状态
        Container.BoundingBox bbox = container.getBoundingBox();
        if (bbox == null || bbox.getMin() == null || bbox.getMax() == null) {
            return Resolution.fail("无法获取容器「" + container.getName() + "」的有效包围盒");
        }
        BlockPos min = bbox.getMin();
        BlockPos max = bbox.getMax();
        Box worldBox = new Box(
                min.getX(), min.getY(), min.getZ(),
                max.getX() + 1.0, max.getY() + 1.0, max.getZ() + 1.0
        );
        if (!WorldFocusTarget.isFiniteBox(worldBox)) {
            return Resolution.fail("容器包围盒包含非法坐标");
        }
        return Resolution.ok(new WorldFocusTarget(
                WorldFocusTarget.ObjectType.CONTAINER,
                container.getId(),
                container.getName(),
                container.getLevelKey(),
                worldBox.getCenter(),
                worldBox,
                null,
                sampleTime
        ));
    }

    // ==================== 2. Voxel ====================

    private static Resolution resolveVoxel(VoxelClip voxelClip, float sampleTime) {
        VoxelGraphic graphic = voxelClip.graphic();
        if (graphic == null) {
            return Resolution.fail("体素图形数据缺失");
        }
        VoxelGraphic.Pose pose;
        try {
            pose = voxelClip.sample(sampleTime);
        } catch (RuntimeException e) {
            return Resolution.fail("无法采样体素图形姿态");
        }
        if (pose == null) {
            return Resolution.fail("无法采样体素图形姿态");
        }
        Box worldBox = computeVoxelWorldBounds(graphic, pose);
        if (!WorldFocusTarget.isFiniteBox(worldBox)) {
            return Resolution.fail("体素图形世界包围盒包含非法坐标");
        }
        return Resolution.ok(new WorldFocusTarget(
                WorldFocusTarget.ObjectType.VOXEL,
                voxelClip.getClipId(),
                voxelClip.getLabel(),
                null,
                worldBox.getCenter(),
                worldBox,
                null,
                sampleTime
        ));
    }

    /**
     * 计算体素图形在给定 Pose 下（含位置、旋转 yaw/pitch/roll、缩放与锚点偏移）的世界空间 AABB。
     * 矩阵顺序与 {@link com.director.client.renderer.VoxelRenderer} 完全一致。
     */
    public static Box computeVoxelWorldBounds(VoxelGraphic graphic, VoxelGraphic.Pose pose) {
        double x0 = graphic.offsetX();
        double y0 = graphic.offsetY();
        double z0 = graphic.offsetZ();
        double x1 = x0 + graphic.width();
        double y1 = y0 + graphic.height();
        double z1 = z0 + graphic.depth();

        Matrix4d mat = new Matrix4d()
                .translate(pose.x(), pose.y(), pose.z())
                .rotateY(Math.toRadians(pose.yaw()))
                .rotateX(Math.toRadians(pose.pitch()))
                .rotateZ(Math.toRadians(pose.roll()))
                .scale(pose.scale(),pose.scaleY(),pose.scaleZ());

        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        double[] xs = {x0, x1};
        double[] ys = {y0, y1};
        double[] zs = {z0, z1};
        Vector3d corner = new Vector3d();
        for (double x : xs) {
            for (double y : ys) {
                for (double z : zs) {
                    corner.set(x, y, z).mulPosition(mat);
                    if (corner.x < minX) minX = corner.x;
                    if (corner.y < minY) minY = corner.y;
                    if (corner.z < minZ) minZ = corner.z;
                    if (corner.x > maxX) maxX = corner.x;
                    if (corner.y > maxY) maxY = corner.y;
                    if (corner.z > maxZ) maxZ = corner.z;
                }
            }
        }
        return new Box(minX, minY, minZ, maxX, maxY, maxZ);
    }

    // ==================== 3. Light ====================

    private static Resolution resolveLight(TimelineModel model, LightTimelineClip lightClip, float sampleTime) {
        if (model == null) {
            return Resolution.fail("时间线模型不可用");
        }
        PointLight base = model.getPointLight(lightClip.lightId());
        if (base == null) {
            return Resolution.fail("该灯光对象已不存在或已被删除");
        }
        // 只读采样灯光在 sampleTime 的位置与几何，不强制开启灯光，不按 range 无限拉远
        PointLight sampled = lightClip.sample(base, sampleTime);
        if (sampled == null) {
            sampled = base;
        }
        if (!Double.isFinite(sampled.x()) || !Double.isFinite(sampled.y()) || !Double.isFinite(sampled.z())) {
            return Resolution.fail("灯光坐标无效");
        }

        Box bodyBox;
        Vec3d direction = null;
        if (sampled.type() == LightType.LINE && sampled.anchors() != null && !sampled.anchors().isEmpty()) {
            double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
            double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
            for (LightPoint anchor : sampled.anchors()) {
                if (anchor == null) continue;
                double wx = sampled.x() + anchor.x();
                double wy = sampled.y() + anchor.y();
                double wz = sampled.z() + anchor.z();
                if (!Double.isFinite(wx) || !Double.isFinite(wy) || !Double.isFinite(wz)) continue;
                minX = Math.min(minX, wx);
                minY = Math.min(minY, wy);
                minZ = Math.min(minZ, wz);
                maxX = Math.max(maxX, wx);
                maxY = Math.max(maxY, wy);
                maxZ = Math.max(maxZ, wz);
            }
            if (!Double.isFinite(minX)) {
                bodyBox = gizmoBox(sampled.x(), sampled.y(), sampled.z(), POINT_LIGHT_GIZMO_HALF_EXTENT);
            } else {
                bodyBox = new Box(minX - 0.5, minY - 0.5, minZ - 0.5, maxX + 0.5, maxY + 0.5, maxZ + 0.5);
            }
        } else if (sampled.type() == LightType.AREA) {
            double halfW = Math.min(MAX_LIGHT_BODY_HALF_EXTENT, Math.max(POINT_LIGHT_GIZMO_HALF_EXTENT, sampled.width() * 0.5));
            double halfH = Math.min(MAX_LIGHT_BODY_HALF_EXTENT, Math.max(POINT_LIGHT_GIZMO_HALF_EXTENT, sampled.height() * 0.5));
            double halfSpan = Math.max(halfW, halfH);
            bodyBox = gizmoBox(sampled.x(), sampled.y(), sampled.z(), halfSpan);
            double yawRad = Math.toRadians(sampled.yaw());
            double pitchRad = Math.toRadians(sampled.pitch());
            direction = new Vec3d(
                    -Math.sin(yawRad) * Math.cos(pitchRad),
                    -Math.sin(pitchRad),
                    Math.cos(yawRad) * Math.cos(pitchRad)
            );
        } else {
            // POINT light: 仅按灯光本体 Gizmo 尺寸取景，绝不按 illumination range 拉远
            bodyBox = gizmoBox(sampled.x(), sampled.y(), sampled.z(), POINT_LIGHT_GIZMO_HALF_EXTENT);
        }

        return Resolution.ok(new WorldFocusTarget(
                WorldFocusTarget.ObjectType.LIGHT,
                sampled.id(),
                sampled.name(),
                null,
                bodyBox.getCenter(),
                bodyBox,
                direction,
                sampleTime
        ));
    }

    private static Box gizmoBox(double x, double y, double z, double halfExtent) {
        return new Box(x - halfExtent, y - halfExtent, z - halfExtent,
                x + halfExtent, y + halfExtent, z + halfExtent);
    }

    // ==================== 4. Actor (READ-ONLY) ====================

    private static Resolution resolveActor(EntityTimelineClip wrapper, TimelineTrack track, float sampleTime) {
        EntityClip entityClip = wrapper.getEntityClip();
        ActorTrack actorTrack = track.getActorTrackPayload();

        Vector3f resolvedFeet = null;
        if (actorTrack != null) {
            try {
                // 使用独立临时采样器的 sampleSnapshot（纯只读查询，不触发事件、不创建或移动实体）
                EntityClipSampler sampler = new EntityClipSampler(actorTrack);
                EntitySample sample = sampler.sampleSnapshot(sampleTime);
                if (sample != null && sample.enabled && isFiniteVector(sample.position)) {
                    resolvedFeet = new Vector3f(sample.position);
                }
            } catch (RuntimeException ignored) {
                // Fallback below to clip's own saved coordinates
            }
        }

        // 若演员在 sampleTime 尚未生成或已离开，只读回退到片段自身已保存的位置数据
        if (resolvedFeet == null && entityClip != null) {
            resolvedFeet = extractSavedActorPosition(entityClip);
        }
        if (resolvedFeet == null && actorTrack != null) {
            for (EntityClip c : actorTrack.getClips()) {
                if (c instanceof EntitySpawnClip spawn && isFiniteVector(spawn.getPosition())) {
                    resolvedFeet = new Vector3f(spawn.getPosition());
                    break;
                }
            }
        }

        if (resolvedFeet == null || !isFiniteVector(resolvedFeet)) {
            return Resolution.fail("无法从当前演员片段解析有效的世界坐标");
        }

        Box actorBox = new Box(
                resolvedFeet.x - ACTOR_HALF_WIDTH,
                resolvedFeet.y,
                resolvedFeet.z - ACTOR_HALF_WIDTH,
                resolvedFeet.x + ACTOR_HALF_WIDTH,
                resolvedFeet.y + ACTOR_HEIGHT,
                resolvedFeet.z + ACTOR_HALF_WIDTH
        );
        UUID id = actorTrack != null && actorTrack.getActorId() != null ? actorTrack.getActorId()
                : (entityClip != null ? entityClip.getId() : wrapper.getClipId());
        String name = track.getName() != null && !track.getName().isBlank()
                ? track.getName()
                : wrapper.getLabel();

        return Resolution.ok(new WorldFocusTarget(
                WorldFocusTarget.ObjectType.ACTOR,
                id,
                name,
                null,
                actorBox.getCenter(),
                actorBox,
                null,
                sampleTime
        ));
    }

    private static Vector3f extractSavedActorPosition(EntityClip clip) {
        if (clip instanceof EntitySpawnClip spawn && isFiniteVector(spawn.getPosition())) {
            return new Vector3f(spawn.getPosition());
        }
        if (clip instanceof EntityTransformClip transform) {
            for (EntityClipKeyframe kf : transform.getKeyframes()) {
                if (kf != null && isFiniteVector(kf.getPosition())) {
                    return new Vector3f(kf.getPosition());
                }
            }
        }
        return null;
    }

    private static boolean isFiniteVector(Vector3f v) {
        return v != null && Float.isFinite(v.x) && Float.isFinite(v.y) && Float.isFinite(v.z);
    }
}
