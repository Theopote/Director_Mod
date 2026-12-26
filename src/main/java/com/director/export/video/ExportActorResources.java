package com.director.export.video;

import com.director.actor.*;
import com.director.actor.animation.*;
import com.director.actor.animation.asset.*;
import com.director.actor.model.*;
import com.director.actor.persistence.ActorRegistryPersistence;
import com.director.actor.rig.skeleton.*;
import com.google.gson.Gson;
import java.util.LinkedHashMap;
import java.util.Map;

/** Captures authored actor resources on the client thread before export rendering begins. */
final class ExportActorResources {
    private ExportActorResources() {}
    private static void collectIds(com.google.gson.JsonElement element, java.util.Set<String> keys, java.util.Set<String> ids) {
        if (element == null || element.isJsonNull()) return;
        if (element.isJsonArray()) { for (var value : element.getAsJsonArray()) collectIds(value, keys, ids); }
        else if (element.isJsonObject()) for (var entry : element.getAsJsonObject().entrySet()) {
            if (keys.contains(entry.getKey())
                    && entry.getValue().isJsonPrimitive()) ids.add(entry.getValue().getAsString());
            else collectIds(entry.getValue(), keys, ids);
        }
    }

    static Map<Class<?>, Object> capture() { return capture(null); }

    static Map<Class<?>, Object> capture(com.director.timeline.model.TimelineModel timeline) {
        java.util.Set<String> required = new java.util.HashSet<>();
        java.util.Set<String> requiredActors = new java.util.HashSet<>();
        java.util.Set<String> requiredRigs = new java.util.HashSet<>();
        java.util.Set<String> requiredModels = new java.util.HashSet<>();
        if (timeline != null) {
            var dto = com.director.timeline.persistence.TimelineModelPersistence.toDTO(timeline, timeline.getViewportState());
            var json = new Gson().toJsonTree(dto);
            collectIds(json, java.util.Set.of("animationId", "spawnBoneAnimationId"), required);
            collectIds(json, java.util.Set.of("actorRefId", "targetEntityUuid", "lookAtTargetEntityUuid",
                    "relationTargetActorId", "lookAtActorId"), requiredActors);
            for (var actor : ActorRegistryManager.getInstance().getAllActors()) {
                if (!requiredActors.contains(actor.getActorId().toString()) || actor.getType() != ActorType.CUSTOM) continue;
                if (actor.getCustomRigId() != null) requiredRigs.add(actor.getCustomRigId());
                if (actor.getCustomModelId() != null) requiredModels.add(actor.getCustomModelId());
            }
            for (var asset : AnimationAssetLibrary.getInstance().all())
                if (required.contains(asset.id())) requiredRigs.add(asset.rigId());
            for (String id : requiredModels) {
                var model = CustomModelLibrary.getInstance().find(id).orElseThrow(
                        () -> new IllegalArgumentException("Cannot export missing model: " + id));
                requiredRigs.add(model.rigId());
            }
            for (String id : requiredRigs)
                if (RigDefinitions.find(id).isEmpty()) throw new IllegalArgumentException("Cannot export missing rig: " + id);
        }
        var gson = new Gson();
        var rigs = new CustomRigLibrary();
        for (var rig : CustomRigLibrary.getInstance().all()) {
            if (timeline != null && !requiredRigs.contains(rig.id())) continue;
            try {
                var copy = gson.fromJson(gson.toJson(rig), RigDefinition.class);
                rigs.register(new RigDefinition(copy.id(), copy.displayName(), copy.bones(), copy.legs()));
            } catch (RuntimeException invalid) {
                throw new IllegalArgumentException("Cannot export rig \"" + rig.displayName() + "\" (" + rig.id() + ")", invalid);
            }
        }
        var models = new CustomModelLibrary();
        for (var model : CustomModelLibrary.getInstance().all()) {
            if (timeline != null && !requiredModels.contains(model.id())) continue;
            try {
                var copy = gson.fromJson(gson.toJson(model), CustomModelDefinition.class);
                models.register(new CustomModelDefinition(copy.id(), copy.displayName(), copy.rigId(), copy.cuboids()));
            } catch (RuntimeException invalid) {
                throw new IllegalArgumentException("Cannot export model \"" + model.displayName() + "\" (" + model.id()
                        + ", rig " + model.rigId() + ")", invalid);
            }
        }
        var animations = new AnimationAssetLibrary();
        for (var asset : AnimationAssetLibrary.getInstance().all()) {
            if (timeline != null && !required.contains(asset.id())) continue;
            try {
                animations.register(AnimationAssetPersistence.copy(asset));
            } catch (RuntimeException invalidAsset) {
                throw new IllegalArgumentException("Cannot export animation asset \"" + asset.name()
                        + "\" (" + asset.id() + ", rig " + asset.rigId() + "): "
                        + invalidAsset.getMessage(), invalidAsset);
            }
        }
        animations.markReadOnlySnapshot();
        var builtIns = new AnimationLibrary(false);
        for (var animation : AnimationLibrary.getInstance().getAllAnimations()) {
            builtIns.register(gson.fromJson(gson.toJson(animation), AnimationData.class));
        }
        Map<Class<?>, Object> resources = new LinkedHashMap<>();
        resources.put(ActorRegistry.class, ActorRegistryPersistence.copy(ActorRegistryManager.getInstance()));
        resources.put(CustomRigLibrary.class, rigs);
        resources.put(CustomModelLibrary.class, models);
        resources.put(AnimationAssetLibrary.class, animations);
        resources.put(AnimationLibrary.class, builtIns);
        // Freeze skin / model-texture bytes (project + shared disk) so export is stable.
        resources.put(
                com.director.actor.asset.project.ProjectAssetBinaryBundle.class,
                com.director.actor.asset.project.ProjectAssetBinaryBundle.captureForExport(
                        timeline, ActorRegistryManager.getInstance()));
        return resources;
    }
}
