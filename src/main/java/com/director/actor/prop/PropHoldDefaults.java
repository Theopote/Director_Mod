package com.director.actor.prop;

import java.util.Locale;
import java.util.Map;

/**
 * Default local offset / rotation / scale / itemPose for prop attach events,
 * calibrated by semantic {@link PropCategory} and {@link ActorPropSlot}
 * (including left/right hand mirroring, diagonal back slinging, chest-clear two-hand carry,
 * palm-centered juggling items, and vanilla HEAD display context).
 */
public final class PropHoldDefaults {
    public record Pose(float offsetX, float offsetY, float offsetZ,
                       float rotationX, float rotationY, float rotationZ,
                       float propScale, String itemPose) {}

    public enum PropCategory {
        MELEE_TOOL,
        POLEARM,
        BOW_CROSSBOW,
        SHIELD,
        LIGHT_SOURCE,
        HEADGEAR,
        SMALL_JUGGLE_ITEM,
        GENERIC_ITEM,
        BLOCK
    }

    public enum HoldPreset {
        RECOMMENDED,
        STANDARD_GRIP,
        REVERSE_GRIP,
        TWO_HAND_CARRY,
        BACK_DIAGONAL,
        PALM_JUGGLE,
        HEAD_WORN
    }

    private PropHoldDefaults() {}

    public static PropCategory classify(PropDescriptor descriptor) {
        if (descriptor == null) return PropCategory.GENERIC_ITEM;
        if (descriptor.getVisualType() == PropVisualType.BLOCK) {
            if (looksLikeHeadgear(descriptor.getBlockStateId())) return PropCategory.HEADGEAR;
            return PropCategory.BLOCK;
        }
        String path = normalizePath(descriptor.getBlockStateId());
        if (path.isEmpty()) return PropCategory.GENERIC_ITEM;
        if (path.contains("shield")) return PropCategory.SHIELD;
        if (path.contains("trident") || path.contains("spear") || path.contains("halberd") || path.contains("staff")) {
            return PropCategory.POLEARM;
        }
        if (path.contains("bow") || path.contains("crossbow")) return PropCategory.BOW_CROSSBOW;
        if (path.contains("torch") || path.contains("lantern")) return PropCategory.LIGHT_SOURCE;
        if (looksLikeHeadgear(path)) return PropCategory.HEADGEAR;
        if (looksLikeMeleeTool(path)) return PropCategory.MELEE_TOOL;
        if (looksLikeSmallJuggleItem(path)) return PropCategory.SMALL_JUGGLE_ITEM;
        return PropCategory.GENERIC_ITEM;
    }

