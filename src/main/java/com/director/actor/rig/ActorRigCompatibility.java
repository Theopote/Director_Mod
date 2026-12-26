package com.director.actor.rig;

import com.director.actor.*;
import com.director.actor.animation.AnimationData;
import com.director.actor.animation.AnimationLibrary;
import com.director.actor.rig.skeleton.*;
import com.director.timeline.model.TimelineModel;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import java.util.Optional;
import java.util.UUID;

/** Explicit authoring capabilities; procedural motion profiles are not skeleton bindings. */
public final class ActorRigCompatibility {
    public enum Family { HUMANOID, VILLAGER, QUADRUPED, CUSTOM }
    private ActorRigCompatibility() {}
    public static Family family(ActorType type) {
        if (type == null) return Family.CUSTOM;
        return switch (type) {
            case PLAYER, ZOMBIE, SKELETON -> Family.HUMANOID;
            case VILLAGER -> Family.VILLAGER;
            case COW, SHEEP -> Family.QUADRUPED;
            case CUSTOM -> Family.CUSTOM;
        };
    }
    public static boolean accepts(ActorType type, String rigId) {
        if (type == null) return false;
        return switch (type) {
            case VILLAGER -> VillagerRig.DEFINITION.id().equals(rigId);
            case COW, SHEEP -> QuadrupedRig.DEFINITION.id().equals(rigId);
            case PLAYER, ZOMBIE, SKELETON -> HumanoidRig.DEFINITION.id().equals(rigId)
                    || type == ActorType.PLAYER && ArticulatedPlayerRig.DEFINITION.id().equals(rigId);
            case CUSTOM -> false;
        };
    }
    /**
     * Instance-aware check. CUSTOM actors must match their bound rig;
     * built-in types reuse {@link #accepts(ActorType, String)} so PLAYER still accepts
     * both {@code director:humanoid} and {@code director:articulated_player}.
     */
    public static boolean accepts(Actor actor, String rigId) {
        if (actor == null) return false;
        if (actor.getType() == ActorType.CUSTOM) {
            return resolveRig(actor).map(rig -> rig.id().equals(rigId)).orElse(false);
        }
        return accepts(actor.getType(), rigId);
    }

    /**
     * Playback &amp; try-on compatibility check using bone-ID mapping (not full arbitrary retargeting).
     *
     * <p>Compatibility layers in {@link ActorRigCompatibility}:</p>
     * <ol>
     *   <li><b>Strict editing</b> ({@link #accepts(Actor, String)}, {@link #requireCompatible}):
     *       required for authoring keyframes into an animation asset or editing embedded bone tracks.</li>
     *   <li><b>Playback &amp; try-on</b> ({@link #acceptsForPlayback}, {@link #acceptsAnimationForPlayback}):
     *       allows identical bone layouts OR cross-humanoid bone-ID mapping (PLAYER, ZOMBIE, SKELETON,
     *       VILLAGER, or humanoid-topology CUSTOM rigs). Distinct families (e.g. QUADRUPED) stay isolated.</li>
     *   <li><b>Built-in animations</b> ({@link #acceptsBuiltin}): supports built-in Pose library clips
     *       when at least one non-generic control bone matches.</li>
     *   <li><b>Actor type change</b> ({@link #canChangeType}): remains strict for bound assets so switching
     *       an actor's type never silently strips articulated joints or breaks embedded bone authoring.</li>
     * </ol>
     */
    public static boolean acceptsForPlayback(Actor actor, RigDefinition assetRig) {
        if (actor == null || assetRig == null) return false;
        RigDefinition targetRig = resolveRig(actor).orElse(null);
        return acceptsForPlayback(targetRig, assetRig);
    }

    /** Layout-aware playback compatibility between two resolved rig definitions. */
    public static boolean acceptsForPlayback(RigDefinition targetRig, RigDefinition assetRig) {
        if (targetRig == null || assetRig == null) return false;
        if (RigPoseComposer.sameLayout(targetRig, assetRig)) {
            return true;
        }
        return isHumanoidRetargetable(targetRig) && isHumanoidRetargetable(assetRig);
    }

