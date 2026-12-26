package com.director.actor.asset.project;

import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationAssetPersistence;
import com.director.actor.model.CustomModelDefinition;
import com.director.actor.model.CustomModelLibrary;
import com.director.actor.model.CustomModelPersistence;
import com.director.actor.rig.skeleton.CustomRigLibrary;
import com.director.actor.rig.skeleton.RigDefinition;
import com.director.actor.rig.skeleton.RigDefinitionPersistence;
import com.director.timeline.model.TimelineModel;

import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Process-local project asset overlay. Never writes shared world libraries.
 * {@code *Library.getInstance()} resolve order: Export &gt; Project-merge &gt; Shared editor.
 * Save / dependency collect use {@link ProjectAssetAuthority} (Project-merge &gt; Shared; no Export).
 * <p>Per-id merge: snapshot hit wins; otherwise fall through to shared. Mutations on the
 * merge view update the overlay only (default does not overwrite shared source).
 * Delete installs a tombstone so the shared same-id asset does not silently reappear.
 */
public final class ProjectAssetViews {
    private static final java.util.concurrent.atomic.AtomicLong IDENTITY =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile ProjectAssetViews active;

    private final long identity = IDENTITY.incrementAndGet();
    private final ProjectAssetSnapshot snapshot;
    private final AnimationAssetLibrary overlayAnimations = new AnimationAssetLibrary();
    private final CustomRigLibrary overlayRigs = new CustomRigLibrary();
    private final CustomModelLibrary overlayModels = new CustomModelLibrary();
    private final AnimationAssetLibrary mergeAnimations;
    private final CustomRigLibrary mergeRigs;
    private final CustomModelLibrary mergeModels;
    private final Map<String, byte[]> skinsByRelativePath = new LinkedHashMap<>();
    private final Map<String, byte[]> modelTexturesByRef = new LinkedHashMap<>();
    private final Map<String, String> contentFingerprints = new LinkedHashMap<>();
    private final Set<String> removedAnimations = new LinkedHashSet<>();
    private final Set<String> removedRigs = new LinkedHashSet<>();
    private final Set<String> removedModels = new LinkedHashSet<>();
    /** Identity-keyed so replace/remove can detach without accumulating listeners. */
    private final Map<AnimationAsset, Runnable> overlayDirtyListeners = new IdentityHashMap<>();
    private long revision;
    private boolean dirty;

    private ProjectAssetViews(ProjectAssetSnapshot snapshot) {
        this.snapshot = snapshot;
        this.revision = snapshot.contentRevision();
        installFromSnapshot(snapshot);
        this.mergeAnimations = new MergingAnimationLibrary(overlayAnimations, AnimationAssetLibrary.getEditorInstance());
        this.mergeRigs = new MergingRigLibrary(overlayRigs, CustomRigLibrary.getEditorInstance());
        this.mergeModels = new MergingModelLibrary(overlayModels, CustomModelLibrary.getEditorInstance());
    }

    private void installFromSnapshot(ProjectAssetSnapshot snapshot) {
        for (ProjectAssetSnapshot.AssetEntry entry : snapshot.assets()) {
            contentFingerprints.put(entry.ref().stableKey(),
                    ProjectAssetIntegrity.contentFingerprint(entry.kind(), entry.id(), entry.sha256()));
            switch (entry.kind()) {
                case ANIMATION_ASSET -> {
                    AnimationAsset asset = AnimationAssetPersistence.fromJsonObject(entry.payload());
                    overlayAnimations.register(asset);
                    attachOverlayDirtyListener(asset);
                }
                case CUSTOM_RIG -> overlayRigs.register(
                        RigDefinitionPersistence.read(entry.payload()));
                case CUSTOM_MODEL -> overlayModels.register(
                        CustomModelPersistence.fromJsonObject(entry.payload()));
                case SKIN -> {
                    byte[] bytes = snapshot.filesByArchivePath().get(entry.archivePath());
                    if (bytes != null) skinsByRelativePath.put(entry.id(), bytes.clone());
                }
                case MODEL_TEXTURE -> {
                    byte[] bytes = snapshot.filesByArchivePath().get(entry.archivePath());
                    if (bytes != null) modelTexturesByRef.put(entry.id(), bytes.clone());
                }
            }
        }
        for (ProjectAssetRef ref : snapshot.suppressed()) {
            switch (ref.kind()) {
                case ANIMATION_ASSET -> removedAnimations.add(ref.id());
                case CUSTOM_RIG -> removedRigs.add(ref.id());
                case CUSTOM_MODEL -> removedModels.add(ref.id());
                default -> { /* binary suppressions unused */ }
            }
        }
    }

