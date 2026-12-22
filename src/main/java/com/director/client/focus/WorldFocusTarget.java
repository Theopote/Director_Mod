package com.director.client.focus;

import net.minecraft.registry.RegistryKey;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.Objects;
import java.util.UUID;

/**
 * 统一的只读世界空间定位目标描述（不持有任何世界实体或 World 强引用）。
 */
public record WorldFocusTarget(
        ObjectType objectType,
        UUID targetId,
        String displayName,
        RegistryKey<World> dimension,
        Vec3d center,
        Box bounds,
        Vec3d direction,
        float sampleTime
) {
    public enum ObjectType {
        CONTAINER,
        ACTOR,
        VOXEL,
        LIGHT
    }

    public WorldFocusTarget {
        Objects.requireNonNull(objectType, "objectType");
        Objects.requireNonNull(center, "center");
        if (!isFiniteVec(center)) {
            throw new IllegalArgumentException("Focus target center must be finite: " + center);
        }
        if (bounds != null && !isFiniteBox(bounds)) {
            throw new IllegalArgumentException("Focus target bounds must be finite: " + bounds);
        }
        if (direction != null && !isFiniteVec(direction)) {
            direction = null;
        }
        if (!Float.isFinite(sampleTime)) {
            sampleTime = 0f;
        }
        displayName = (displayName == null || displayName.isBlank()) ? objectType.name() : displayName;
    }

    public static boolean isFiniteVec(Vec3d v) {
        return v != null && Double.isFinite(v.x) && Double.isFinite(v.y) && Double.isFinite(v.z);
    }

    public static boolean isFiniteBox(Box b) {
        return b != null
                && Double.isFinite(b.minX) && Double.isFinite(b.minY) && Double.isFinite(b.minZ)
                && Double.isFinite(b.maxX) && Double.isFinite(b.maxY) && Double.isFinite(b.maxZ)
                && b.maxX >= b.minX && b.maxY >= b.minY && b.maxZ >= b.minZ;
    }
}