    /**
     * Unified playback &amp; try-on compatibility for any animation ID (project/global asset or built-in).
     * Returns {@code false} if the actor, actor rig, or animation does not exist, or if incompatible.
     */
    public static boolean acceptsAnimationForPlayback(Actor actor, String animationId) {
        if (actor == null || animationId == null || animationId.isBlank()) return false;
        RigDefinition targetRig = resolveRig(actor).orElse(null);
        if (targetRig == null) return false;
        var asset = AnimationAssetLibrary.getInstance().find(animationId).orElse(null);
        if (asset != null) {
            return acceptsForPlayback(targetRig, asset.rig());
        }
        var builtin = AnimationLibrary.getInstance().get(animationId).orElse(null);
        return builtin != null && acceptsBuiltin(targetRig, builtin);
    }

    public static boolean isHumanoidRetargetable(RigDefinition rig) {
        if (rig == null) return false;
        if (HumanoidTopology.matches(rig)) return true;
        // VillagerRig shares root, body, head, left_leg, right_leg (plus arms)
        return VillagerRig.DEFINITION.id().equals(rig.id());
    }
    /** Rig this actor can currently author/play keyframe animation against, if any. */
    public static Optional<RigDefinition> resolveRig(Actor actor) {
        if (actor == null) return Optional.empty();
        Family fam = family(actor.getType());
        if (actor.getType() == ActorType.PLAYER) return Optional.of(com.director.actor.rig.skeleton.ArticulatedPlayerRig.DEFINITION);
        if (actor.getType() == ActorType.VILLAGER) return Optional.of(VillagerRig.DEFINITION);
        if (fam == Family.QUADRUPED) return Optional.of(QuadrupedRig.DEFINITION);
        if (fam == Family.HUMANOID) return Optional.of(HumanoidRig.DEFINITION);
        if (fam == Family.CUSTOM) {
            String rigId = actor.getCustomRigId();
            return rigId == null ? Optional.empty() : RigDefinitions.find(rigId);
        }
        return Optional.empty();
    }
    public static boolean editable(UUID actorId) {
        return actorId != null && ActorRegistryManager.getInstance().getActor(actorId)
                .map(a -> resolveRig(a).isPresent()).orElse(false);
    }
    public static String explanation(ActorType type) {
        return switch (family(type)) {
            case HUMANOID -> "标准人形：支持身体、头、双臂与双腿关键帧。";
            case VILLAGER -> "村民型：支持头、交叉手臂与双腿关键帧。";
            case QUADRUPED -> "四足型：支持独立前后四肢、头和身体关键帧。";
            case CUSTOM -> "自定义类型：尚未绑定自定义骨架，不能使用关键帧动画。";
        };
    }
    /** Instance-aware variant: for CUSTOM actors, reports the actually-bound rig (if any). */
    public static String explanation(Actor actor) {
        if (actor == null) return explanation((ActorType) null);
        if (family(actor.getType()) == Family.CUSTOM) {
            return resolveRig(actor)
                    .map(rig -> "自定义类型：已绑定骨架 \"" + rig.displayName() + "\"，支持关键帧动画。")
                    .orElse("自定义类型：尚未绑定自定义骨架，请先在演员属性中选择一个骨架。");
        }
        return explanation(actor.getType());
    }
    public static void requireCompatible(UUID actorId, String rigId) {
        var actor = actorId == null ? null : ActorRegistryManager.getInstance().getActor(actorId).orElse(null);
        if (actor == null) throw new IllegalArgumentException("演员不存在，请重新绑定演员轨道");
        if (!accepts(actor, rigId)) throw new IllegalArgumentException(explanation(actor) + " 动画骨架：" + rigId);
    }
    /**
     * Built-in Pose library clips may partially remap onto non-humanoid rigs when they share
     * controlled bone ids (e.g. villager {@code left_leg}/{@code right_leg} from {@code walk}).
     */
    public static boolean acceptsBuiltin(RigDefinition rig, String animationId) {
        if (rig == null || animationId == null || animationId.isBlank()) return false;
        return AnimationLibrary.getInstance().get(animationId).map(data -> acceptsBuiltin(rig, data)).orElse(false);
    }

