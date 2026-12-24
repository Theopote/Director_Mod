package com.director.ui.actor.path;

import com.director.actor.path.ActorPathDefinition;
import com.director.actor.query.ActorPathReferences;
import com.director.timeline.model.TimelineModel;

/** Shared explanation for library mutation controls; browsing remains available. */
final class ActorPathEditAvailability {
    private ActorPathEditAvailability() {}

    /**
     * Blocks rename / open-for-edit / lock-gated mutations when the project cannot accept edits.
     * Does <strong>not</strong> treat timeline route bindings as a general edit block.
     */
    static String editReason(TimelineModel model, ActorPathDefinition path) {
        String project = projectReason(model);
        if (!project.isEmpty()) return project;
        if (path != null && path.isLocked())
            return text("gui.director.actor.path.locked_edit", "This path is locked. Unlock it before renaming or deleting.");
        return "";
    }

    /**
     * Blocks delete when the project cannot accept edits, the path is locked, or route clips still bind it.
     */
    static String deleteReason(TimelineModel model, ActorPathDefinition path) {
        String project = projectReason(model);
        if (!project.isEmpty()) return project;
        if (path != null && path.isLocked())
            return text("gui.director.actor.path.locked_edit", "This path is locked. Unlock it before renaming or deleting.");
        if (path != null && model != null && ActorPathReferences.referenceCount(model, path.getId()) > 0) {
            return text("gui.director.actor.path.in_use",
                    "This path is still used by timeline route clips. Make those routes independent (or switch them) before deleting.");
        }
        return "";
    }

    /** @deprecated use {@link #editReason(TimelineModel, ActorPathDefinition)} */
    @Deprecated
    static String reason(TimelineModel model, ActorPathDefinition path) {
        return editReason(model, path);
    }

    private static String projectReason(TimelineModel model) {
        if (model == null) return text("gui.director.actor.path.need_project", "Open a timeline project before editing paths.");
        if (model.isPlaying()) return text("gui.director.actor.path.pause", "Pause playback before editing paths.");
        if (model.isScrubbing()) return text("gui.director.actor.path.finish_scrub", "Finish dragging the playhead before editing paths.");
        if (!Float.isFinite(model.getCurrentTime()) || model.getCurrentTime() < 0)
            return text("gui.director.actor.path.bad_time", "The playhead time is invalid. Reset it before editing paths.");
        return "";
    }

    /** Uses the loaded language, and a stable fallback when unit tests have no language. */
    static String text(String key, String fallback) {
        try {
            String value = net.minecraft.util.Language.getInstance().get(key, fallback);
            if (value == null || value.isBlank() || value.equals(key)) return fallback;
            return value;
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