    private void attachOverlayDirtyListener(AnimationAsset asset) {
        if (asset == null || overlayDirtyListeners.containsKey(asset)) return;
        Runnable listener = this::markEditedIfCurrent;
        overlayDirtyListeners.put(asset, listener);
        asset.addMetadataListener(listener);
    }

    private void detachOverlayDirtyListener(AnimationAsset asset) {
        if (asset == null) return;
        Runnable listener = overlayDirtyListeners.remove(asset);
        if (listener != null) asset.removeMetadataListener(listener);
    }

    private void detachOverlayDirtyListenerById(String id) {
        if (id == null) return;
        overlayAnimations.find(id).ifPresent(this::detachOverlayDirtyListener);
    }

    /** True only while this instance is the process-active project overlay. */
    public boolean isCurrent() {
        return this == active;
    }

    public long identity() {
        return identity;
    }

    /** PRE-03: refuse mutations from a detached/stale project view. */
    public void requireCurrent() {
        if (this != active) {
            throw new IllegalStateException("工程素材视图已失效（工程已切换），拒绝修改");
        }
    }

    private void markEditedIfCurrent() {
        if (this != active) return;
        dirty = true;
        revision++;
        try {
            if (com.director.core.DirectorServices.isInitialized()) {
                TimelineModel model = com.director.core.DirectorServices.get()
                        .containerTimeline().getTimelineModel();
                if (model != null) model.markDirty();
            }
        } catch (Throwable ignored) {
            // Headless / early bootstrap
        }
    }

    public static synchronized ProjectAssetViews install(ProjectAssetSnapshot snapshot) {
        ProjectAssetSnapshot safe = snapshot != null ? snapshot : ProjectAssetSnapshotBuilder.empty();
        ProjectAssetViews view = new ProjectAssetViews(safe);
        active = view;
        return view;
    }

    public static synchronized ProjectAssetViews captureActive() {
        return active;
    }

    public static synchronized void restore(ProjectAssetViews previous) {
        active = previous;
    }

    public static synchronized void clear() {
        active = null;
    }

    public static long revision() {
        ProjectAssetViews view = active;
        return view == null ? 0L : view.revision;
    }

    public static boolean isDirty() {
        ProjectAssetViews view = active;
        return view != null && view.dirty;
    }

    public static void markEdited() {
        ProjectAssetViews view = active;
        if (view == null) return;
        view.markEditedIfCurrent();
    }

    /** Persistable tombstones for the active project (empty when no overlay). */
    public static List<ProjectAssetRef> captureSuppressed() {
        ProjectAssetViews view = active;
        if (view == null) return List.of();
        List<ProjectAssetRef> out = new java.util.ArrayList<>();
        for (String id : view.removedAnimations) {
            out.add(new ProjectAssetRef(ProjectAssetKind.ANIMATION_ASSET, id));
        }
        for (String id : view.removedRigs) {
            out.add(new ProjectAssetRef(ProjectAssetKind.CUSTOM_RIG, id));
        }
        for (String id : view.removedModels) {
            out.add(new ProjectAssetRef(ProjectAssetKind.CUSTOM_MODEL, id));
        }
        return List.copyOf(out);
    }

