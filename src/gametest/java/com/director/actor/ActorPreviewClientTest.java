package com.director.actor;

import com.director.actor.preview.ActorPreviewManager;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

public final class ActorPreviewClientTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        try (var world = context.worldBuilder().create()) {
            world.getClientWorld().waitForChunksRender();
            context.runOnClient(client -> {
                var previews = ActorPreviewManager.getInstance();
                var actor = new Actor("Lifecycle", ActorType.COW);
                var id = actor.getActorId();
                try {
                    var entity = previews.ensurePreview(actor);
                    if (entity == null) throw new AssertionError("Missing preview");
                    entity.discard();
                    if (previews.getPreview(id) != null || previews.getActorId(entity) != null
                            || previews.getActorIdByEntityId(entity.getId()) != null)
                        throw new AssertionError("Discarded entity still selectable");
                    if (!previews.previewActorIds().contains(id)) throw new AssertionError("Query mutated preview map");
                    previews.pruneDiscarded();
                    if (previews.previewActorIds().contains(id)) throw new AssertionError("Stale mapping");
                    var replacement = previews.ensurePreview(actor);
                    if (replacement == null || replacement == entity || !id.equals(previews.getActorId(replacement)))
                        throw new AssertionError("Preview not recreated");
                } finally {
                    previews.removePreview(id);
                }
            });
        }
    }
}