    public static boolean acceptsBuiltin(RigDefinition rig, AnimationData data) {
        if (rig == null || data == null) return false;
        if (data.getSource() == AnimationData.AnimationSource.BUILT_IN
                && ("graze".equals(data.getId()) || "roar".equals(data.getId()))) {
            return QuadrupedRig.DEFINITION.id().equals(rig.id());
        }
        if (HumanoidTopology.matches(rig)) return true;
        // Partial remap needs a shared limb/control bone — not just torso ids like body/head
        // that exist on every family (otherwise "wave" would incorrectly bind to cows).
        for (String bone : data.controlledBones()) {
            if (isGenericAxisBone(bone)) continue;
            if (rig.findBoneIndex(bone) >= 0) return true;
        }
        return false;
    }

    private static boolean isGenericAxisBone(String bone) {
        return HumanoidRig.ROOT.equals(bone) || HumanoidRig.BODY.equals(bone) || HumanoidRig.HEAD.equals(bone);
    }

    public static Optional<RigDefinition> defaultRig(ActorType type) {
        if (type == null) return Optional.empty();
        return switch (type) {
            case PLAYER -> Optional.of(ArticulatedPlayerRig.DEFINITION);
            case VILLAGER -> Optional.of(VillagerRig.DEFINITION);
            case COW, SHEEP -> Optional.of(QuadrupedRig.DEFINITION);
            case ZOMBIE, SKELETON -> Optional.of(HumanoidRig.DEFINITION);
            case CUSTOM -> Optional.empty();
        };
    }

    /**
     * Whether {@code actorId} may switch to {@code targetType} given animations already bound
     * on its tracks. Validation uses the <em>target</em> type's effective rig — not a naive
     * {@code accepts(CUSTOM, *)} gate (which is intentionally always false for type-only checks).
     * For CUSTOM, the actor's existing {@code customRigId} must resolve and match asset rig ids.
     */
    public static boolean canChangeType(TimelineModel model, UUID actorId, ActorType targetType) {
        if (model == null || actorId == null || targetType == null) return false;
        Actor actor = ActorRegistryManager.getInstance().getActor(actorId).orElse(null);
        Optional<RigDefinition> targetRig = resolveTargetRig(actor, targetType);
        if (targetType == ActorType.CUSTOM && targetRig.isEmpty()) {
            // Switching to CUSTOM requires a resolvable customRigId when animations exist;
            // with no animation references the change is still allowed (author can bind later).
            for (var track : model.getAllTracks()) {
                var payload = track.getActorTrackPayload();
                if (payload == null || payload.getActorRef() == null
                        || !actorId.equals(payload.getActorRef().getActorId())) continue;
                if (!com.director.actor.query.ActorAnimationReferences.ids(payload).isEmpty()) return false;
            }
            return actor != null;
        }
        for (var track : model.getAllTracks()) {
            var payload = track.getActorTrackPayload();
            if (payload == null || payload.getActorRef() == null
                    || !actorId.equals(payload.getActorRef().getActorId())) continue;
            for (String id : com.director.actor.query.ActorAnimationReferences.ids(payload)) {
                var asset = AnimationAssetLibrary.getInstance().find(id).orElse(null);
                if (asset != null) {
                    if (!acceptsTarget(targetType, targetRig, asset)) return false;
                } else {
                    var builtin = AnimationLibrary.getInstance().get(id);
                    if (builtin.isPresent()
                            && targetRig.map(rig -> !acceptsBuiltin(rig, builtin.get())).orElse(true)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** Effective skeleton the actor would animate against after switching to {@code targetType}. */
    public static Optional<RigDefinition> resolveTargetRig(Actor actor, ActorType targetType) {
        if (targetType == null) return Optional.empty();
        if (targetType == ActorType.CUSTOM) {
            if (actor == null) return Optional.empty();
            String rigId = actor.getCustomRigId();
            return rigId == null || rigId.isBlank() ? Optional.empty() : RigDefinitions.find(rigId);
        }
        return defaultRig(targetType);
    }

    private static boolean acceptsTarget(ActorType targetType, Optional<RigDefinition> targetRig,
                                         com.director.actor.animation.asset.AnimationAsset asset) {
        if (asset == null) return false;
        String assetRigId = asset.rigId();
        if (assetRigId == null || assetRigId.isBlank()) return false;
        if (targetType == ActorType.CUSTOM) {
            return targetRig.map(rig -> rig.id().equals(assetRigId)
                    && RigPoseComposer.sameLayout(rig, asset.rig())).orElse(false);
        }
        return accepts(targetType, assetRigId);
    }
}
