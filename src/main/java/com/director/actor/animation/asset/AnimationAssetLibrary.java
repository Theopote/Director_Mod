package com.director.actor.animation.asset;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/** Project-facing registry for new rig-based animation assets. */
public class AnimationAssetLibrary {
    private static final AtomicLong ENTRY_SEQUENCE = new AtomicLong();
    private static final AnimationAssetLibrary INSTANCE = new AnimationAssetLibrary();
    private final Map<String, AnimationAsset> assets = new LinkedHashMap<>();
    private final Map<String, Runnable> listeners = new LinkedHashMap<>();
    private final Map<String, Long> entryRevisions = new LinkedHashMap<>();
    private long clearEpoch = ENTRY_SEQUENCE.incrementAndGet();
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

    public AnimationAssetLibrary() {
    }
    public long revision() { return revision; }

    /**
     * Monotonic per-asset revision (Phase 2.8-G.2.2).
     * Never resets on clear/reload/ID-reuse because it draws from a global monotonic sequence.
     */
    public long revisionOf(String id) {
        if (id == null || id.isBlank()) return 0L;
        return entryRevisions.getOrDefault(id, clearEpoch);
    }

    private void attachListener(AnimationAsset asset) {
        String id = asset.id();
        var owner = new java.lang.ref.WeakReference<>(this);
        Runnable listener = () -> {
            var library = owner.get();
            if (library != null) {
                library.revision++;
                library.entryRevisions.put(id, ENTRY_SEQUENCE.incrementAndGet());
            }
        };
        listeners.put(id, listener);
        asset.addMetadataListener(listener);
    }

    private void detachListener(AnimationAsset asset) {
        Runnable listener = listeners.remove(asset.id());
        if (listener != null) asset.removeMetadataListener(listener);
    }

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
            if(previous!=null) detachListener(previous);
            attachListener(asset);
            revision++;
            entryRevisions.put(asset.id(), ENTRY_SEQUENCE.incrementAndGet());
        }
        return Optional.ofNullable(previous);
    }

    public Optional<AnimationAsset> find(String id) { return Optional.ofNullable(assets.get(id)); }
    /** Editor insert: unlike register, never replaces an existing asset. */
    public boolean addIfAbsent(AnimationAsset asset) {
        requireWritable();
        Objects.requireNonNull(asset, "asset");
        if(assets.putIfAbsent(asset.id(), asset)!=null) return false;
        attachListener(asset);
        revision++;
        entryRevisions.put(asset.id(), ENTRY_SEQUENCE.incrementAndGet());
        return true;
    }
    public boolean contains(String id) { return assets.containsKey(id); }
    public boolean remove(String id) {
        requireWritable();
        var removed=assets.remove(id); if(removed==null) return false;
        detachListener(removed);
        revision++;
        entryRevisions.put(id, ENTRY_SEQUENCE.incrementAndGet());
        return true;
    }
    public int size() { return assets.size(); }
    public void clear() {
        requireWritable();
        if(assets.isEmpty()) return;
        assets.values().forEach(this::detachListener);
        assets.clear();
        listeners.clear();
        entryRevisions.clear();
        clearEpoch = ENTRY_SEQUENCE.incrementAndGet();
        revision++;
    }
    public List<AnimationAsset> all() { return Collections.unmodifiableList(new ArrayList<>(assets.values())); }
}
