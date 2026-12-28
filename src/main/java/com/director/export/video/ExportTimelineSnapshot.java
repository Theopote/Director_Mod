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
    private final TimelineTrack cameraTrack;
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
        List<TimelineTrack> srcTracks = source.getTracks();
        List<TimelineTrack> dstTracks = model.getTracks();
        for (int i = 0; i < Math.min(srcTracks.size(), dstTracks.size()); i++) {
            if (srcTracks.get(i) instanceof com.director.timeline.model.audio.AudioTrack srcAudio
                    && dstTracks.get(i) instanceof com.director.timeline.model.audio.AudioTrack dstAudio) {
                dstAudio.setTrackVolume(srcAudio.getTrackVolume());
            }
        }
        model.setCurrentTime(source.getCurrentTime());
        model.setPlaying(false);
        model.setScrubbing(false);
        return model;
    }

    ExportTimelineSnapshot(TimelineModel original) {
        this.original = original;
        this.frozen = copy(original);
        this.resourceSnapshot = ExportActorResources.capture(frozen);
        cameraTrack = TimelineCameraController.getInstance().getActiveCameraTrack();
        timeTrack = TimelineWorldController.getInstance().getActiveTimeTrack();
        seasonTrack = TimelineSeasonController.getInstance().getActiveSeasonTrack();
        weatherTrack = TimelineWeatherController.getInstance().getActiveWeatherTrack();
    }

    TimelineModel model() { return frozen; }

    String identity() {
        var gson = new Gson();
        var root = new com.google.gson.JsonObject();
        var timeline = gson.toJsonTree(TimelineModelPersistence.toDTO(frozen, frozen.getViewportState())).getAsJsonObject();
        for (String key : new String[] {"timestamp", "currentTime", "pixelsPerSecond", "scrollX", "snapEnabled", "snapInterval",
                "snapToGrid", "snapToClipEdges", "snapToKeyframes", "snapPixelThreshold", "timeUnit", "loopEnabled", "playbackSpeed"}) timeline.remove(key);
        root.add("timeline", timeline);
        root.addProperty("cameraTrack", original.getTracks().indexOf(cameraTrack));
        root.addProperty("timeTrack", original.getTracks().indexOf(timeTrack));
        root.addProperty("seasonTrack", original.getTracks().indexOf(seasonTrack));
        root.addProperty("weatherTrack", original.getTracks().indexOf(weatherTrack));
        root.add("actors", com.google.gson.JsonParser.parseString(com.director.actor.persistence.ActorRegistryPersistence.snapshot(
                (com.director.actor.ActorRegistry) resourceSnapshot.get(com.director.actor.ActorRegistry.class))));
        root.add("models", gson.toJsonTree(((com.director.actor.model.CustomModelLibrary)resourceSnapshot.get(com.director.actor.model.CustomModelLibrary.class)).all()));
        root.add("rigs", gson.toJsonTree(((com.director.actor.rig.skeleton.CustomRigLibrary)resourceSnapshot.get(com.director.actor.rig.skeleton.CustomRigLibrary.class)).all()));
        // AnimationAsset has Runnable owner cycles — never reflective-Gson the live objects.
        var animations = new com.google.gson.JsonArray();
        for (var asset : ((com.director.actor.animation.asset.AnimationAssetLibrary) resourceSnapshot
                .get(com.director.actor.animation.asset.AnimationAssetLibrary.class)).all()) {
            animations.add(com.director.actor.animation.asset.AnimationAssetPersistence.toJsonObject(asset));
        }
        root.add("animations", animations);
        root.add("builtInAnimations", gson.toJsonTree(((com.director.actor.animation.AnimationLibrary)resourceSnapshot.get(com.director.actor.animation.AnimationLibrary.class)).getAllAnimations()));
        root.addProperty("world", com.director.util.WorldIdentifier.getCurrentWorldId());
        var client = net.minecraft.client.MinecraftClient.getInstance();
        root.addProperty("dimension", client.world.getRegistryKey().getValue().toString());
        root.addProperty("renderDistance", client.options.getClampedViewDistance());
        try { return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(gson.toJson(root).getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    void install() {
        try {
            resourceViews = ExportResourceViews.install(resourceSnapshot);
            bind(frozen, matching(cameraTrack), matching(timeTrack), matching(seasonTrack), matching(weatherTrack));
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

    private static void bind(TimelineModel model, TimelineTrack camera, TimelineTrack time, TimelineTrack season, TimelineTrack weather) {
        // Execute every restoration step even if one subsystem rejects its state.
        RuntimeException failure = null;
        List<Runnable> steps = List.of(
                () -> DirectorServices.get().containerTimeline().setTimelineModel(model),
                () -> TimelineClipBlockController.getInstance().setTimelineModel(model),
                () -> TimelineCameraController.getInstance().init(model),
                () -> { if (camera != null) TimelineCameraController.getInstance().setActiveCameraTrack(camera); },
                () -> TimelineWorldController.getInstance().init(model),
                () -> TimelineWorldController.getInstance().setActiveTimeTrack(time),
                () -> TimelineSeasonController.getInstance().init(model),
                () -> TimelineSeasonController.getInstance().setActiveSeasonTrack(season),
                () -> TimelineWeatherController.getInstance().bindActiveTrack(weather),
                () -> ActorRuntimeController.getInstance().bind(model, ActorRegistryManager.getInstance()),
                // Phase 2.8-B-R1: export ownership retain (not currentScreen).
                () -> ActorRuntimeController.getInstance().setExportSessionActive(true, true));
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
        if (resourceViews != null) {
            resourceViews.close();
            resourceViews = null;
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        // A world/project replacement owns its own bindings and must not be overwritten.
        releaseResources();
        var current = DirectorServices.get().containerTimeline().getTimelineModel();
        if (current != frozen && current != original) {
            // Phase 2.8-B-R1 / B-R01: another session already owns the timeline binding —
            // clear export retain only; never disable or rebind their runtime.
            ActorRuntimeController.getInstance().setExportSessionActive(false, false);
            return;
        }
        bind(original, cameraTrack, timeTrack, seasonTrack, weatherTrack);
        // End export ownership; disable only when the editor session is also inactive.
        ActorRuntimeController.getInstance().setExportSessionActive(false, true);
    }
}
