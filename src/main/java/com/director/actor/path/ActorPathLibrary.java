package com.director.actor.path;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 演员路径库：管理路径定义，保证名称唯一（不区分大小写）。
 */
public final class ActorPathLibrary {

    private static final AtomicLong GLOBAL_GEOMETRY_REVISION = new AtomicLong();
    private final Map<UUID, ActorPathDefinition> byId = new LinkedHashMap<>();
    private final Map<UUID, Long> entryRevisions = new LinkedHashMap<>();
    private long clearEpoch = GLOBAL_GEOMETRY_REVISION.incrementAndGet();
    private long geometryRevision = clearEpoch;

    public long geometryRevision() { return geometryRevision; }

    /** Monotonic per-path geometry revision (Phase 2.8-G.2.2). */
    public long geometryRevisionOf(UUID id) {
        if (id == null) return 0L;
        return entryRevisions.getOrDefault(id, clearEpoch);
    }

    void noteGeometry() {
        geometryRevision = GLOBAL_GEOMETRY_REVISION.incrementAndGet();
    }

    void noteGeometry(UUID pathId) {
        long rev = GLOBAL_GEOMETRY_REVISION.incrementAndGet();
        geometryRevision = rev;
        if (pathId != null) {
            entryRevisions.put(pathId, rev);
        }
    }

    public List<ActorPathDefinition> getAll() {
        return Collections.unmodifiableList(new ArrayList<>(byId.values()));
    }

    public int size() {
        return byId.size();
    }

    public boolean isEmpty() {
        return byId.isEmpty();
    }

    public void clear() {
        if (byId.isEmpty()) return;
        ActorPathBoundGeometry.mirrorAllInLibrary(this);
        clearEntriesOnly();
    }

    /**
     * Project-switch / reset: drop library entries without baking into the live timeline.
     * Ordinary user delete/edit must keep using {@link #clear()} / {@link #remove(UUID)}.
     */
    public void clearForProjectReplace() {
        if (byId.isEmpty()) return;
        clearEntriesOnly();
    }

    private void clearEntriesOnly() {
        for (ActorPathDefinition path : byId.values()) path.attachLibrary(null);
        byId.clear();
        entryRevisions.clear();
        clearEpoch = GLOBAL_GEOMETRY_REVISION.incrementAndGet();
        geometryRevision = clearEpoch;
    }

    @Nullable
    public ActorPathDefinition get(UUID id) {
        if (id == null) {
            return null;
        }
        return byId.get(id);
    }

    @Nullable
    public ActorPathDefinition findByName(String name) {
        String key = normalizeNameKey(name);
        if (key.isEmpty()) {
            return null;
        }
        for (ActorPathDefinition path : byId.values()) {
            if (normalizeNameKey(path.getName()).equals(key)) {
                return path;
            }
        }
        return null;
    }

    public boolean isNameAvailable(String name, @Nullable UUID excludeId) {
        String key = normalizeNameKey(name);
        if (key.isEmpty()) {
            return false;
        }
        for (ActorPathDefinition path : byId.values()) {
            if (excludeId != null && excludeId.equals(path.getId())) {
                continue;
            }
            if (normalizeNameKey(path.getName()).equals(key)) {
                return false;
            }
        }
        return true;
    }

    public String generateUniqueName(String baseName) {
        String base = baseName == null || baseName.isBlank() ? "Path" : baseName.trim();
        if (isNameAvailable(base, null)) {
            return base;
        }
        int index = 1;
        while (!isNameAvailable(base + " " + index, null)) {
            index++;
        }
        return base + " " + index;
    }

    public ActorPathDefinition add(ActorPathDefinition path) {
        Objects.requireNonNull(path, "path");
        if (!isNameAvailable(path.getName(), path.getId())) {
            path.setName(generateUniqueName(path.getName()));
        }
        ActorPathDefinition previous = byId.put(path.getId(), path);
        if (previous != null && previous != path) previous.attachLibrary(null);
        path.attachLibrary(this);
        noteGeometry(path.getId());
        return path;
    }

    public boolean rename(UUID id, String newName) {
        ActorPathDefinition path = get(id);
        if (path == null) {
            return false;
        }
        String trimmed = newName == null ? "" : newName.trim();
        if (trimmed.isEmpty() || !isNameAvailable(trimmed, id)) {
            return false;
        }
        path.setName(trimmed);
        return true;
    }

    public boolean remove(UUID id) {
        if (id == null) return false;
        ActorPathDefinition removed = byId.get(id);
        if (removed == null) return false;
        // Bake last shared geometry into every bound clip before the library entry disappears.
        ActorPathBoundGeometry.mirrorLocalFromLibrary(removed);
        byId.remove(id);
        removed.attachLibrary(null);
        noteGeometry(id);
        return true;
    }

    public void replaceAll(List<ActorPathDefinition> paths) {
        clear();
        addAll(paths);
    }

    /**
     * Quiet whole-library replace for project load / rollback (no BoundGeometry side effects).
     */
    public void replaceAllForProjectSwitch(List<ActorPathDefinition> paths) {
        clearForProjectReplace();
        addAll(paths);
    }

    private void addAll(List<ActorPathDefinition> paths) {
        if (paths == null) {
            return;
        }
        for (ActorPathDefinition path : paths) {
            if (path != null) {
                add(path);
            }
        }
    }

    private static String normalizeNameKey(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }
}
