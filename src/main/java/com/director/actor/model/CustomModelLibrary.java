package com.director.actor.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Project-facing registry for user-authored custom block-cuboid models. */
public class CustomModelLibrary {
    private static final CustomModelLibrary INSTANCE = new CustomModelLibrary();
    private final Map<String, CustomModelDefinition> models = new LinkedHashMap<>();
    private java.nio.file.Path worldFile;

    private long revision;
    public long revision() { return revision; }

    public CustomModelLibrary() {}

    /** Persistence must bypass the export-sensitive rendering view. */
    public static CustomModelLibrary getEditorInstance() { return INSTANCE; }

    public static CustomModelLibrary getInstance() {
        return com.director.export.video.ExportResourceViews.resolve(
                CustomModelLibrary.class,
                com.director.actor.asset.project.ProjectAssetViews.resolve(
                        CustomModelLibrary.class, INSTANCE));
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

    public Optional<CustomModelDefinition> register(CustomModelDefinition model) {
        Objects.requireNonNull(model, "model");
        var previous = models.put(model.id(), model);
        if (previous != model) revision++;
        return Optional.ofNullable(previous);
    }

    /** Editor insert: unlike register, never replaces an existing model. */
    public boolean addIfAbsent(CustomModelDefinition model) {
        Objects.requireNonNull(model, "model");
        if (models.putIfAbsent(model.id(), model) != null) return false;
        revision++;
        return true;
    }

    public Optional<CustomModelDefinition> find(String id) { return Optional.ofNullable(models.get(id)); }
    public boolean contains(String id) { return models.containsKey(id); }
    public boolean remove(String id) { if (models.remove(id) == null) return false; revision++; return true; }
    public void clear() { if (!models.isEmpty()) { models.clear(); revision++; } }
    public List<CustomModelDefinition> all() { return Collections.unmodifiableList(new ArrayList<>(models.values())); }
    public List<CustomModelDefinition> forRig(String rigId) {
        return models.values().stream().filter(m -> m.rigId().equals(rigId)).toList();
    }
}
