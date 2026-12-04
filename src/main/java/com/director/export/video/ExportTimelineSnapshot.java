package com.director.export.video;

import com.director.actor.ActorRegistryManager;
import com.director.actor.runtime.ActorRuntimeController;
import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.block.TimelineClipBlockController;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.timeline.playback.season.TimelineSeasonController;
import com.director.timeline.playback.time.TimelineWorldController;
import com.director.timeline.playback.weather.TimelineWeatherController;
import com.google.gson.Gson;
import java.util.List;

/** Client-thread ownership of an isolated timeline for the duration of an export. */
final class ExportTimelineSnapshot implements AutoCloseable {
    private final TimelineModel original;
    private final TimelineModel frozen;
    private final TimelineTrack timeTrack;
    private final TimelineTrack seasonTrack;
    private final TimelineTrack weatherTrack;
    private boolean closed;
    private final java.util.Map<Class<?>, Object> resourceSnapshot;
    private ExportResourceViews resourceViews;

    static TimelineModel copy(TimelineModel source) {
        var gson = new Gson();
        var dto = TimelineModelPersistence.toDTO(source, source.getViewportState());
        // DTOs may still contain mutable scene-light objects or nested collections.
        var detached = gson.fromJson(gson.toJson(dto), TimelineModelPersistence.TimelineDTO.class);
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(detached, model, model.getViewportState());
        model.setCurrentTime(source.getCurrentTime());
        model.setPlaying(false);
        model.setScrubbing(false);
        return model;
    }

    ExportTimelineSnapshot(TimelineModel original) {
        this.original = original;
        this.frozen = copy(original);
        this.resourceSnapshot = ExportActorResources.capture(frozen);
        timeTrack = TimelineWorldController.getInstance().getActiveTimeTrack();
        seasonTrack = TimelineSeasonController.getInstance().getActiveSeasonTrack();
        weatherTrack = TimelineWeatherController.getInstance().getActiveWeatherTrack();
    }

    TimelineModel model() { return frozen; }

    void install() {
        try {
            resourceViews = ExportResourceViews.install(resourceSnapshot);
            bind(frozen, matching(timeTrack), matching(seasonTrack), matching(weatherTrack));
        } catch (RuntimeException failure) {
            try { close(); } catch (RuntimeException restore) { failure.addSuppressed(restore); }
            throw failure;
        }
    }

    private TimelineTrack matching(TimelineTrack track) {
        if (track == null) return null;
        int index = original.getTracks().indexOf(track);
        return index >= 0 && index < frozen.getTracks().size() ? frozen.getTracks().get(index) : null;
    }

    private static void bind(TimelineModel model, TimelineTrack time, TimelineTrack season, TimelineTrack weather) {
        // Execute every restoration step even if one subsystem rejects its state.
        RuntimeException failure = null;
        List<Runnable> steps = List.of(
                () -> DirectorServices.get().containerTimeline().setTimelineModel(model),
                () -> TimelineClipBlockController.getInstance().setTimelineModel(model),
                () -> TimelineCameraController.getInstance().init(model),
                () -> TimelineWorldController.getInstance().init(model),
                () -> TimelineWorldController.getInstance().setActiveTimeTrack(time),
                () -> TimelineSeasonController.getInstance().init(model),
                () -> TimelineSeasonController.getInstance().setActiveSeasonTrack(season),
                () -> TimelineWeatherController.getInstance().bindActiveTrack(weather),
                () -> ActorRuntimeController.getInstance().bind(model, ActorRegistryManager.getInstance()));
        for (Runnable step : steps) {
            try { step.run(); }
            catch (RuntimeException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
        }
        if (failure != null) throw failure;
    }

    void releaseResources() {
        if (resourceViews != null) resourceViews.close();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        // A world/project replacement owns its own bindings and must not be overwritten.
        releaseResources();
        var current = DirectorServices.get().containerTimeline().getTimelineModel();
        if (current != frozen && current != original) return;
        bind(original, timeTrack, seasonTrack, weatherTrack);
    }
}
