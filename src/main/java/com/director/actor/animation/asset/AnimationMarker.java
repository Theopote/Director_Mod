package com.director.actor.animation.asset;

import com.director.timeline.playback.entity.EntityActionEvent;

/**
 * Named point in an animation, optionally carrying a sound or a general {@link EntityActionEvent}
 * (such as prop attach/switch/throw, particle burst, or camera shake) so animation packs stay
 * self-contained when shared and applied to any actor.
 */
public record AnimationMarker(float time, String name, Sound sound, EntityActionEvent action, java.util.UUID eventId) {
    public AnimationMarker(float time,String name,Sound sound,EntityActionEvent action) {
        this(time,name,sound,action,null);
    }

    public AnimationMarker identified(java.util.UUID id) {
        return new AnimationMarker(time,name,sound,action,id);
    }

    public AnimationMarker(float time, String name) {
        this(time, name, null, null);
    }

    public AnimationMarker(float time, String name, Sound sound) {
        this(time, name, sound, null);
    }

    public static AnimationMarker event(float time, String name, EntityActionEvent action) {
        if (action == null) throw new IllegalArgumentException("Marker action must not be null");
        return new AnimationMarker(time, name, null, action);
    }

    /** Returns the explicit action event, or the legacy sound event if present. */
    public EntityActionEvent resolvedAction() {
        if (action != null) return action;
        return sound != null ? sound.action() : null;
    }

    public record Sound(String soundId, float volume, float pitch) {
        public Sound {
            com.director.actor.prop.AnimationEventParameters.validateActor(null,
                    com.director.timeline.model.entity.EntityActionClip.ActionType.PLAY_SOUND,
                    java.util.Map.of("soundId", soundId, "volume", volume, "pitch", pitch));
        }

        public EntityActionEvent action() {
            return new EntityActionEvent(
                    com.director.timeline.model.entity.EntityActionClip.ActionType.PLAY_SOUND,
                    java.util.Map.of("soundId", soundId, "volume", volume, "pitch", pitch));
        }
    }

    public AnimationMarker {
        if (!Float.isFinite(time) || time < 0f) throw new IllegalArgumentException("Marker time must be finite and non-negative");
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Marker name must not be blank");
    }
}