    public static Pose forHold(ActorPropSlot slot, PropDescriptor descriptor) {
        if (slot == null) return fixed(0, 0, 0, 0, 0, 0, 1f);
        PropCategory category = classify(descriptor);
        boolean offHand = slot == ActorPropSlot.OFF_HAND;
        float handSign = offHand ? 1f : -1f; // MAIN_HAND uses -90° Z, OFF_HAND mirrors to +90° Z.
        return switch (slot) {
            case MAIN_HAND, OFF_HAND -> switch (category) {
                case MELEE_TOOL -> new Pose(0f, 0f, 0f, -15f, 0f, 90f * handSign, 1f, "HAND");
                case POLEARM -> new Pose(0f, 0f, 0.05f, -10f, 0f, 90f * handSign, 1f, "HAND");
                case BOW_CROSSBOW -> new Pose(0f, 0f, 0.04f, 0f, 0f, 0f, 1f, "HAND");
                case SHIELD -> new Pose(offHand ? -0.04f : 0.04f, 0f, 0.04f, 0f, 0f, 0f, 1f, "HAND");
                case LIGHT_SOURCE -> new Pose(0f, 0.04f, 0.04f, 0f, 0f, 0f, 0.85f, "HAND");
                case SMALL_JUGGLE_ITEM -> new Pose(0f, 0.04f, 0.02f, 0f, 0f, 0f, 0.65f, "FIXED");
                case BLOCK -> new Pose(0f, 0.04f, 0.06f, 0f, 0f, 0f, 0.4f, "FIXED");
                case HEADGEAR, GENERIC_ITEM -> new Pose(0f, 0f, 0f, 0f, 0f, 0f, 0.85f, "HAND");
            };
            case BOTH_HANDS -> switch (category) {
                case BLOCK -> new Pose(0f, 0.12f, 0.22f, 0f, 0f, 0f, 0.55f, "FIXED");
                case MELEE_TOOL, POLEARM -> new Pose(0f, 0.08f, 0.16f, -15f, 0f, -90f, 1f, "HAND");
                default -> new Pose(0f, 0.08f, 0.16f, 0f, 0f, 0f, 0.9f,
                        descriptor != null && descriptor.getVisualType() == PropVisualType.ITEM ? "HAND" : "FIXED");
            };
            case HEAD -> switch (category) {
                case HEADGEAR -> new Pose(0f, 0f, 0f, 0f, 0f, 0f, 1f,
                        descriptor != null && descriptor.getVisualType() == PropVisualType.BLOCK ? "FIXED" : "HEAD");
                case BLOCK -> new Pose(0f, 0.12f, 0f, 0f, 0f, 0f, 0.55f, "FIXED");
                default -> new Pose(0f, 0.06f, 0f, 0f, 0f, 0f, 0.85f, "HEAD");
            };
            case BACK -> switch (category) {
                case MELEE_TOOL, POLEARM -> new Pose(0f, 0.06f, -0.05f, 0f, 180f, 45f, 0.95f, "FIXED");
                case SHIELD -> new Pose(0f, 0.04f, -0.07f, 0f, 180f, 0f, 0.9f, "FIXED");
                case BOW_CROSSBOW -> new Pose(0f, 0.06f, -0.05f, 0f, 180f, -35f, 0.95f, "FIXED");
                case BLOCK -> new Pose(0f, 0.08f, -0.16f, 0f, 180f, 0f, 0.5f, "FIXED");
                default -> new Pose(0f, 0.06f, -0.05f, 0f, 180f, 0f, 0.85f, "FIXED");
            };
        };
    }

