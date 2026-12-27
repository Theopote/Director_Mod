package com.director.actor.model;

import com.director.actor.Actor;
import com.director.actor.ActorType;
import com.director.actor.preview.ActorPosePreview;
import com.director.actor.rig.skeleton.RigDefinitions;
import com.director.actor.rig.skeleton.RigPose;
import com.director.actor.rig.skeleton.RigPoseComposer;
import com.director.actor.rig.skeleton.RigWorldPose;
import com.director.mixin.accessor.BlockDisplayEntityAccessor;
import com.director.mixin.accessor.DisplayEntityAccessor;
import com.director.registry.ModItems;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.decoration.DisplayEntity;
import net.minecraft.item.ItemDisplayContext;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.AffineTransformation;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Client-only renderer for {@link CustomModelDefinition}s: one display entity per
 * {@link BoneCuboid}, repositioned every frame to follow the owning actor's {@link RigWorldPose}.
 */
public final class CustomModelPreviewRenderer {
    private static final Logger LOGGER = LoggerFactory.getLogger(CustomModelPreviewRenderer.class);
    private static final CustomModelPreviewRenderer INSTANCE = new CustomModelPreviewRenderer();

    /**
     * Per-cuboid runtime holder with exact {@link Matrix4f} dirty tracking (Phase 2.8-G.3.3).
     * Static/paused custom models skip redundant vector/quaternion/AffineTransformation allocations
     * and DisplayEntity position/transformation submissions when the bone world matrix is unchanged.
     */
    private static final class SpawnedCuboid {
        final BoneCuboid cuboid;
        final DisplayEntity entity;
        final Matrix4f lastBoneMatrix = new Matrix4f();
        boolean hasTransform;

        SpawnedCuboid(BoneCuboid cuboid, DisplayEntity entity) {
            this.cuboid = cuboid;
            this.entity = entity;
        }

        BoneCuboid cuboid() { return cuboid; }
        DisplayEntity entity() { return entity; }

        boolean updateIfChanged(Matrix4f next) {
            if (hasTransform && exactMatrixEquals(lastBoneMatrix, next)) {
                return false;
            }
            lastBoneMatrix.set(next);
            hasTransform = true;
            return true;
        }
    }

    /** Exact IEEE-754 element-wise comparison with {@code -0.0f} normalized to {@code +0.0f}. */
    public static boolean exactMatrixEquals(Matrix4f a, Matrix4f b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return sameFloatBits(a.m00(), b.m00()) && sameFloatBits(a.m01(), b.m01())
                && sameFloatBits(a.m02(), b.m02()) && sameFloatBits(a.m03(), b.m03())
                && sameFloatBits(a.m10(), b.m10()) && sameFloatBits(a.m11(), b.m11())
                && sameFloatBits(a.m12(), b.m12()) && sameFloatBits(a.m13(), b.m13())
                && sameFloatBits(a.m20(), b.m20()) && sameFloatBits(a.m21(), b.m21())
                && sameFloatBits(a.m22(), b.m22()) && sameFloatBits(a.m23(), b.m23())
                && sameFloatBits(a.m30(), b.m30()) && sameFloatBits(a.m31(), b.m31())
                && sameFloatBits(a.m32(), b.m32()) && sameFloatBits(a.m33(), b.m33());
    }

    private static boolean sameFloatBits(float x, float y) {
        return Float.floatToIntBits(x == 0.0f ? 0.0f : x) == Float.floatToIntBits(y == 0.0f ? 0.0f : y);
    }
    public record SelectionTarget(UUID actorId,String boneId) {}
    private final Map<net.minecraft.entity.Entity,SelectionTarget> selectionTargets=new java.util.WeakHashMap<>();
    public SelectionTarget selectionTarget(net.minecraft.entity.Entity entity) { return selectionTargets.get(entity); }

    private final Map<UUID, List<SpawnedCuboid>> spawned = new HashMap<>();
    private final Map<UUID, CustomModelDefinition> spawnedModels = new HashMap<>();
    private final Map<UUID, RigWorldPose> pickingPoses = new HashMap<>();
    public boolean hasModel(UUID actorId) { return spawned.containsKey(actorId) && !spawned.get(actorId).isEmpty(); }
    public java.util.Optional<net.minecraft.util.math.Vec3d> raycast(UUID actorId, net.minecraft.util.math.Vec3d start, net.minecraft.util.math.Vec3d end) {
        var model=spawnedModels.get(actorId);var pose=pickingPoses.get(actorId);
        return model==null || pose==null?java.util.Optional.empty():ActorModelPicking.raycast(model,pose,start,end);
    }

