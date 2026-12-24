package com.director.actor.rig.skeleton;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Project-facing registry for user-authored custom rig skeletons (used by {@code ActorType.CUSTOM}). */
public class CustomRigLibrary {
    private static final CustomRigLibrary INSTANCE = new CustomRigLibrary();
    private final Map<String, RigDefinition> rigs = new LinkedHashMap<>();
    private java.nio.file.Path worldFile;

    private long revision;
    public long revision() { return revision; }

    public CustomRigLibrary() {}

    /** Persistence must bypass the export-sensitive rendering view. */
    public static CustomRigLibrary getEditorInstance() { return INSTANCE; }

    public static CustomRigLibrary getInstance() {
        return com.director.export.video.ExportResourceViews.resolve(
                CustomRigLibrary.class,
                com.director.actor.asset.project.ProjectAssetViews.resolve(
                        CustomRigLibrary.class, INSTANCE));
    }

    boolean belongsTo(java.nio.file.Path file) {
        return worldFile != null && file != null
                && file.toAbsolutePath().normalize().equals(worldFile);
    }

    void bindWorld(java.nio.file.Path file) {
        if (file == null) {
            worldFile = null;
            return;
        }
        java.nio.file.Path normalized = file.toAbsolutePath().normalize();
        if (!belongsTo(normalized)) clear();
        worldFile = normalized;
    }

    public Optional<RigDefinition> register(RigDefinition rig) {
        Objects.requireNonNull(rig, "rig");
        var previous = rigs.put(rig.id(), rig);
        if (previous != rig) revision++;
        return Optional.ofNullable(previous);
    }

    /** Editor insert: unlike register, never replaces an existing rig. */
    public boolean addIfAbsent(RigDefinition rig) {
        Objects.requireNonNull(rig, "rig");
        if (rigs.putIfAbsent(rig.id(), rig) != null) return false;
        revision++;
        return true;
    }

    public Optional<RigDefinition> find(String id) { return Optional.ofNullable(rigs.get(id)); }
    public boolean contains(String id) { return rigs.containsKey(id); }
    public boolean remove(String id) { if (rigs.remove(id) == null) return false; revision++; return true; }
    public void clear() { if (!rigs.isEmpty()) { rigs.clear(); revision++; } }
    public List<RigDefinition> all() { return Collections.unmodifiableList(new ArrayList<>(rigs.values())); }
}
