package com.director.actor;

import com.director.actor.persistence.ActorRegistryPersistence;
import com.director.persistence.ActorLibrarySaveQueue;
import com.director.persistence.PersistenceSaveStatus;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ActorRegistryManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(ActorRegistryManager.class);
    private static final ActorLibrarySaveQueue SAVES = new ActorLibrarySaveQueue(
            "Director-ActorRegistrySave", ActorRegistryPersistence::writeSnapshot,
            PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY);
    private static ActorRegistry registry;
    private static Path boundRegistryFile;

    private ActorRegistryManager() {}

    public static synchronized ActorRegistry getInstance() {
        if (registry == null) load(new ActorRegistry());
        return com.director.export.video.ExportResourceViews.resolve(ActorRegistry.class, registry);
    }

    public static synchronized ActorRegistry createNewRegistry() {
        flushCurrent();
        load(new ActorRegistry());
        return registry;
    }

    public static synchronized void setRegistry(ActorRegistry next) {
        if (registry == next) return;
        flushCurrent();
        if (next == null) {
            registry = null;
            boundRegistryFile = null;
        } else {
            load(next);
        }
    }

    public static synchronized void clear() {
        var previous = registry;
        setRegistry(null);
        if (previous != null) previous.clear();
    }

    /**
     * Default edit-path persistence: coalesce rapid actor edits onto the save queue.
     * Project-level / destructive operations must call {@link #saveImmediately()} instead.
     */
    public static synchronized boolean save() {
        return scheduleSave();
    }

    /** Debounced capture for callers that intentionally coalesce rapid edits. */
    public static synchronized boolean scheduleSave() {
        if (registry == null || boundRegistryFile == null) return true;
        if (!ActorRegistryPersistence.canQueueSave(boundRegistryFile)) return false;
        try {
            SAVES.submit(boundRegistryFile, ActorRegistryPersistence.snapshot(registry));
            return true;
        } catch (RuntimeException failure) {
            LOGGER.error("Unable to capture actor registry", failure);
            PersistenceSaveStatus.reportFailure(PersistenceSaveStatus.Domain.ACTOR,
                    PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY, failure.getMessage(), boundRegistryFile);
            return false;
        }
    }

    public static synchronized boolean saveImmediately() {
        return flushCurrent();
    }

    /** Deep-copy current registry for project-switch backup / rollback (C.2.2). */
    public static synchronized ActorRegistry snapshotRegistry() {
        return ActorRegistryPersistence.copy(getInstance());
    }

    /**
     * JSON snapshot for .director archive: prefers any pending deferred write so unsaved
     * edits are included without flushing or discarding the queue.
     */
    public static synchronized String snapshotJsonForArchive() {
        if (registry == null) {
            return ActorRegistryPersistence.emptySnapshot();
        }
        if (boundRegistryFile != null) {
            String pending = SAVES.pendingSnapshot(boundRegistryFile);
            if (pending == null) {
                pending = SAVES.pendingSnapshot(boundRegistryFile.toAbsolutePath().normalize());
            }
            if (pending != null) return pending;
        }
        return ActorRegistryPersistence.snapshot(registry);
    }

    /**
     * Quiet project-switch / rollback replace. Disk write is coordinated by
     * {@link com.director.persistence.ProjectLoadTransaction}.
     */
    public static synchronized void replaceAllInMemory(ActorRegistry next) {
        if (boundRegistryFile != null) {
            SAVES.discard(boundRegistryFile);
        }
        ActorRegistry target = next != null ? next : new ActorRegistry();
        // Keep bound file; do not reload from disk (would undo the project snapshot).
        if (registry == null) {
            boundRegistryFile = ActorRegistryPersistence.currentRegistryFile();
            registry = target;
        } else {
            registry.clear();
            target.getAllActors().forEach(registry::registerActor);
            target.getAllGroups().forEach(registry::registerGroup);
        }
    }

    /** Drop deferred registry writes for the bound world file (project switch / reset). */
    public static synchronized void discardDeferredSaves() {
        if (boundRegistryFile != null) {
            SAVES.discard(boundRegistryFile);
        }
    }

    /** In-memory quiet clear used after durable new-project COMMITTED proof. */
    public static synchronized void clearInMemoryForProjectReset() {
        discardDeferredSaves();
        getInstance().clear();
    }

    /** Visible for persistence txn tests. */
    public static ActorLibrarySaveQueue saveQueueForTests() {
        return SAVES;
    }

    private static void load(ActorRegistry next) {
        boundRegistryFile = ActorRegistryPersistence.currentRegistryFile();
        ActorRegistryPersistence.loadLatest(next, boundRegistryFile, SAVES.pendingSnapshot(boundRegistryFile));
        registry = next;
    }

    private static boolean flushCurrent() {
        if (registry == null) return true;
        if (boundRegistryFile == null || !ActorRegistryPersistence.canQueueSave(boundRegistryFile)) return false;
        try {
            return SAVES.flush(boundRegistryFile, ActorRegistryPersistence.snapshot(registry));
        } catch (RuntimeException failure) {
            LOGGER.error("Unable to capture actor registry", failure);
            PersistenceSaveStatus.reportFailure(PersistenceSaveStatus.Domain.ACTOR,
                    PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY, failure.getMessage(), boundRegistryFile);
            return false;
        }
    }

    public static synchronized boolean hasActiveRegistry() {
        return registry != null;
    }
}
