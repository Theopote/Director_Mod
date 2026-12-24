package com.director.actor.asset.project;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorType;
import com.director.actor.animation.AnimationLibrary;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.model.CustomModelDefinition;
import com.director.actor.model.CustomModelLibrary;
import com.director.actor.model.texture.CustomModelTexturePaths;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.actor.rig.skeleton.CustomRigLibrary;
import com.director.actor.rig.skeleton.HumanoidRig;
import com.director.actor.rig.skeleton.QuadrupedRig;
import com.director.actor.rig.skeleton.RigDefinition;
import com.director.actor.rig.skeleton.VillagerRig;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.google.gson.Gson;
import com.google.gson.JsonElement;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Collects the actual actor-asset dependency closure from live registry + timeline.
 * Does not invent fields — walks production DTO keys and actor appearance refs.
 */
public final class ProjectAssetDependencyCollector {
    private static final Gson GSON = new Gson();
    private static final Set<String> ANIMATION_ID_KEYS = Set.of(
            "animationId", "spawnBoneAnimationId");

    private ProjectAssetDependencyCollector() {}

    public record Closure(
            Set<ProjectAssetRef> refs,
            List<ProjectAssetDiagnosis> diagnoses,
            long collectNanos
    ) {
        public Closure {
            refs = Set.copyOf(refs);
            diagnoses = List.copyOf(diagnoses);
        }
    }

    public static Closure collect(TimelineModel timeline, ActorRegistry registry) {
        long start = System.nanoTime();
        LinkedHashSet<ProjectAssetRef> refs = new LinkedHashSet<>();
        List<ProjectAssetDiagnosis> diagnoses = new ArrayList<>();
        ArrayDeque<ProjectAssetRef> stack = new ArrayDeque<>();
        Set<String> visiting = new LinkedHashSet<>();

        Set<String> animationIds = new LinkedHashSet<>();
        if (timeline != null) {
            var dto = TimelineModelPersistence.toDTO(timeline, timeline.getViewportState());
            collectIds(GSON.toJsonTree(dto), ANIMATION_ID_KEYS, animationIds);
        }
        for (String animationId : animationIds) {
            resolveAnimation(animationId, refs, diagnoses, stack, visiting);
        }

        ActorRegistry actors = registry != null ? registry : new ActorRegistry();
        for (Actor actor : actors.getAllActors()) {
            if (actor.getSkinFileName() != null && !actor.getSkinFileName().isBlank()) {
                add(new ProjectAssetRef(ProjectAssetKind.SKIN, actor.getSkinFileName().trim()),
                        refs, diagnoses, stack, visiting);
            }
            if (actor.getType() == ActorType.CUSTOM) {
                if (actor.getCustomModelId() != null) {
                    resolveModel(actor.getCustomModelId(), refs, diagnoses, stack, visiting);
                }
                if (actor.getCustomRigId() != null) {
                    resolveRig(actor.getCustomRigId(), refs, diagnoses, stack, visiting);
                }
            }
        }

        return new Closure(refs, diagnoses, System.nanoTime() - start);
    }

    private static void resolveAnimation(
            String id,
            Set<ProjectAssetRef> refs,
            List<ProjectAssetDiagnosis> diagnoses,
            ArrayDeque<ProjectAssetRef> stack,
            Set<String> visiting) {
        if (id == null || id.isBlank()) return;
        // Built-in / procedural library — do not package.
        if (AnimationLibrary.getInstance().get(id).isPresent()) return;
        ProjectAssetRef ref = new ProjectAssetRef(ProjectAssetKind.ANIMATION_ASSET, id);
        if (!enter(ref, refs, diagnoses, stack, visiting)) return;
        try {
            AnimationAsset asset = AnimationAssetLibrary.getEditorInstance().find(id).orElse(null);
            if (asset == null) {
                // Prefer project overlay if present during collect-from-open scenarios.
                asset = AnimationAssetLibrary.getInstance().find(id).orElse(null);
            }
            if (asset == null) {
                refs.remove(ref);
                diagnoses.add(ProjectAssetDiagnosis.missing(ref, "共享动画素材缺失: " + id));
                return;
            }
            resolveRig(asset.rigId(), refs, diagnoses, stack, visiting);
        } finally {
            leave(ref, stack, visiting);
        }
    }

