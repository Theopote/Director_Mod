package com.director.actor.prop;

import java.util.Locale;
import java.util.Map;

/**
 * Default local offset / rotation / scale / itemPose for prop attach events.
 * Socket bones already place the prop near the hand; these tune visual grip.
 */
public final class PropHoldDefaults {
    public record Pose(float offsetX, float offsetY, float offsetZ,
                       float rotationX, float rotationY, float rotationZ,
                       float propScale, String itemPose) {}

    private PropHoldDefaults() {}

    public static Pose forHold(ActorPropSlot slot, PropDescriptor descriptor) {
        if (slot == null) return fixed(0, 0, 0, 0, 0, 0, 1f);
        boolean item = descriptor != null && descriptor.getVisualType() == PropVisualType.ITEM;
        boolean tool = item && looksLikeHandheldTool(descriptor.getBlockStateId());
        boolean block = descriptor != null && descriptor.getVisualType() == PropVisualType.BLOCK;
        return switch (slot) {
            case MAIN_HAND, OFF_HAND -> {
                if (tool) yield new Pose(0f, 0f, 0f, -15f, 0f, -90f, 1f, "HAND");
                if (item) yield new Pose(0f, 0f, 0f, 0f, 0f, 0f, 1f, "HAND");
                // Block cube in a single hand: smaller + slight forward bias.
                yield new Pose(0f, 0.04f, 0.06f, 0f, 0f, 0f, 0.4f, "FIXED");
            }
            case BOTH_HANDS -> block
                    ? new Pose(0f, 0.12f, 0.22f, 0f, 0f, 0f, 0.55f, "FIXED")
                    : new Pose(0f, 0.08f, 0.16f, 0f, 0f, 0f, 1f, item ? "HAND" : "FIXED");
            case HEAD -> new Pose(0f, 0.08f, 0f, 0f, 0f, 0f, block ? 0.5f : 1f, "FIXED");
            case BACK -> new Pose(0f, 0.1f, 0f, 0f, 180f, 0f, block ? 0.5f : 1f, "FIXED");
        };
    }

    /** Fill only keys the author has not set yet. */
    public static void applyMissing(Map<String, Object> params, ActorPropSlot slot, PropDescriptor descriptor) {
        if (params == null) return;
        Pose pose = forHold(slot, descriptor);
        params.putIfAbsent("offsetX", pose.offsetX());
        params.putIfAbsent("offsetY", pose.offsetY());
        params.putIfAbsent("offsetZ", pose.offsetZ());
        params.putIfAbsent("rotationX", pose.rotationX());
        params.putIfAbsent("rotationY", pose.rotationY());
        params.putIfAbsent("rotationZ", pose.rotationZ());
        params.putIfAbsent("propScale", pose.propScale());
        params.putIfAbsent("itemPose", pose.itemPose());
    }

    /** Overwrite hold visual keys with the recommended pose for this slot + prop. */
    public static void applyForced(Map<String, Object> params, ActorPropSlot slot, PropDescriptor descriptor) {
        if (params == null) return;
        Pose pose = forHold(slot, descriptor);
        params.put("offsetX", pose.offsetX());
        params.put("offsetY", pose.offsetY());
        params.put("offsetZ", pose.offsetZ());
        params.put("rotationX", pose.rotationX());
        params.put("rotationY", pose.rotationY());
        params.put("rotationZ", pose.rotationZ());
        params.put("propScale", pose.propScale());
        params.put("itemPose", pose.itemPose());
    }

    public static boolean looksLikeHandheldTool(String minecraftId) {
        if (minecraftId == null || minecraftId.isBlank()) return false;
        String path = minecraftId.toLowerCase(Locale.ROOT);
        int colon = path.indexOf(':');
        if (colon >= 0) path = path.substring(colon + 1);
        return path.contains("pickaxe") || path.contains("axe") || path.contains("shovel")
                || path.contains("hoe") || path.contains("sword") || path.contains("trident")
                || path.contains("bow") || path.contains("crossbow") || path.contains("mace")
                || path.contains("spear") || path.endsWith("_rod") || path.contains("brush");
    }

    private static Pose fixed(float x, float y, float z, float rx, float ry, float rz, float scale) {
        return new Pose(x, y, z, rx, ry, rz, scale, "FIXED");
    }
}