    /** Save-path lookup: project overlay only (no export freeze). */
    public static Optional<byte[]> findSkinBytesLocalStatic(String relativePath) {
        ProjectAssetViews view = active;
        if (view == null || relativePath == null) return Optional.empty();
        return view.findSkinBytesLocal(relativePath);
    }

    public static Optional<byte[]> findModelTextureBytesLocalStatic(String modelId, String textureKey) {
        ProjectAssetViews view = active;
        if (view == null) return Optional.empty();
        return view.findModelTextureBytesLocal(modelId, textureKey);
    }

    public static void clearDirty() {
        ProjectAssetViews view = active;
        if (view != null) view.dirty = false;
    }

    public static <T> T resolve(Class<T> type, T editorResource) {
        ProjectAssetViews view = active;
        if (view == null) return editorResource;
        if (type == AnimationAssetLibrary.class) return type.cast(view.mergeAnimations);
        if (type == CustomRigLibrary.class) return type.cast(view.mergeRigs);
        if (type == CustomModelLibrary.class) return type.cast(view.mergeModels);
        return editorResource;
    }

    /**
     * Copy-on-write: when a project overlay is active and {@code id} exists only in the shared
     * library, materialize an independent overlay copy so in-place edits cannot pollute shared.
     * No-ops when no overlay is active (shared editing remains the authoring path).
     */
    public static Optional<AnimationAsset> ensureEditableAnimation(String id) {
        ProjectAssetViews view = active;
        if (view == null || id == null || id.isBlank()) return Optional.empty();
        if (view.removedAnimations.contains(id)) return Optional.empty();
        Optional<AnimationAsset> overlay = view.overlayAnimations.find(id);
        if (overlay.isPresent()) return overlay;
        Optional<AnimationAsset> shared = AnimationAssetLibrary.getEditorInstance().find(id);
        if (shared.isEmpty()) return Optional.empty();
        AnimationAsset copy = AnimationAssetPersistence.copy(shared.get());
        view.overlayAnimations.register(copy);
        view.attachOverlayDirtyListener(copy);
        view.markEditedIfCurrent();
        return Optional.of(copy);
    }

    public static Optional<byte[]> findSkinBytes(String relativePath) {
        var export = com.director.export.video.ExportResourceViews.resolve(
                ProjectAssetBinaryBundle.class, null);
        if (export != null) {
            // Export freeze is authoritative for binaries: presence and absence stay fixed.
            return export.skin(relativePath);
        }
        ProjectAssetViews view = active;
        if (view == null || relativePath == null) return Optional.empty();
        return Optional.ofNullable(view.skinsByRelativePath.get(relativePath.trim()));
    }

    public static Optional<byte[]> findModelTextureBytes(String modelId, String textureKey) {
        var export = com.director.export.video.ExportResourceViews.resolve(
                ProjectAssetBinaryBundle.class, null);
        if (export != null) {
            // Export freeze is authoritative for binaries: presence and absence stay fixed.
            return export.modelTexture(modelId, textureKey);
        }
        ProjectAssetViews view = active;
        if (view == null || modelId == null || textureKey == null) return Optional.empty();
        return Optional.ofNullable(view.modelTexturesByRef.get(modelId + "/" + textureKey));
    }

    public static Optional<String> contentFingerprint(ProjectAssetKind kind, String id) {
        ProjectAssetViews view = active;
        if (view == null) return Optional.empty();
        return Optional.ofNullable(view.contentFingerprints.get(new ProjectAssetRef(kind, id).stableKey()));
    }

    /** Put / replace live skin bytes in the active overlay (Save As / edit). */
    public static void putSkinBytes(String relativePath, byte[] bytes) {
        ProjectAssetViews view = active;
        if (view == null || relativePath == null || bytes == null) return;
        String id = relativePath.trim();
        view.skinsByRelativePath.put(id, bytes.clone());
        view.contentFingerprints.put(
                new ProjectAssetRef(ProjectAssetKind.SKIN, id).stableKey(),
                ProjectAssetIntegrity.contentFingerprint(
                        ProjectAssetKind.SKIN, id, ProjectAssetIntegrity.sha256Hex(bytes)));
        view.markEditedIfCurrent();
    }