    public static Pose poseForPreset(HoldPreset preset, ActorPropSlot slot, PropDescriptor descriptor) {
        if (preset == null || preset == HoldPreset.RECOMMENDED) {
            return forHold(slot, descriptor);
        }
        float handSign = slot == ActorPropSlot.OFF_HAND ? 1f : -1f;
        boolean block = descriptor != null && descriptor.getVisualType() == PropVisualType.BLOCK;
        return switch (preset) {
            case RECOMMENDED -> forHold(slot, descriptor);
            case STANDARD_GRIP -> new Pose(0f, 0f, 0f, -15f, 0f, 90f * handSign, 1f, "HAND");
            case REVERSE_GRIP -> new Pose(0f, 0f, 0f, 165f, 0f, 90f * handSign, 1f, "HAND");
            case TWO_HAND_CARRY -> new Pose(0f, 0.12f, 0.22f, 0f, 0f, 0f, block ? 0.55f : 0.85f, "FIXED");
            case BACK_DIAGONAL -> new Pose(0f, 0.06f, -0.05f, 0f, 180f, 45f, block ? 0.5f : 0.95f, "FIXED");
            case PALM_JUGGLE -> new Pose(0f, 0.04f, 0.02f, 0f, 0f, 0f, block ? 0.35f : 0.65f, "FIXED");
            case HEAD_WORN -> new Pose(0f, block ? 0.12f : 0f, 0f, 0f, 0f, 0f, block ? 0.55f : 1f, block ? "FIXED" : "HEAD");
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
        applyPose(params, forHold(slot, descriptor));
    }

    /** Overwrite hold visual keys with an explicit {@link Pose}. */
    public static void applyPose(Map<String, Object> params, Pose pose) {
        if (params == null || pose == null) return;
        params.put("offsetX", pose.offsetX());
        params.put("offsetY", pose.offsetY());
        params.put("offsetZ", pose.offsetZ());
        params.put("rotationX", pose.rotationX());
        params.put("rotationY", pose.rotationY());
        params.put("rotationZ", pose.rotationZ());
        params.put("propScale", pose.propScale());
        params.put("itemPose", pose.itemPose());
    }

    /** Returns true if {@code params} still match {@code pose} within floating tolerance (unmodified by user). */
    public static boolean matchesPose(Map<String, Object> params, Pose pose) {
        if (params == null || pose == null) return false;
        return approx(params, "offsetX", pose.offsetX())
                && approx(params, "offsetY", pose.offsetY())
                && approx(params, "offsetZ", pose.offsetZ())
                && approx(params, "rotationX", pose.rotationX())
                && approx(params, "rotationY", pose.rotationY())
                && approx(params, "rotationZ", pose.rotationZ())
                && approx(params, "propScale", pose.propScale())
                && pose.itemPose().equals(params.getOrDefault("itemPose", pose.itemPose()));
    }

    /**
     * Adapts hold visual parameters when switching from {@code fromSlot} to {@code toSlot}.
     * <ul>
     *   <li>If parameters still match {@code fromSlot}'s default pose, or when switching across
     *       distinct body regions (e.g. hand ↔ back/head/both hands), applies {@code toSlot}'s
     *       calibrated default pose.</li>
     *   <li>When switching directly between {@code MAIN_HAND} ↔ {@code OFF_HAND} with custom
     *       user tweaks, mirrors {@code offsetX}, {@code rotationY}, and {@code rotationZ}
     *       across the body midline so the prop immediately faces the right way in the new hand.</li>
     * </ul>
     */
    public static void adaptForSlotChange(Map<String, Object> params,
                                          ActorPropSlot fromSlot,
                                          ActorPropSlot toSlot,
                                          PropDescriptor descriptor) {
        if (params == null || toSlot == null || fromSlot == toSlot) return;
        boolean handSwap = (fromSlot == ActorPropSlot.MAIN_HAND && toSlot == ActorPropSlot.OFF_HAND)
                || (fromSlot == ActorPropSlot.OFF_HAND && toSlot == ActorPropSlot.MAIN_HAND);
        if (fromSlot != null && matchesPose(params, forHold(fromSlot, descriptor))) {
            applyForced(params, toSlot, descriptor);
            return;
        }
        if (handSwap) {
            negateIfPresent(params, "offsetX");
            negateIfPresent(params, "rotationY");
            negateIfPresent(params, "rotationZ");
            return;
        }
        applyForced(params, toSlot, descriptor);
    }

    private static void negateIfPresent(Map<String, Object> params, String key) {
        Object value = params.get(key);
        if (value instanceof Number n) {
            float negated = -n.floatValue();
            params.put(key, Math.abs(negated) < 1e-6f ? 0f : negated);
        }
    }

    public static boolean looksLikeHandheldTool(String minecraftId) {
        String path = normalizePath(minecraftId);
        if (path.isEmpty()) return false;
        return looksLikeMeleeTool(path) || path.contains("trident") || path.contains("spear")
                || path.contains("bow") || path.contains("crossbow");
    }

    private static boolean looksLikeMeleeTool(String path) {
        return path.contains("pickaxe") || path.contains("axe") || path.contains("shovel")
                || path.contains("hoe") || path.contains("sword") || path.contains("mace")
                || path.endsWith("_rod") || path.contains("brush") || path.contains("shears");
    }

    private static boolean looksLikeHeadgear(String path) {
        return path.contains("helmet") || path.contains("pumpkin") || path.contains("skull")
                || path.endsWith("_head") || path.equals("turtle_helmet");
    }

    private static boolean looksLikeSmallJuggleItem(String path) {
        return path.equals("snowball") || path.equals("slime_ball") || path.equals("magma_cream")
                || path.equals("ender_pearl") || path.equals("ender_eye") || path.equals("fire_charge")
                || path.equals("egg") || path.endsWith("apple") || path.contains("potion")
                || path.equals("wind_charge") || path.equals("clay_ball");
    }

    private static String normalizePath(String minecraftId) {
        if (minecraftId == null || minecraftId.isBlank()) return "";
        String path = minecraftId.toLowerCase(Locale.ROOT).trim();
        int colon = path.indexOf(':');
        return colon >= 0 ? path.substring(colon + 1) : path;
    }

    private static boolean approx(Map<String, Object> params, String key, float expected) {
        Object value = params.get(key);
        if (value == null) return true;
        return value instanceof Number n && Math.abs(n.floatValue() - expected) <= 1e-3f;
    }

    private static Pose fixed(float x, float y, float z, float rx, float ry, float rz, float scale) {
        return new Pose(x, y, z, rx, ry, rz, scale, "FIXED");
    }
}