    private static void resolveModel(
            String id,
            Set<ProjectAssetRef> refs,
            List<ProjectAssetDiagnosis> diagnoses,
            ArrayDeque<ProjectAssetRef> stack,
            Set<String> visiting) {
        if (id == null || id.isBlank()) return;
        ProjectAssetRef ref = new ProjectAssetRef(ProjectAssetKind.CUSTOM_MODEL, id);
        if (!enter(ref, refs, diagnoses, stack, visiting)) return;
        try {
            CustomModelDefinition model = CustomModelLibrary.getEditorInstance().find(id)
                    .or(() -> CustomModelLibrary.getInstance().find(id))
                    .orElse(null);
            if (model == null) {
                refs.remove(ref);
                diagnoses.add(ProjectAssetDiagnosis.missing(ref, "自定义模型缺失: " + id));
                return;
            }
            resolveRig(model.rigId(), refs, diagnoses, stack, visiting);
            Map<String, Path> textures = CustomModelTexturePaths.loadFromWorld(id);
            for (Map.Entry<String, Path> entry : textures.entrySet()) {
                if (entry.getValue() != null && Files.isRegularFile(entry.getValue())) {
                    add(new ProjectAssetRef(ProjectAssetKind.MODEL_TEXTURE, id + "/" + entry.getKey()),
                            refs, diagnoses, stack, visiting);
                }
            }
            if (model.cuboids() != null) {
                for (var cuboid : model.cuboids()) {
                    if (cuboid != null && cuboid.textureId() != null && !cuboid.textureId().isBlank()) {
                        String texRef = id + "/" + cuboid.textureId().trim();
                        add(new ProjectAssetRef(ProjectAssetKind.MODEL_TEXTURE, texRef),
                                refs, diagnoses, stack, visiting);
                    }
                }
            }
        } finally {
            leave(ref, stack, visiting);
        }
    }

    private static void resolveRig(
            String id,
            Set<ProjectAssetRef> refs,
            List<ProjectAssetDiagnosis> diagnoses,
            ArrayDeque<ProjectAssetRef> stack,
            Set<String> visiting) {
        if (id == null || id.isBlank()) return;
        if (isBuiltinRig(id)) return;
        ProjectAssetRef ref = new ProjectAssetRef(ProjectAssetKind.CUSTOM_RIG, id);
        if (!enter(ref, refs, diagnoses, stack, visiting)) return;
        try {
            RigDefinition rig = CustomRigLibrary.getEditorInstance().find(id)
                    .or(() -> CustomRigLibrary.getInstance().find(id))
                    .orElse(null);
            if (rig == null) {
                refs.remove(ref);
                diagnoses.add(ProjectAssetDiagnosis.missing(ref, "自定义骨架缺失: " + id));
            }
        } finally {
            leave(ref, stack, visiting);
        }
    }

    private static boolean isBuiltinRig(String id) {
        return HumanoidRig.DEFINITION.id().equals(id)
                || ArticulatedPlayerRig.DEFINITION.id().equals(id)
                || VillagerRig.DEFINITION.id().equals(id)
                || QuadrupedRig.DEFINITION.id().equals(id);
    }

    private static boolean enter(
            ProjectAssetRef ref,
            Set<ProjectAssetRef> refs,
            List<ProjectAssetDiagnosis> diagnoses,
            ArrayDeque<ProjectAssetRef> stack,
            Set<String> visiting) {
        String key = ref.stableKey();
        if (visiting.contains(key)) {
            diagnoses.add(ProjectAssetDiagnosis.cycle(ref, "循环依赖: " + String.join(" -> ", visiting) + " -> " + key));
            return false;
        }
        if (!refs.add(ref)) return false;
        visiting.add(key);
        stack.push(ref);
        return true;
    }

    private static void add(
            ProjectAssetRef ref,
            Set<ProjectAssetRef> refs,
            List<ProjectAssetDiagnosis> diagnoses,
            ArrayDeque<ProjectAssetRef> stack,
            Set<String> visiting) {
        enter(ref, refs, diagnoses, stack, visiting);
        leave(ref, stack, visiting);
    }

    private static void leave(ProjectAssetRef ref, ArrayDeque<ProjectAssetRef> stack, Set<String> visiting) {
        visiting.remove(ref.stableKey());
        if (!stack.isEmpty() && Objects.equals(stack.peek(), ref)) stack.pop();
    }

    private static void collectIds(JsonElement element, Set<String> keys, Set<String> ids) {
        if (element == null || element.isJsonNull()) return;
        if (element.isJsonArray()) {
            for (var value : element.getAsJsonArray()) collectIds(value, keys, ids);
        } else if (element.isJsonObject()) {
            for (var entry : element.getAsJsonObject().entrySet()) {
                if (keys.contains(entry.getKey()) && entry.getValue().isJsonPrimitive()) {
                    String value = entry.getValue().getAsString();
                    if (value != null && !value.isBlank()) ids.add(value.trim());
                } else {
                    collectIds(entry.getValue(), keys, ids);
                }
            }
        }
    }
}
