package com.director.export.video;

import com.director.actor.*;
import com.director.actor.animation.asset.*;
import com.director.actor.rig.skeleton.HumanoidRig;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExportActorResourcesTest {
    @Test void rigAndModelRemovalCannotInvalidateFrozenLookups() {
        var rigs = com.director.actor.rig.skeleton.CustomRigLibrary.getInstance();
        var models = com.director.actor.model.CustomModelLibrary.getInstance();
        var rig = new com.director.actor.rig.skeleton.RigDefinition("test:export-rig", "Export rig",
                HumanoidRig.DEFINITION.bones());
        var cuboid = new com.director.actor.model.BoneCuboid("root", new Vector3f(),
                new Vector3f(1), "minecraft:stone");
        var model = new com.director.actor.model.CustomModelDefinition("test:export-model", "Export model",
                rig.id(), java.util.List.of(cuboid));
        var oldRig = rigs.register(rig);
        var oldModel = models.register(model);
        try {
            var snapshot = ExportActorResources.capture();
            rigs.remove(rig.id());
            models.remove(model.id());
            try (var view = ExportResourceViews.install(snapshot)) {
                var frozenRig = com.director.actor.rig.skeleton.CustomRigLibrary.getInstance()
                        .find(rig.id()).orElseThrow();
                var frozenModel = com.director.actor.model.CustomModelLibrary.getInstance()
                        .find(model.id()).orElseThrow();
                assertNotSame(rig, frozenRig);
                assertNotSame(model, frozenModel);
                assertEquals("Export rig", frozenRig.displayName());
                assertEquals(1, frozenModel.cuboids().size());
            }
            assertSame(rigs, com.director.actor.rig.skeleton.CustomRigLibrary.getInstance());
        } finally {
            rigs.remove(rig.id());
            models.remove(model.id());
            oldRig.ifPresent(rigs::register);
            oldModel.ifPresent(models::register);
        }
    }

    @Test void editorMutationsDoNotReachExportAndClosingRestoresEditorResources() {
        var registry = ActorRegistryManager.getInstance();
        var actor = registry.createActor("Original actor", ActorType.PLAYER);
        var library = AnimationAssetLibrary.getInstance();
        var asset = new AnimationAsset("test:export-resource", "Original animation", HumanoidRig.DEFINITION,
                1, AnimationLoopMode.ONCE);
        asset.getOrCreateBoneTrack("root").translation().put(0, new Vector3f(1,2,3), InterpolationMode.LINEAR);
        var previous = library.register(asset);
        try {
            var snapshot = ExportActorResources.capture();
            actor.setName("Edited actor");
            asset.setName("Edited animation");
            asset.getOrCreateBoneTrack("root").translation().put(0, new Vector3f(9,9,9), InterpolationMode.LINEAR);
            registry.removeActor(actor.getActorId());
            library.remove(asset.id());

            try (var view = ExportResourceViews.install(snapshot)) {
                assertEquals("Original actor", ActorRegistryManager.getInstance()
                        .getActor(actor.getActorId()).orElseThrow().getName());
                var frozenAsset = AnimationAssetLibrary.getInstance().find(asset.id()).orElseThrow();
                assertEquals("Original animation", frozenAsset.name());
                assertEquals(new Vector3f(1,2,3), frozenAsset.findBoneTrack("root").orElseThrow()
                        .translation().keyframes().getFirst().value());
                assertThrows(IllegalStateException.class, () -> ExportResourceViews.install(snapshot));
            }
            assertSame(registry, ActorRegistryManager.getInstance());
            assertSame(library, AnimationAssetLibrary.getInstance());
            assertFalse(registry.contains(actor.getActorId()));
            assertFalse(library.contains(asset.id()));
        } finally {
            registry.removeActor(actor.getActorId());
            library.remove(asset.id());
            previous.ifPresent(library::register);
        }
    }

    @Test void invalidAssetReportsNameIdAndRigBeforeExport() {
        var library = AnimationAssetLibrary.getEditorInstance();
        var asset = new AnimationAsset("test:bad-export", "Broken animation", HumanoidRig.DEFINITION,
                1, AnimationLoopMode.ONCE);
        asset.getOrCreateBoneTrack("root").translation().put(2, new Vector3f(), InterpolationMode.LINEAR);
        var previous = library.register(asset);
        try {
            var timeline = new com.director.timeline.model.TimelineModel(new com.director.timeline.model.TimelineViewportState(), false);
            assertDoesNotThrow(() -> ExportActorResources.capture(timeline));
            var owner = new com.director.timeline.model.TimelineTrack("actor", com.director.timeline.model.TrackType.ACTOR);
            timeline.addTrack(owner);
            var clip = new com.director.timeline.model.entity.EntityAnimationClip("bad",0,1);
            clip.setAnimationId(asset.id());owner.getOrCreateActorTrackPayload().addClip(clip);
            assertThrows(IllegalArgumentException.class, () -> ExportActorResources.capture(timeline));
            var error = assertThrows(IllegalArgumentException.class, ExportActorResources::capture);
            assertTrue(error.getMessage().contains(asset.name()));
            assertTrue(error.getMessage().contains(asset.id()));
            assertTrue(error.getMessage().contains(asset.rigId()));
        } finally {
            library.remove(asset.id()); previous.ifPresent(library::register);
        }
    }

    @Test void persistenceAccessBypassesAllFrozenLibraries() {
        var animations = AnimationAssetLibrary.getEditorInstance();
        var rigs = com.director.actor.rig.skeleton.CustomRigLibrary.getEditorInstance();
        var models = com.director.actor.model.CustomModelLibrary.getEditorInstance();
        try (var view = ExportResourceViews.install(ExportActorResources.capture())) {
            assertNotSame(animations, AnimationAssetLibrary.getInstance());
            assertNotSame(rigs, com.director.actor.rig.skeleton.CustomRigLibrary.getInstance());
            assertNotSame(models, com.director.actor.model.CustomModelLibrary.getInstance());
            assertSame(animations, AnimationAssetLibrary.getEditorInstance());
            assertSame(rigs, com.director.actor.rig.skeleton.CustomRigLibrary.getEditorInstance());
            assertSame(models, com.director.actor.model.CustomModelLibrary.getEditorInstance());
        }
    }

    @Test void onlyReferencedModelsAndTheirRigsAreFrozenAndBrokenOnesAreNamed() throws Exception {
        var rigs=com.director.actor.rig.skeleton.CustomRigLibrary.getEditorInstance();
        var models=com.director.actor.model.CustomModelLibrary.getEditorInstance();
        var rig=new com.director.actor.rig.skeleton.RigDefinition("test:dependency-rig","Dependency rig",HumanoidRig.DEFINITION.bones());
        var model=new com.director.actor.model.CustomModelDefinition("test:dependency-model","Dependency model",rig.id(),java.util.List.of());
        var oldRig=rigs.register(rig);var oldModel=models.register(model);
        var registry=ActorRegistryManager.getInstance();var actor=registry.createActor("Dependency actor",ActorType.CUSTOM);
        actor.setCustomRigId(rig.id());actor.setCustomModelId(model.id());
        var timeline=new com.director.timeline.model.TimelineModel(new com.director.timeline.model.TimelineViewportState(),false);
        try {
            var empty=ExportActorResources.capture(timeline);
            assertFalse(((com.director.actor.rig.skeleton.CustomRigLibrary)empty.get(com.director.actor.rig.skeleton.CustomRigLibrary.class)).contains(rig.id()));
            assertFalse(((com.director.actor.model.CustomModelLibrary)empty.get(com.director.actor.model.CustomModelLibrary.class)).contains(model.id()));
            var owner=new com.director.timeline.model.TimelineTrack("actor",com.director.timeline.model.TrackType.ACTOR);timeline.addTrack(owner);
            owner.getOrCreateActorTrackPayload().setActorRef(new ActorRef(actor.getActorId()));
            var snapshot=ExportActorResources.capture(timeline);
            assertTrue(((com.director.actor.rig.skeleton.CustomRigLibrary)snapshot.get(com.director.actor.rig.skeleton.CustomRigLibrary.class)).contains(rig.id()));
            assertTrue(((com.director.actor.model.CustomModelLibrary)snapshot.get(com.director.actor.model.CustomModelLibrary.class)).contains(model.id()));
            var field=com.director.actor.model.CustomModelDefinition.class.getDeclaredField("cuboids");field.setAccessible(true);field.set(model,null);
            var invalid=assertThrows(IllegalArgumentException.class,()->ExportActorResources.capture(timeline));
            assertTrue(invalid.getMessage().contains(model.id()));assertTrue(invalid.getMessage().contains(model.displayName()));
            owner.getOrCreateActorTrackPayload().setActorRef(null);
            assertDoesNotThrow(()->ExportActorResources.capture(timeline));
            var bones=com.director.actor.rig.skeleton.RigDefinition.class.getDeclaredField("bones");bones.setAccessible(true);bones.set(rig,null);
            owner.getOrCreateActorTrackPayload().setActorRef(new ActorRef(actor.getActorId()));
            invalid=assertThrows(IllegalArgumentException.class,()->ExportActorResources.capture(timeline));
            assertTrue(invalid.getMessage().contains(rig.id()));assertTrue(invalid.getMessage().contains(rig.displayName()));
        } finally {
            registry.removeActor(actor.getActorId());rigs.remove(rig.id());models.remove(model.id());
            oldRig.ifPresent(rigs::register);oldModel.ifPresent(models::register);
        }
    }
}
