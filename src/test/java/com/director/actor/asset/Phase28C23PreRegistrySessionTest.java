package com.director.actor.asset;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.persistence.ActorRegistryPersistence;
import com.director.util.WorldIdentifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * C.2.3 PRE — restoreLiveRegistrySession vs recovery lock / deferred save re-arm.
 */
@Timeout(60)
class Phase28C23PreRegistrySessionTest {

    @TempDir
    Path tempDir;

    private Path worldDir;
    private Path registryFile;

    @BeforeEach
    void setUp() throws Exception {
        worldDir = tempDir.resolve("world_" + UUID.randomUUID());
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);
        ActorRegistryPersistence.clearTransactionRecoveryBlocksForTests();
        // Rebind manager to this temp world so recovery locks match canQueueSave paths.
        ActorRegistryManager.createNewRegistry();
        registryFile = ActorRegistryPersistence.currentRegistryFile();
        assertNotNull(registryFile);
    }

    @AfterEach
    void tearDown() {
        ActorRegistryPersistence.clearTransactionRecoveryBlocksForTests();
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        WorldIdentifier.overrideWorldSavePathForTesting(null);
    }

    @Test
    void restoreLiveSession_doesNotRearmWhileRecoveryBlocked() {
        ActorRegistry previous = ActorRegistryManager.getInstance();
        previous.registerActor(new Actor("Keep", ActorType.VILLAGER));

        ActorRegistry next = new ActorRegistry();
        next.registerActor(new Actor("Incoming", ActorType.PLAYER));
        ActorRegistryManager.replaceAllInMemory(next);
        assertEquals(1, ActorRegistryManager.getInstance().getAllActors().size());
        assertTrue(ActorRegistryManager.getInstance().getActor(
                next.getAllActors().get(0).getActorId()).isPresent());

        ActorRegistryPersistence.setTransactionRecoveryBlocked(registryFile, true);
        ActorRegistryManager.restoreLiveRegistrySession(previous);

        assertSame(previous, ActorRegistryManager.getInstance());
        assertFalse(ActorRegistryManager.rearmDeferredSaveFromLive(),
                "must not bypass write protection while recovery-blocked");
        assertNull(ActorRegistryManager.saveQueueForTests().pendingSnapshot(registryFile));
    }

    @Test
    void rearmDeferredSave_afterUnlock_queuesLiveAuthority() {
        ActorRegistry live = ActorRegistryManager.getInstance();
        live.registerActor(new Actor("Edited", ActorType.VILLAGER));
        ActorRegistryPersistence.setTransactionRecoveryBlocked(registryFile, true);

        ActorRegistryManager.restoreLiveRegistrySession(live);
        assertFalse(ActorRegistryManager.rearmDeferredSaveFromLive());

        ActorRegistryPersistence.setTransactionRecoveryBlocked(registryFile, false);
        assertTrue(ActorRegistryManager.rearmDeferredSaveFromLive());
        assertNotNull(ActorRegistryManager.saveQueueForTests().pendingSnapshot(registryFile));
    }
}
