package com.director.actor.animation.asset;

/** Named point in an animation, optionally carrying a sound. */
public record AnimationMarker(float time, String name, Sound sound) {
    public AnimationMarker(float time, String name) {
        this(time, name, null);
    }

    public record Sound(String soundId, float volume, float pitch) {
        public Sound {
            com.director.actor.prop.AnimationEventParameters.validateActor(null,
                    com.director.timeline.model.entity.EntityActionClip.ActionType.PLAY_SOUND,
                    java.util.Map.of("soundId", soundId, "volume", volume, "pitch", pitch));
        }

        public com.director.timeline.playback.entity.EntityActionEvent action() {
            return new com.director.timeline.playback.entity.EntityActionEvent(
                    com.director.timeline.model.entity.EntityActionClip.ActionType.PLAY_SOUND,
                    java.util.Map.of("soundId", soundId, "volume", volume, "pitch", pitch));
        }
    }

    public AnimationMarker {
        if (!Float.isFinite(time) || time < 0f) throw new IllegalArgumentException("Marker time must be finite and non-negative");
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Marker name must not be blank");
    }
}
