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
    private static void collectAnimationIds(com.google.gson.JsonElement element, java.util.Set<String> ids) {
        if (element == null || element.isJsonNull()) return;
        if (element.isJsonArray()) { for (var value : element.getAsJsonArray()) collectAnimationIds(value, ids); }
        else if (element.isJsonObject()) for (var entry : element.getAsJsonObject().entrySet()) {
            if ((entry.getKey().equals("animationId") || entry.getKey().equals("spawnBoneAnimationId"))
                    && entry.getValue().isJsonPrimitive()) ids.add(entry.getValue().getAsString());
            else collectAnimationIds(entry.getValue(), ids);
        }
    }

    static Map<Class<?>, Object> capture() { return capture(null); }

    static Map<Class<?>, Object> capture(com.director.timeline.model.TimelineModel timeline) {
        java.util.Set<String> required = new java.util.HashSet<>();
        if (timeline != null) {
            var dto = com.director.timeline.persistence.TimelineModelPersistence.toDTO(timeline, timeline.getViewportState());
            collectAnimationIds(new Gson().toJsonTree(dto), required);
        }
        var gson = new Gson();
        var rigs = new CustomRigLibrary();
        for (var rig : CustomRigLibrary.getInstance().all()) {
            rigs.register(gson.fromJson(gson.toJson(rig), RigDefinition.class));
        }
        var models = new CustomModelLibrary();
        for (var model : CustomModelLibrary.getInstance().all()) {
            models.register(gson.fromJson(gson.toJson(model), CustomModelDefinition.class));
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
        return resources;
    }
}