    public static void putModelTextureBytes(String modelId, String textureKey, byte[] bytes) {
        ProjectAssetViews view = active;
        if (view == null || modelId == null || textureKey == null || bytes == null) return;
        String id = modelId + "/" + textureKey;
        view.modelTexturesByRef.put(id, bytes.clone());
        view.contentFingerprints.put(
                new ProjectAssetRef(ProjectAssetKind.MODEL_TEXTURE, id).stableKey(),
                ProjectAssetIntegrity.contentFingerprint(
                        ProjectAssetKind.MODEL_TEXTURE, id, ProjectAssetIntegrity.sha256Hex(bytes)));
        view.markEditedIfCurrent();
    }

    Optional<byte[]> findSkinBytesLocal(String relativePath) {
        if (relativePath == null) return Optional.empty();
        return Optional.ofNullable(skinsByRelativePath.get(relativePath.trim()));
    }

    Optional<byte[]> findModelTextureBytesLocal(String modelId, String textureKey) {
        if (modelId == null || textureKey == null) return Optional.empty();
        return Optional.ofNullable(modelTexturesByRef.get(modelId + "/" + textureKey));
    }

    Map<String, byte[]> skinBytesSnapshot() {
        return Map.copyOf(skinsByRelativePath);
    }

    Map<String, byte[]> modelTextureBytesSnapshot() {
        return Map.copyOf(modelTexturesByRef);
    }

    /** Texture keys present in the overlay for a model (project snapshot / edits). */
    public static Set<String> modelTextureKeys(String modelId) {
        ProjectAssetViews view = active;
        if (view == null || modelId == null) return Set.of();
        String prefix = modelId + "/";
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        for (String id : view.modelTexturesByRef.keySet()) {
            if (id.startsWith(prefix)) keys.add(id.substring(prefix.length()));
        }
        return keys;
    }

    public ProjectAssetSnapshot snapshot() {
        return snapshot;
    }

    public boolean hasOverlay(ProjectAssetRef ref) {
        return snapshot.index().containsKey(ref) || switch (ref.kind()) {
            case ANIMATION_ASSET -> overlayAnimations.contains(ref.id());
            case CUSTOM_RIG -> overlayRigs.contains(ref.id());
            case CUSTOM_MODEL -> overlayModels.contains(ref.id());
            case SKIN -> skinsByRelativePath.containsKey(ref.id());
            case MODEL_TEXTURE -> modelTexturesByRef.containsKey(ref.id());
        };
    }

    /** Animation merge: project overlay wins; register/remove mutate overlay only. */
    private final class MergingAnimationLibrary extends AnimationAssetLibrary {
        private final AnimationAssetLibrary overlay;
        private final AnimationAssetLibrary shared;

        MergingAnimationLibrary(AnimationAssetLibrary overlay, AnimationAssetLibrary shared) {
            this.overlay = overlay;
            this.shared = shared;
        }

        @Override public boolean acceptsGlobalPackSync() { return false; }

        @Override public Optional<AnimationAsset> find(String id) {
            if (id != null && removedAnimations.contains(id)) return Optional.empty();
            return overlay.find(id).or(() -> shared.find(id));
        }

        @Override public boolean contains(String id) {
            if (id != null && removedAnimations.contains(id)) return false;
            return overlay.contains(id) || shared.contains(id);
        }

        @Override public Optional<AnimationAsset> register(AnimationAsset asset) {
            ProjectAssetViews.this.requireCurrent();
            removedAnimations.remove(asset.id());
            ProjectAssetViews.this.detachOverlayDirtyListenerById(asset.id());
            var previous = overlay.register(asset);
            previous.ifPresent(ProjectAssetViews.this::detachOverlayDirtyListener);
            ProjectAssetViews.this.attachOverlayDirtyListener(asset);
            ProjectAssetViews.this.markEditedIfCurrent();
            return previous;
        }

