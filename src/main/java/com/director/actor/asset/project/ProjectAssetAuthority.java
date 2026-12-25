package com.director.actor.asset.project;

import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.model.CustomModelDefinition;
import com.director.actor.model.CustomModelLibrary;
import com.director.actor.rig.skeleton.CustomRigLibrary;
import com.director.actor.rig.skeleton.RigDefinition;

import java.util.Optional;

/**
 * Save / dependency-collect authority: project overlay &gt; shared editor.
 * Never consults {@link com.director.export.video.ExportResourceViews} — export freeze
 * must not rewrite the next project save.
 */
public final class ProjectAssetAuthority {
    private ProjectAssetAuthority() {}

    /** Project-merge when a project overlay is active; otherwise the shared editor library. */
    public static AnimationAssetLibrary animations() {
        return ProjectAssetViews.resolve(
                AnimationAssetLibrary.class, AnimationAssetLibrary.getEditorInstance());
    }

    public static CustomRigLibrary rigs() {
        return ProjectAssetViews.resolve(
                CustomRigLibrary.class, CustomRigLibrary.getEditorInstance());
    }

    public static CustomModelLibrary models() {
        return ProjectAssetViews.resolve(
                CustomModelLibrary.class, CustomModelLibrary.getEditorInstance());
    }

    public static Optional<AnimationAsset> findAnimation(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        return animations().find(id);
    }

    public static Optional<RigDefinition> findRig(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        return rigs().find(id);
    }

    public static Optional<CustomModelDefinition> findModel(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        return models().find(id);
    }
}
