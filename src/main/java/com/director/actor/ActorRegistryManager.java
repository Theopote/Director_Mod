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
        com.director.ui.actor.placement.ActorWorldDragPlacer.getInstance().cancel();
        ActorRegistry previous = registry;
        flushCurrent();
        if (next == null) {
            registry = null;
            boundRegistryFile = null;
            syncRuntimeRegistry(previous, null);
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

    /** Deep-copy current registry for diagnostics / independent snapshots (not live-session restore). */
    public static synchronized ActorRegistry snapshotRegistry() {
        return ActorRegistryPersistence.copy(getInstance());
    }

    /**
     * Capture the live registry instance for pre-commit rollback identity restore (C.2.2-R1).
     * Callers must not mutate the returned object after a successful project replace.
     */
    public static synchronized ActorRegistry captureLiveRegistryForTransaction() {
        return getInstance();
    }

    /**
     * JSON snapshot for .director archive.
     * <p>C.2.2-R1: live in-memory registry is the sole authority. Deferred save queue is a disk
     * persistence mechanism only and must not override newer memory edits.
     */
    public static synchronized String snapshotJsonForArchive() {
        if (registry == null) {
            return ActorRegistryPersistence.emptySnapshot();
        }
        return ActorRegistryPersistence.snapshot(registry);
    }

    /**
     * Quiet project-switch replace via registry reference swap (preserves the previous instance
     * for identity-preserving rollback). Disk write is coordinated by
     * {@link com.director.persistence.ProjectLoadTransaction}.
     */
    public static synchronized void replaceAllInMemory(ActorRegistry next) {
        if (boundRegistryFile != null) {
            SAVES.discard(boundRegistryFile);
        }
        ActorRegistry previous = registry;
        ActorRegistry target = next != null ? next : new ActorRegistry();
        if (boundRegistryFile == null) {
            boundRegistryFile = ActorRegistryPersistence.currentRegistryFile();
        }
        registry = target;
        syncRuntimeRegistry(previous, target);
    }

    /**
     * Pre-commit rollback: restore the exact pre-mutation registry instance.
     * Does <strong>not</strong> re-arm deferred saves — caller must restore recovery locks first,
     * then call {@link #rearmDeferredSaveFromLive()} only when writes are allowed (C.2.3 PRE-01).
     */
    public static synchronized void restoreLiveRegistrySession(ActorRegistry previousLive) {
        if (boundRegistryFile != null) {
            SAVES.discard(boundRegistryFile);
        }
        ActorRegistry previous = registry;
        registry = previousLive != null ? previousLive : new ActorRegistry();
        if (boundRegistryFile == null) {
            boundRegistryFile = ActorRegistryPersistence.currentRegistryFile();
        }
        syncRuntimeRegistry(previous, registry);
    }

    /**
     * Re-arm deferred persistence from live memory after recovery locks are restored.
     * No-ops when the bound file is recovery-blocked (must not bypass write protection).
     */
    public static synchronized boolean rearmDeferredSaveFromLive() {
        if (registry == null || boundRegistryFile == null) return true;
        if (!ActorRegistryPersistence.canQueueSave(boundRegistryFile)) {
            LOGGER.debug("[ActorRegistryManager] Skip re-arm: registry writes still protected for {}",
                    boundRegistryFile);
            return false;
        }
        try {
            SAVES.submit(boundRegistryFile, ActorRegistryPersistence.snapshot(registry));
            return true;
        } catch (RuntimeException failure) {
            LOGGER.error("Unable to re-arm actor registry save after rollback", failure);
            PersistenceSaveStatus.reportFailure(PersistenceSaveStatus.Domain.ACTOR,
                    PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY, failure.getMessage(), boundRegistryFile);
            return false;
        }
    }

    /** Drop deferred registry writes for the bound world file (successful project switch / reset). */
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
        ActorRegistry previous = registry;
        boundRegistryFile = ActorRegistryPersistence.currentRegistryFile();
        ActorRegistryPersistence.loadLatest(next, boundRegistryFile, SAVES.pendingSnapshot(boundRegistryFile));
        registry = next;
        syncRuntimeRegistry(previous, next);
    }

    /** PRE-02: ActorRuntimeController must not keep a detached registry after manager swap. */
    private static void syncRuntimeRegistry(ActorRegistry previous, ActorRegistry next) {
        try {
            com.director.actor.runtime.ActorRuntimeController.getInstance()
                    .replaceBoundRegistry(previous, next);
        } catch (Throwable ignored) {
            // Runtime may be unavailable during early bootstrap / headless teardown.
        }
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