        @Override public boolean addIfAbsent(AnimationAsset asset) {
            ProjectAssetViews.this.requireCurrent();
            if (removedAnimations.contains(asset.id())) {
                ProjectAssetViews.this.detachOverlayDirtyListenerById(asset.id());
                overlay.register(asset);
                removedAnimations.remove(asset.id());
                ProjectAssetViews.this.attachOverlayDirtyListener(asset);
                ProjectAssetViews.this.markEditedIfCurrent();
                return true;
            }
            if (overlay.contains(asset.id()) || shared.contains(asset.id())) return false;
            boolean added = overlay.addIfAbsent(asset);
            if (added) {
                ProjectAssetViews.this.attachOverlayDirtyListener(asset);
                ProjectAssetViews.this.markEditedIfCurrent();
            }
            return added;
        }

        @Override public boolean remove(String id) {
            ProjectAssetViews.this.requireCurrent();
            ProjectAssetViews.this.detachOverlayDirtyListenerById(id);
            boolean inOverlay = overlay.remove(id);
            boolean inShared = shared.contains(id);
            if (inOverlay || inShared) {
                removedAnimations.add(id);
                ProjectAssetViews.this.markEditedIfCurrent();
                return true;
            }
            return false;
        }

        @Override public java.util.List<AnimationAsset> all() {
            LinkedHashSet<String> seen = new LinkedHashSet<>();
            java.util.ArrayList<AnimationAsset> out = new java.util.ArrayList<>();
            for (AnimationAsset asset : overlay.all()) {
                if (removedAnimations.contains(asset.id())) continue;
                seen.add(asset.id());
                out.add(asset);
            }
            for (AnimationAsset asset : shared.all()) {
                if (removedAnimations.contains(asset.id())) continue;
                if (seen.add(asset.id())) out.add(asset);
            }
            return java.util.Collections.unmodifiableList(out);
        }

        @Override public int size() { return all().size(); }

        @Override public void clear() {
            ProjectAssetViews.this.requireCurrent();
            for (AnimationAsset asset : java.util.List.copyOf(overlay.all())) {
                ProjectAssetViews.this.detachOverlayDirtyListener(asset);
            }
            overlay.clear();
            removedAnimations.clear();
            ProjectAssetViews.this.markEditedIfCurrent();
        }

        @Override public long revision() {
            return overlay.revision() + shared.revision() + ProjectAssetViews.this.revision;
        }
    }

    private final class MergingRigLibrary extends CustomRigLibrary {
        private final CustomRigLibrary overlay;
        private final CustomRigLibrary shared;

        MergingRigLibrary(CustomRigLibrary overlay, CustomRigLibrary shared) {
            this.overlay = overlay;
            this.shared = shared;
        }

        @Override public Optional<RigDefinition> find(String id) {
            if (id != null && removedRigs.contains(id)) return Optional.empty();
            return overlay.find(id).or(() -> shared.find(id));
        }

        @Override public boolean contains(String id) {
            if (id != null && removedRigs.contains(id)) return false;
            return overlay.contains(id) || shared.contains(id);
        }

        @Override public Optional<RigDefinition> register(RigDefinition rig) {
            ProjectAssetViews.this.requireCurrent();
            removedRigs.remove(rig.id());
            var previous = overlay.register(rig);
            ProjectAssetViews.this.markEditedIfCurrent();
            return previous;
        }

        @Override public boolean addIfAbsent(RigDefinition rig) {
            ProjectAssetViews.this.requireCurrent();
            if (removedRigs.contains(rig.id())) {
                overlay.register(rig);
                removedRigs.remove(rig.id());
                ProjectAssetViews.this.markEditedIfCurrent();
                return true;
            }
            if (overlay.contains(rig.id()) || shared.contains(rig.id())) return false;
            boolean added = overlay.addIfAbsent(rig);
            if (added) ProjectAssetViews.this.markEditedIfCurrent();
            return added;
        }

