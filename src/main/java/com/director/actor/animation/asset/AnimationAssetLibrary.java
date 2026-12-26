package com.director.actor.animation.asset;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Project-facing registry for new rig-based animation assets. */
public class AnimationAssetLibrary {
    private static final AnimationAssetLibrary INSTANCE = new AnimationAssetLibrary();
    private final Map<String, AnimationAsset> assets = new LinkedHashMap<>();
    private long revision;
    private java.nio.file.Path worldFile;
    private boolean readOnlySnapshot;

    boolean belongsTo(java.nio.file.Path file) {
        return file.toAbsolutePath().normalize().equals(worldFile);
    }

    void bindWorld(java.nio.file.Path file) {
        if (!belongsTo(file)) clear();
        worldFile = file.toAbsolutePath().normalize();
    }

    private final Runnable metadataChanged;
    public AnimationAssetLibrary() {
        var owner = new java.lang.ref.WeakReference<>(this);
        metadataChanged = () -> { var library=owner.get(); if(library!=null) library.revision++; };
    }
    public long revision() { return revision; }

    /** Marks this library as an immutable snapshot (e.g. export capture) that refuses mutations. */
    public AnimationAssetLibrary markReadOnlySnapshot() {
        this.readOnlySnapshot = true;
        return this;
    }

    public boolean isReadOnlySnapshot() { return readOnlySnapshot; }

    /**
     * Whether background global-pack synchronization may write directly into this library instance.
     * Project overlays and read-only export snapshots return {@code false} so global sync targets
     * {@link #getEditorInstance()} instead and never mutates archived or exported snapshots.
     */
    public boolean acceptsGlobalPackSync() { return !readOnlySnapshot; }

    private void requireWritable() {
        if (readOnlySnapshot) {
            throw new UnsupportedOperationException("Cannot mutate read-only AnimationAssetLibrary snapshot");
        }
    }

    /** Persistence must bypass the export-sensitive rendering view. */
    public static AnimationAssetLibrary getEditorInstance() { return INSTANCE; }

    public static AnimationAssetLibrary getInstance() {
        return com.director.export.video.ExportResourceViews.resolve(
                AnimationAssetLibrary.class,
                com.director.actor.asset.project.ProjectAssetViews.resolve(
                        AnimationAssetLibrary.class, INSTANCE));
    }

    public Optional<AnimationAsset> register(AnimationAsset asset) {
        requireWritable();
        Objects.requireNonNull(asset, "asset");
        var previous=assets.put(asset.id(), asset);
        if(previous!=asset) {
            if(previous!=null) previous.removeMetadataListener(metadataChanged);
            asset.addMetadataListener(metadataChanged); revision++;
        }
        return Optional.ofNullable(previous);
    }

    public Optional<AnimationAsset> find(String id) { return Optional.ofNullable(assets.get(id)); }
    /** Editor insert: unlike register, never replaces an existing asset. */
    public boolean addIfAbsent(AnimationAsset asset) {
        requireWritable();
        Objects.requireNonNull(asset, "asset");
        if(assets.putIfAbsent(asset.id(), asset)!=null) return false;
        asset.addMetadataListener(metadataChanged); revision++; return true;
    }
    public boolean contains(String id) { return assets.containsKey(id); }
    public boolean remove(String id) {
        requireWritable();
        var removed=assets.remove(id); if(removed==null) return false;
        removed.removeMetadataListener(metadataChanged); revision++; return true;
    }
    public int size() { return assets.size(); }
    public void clear() {
        requireWritable();
        if(assets.isEmpty()) return;
        assets.values().forEach(asset->asset.removeMetadataListener(metadataChanged));
        assets.clear(); revision++;
    }
    public List<AnimationAsset> all() { return Collections.unmodifiableList(new ArrayList<>(assets.values())); }
}