    private CustomModelPreviewRenderer() {}

    public static CustomModelPreviewRenderer getInstance() { return INSTANCE; }

    /** Uses the host's final pose, including gaze, to place its custom display model. */
    public void syncActor(Actor actor, Entity host, boolean visible) {
        UUID actorId = actor.getActorId();
        // Only CUSTOM actors own BlockDisplay overlays; other types must not keep stale models.
        String modelId = actor.getType() == ActorType.CUSTOM ? actor.getCustomModelId() : null;
        if (!visible || modelId == null || modelId.isBlank()) {
            remove(actorId);
            return;
        }
        var model = CustomModelLibrary.getInstance().find(modelId).orElse(null);
        var rig = model == null ? null : RigDefinitions.find(model.rigId()).orElse(null);
        if (rig == null) {
            remove(actorId);
            return;
        }
        RigPose pose = null;
        Vector3f scale = null;
        if (host instanceof ActorPosePreview preview) {
            var current = preview.getFinalRigPose();
            if (current != null && RigPoseComposer.sameLayout(current.rig(), rig)) pose = current;
            scale = preview.getActorTransformScale();
        }
        if (!(host.getEntityWorld() instanceof ClientWorld world)) return;
        if (pose == null) pose = new RigPose(rig);
        if (scale == null || !scale.isFinite()) scale = new Vector3f(1);
        var rotation = com.director.actor.preview.ActorPreviewManager.getInstance().rootRotation(host);
        var actorTransform = com.director.actor.runtime.ActorRootTransform.basis(
                new Vector3f((float)host.getX(),(float)host.getY(),(float)host.getZ()),
                host.getYaw(),rotation.y,rotation.z).scale(scale);
        sync(actorId, world, RigWorldPose.resolve(pose, actorTransform), model);
    }

    public void sync(UUID actorId, ClientWorld world, RigWorldPose worldPose, CustomModelDefinition model) {
        if (actorId == null || world == null || worldPose == null || model == null) {
            remove(actorId);
            return;
        }
        var existing = spawned.get(actorId);
        boolean staleWorld = existing != null && existing.stream().anyMatch(sc ->
                sc.entity().isRemoved() || sc.entity().getEntityWorld() != world);
        if (staleWorld || spawnedModels.get(actorId) != model) {
            remove(actorId);
            var parts=spawnAll(world,model);
            spawned.put(actorId,parts);
            for(var part:parts) selectionTargets.put(part.entity(),new SelectionTarget(actorId,part.cuboid().boneId()));
            spawnedModels.put(actorId, model);
        }
        for (SpawnedCuboid sc : spawned.getOrDefault(actorId, List.of())) {
            int boneIndex = worldPose.rig().findBoneIndex(sc.cuboid().boneId());
            if (boneIndex < 0) continue;
            applyTransform(sc, worldPose.transform(boneIndex));
        }
        pickingPoses.put(actorId,worldPose);
    }

