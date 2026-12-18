package com.director.actor;

import com.director.actor.model.BoneCuboid;
import com.director.actor.model.CustomModelDefinition;
import com.director.actor.model.CustomModelLibrary;
import com.director.actor.rig.skeleton.BoneCapabilities;
import com.director.actor.rig.skeleton.BoneDefinition;
import com.director.actor.rig.skeleton.BoneTransform;
import com.director.actor.rig.skeleton.CustomRigLibrary;
import com.director.actor.rig.skeleton.RigDefinition;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 1.5: asset identity isolation for registry / model / rig libraries. */
class AssetIdentityIsolationTest {

    @Test
    void addActorIfAbsentRejectsDifferentInstanceWithSameId() {
        ActorRegistry registry = new ActorRegistry();
        UUID id = UUID.randomUUID();
        Actor first = new Actor(id, "A", ActorType.PLAYER);
        Actor second = new Actor(id, "B", ActorType.PLAYER);
        assertTrue(registry.addActorIfAbsent(first));
        assertFalse(registry.addActorIfAbsent(second));
        assertSame(first, registry.getActor(id).orElseThrow());
        assertTrue(registry.addActorIfAbsent(first));
        // Intentional replace remains available for load/undo.
        registry.registerActor(second);
        assertSame(second, registry.getActor(id).orElseThrow());
    }

    @Test
    void customModelAddIfAbsentDoesNotOverwrite() {
        CustomModelLibrary library = new CustomModelLibrary();
        CustomModelDefinition first = new CustomModelDefinition(
                "project:model_a", "A", "project:rig_a",
                List.of(new BoneCuboid("root", new Vector3f(), new Vector3f(1, 1, 1), "minecraft:stone")));
        CustomModelDefinition second = new CustomModelDefinition(
                "project:model_a", "B", "project:rig_a",
                List.of(new BoneCuboid("root", new Vector3f(), new Vector3f(2, 2, 2), "minecraft:dirt")));
        assertTrue(library.addIfAbsent(first));
        assertFalse(library.addIfAbsent(second));
        assertSame(first, library.find("project:model_a").orElseThrow());
    }

    @Test
    void customRigAddIfAbsentDoesNotOverwrite() {
        CustomRigLibrary library = new CustomRigLibrary();
        RigDefinition first = new RigDefinition("project:rig_a", "A", List.of(
                new BoneDefinition("root", "Root", -1, BoneTransform.identity(), BoneCapabilities.full())));
        RigDefinition second = new RigDefinition("project:rig_a", "B", List.of(
                new BoneDefinition("root", "Root", -1, BoneTransform.identity(), BoneCapabilities.full())));
        assertTrue(library.addIfAbsent(first));
        assertFalse(library.addIfAbsent(second));
        assertSame(first, library.find("project:rig_a").orElseThrow());
    }
}
