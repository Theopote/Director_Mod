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

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;

/**
 * Process-local project asset overlay. Never writes shared world libraries.
 * {@code *Library.getInstance()} resolve order: Export &gt; Project-merge &gt; Shared editor.
 * <p>Per-id merge: snapshot hit wins; otherwise fall through to shared. Mutations on the
 * merge view update the overlay only (default does not overwrite shared source).
 */
public final class ProjectAssetViews {
    private static volatile ProjectAssetViews active;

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
                case ANIMATION_ASSET -> overlayAnimations.register(
                        AnimationAssetPersistence.fromJsonObject(entry.payload()));
                case CUSTOM_RIG -> overlayRigs.register(
                        RigDefinitionPersistence.read(entry.payload()));
                case CUSTOM_MODEL -> overlayModels.register(
                        CustomModelPersistence.fromJsonObject(entry.payload()));
                case SKIN -> {
                    byte[] bytes = snapshot.filesByArchivePath().get(entry.archivePath());
                    if (bytes != null) skinsByRelativePath.put(entry.id(), bytes);
                }
                case MODEL_TEXTURE -> {
                    byte[] bytes = snapshot.filesByArchivePath().get(entry.archivePath());
                    if (bytes != null) modelTexturesByRef.put(entry.id(), bytes);
                }
            }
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
        view.dirty = true;
        view.revision++;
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

    public static Optional<byte[]> findSkinBytes(String relativePath) {
        ProjectAssetViews view = active;
        if (view == null || relativePath == null) return Optional.empty();
        return Optional.ofNullable(view.skinsByRelativePath.get(relativePath.trim()));
    }

    public static Optional<byte[]> findModelTextureBytes(String modelId, String textureKey) {
        ProjectAssetViews view = active;
        if (view == null || modelId == null || textureKey == null) return Optional.empty();
        return Optional.ofNullable(view.modelTexturesByRef.get(modelId + "/" + textureKey));
    }

    public static Optional<String> contentFingerprint(ProjectAssetKind kind, String id) {
        ProjectAssetViews view = active;
        if (view == null) return Optional.empty();
        return Optional.ofNullable(view.contentFingerprints.get(new ProjectAssetRef(kind, id).stableKey()));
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

        @Override public Optional<AnimationAsset> find(String id) {
            return overlay.find(id).or(() -> shared.find(id));
        }

        @Override public boolean contains(String id) {
            return overlay.contains(id) || shared.contains(id);
        }

        @Override public Optional<AnimationAsset> register(AnimationAsset asset) {
            var previous = overlay.register(asset);
            markEdited();
            return previous;
        }

        @Override public boolean addIfAbsent(AnimationAsset asset) {
            if (overlay.contains(asset.id()) || shared.contains(asset.id())) return false;
            boolean added = overlay.addIfAbsent(asset);
            if (added) markEdited();
            return added;
        }

        @Override public boolean remove(String id) {
            boolean removed = overlay.remove(id);
            if (removed) markEdited();
            return removed;
        }

        @Override public java.util.List<AnimationAsset> all() {
            LinkedHashSet<String> seen = new LinkedHashSet<>();
            java.util.ArrayList<AnimationAsset> out = new java.util.ArrayList<>();
            for (AnimationAsset asset : overlay.all()) {
                seen.add(asset.id());
                out.add(asset);
            }
            for (AnimationAsset asset : shared.all()) {
                if (seen.add(asset.id())) out.add(asset);
            }
            return java.util.Collections.unmodifiableList(out);
        }

        @Override public int size() { return all().size(); }

        @Override public void clear() {
            overlay.clear();
            markEdited();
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
            return overlay.find(id).or(() -> shared.find(id));
        }

        @Override public boolean contains(String id) {
            return overlay.contains(id) || shared.contains(id);
        }

        @Override public Optional<RigDefinition> register(RigDefinition rig) {
            var previous = overlay.register(rig);
            markEdited();
            return previous;
        }

        @Override public boolean addIfAbsent(RigDefinition rig) {
            if (overlay.contains(rig.id()) || shared.contains(rig.id())) return false;
            boolean added = overlay.addIfAbsent(rig);
            if (added) markEdited();
            return added;
        }

        @Override public boolean remove(String id) {
            boolean removed = overlay.remove(id);
            if (removed) markEdited();
            return removed;
        }

        @Override public java.util.List<RigDefinition> all() {
            LinkedHashSet<String> seen = new LinkedHashSet<>();
            java.util.ArrayList<RigDefinition> out = new java.util.ArrayList<>();
            for (RigDefinition rig : overlay.all()) {
                seen.add(rig.id());
                out.add(rig);
            }
            for (RigDefinition rig : shared.all()) {
                if (seen.add(rig.id())) out.add(rig);
            }
            return java.util.Collections.unmodifiableList(out);
        }

        @Override public void clear() {
            overlay.clear();
            markEdited();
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
            return overlay.find(id).or(() -> shared.find(id));
        }

        @Override public boolean contains(String id) {
            return overlay.contains(id) || shared.contains(id);
        }

        @Override public Optional<CustomModelDefinition> register(CustomModelDefinition model) {
            var previous = overlay.register(model);
            markEdited();
            return previous;
        }

        @Override public boolean addIfAbsent(CustomModelDefinition model) {
            if (overlay.contains(model.id()) || shared.contains(model.id())) return false;
            boolean added = overlay.addIfAbsent(model);
            if (added) markEdited();
            return added;
        }

        @Override public boolean remove(String id) {
            boolean removed = overlay.remove(id);
            if (removed) markEdited();
            return removed;
        }

        @Override public java.util.List<CustomModelDefinition> all() {
            LinkedHashSet<String> seen = new LinkedHashSet<>();
            java.util.ArrayList<CustomModelDefinition> out = new java.util.ArrayList<>();
            for (CustomModelDefinition model : overlay.all()) {
                seen.add(model.id());
                out.add(model);
            }
            for (CustomModelDefinition model : shared.all()) {
                if (seen.add(model.id())) out.add(model);
            }
            return java.util.Collections.unmodifiableList(out);
        }

        @Override public void clear() {
            overlay.clear();
            markEdited();
        }

        @Override public long revision() {
            return overlay.revision() + shared.revision() + ProjectAssetViews.this.revision;
        }
    }
}
