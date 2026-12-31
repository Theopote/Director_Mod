package com.director.persistence;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorType;
import com.director.client.DirectorClient;
import com.director.client.camera.CameraDepthOfField;
import com.director.client.gizmo.GizmoRenderEvents;
import com.director.core.container.ContainerManager;
import com.director.lighting.LightRig;
import com.director.lighting.PointLight;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.ui.DirectorScreen;
import com.director.ui.timeline.commands.DeleteActorCommand;
import com.director.ui.timeline.state.AutoSaveManager;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.world.World;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.11-E.1: 发布前工程数据安全、异常恢复与资源生命周期行为回归测试。
 */
class Phase211E1DataSafetyAndLifecycleTest {

    @Test
    void pendingWorldRestoreIsClearedOnDisconnectAndDimensionSwitch() {
        DirectorScreen.schedulePendingRestoreForTests(101L, "world-A");
        assertTrue(DirectorScreen.hasPendingRestore());

        DirectorClient.cleanupSessionOnDisconnect();
        assertFalse(DirectorScreen.hasPendingRestore(),
                "Disconnect must clear pending deferred world restore to prevent cross-world pollution");

        RegistryKey<World> overworld = RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "overworld"));
        RegistryKey<World> nether = RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "the_nether"));
        DirectorClient.observeClientDimension(overworld);
        DirectorScreen.schedulePendingRestoreForTests(102L, "world-A");
        assertTrue(DirectorScreen.hasPendingRestore());

        assertTrue(DirectorClient.observeClientDimension(nether));
        assertFalse(DirectorScreen.hasPendingRestore(),
                "Dimension switch must clear pending deferred world restore");
    }

    @Test
    void deleteActorCommandDetachesPointLightRigAndRestoresOnUndo() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        ActorRegistry registry = new ActorRegistry();
        Actor actor = new Actor(UUID.randomUUID(), "Hero", ActorType.PLAYER);
        registry.registerActor(actor);

        UUID lightId = UUID.randomUUID();
        PointLight attachedLight = new PointLight(
                lightId, "HeroKeyLight", 1.0, 2.0, 3.0, 1.0f, 10f, 1.0f, true)
                .withRig(new LightRig(true, 45f, 0.3f, 0.5f, actor.getActorId()));
        model.replacePointLight(lightId, attachedLight);

        DeleteActorCommand cmd = new DeleteActorCommand(model, registry, actor.getActorId());
        cmd.execute();

        assertFalse(registry.contains(actor.getActorId()));
        PointLight afterDelete = model.getPointLight(lightId);
        assertNotNull(afterDelete);
        assertNull(afterDelete.rig().actorId(),
                "Deleting actor must clear dangling actorId on attached PointLight");
        assertTrue(afterDelete.rig().spotlight());
        assertEquals(45f, afterDelete.rig().angle(), 1e-4f);

        // Undo must restore both actor and light rig attachment
        cmd.undo();
        assertTrue(registry.contains(actor.getActorId()));
        PointLight afterUndo = model.getPointLight(lightId);
        assertNotNull(afterUndo);
        assertEquals(actor.getActorId(), afterUndo.rig().actorId(),
                "Undo of DeleteActorCommand must restore PointLight actor attachment");
    }

    @Test
    void corruptedArchiveLoadPreservesLiveProjectAndFailedSavePreservesDirty(@TempDir Path tempDir) throws Exception {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack track = new TimelineTrack("Containers", TrackType.CONTAINER);
        TimelineClip clip = new TimelineClip("Tower", 0.0f, 3.0f, 0xFF4A90D9);
        track.addClip(clip);
        model.addTrack(track);

        // Write a corrupted .director archive
        Path corrupted = tempDir.resolve("broken.director");
        Files.writeString(corrupted, "{not a valid zip or json", StandardCharsets.UTF_8);

        ContainerManager containerManager = new ContainerManager();
        var result = DirectorProjectArchive.loadArchive(
                corrupted, model, new TimelineViewportState(), containerManager);
        assertFalse(result.success(), "Corrupted archive must fail to load");
        assertEquals(1, model.getTracks().size(), "Live project tracks must stay intact after failed load");
        assertEquals("Tower", model.getTracks().get(0).getClips().get(0).getLabel());

        // Failed save must NOT clear AutoSaveManager dirty flag
        TimelineModel failingSaveModel = new TimelineModel(new TimelineViewportState(), false) {
            @Override
            public boolean save() {
                return false;
            }
        };
        AutoSaveManager autoSave = new AutoSaveManager(failingSaveModel);
        autoSave.markDirty();
        assertTrue(autoSave.isDirty());
        assertFalse(autoSave.flushNow(), "Failed save must return false");
        assertTrue(autoSave.isDirty(), "Failed save must keep dirty flag set");
    }

    @Test
    void repeatedCleanupOperationsAreIdempotent() {
        assertDoesNotThrow(() -> {
            DirectorClient.cleanupSessionOnDisconnect();
            DirectorClient.cleanupSessionOnDisconnect();
            CameraDepthOfField.close();
            CameraDepthOfField.close();
            GizmoRenderEvents.cancelActiveWorldGizmoDrag(null);
            GizmoRenderEvents.cancelActiveWorldGizmoDrag(null);
        });
    }
}
