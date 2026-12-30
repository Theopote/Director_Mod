package com.director.actor.animation;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Creator-facing preset categories (usage intent), not internal {@link AnimationData.Purpose} codes.
 * Unmapped custom project assets fall under {@link #CUSTOM}.
 */
public enum ActorPresetCategory {
    MOVEMENT,
    COMMUNICATION,
    POSE,
    WORK,
    PERFORMANCE,
    DAILY,
    EMOTION,
    COMBAT,
    CUSTOM;

    private static final Map<String, ActorPresetCategory> BY_ID = Map.ofEntries(
            Map.entry("walk", MOVEMENT),
            Map.entry("run", MOVEMENT),
            Map.entry("wave", COMMUNICATION),
            Map.entry("point", COMMUNICATION),
            Map.entry("nod", COMMUNICATION),
            Map.entry("shake_head", COMMUNICATION),
            Map.entry("idle", POSE),
            Map.entry("sit", POSE),
            Map.entry("meditate", POSE),
            Map.entry("hold_item_idle", POSE),
            Map.entry("attack", WORK),
            Map.entry("carry", WORK),
            Map.entry("throw_prepare", WORK),
            Map.entry("clap", PERFORMANCE),
            Map.entry("look_around", PERFORMANCE),
            Map.entry("listen", COMMUNICATION),
            Map.entry("explain", COMMUNICATION),
            Map.entry("shrug", COMMUNICATION),
            Map.entry("startle", PERFORMANCE),
            Map.entry("inspect", WORK),
            Map.entry("hammer", WORK),
            Map.entry("shovel", WORK),
            Map.entry("lift_box", WORK),
            Map.entry("set_down", WORK),
            Map.entry("wipe_brow", WORK),
            Map.entry("breathe", DAILY),
            Map.entry("stretch", DAILY),
            Map.entry("scratch_head", DAILY),
            Map.entry("check_wrist", DAILY),
            Map.entry("catch_breath", DAILY),
            Map.entry("laugh", EMOTION),
            Map.entry("dejected", EMOTION),
            Map.entry("angry", EMOTION),
            Map.entry("cower", EMOTION),
            Map.entry("sigh", EMOTION),
            Map.entry("beckon", COMMUNICATION),
            Map.entry("halt", COMMUNICATION),
            Map.entry("salute", COMMUNICATION),
            Map.entry("welcome", COMMUNICATION),
            Map.entry("show_way", COMMUNICATION),
            Map.entry("guard", COMBAT),
            Map.entry("recoil", COMBAT),
            Map.entry("dodge", COMBAT),
            Map.entry("power_swing", COMBAT),
            Map.entry("jab", COMBAT),
            Map.entry("dance", PERFORMANCE),
            Map.entry("celebrate", PERFORMANCE),
            Map.entry("bow", PERFORMANCE),
            Map.entry("jump", PERFORMANCE),
            Map.entry("cheer", PERFORMANCE),
            Map.entry("graze", PERFORMANCE),
            Map.entry("roar", PERFORMANCE)
    );

    /** Stable ids that are intentionally not exposed as spawn presets (static poses for gallery). */
    public static final Set<String> STATIC_POSE_IDS = Set.of("idle", "sit", "meditate", "hold_item_idle");

    public static ActorPresetCategory of(String animationId, AnimationData.Purpose purpose,
                                         boolean projectAsset) {
        if (animationId == null) return CUSTOM;
        var mapped = BY_ID.get(animationId.toLowerCase(Locale.ROOT));
        if (mapped != null) return mapped;
        if (projectAsset) return CUSTOM;
        if (purpose == AnimationData.Purpose.LOCOMOTION) return MOVEMENT;
        if (purpose == AnimationData.Purpose.STATIC_POSE) return POSE;
        return PERFORMANCE;
    }

    public String i18nKey() {
        return "gui.director.actor.preset.category." + name().toLowerCase(Locale.ROOT);
    }
}