        @Override public boolean remove(String id) {
            ProjectAssetViews.this.requireCurrent();
            boolean inOverlay = overlay.remove(id);
            boolean inShared = shared.contains(id);
            if (inOverlay || inShared) {
                removedRigs.add(id);
                ProjectAssetViews.this.markEditedIfCurrent();
                return true;
            }
            return false;
        }

        @Override public java.util.List<RigDefinition> all() {
            LinkedHashSet<String> seen = new LinkedHashSet<>();
            java.util.ArrayList<RigDefinition> out = new java.util.ArrayList<>();
            for (RigDefinition rig : overlay.all()) {
                if (removedRigs.contains(rig.id())) continue;
                seen.add(rig.id());
                out.add(rig);
            }
            for (RigDefinition rig : shared.all()) {
                if (removedRigs.contains(rig.id())) continue;
                if (seen.add(rig.id())) out.add(rig);
            }
            return java.util.Collections.unmodifiableList(out);
        }

        @Override public void clear() {
            ProjectAssetViews.this.requireCurrent();
            overlay.clear();
            removedRigs.clear();
            ProjectAssetViews.this.markEditedIfCurrent();
        }

        @Override public long revision() {
            return overlay.revision() + shared.revision() + ProjectAssetViews.this.revision;
        }
    }

    private final class MergingModelLibrary extends CustomModelLibrary {
        private final CustomModelLibrary overlay;
        private final CustomModelLibrary shared;

        MergingModelLibrary(CustomModelLibrary overlay, CustomModelLibrary shared) {
            this.overlay = overlay;
            this.shared = shared;
        }

        @Override public Optional<CustomModelDefinition> find(String id) {
            if (id != null && removedModels.contains(id)) return Optional.empty();
            return overlay.find(id).or(() -> shared.find(id));
        }

        @Override public boolean contains(String id) {
            if (id != null && removedModels.contains(id)) return false;
            return overlay.contains(id) || shared.contains(id);
        }

        @Override public Optional<CustomModelDefinition> register(CustomModelDefinition model) {
            ProjectAssetViews.this.requireCurrent();
            removedModels.remove(model.id());
            var previous = overlay.register(model);
            ProjectAssetViews.this.markEditedIfCurrent();
            return previous;
        }

        @Override public boolean addIfAbsent(CustomModelDefinition model) {
            ProjectAssetViews.this.requireCurrent();
            if (removedModels.contains(model.id())) {
                overlay.register(model);
                removedModels.remove(model.id());
                ProjectAssetViews.this.markEditedIfCurrent();
                return true;
            }
            if (overlay.contains(model.id()) || shared.contains(model.id())) return false;
            boolean added = overlay.addIfAbsent(model);
            if (added) ProjectAssetViews.this.markEditedIfCurrent();
            return added;
        }

        @Override public boolean remove(String id) {
            ProjectAssetViews.this.requireCurrent();
            boolean inOverlay = overlay.remove(id);
            boolean inShared = shared.contains(id);
            if (inOverlay || inShared) {
                removedModels.add(id);
                ProjectAssetViews.this.markEditedIfCurrent();
                return true;
            }
            return false;
        }

        @Override public java.util.List<CustomModelDefinition> all() {
            LinkedHashSet<String> seen = new LinkedHashSet<>();
            java.util.ArrayList<CustomModelDefinition> out = new java.util.ArrayList<>();
            for (CustomModelDefinition model : overlay.all()) {
                if (removedModels.contains(model.id())) continue;
                seen.add(model.id());
                out.add(model);
            }
            for (CustomModelDefinition model : shared.all()) {
                if (removedModels.contains(model.id())) continue;
                if (seen.add(model.id())) out.add(model);
            }
            return java.util.Collections.unmodifiableList(out);
        }

        @Override public void clear() {
            ProjectAssetViews.this.requireCurrent();
            overlay.clear();
            removedModels.clear();
            ProjectAssetViews.this.markEditedIfCurrent();
        }

        @Override public long revision() {
            return overlay.revision() + shared.revision() + ProjectAssetViews.this.revision;
        }
    }
}