    private void applyTransform(SpawnedCuboid sc, Matrix4f boneWorldMatrix) {
        if (!sc.updateIfChanged(boneWorldMatrix)) {
            return;
        }
        Vector3f translation = boneWorldMatrix.getTranslation(new Vector3f());
        // boneWorldMatrix includes actor/bone scale; getNormalizedRotation assumes unit scale
        // and corrupts the quaternion whenever scale != 1 (causing wild spinning on scale changes).
        Quaternionf rotation = boneWorldMatrix.getUnnormalizedRotation(new Quaternionf()).normalize();
        Vector3f boneScale = boneWorldMatrix.getScale(new Vector3f());
        sc.entity().refreshPositionAndAngles(
                translation.x, translation.y, translation.z, sc.entity().getYaw(), sc.entity().getPitch());
        AffineTransformation transform;
        if (sc.entity() instanceof DisplayEntity.ItemDisplayEntity) {
            // Item model geometry is centered at Minecraft's (8,8,8) pixel origin and scaled down
            // by 1/itemDisplayScale() only if its span exceeds 48px. Compensate center offset & scale
            // here so ItemDisplay aligns identically with BlockDisplay and ActorModelPicking.
            Vector3f center = new Vector3f(sc.cuboid().offset()).fma(0.5f, sc.cuboid().size());
            Vector3f rotatedCenter = rotation.transform(center.mul(boneScale));
            float modelScale = com.director.actor.model.texture.CustomModelResourceBuilder.itemDisplayScale(sc.cuboid());
            Vector3f displayScale = new Vector3f(boneScale).mul(modelScale);
            transform = new AffineTransformation(
                    rotatedCenter, new Quaternionf(rotation), displayScale, new Quaternionf());
        } else {
            Vector3f localOffset = new Vector3f(sc.cuboid().offset()).mul(boneScale);
            Vector3f rotatedOffset = rotation.transform(localOffset);
            Vector3f displayScale = new Vector3f(sc.cuboid().size()).mul(boneScale);
            transform = new AffineTransformation(
                    rotatedOffset, new Quaternionf(rotation), displayScale, new Quaternionf());
        }
        ((DisplayEntityAccessor) sc.entity()).director$invokeSetTransformation(transform);
    }

    private List<SpawnedCuboid> spawnAll(ClientWorld world, CustomModelDefinition model) {
        List<SpawnedCuboid> list = new ArrayList<>();
        for (BoneCuboid cuboid : model.cuboids()) {
            try {
                DisplayEntity entity = cuboid.usesCustomTexture()
                        ? spawnTexturedCuboid(world, cuboid)
                        : spawnPlaceholderCuboid(world, cuboid);
                entity.setInvulnerable(true);
                entity.setNoGravity(true);
                entity.setSilent(true);
                world.addEntity(entity);
                list.add(new SpawnedCuboid(cuboid, entity));
            } catch (RuntimeException e) {
                LOGGER.warn("[CustomModelPreviewRenderer] 生成显示实体失败: {}", cuboid.boneId(), e);
            }
        }
        return list;
    }

    private static DisplayEntity spawnPlaceholderCuboid(ClientWorld world, BoneCuboid cuboid) {
        DisplayEntity.BlockDisplayEntity entity = new DisplayEntity.BlockDisplayEntity(EntityType.BLOCK_DISPLAY, world);
        ((BlockDisplayEntityAccessor) entity).director$invokeSetBlockState(resolveBlockState(cuboid.blockStateId()));
        return entity;
    }

    private static DisplayEntity spawnTexturedCuboid(ClientWorld world, BoneCuboid cuboid) {
        if (ModItems.CUSTOM_MODEL_CARRIER == null) {
            throw new IllegalStateException("Custom model carrier item is not registered");
        }
        Identifier modelId = Identifier.tryParse(cuboid.itemModelId());
        if (modelId == null) {
            throw new IllegalArgumentException("Invalid item model id: " + cuboid.itemModelId());
        }
        DisplayEntity.ItemDisplayEntity entity = new DisplayEntity.ItemDisplayEntity(EntityType.ITEM_DISPLAY, world);
        ItemStack stack = new ItemStack(ModItems.CUSTOM_MODEL_CARRIER);
        stack.set(DataComponentTypes.ITEM_MODEL, modelId);
        entity.setItemStack(stack);
        entity.setItemDisplayContext(ItemDisplayContext.FIXED);
        return entity;
    }

    private static BlockState resolveBlockState(String blockStateId) {
        Identifier identifier = Identifier.tryParse(blockStateId);
        Block block = identifier == null ? Blocks.WHITE_CONCRETE : Registries.BLOCK.get(identifier);
        return block.getDefaultState();
    }

    public void remove(UUID actorId) {
        if (actorId == null) return;
        List<SpawnedCuboid> list = spawned.remove(actorId);
        spawnedModels.remove(actorId);
        pickingPoses.remove(actorId);
        if (list == null) return;
        for (SpawnedCuboid sc : list) {
            selectionTargets.remove(sc.entity());
            try {
                sc.entity().discard();
            } catch (RuntimeException e) {
                LOGGER.warn("[CustomModelPreviewRenderer] 移除显示实体失败", e);
            }
        }
    }

    public void clear() {
        for (UUID actorId : new ArrayList<>(spawned.keySet())) remove(actorId);
    }
}
