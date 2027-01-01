package com.director.actor.prop;

import com.director.actor.runtime.ActorDiagnosticReason;
import com.director.actor.runtime.ActorPerformanceMetrics;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.EntityActionEvent;
import net.minecraft.util.math.Vec3d;

import java.util.*;
import java.util.function.Function;

/**
 * Pure, deterministic replay of prop state (Phase 2.8-G.2.1).
 *
 * <p>Events are compiled into a bounded 5-second look-ahead horizon and indexed per owning
 * {@link EntitySpawnClip} (matching {@link ActorTrack#findSpawnClipAt(float)}). Continuous forward
 * playback advances each Spawn's incremental {@link Replay} cursor without re-executing earlier
 * events; reverse scrubs restore from sparse immutable checkpoints; {@link #historicalHeldAt}
 * always executes on an isolated local replay so it never mutates the live playback cursor.</p>
 */
public final class ActorPropTimelineSampler {
    static final int CHECKPOINT_STRIDE = 32;
    private static final int MAX_CHECKPOINTS_PER_SPAWN = 256;
    private static final int MAX_CACHED_TRACKS = 256;

    public record Attachment(String propId, float x, float y, float z, float rx, float ry, float rz, float scale, String itemPose, ActorGripSettings grip) {
        public Attachment(String propId, float x, float y, float z, float rx, float ry, float rz, float scale, String itemPose) {
            this(propId, x, y, z, rx, ry, rz, scale, itemPose, ActorGripSettings.DEFAULT);
        }
        public Attachment(String propId, float x, float y, float z, float rx, float ry, float rz) {
            this(propId, x, y, z, rx, ry, rz, 1, "FIXED");
        }
        public RuntimeProp create(ActorPropSlot slot) {
            var prop = new RuntimeProp(PropRegistry.getInstance().get(propId).orElseThrow(), slot);
            prop.setLocalOffset(x, y, z); prop.setLocalRotation(rx, ry, rz);
            prop.setVisualScale(scale); prop.setItemPose(itemPose); prop.setGripEnabled(grip.enabled()); return prop;
        }
    }
    public record Flight(String id, ActorPropSlot slot, Attachment attachment, Vec3d position, org.joml.Matrix4f transform) {
        public Flight { transform = new org.joml.Matrix4f(transform); }
        @Override public org.joml.Matrix4f transform() { return new org.joml.Matrix4f(transform); }
    }
    public record Snapshot(Map<ActorPropSlot, Attachment> held, List<Flight> flights) {}

    private record Event(String id, float time, EntityActionEvent action) {}
    private record Epoch(
            long clips,
            com.director.actor.group.ActorGroupClipInheritance.GroupCacheKey groupKey,
            long assets,
            long builtins,
            long props,
            long paths,
            int style) {}
    private record Thrown(Event event, ActorPropSlot slot, Attachment attachment) {}
    private record Issue(float time, ActorDiagnosticReason reason) {}

    private record Checkpoint(
            int cursor,
            float time,
            Map<ActorPropSlot, Attachment> held,
            List<Thrown> thrown,
            List<Issue> issues) {}

    /** Per-Spawn ordered event list with isolated forward Replay and sparse checkpoints. */
    private static final class SpawnTimeline {
        final List<Event> events = new ArrayList<>();
        final Replay liveReplay = new Replay();
        final List<Checkpoint> checkpoints = new ArrayList<>();

        void append(Event event) {
            events.add(event);
        }

        Checkpoint findCheckpointAtOrBefore(float at) {
            if (checkpoints.isEmpty()) return null;
            int lo = 0, hi = checkpoints.size() - 1;
            int best = -1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (checkpoints.get(mid).time <= at) {
                    best = mid;
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            return best >= 0 ? checkpoints.get(best) : null;
        }
    }

    private static final class CompiledPropTimeline {
        final Epoch epoch;
        float compiledTo;
        /** Keyed by Spawn UUID (never EntitySpawnClip) so WeakHashMap<ActorTrack, ...> never retains ActorTrack. */
        final Map<UUID, SpawnTimeline> bySpawn = new HashMap<>();
        final SpawnTimeline unbound = new SpawnTimeline();

        CompiledPropTimeline(Epoch epoch, float compiledTo) {
            this.epoch = epoch;
            this.compiledTo = compiledTo;
        }

        void indexEvents(ActorTrack track, List<Event> sortedEvents) {
            boolean allowUnbound = track.getActorRef() == null;
            for (Event event : sortedEvents) {
                EntitySpawnClip owner = track.findSpawnClipAt(event.time);
                if (owner != null) {
                    bySpawn.computeIfAbsent(owner.getId(), ignored -> new SpawnTimeline()).append(event);
                } else if (allowUnbound) {
                    unbound.append(event);
                }
            }
        }

        SpawnTimeline timelineFor(ActorTrack track, float time) {
            EntitySpawnClip spawn = track.findSpawnClipAt(time);
            if (spawn == null) {
                return track.getActorRef() == null ? unbound : null;
            }
            return bySpawn.get(spawn.getId());
        }
    }

    private static final ThreadLocal<Map<ActorTrack, CompiledPropTimeline>> CACHE =
            ThreadLocal.withInitial(WeakHashMap::new);

    private ActorPropTimelineSampler() {}

    /** Clears the current thread's compiled prop timeline cache (project/world switch &amp; tests). */
    public static void clearThreadCache() {
        CACHE.get().clear();
        com.director.actor.runtime.ActorCacheDependencies.clearThreadCache();
    }

    /** Package-visible cache size for bounded-cache verification tests. */
    static int threadCacheSize() {
        return CACHE.get().size();
    }

    @FunctionalInterface public interface LaunchOrigin {
        Vec3d resolve(float time, ActorPropSlot slot, Attachment attachment);
    }
    public static Snapshot sample(ActorTrack track, float time, Function<Float, Vec3d> actorPosition) {
        return sampleSockets(track, time, (at, slot, attachment) -> {
            var origin = actorPosition.apply(at);
            return origin == null ? null : origin.add(attachment.x, attachment.y, attachment.z);
        });
    }
    @FunctionalInterface public interface LaunchTransform {
        org.joml.Matrix4f resolve(float time, ActorPropSlot slot, Attachment attachment);
    }
    public static Snapshot sampleSockets(ActorTrack track, float time, LaunchOrigin launchOrigin) {
        return sampleTransforms(track, time, (at, slot, attachment) -> {
            var origin = launchOrigin.resolve(at, slot, attachment);
            return origin == null ? null : new org.joml.Matrix4f().translate((float) origin.x, (float) origin.y, (float) origin.z)
                    .rotateXYZ((float) Math.toRadians(attachment.rx), (float) Math.toRadians(attachment.ry), (float) Math.toRadians(attachment.rz));
        });
    }
    public static Snapshot sampleTransforms(ActorTrack track, float time, LaunchTransform launchTransform) {
        return sampleTransforms(track, time, launchTransform, (at, reason) -> {});
    }

    public static Map<ActorPropSlot, Attachment> heldAt(ActorTrack track, float time) {
        return heldAt(track, time, false, null);
    }

    /** Independent cursor for launch-time constraints; never rewinds or mutates the live replay. */
    public static Map<ActorPropSlot, Attachment> historicalHeldAt(ActorTrack track, float time) {
        return heldAt(track, time, true, null);
    }

    public static Map<ActorPropSlot, Attachment> heldAt(ActorTrack track, float time, boolean historical, Preview preview) {
        if (!Float.isFinite(time) || time < 0) return Map.of();
        if (!com.director.timeline.playback.entity.ActorEventSources.present(track, time)) return Map.of();
        var metrics = ActorPerformanceMetrics.get();
        boolean measure = metrics.isEnabled();
        long t0 = measure ? System.nanoTime() : 0L;

        var compiled = compiledTimeline(track, time, measure, preview);
        if (compiled == null) return Map.of();
        var spawnTimeline = compiled.timelineFor(track, time);
        if (spawnTimeline == null || spawnTimeline.events.isEmpty()) {
            if (measure) {
                metrics.propHistoryRebuildCount.incrementAndGet();
                metrics.propHistoryRebuildNanos.addAndGet(System.nanoTime() - t0);
                if (historical) metrics.propHistoricalQueryCount.incrementAndGet();
                else metrics.propIncrementalAdvanceCount.incrementAndGet();
            }
            return Map.of();
        }

        Map<ActorPropSlot, Attachment> result;
        if (historical) {
            if (measure) metrics.propHistoricalQueryCount.incrementAndGet();
            var isolated = new Replay();
            var cp = spawnTimeline.findCheckpointAtOrBefore(time);
            if (cp != null) {
                isolated.restore(cp);
                if (measure) metrics.propCheckpointHits.incrementAndGet();
            } else if (measure) {
                metrics.propFullRebuildCount.incrementAndGet();
            }
            int executed = isolated.advanceForward(spawnTimeline.events, time, null, false);
            if (measure) {
                metrics.propHistoryRebuildCount.incrementAndGet();
                metrics.propHistoryRebuildNanos.addAndGet(System.nanoTime() - t0);
                metrics.propEventsExecutedCount.addAndGet(executed);
                metrics.propEventsReplayedCount.addAndGet(executed);
            }
            result = Collections.unmodifiableMap(new EnumMap<>(isolated.held));
        } else {
            int executed = advanceLive(spawnTimeline, time, measure);
            if (measure) {
                metrics.propHistoryRebuildCount.incrementAndGet();
                metrics.propHistoryRebuildNanos.addAndGet(System.nanoTime() - t0);
                metrics.propEventsExecutedCount.addAndGet(executed);
                metrics.propEventsReplayedCount.addAndGet(executed);
            }
            result = Collections.unmodifiableMap(new EnumMap<>(spawnTimeline.liveReplay.held));
        }
        return result;
    }

    public static Snapshot sampleTransforms(ActorTrack track, float time, LaunchTransform launchTransform,
                                            java.util.function.BiConsumer<Float, ActorDiagnosticReason> diagnostic) {
        return sampleTransforms(track,time,launchTransform,diagnostic,null);
    }

    public static Snapshot sampleTransforms(ActorTrack track, float time, LaunchTransform launchTransform,
            java.util.function.BiConsumer<Float, ActorDiagnosticReason> diagnostic, Preview preview) {
        if (!Float.isFinite(time) || time < 0) return new Snapshot(Map.of(), List.of());
        if (!com.director.timeline.playback.entity.ActorEventSources.present(track, time))
            return new Snapshot(Map.of(), List.of());
        var metrics = ActorPerformanceMetrics.get();
        boolean measure = metrics.isEnabled();
        long t0 = measure ? System.nanoTime() : 0L;

        var compiled = compiledTimeline(track, time, measure, preview);
        if (compiled == null) return new Snapshot(Map.of(), List.of());
        var spawnTimeline = compiled.timelineFor(track, time);
        if (spawnTimeline == null || spawnTimeline.events.isEmpty()) {
            if (measure) {
                metrics.propHistoryRebuildCount.incrementAndGet();
                metrics.propHistoryRebuildNanos.addAndGet(System.nanoTime() - t0);
                metrics.propIncrementalAdvanceCount.incrementAndGet();
            }
            return new Snapshot(Map.of(), List.of());
        }

        int executed = advanceLive(spawnTimeline, time, measure);
        // Snapshot immutable copies BEFORE invoking launchTransform so nested queries cannot mutate active state.
        var state = spawnTimeline.liveReplay;
        var held = Collections.unmodifiableMap(new EnumMap<>(state.held));
        var issuesCopy = List.copyOf(state.issues);
        var thrownCopy = List.copyOf(state.thrown);
        if (measure) {
            metrics.propHistoryRebuildCount.incrementAndGet();
            metrics.propHistoryRebuildNanos.addAndGet(System.nanoTime() - t0);
            metrics.propEventsExecutedCount.addAndGet(executed);
            metrics.propEventsReplayedCount.addAndGet(executed);
        }

        for (var issue : issuesCopy) diagnostic.accept(issue.time(), issue.reason());
        var flights = new ArrayList<Flight>(thrownCopy.size());
        for (var thrown : thrownCopy) {
            var event = thrown.event(); var attachment = thrown.attachment(); var slot = thrown.slot();
            var params = event.action.params();
            float duration = value(params, "flightTime", 1), age = time - event.time;
            if (age >= duration) continue;
            var launch = launchTransform.resolve(event.time, slot, attachment);
            if (launch == null || !launch.isFinite()) { diagnostic.accept(event.time, ActorDiagnosticReason.PROP_LAUNCH); continue; }
            var start = launch.getTranslation(new org.joml.Vector3f());
            Vec3d origin = new Vec3d(start.x, start.y, start.z);
            var target = new Vec3d(PropEventParameters.number(params, "targetX"), PropEventParameters.number(params, "targetY"), PropEventParameters.number(params, "targetZ"));
            double progress = age / duration;
            var position = origin.lerp(target, progress).add(0, Math.sin(progress * Math.PI) * value(params, "arcHeight", 1.5f), 0);
            var transform = new org.joml.Matrix4f(launch).setTranslation((float) position.x, (float) position.y, (float) position.z);
            flights.add(new Flight(event.id, slot, attachment, position, transform));
        }
        return new Snapshot(held, List.copyOf(flights));
    }

    /**
     * Advances {@code spawnTimeline.liveReplay} to {@code time}:
     * - Forward or same-time: incremental advance (executes only newly reached events).
     * - Reverse seek: restores from nearest sparse checkpoint <= time (or resets to 0 if none) and advances.
     */
    private static int advanceLive(SpawnTimeline spawnTimeline, float time, boolean measure) {
        var replay = spawnTimeline.liveReplay;
        if (time >= replay.time) {
            if (measure) ActorPerformanceMetrics.get().propIncrementalAdvanceCount.incrementAndGet();
            return replay.advanceForward(spawnTimeline.events, time, spawnTimeline.checkpoints, true);
        }
        var cp = spawnTimeline.findCheckpointAtOrBefore(time);
        if (cp != null) {
            replay.restore(cp);
            if (measure) ActorPerformanceMetrics.get().propCheckpointHits.incrementAndGet();
            return replay.advanceForward(spawnTimeline.events, time, null, false);
        }
        replay.reset();
        if (measure) ActorPerformanceMetrics.get().propFullRebuildCount.incrementAndGet();
        return replay.advanceForward(spawnTimeline.events, time, spawnTimeline.checkpoints, true);
    }

    /** Forward playback applies only new events; reverse seeks restore from checkpoint or reset. */
    private static final class Replay {
        int cursor;
        float time = -1f;
        final EnumMap<ActorPropSlot, Attachment> held = new EnumMap<>(ActorPropSlot.class);
        final List<Thrown> thrown = new ArrayList<>();
        final List<Issue> issues = new ArrayList<>();

        void reset() {
            cursor = 0;
            time = -1f;
            held.clear();
            thrown.clear();
            issues.clear();
        }

        void restore(Checkpoint cp) {
            cursor = cp.cursor;
            time = cp.time;
            held.clear();
            held.putAll(cp.held);
            thrown.clear();
            thrown.addAll(cp.thrown);
            issues.clear();
            issues.addAll(cp.issues);
        }

        /** Advances from {@link #cursor} to {@code upperBound(events, at)}. Returns actual events executed. */
        int advanceForward(List<Event> events, float at, List<Checkpoint> checkpoints, boolean recordCheckpoints) {
            time = at;
            int startCursor = cursor;
            int end = upperBound(events, at);
            int nextCheckpointCursor = (recordCheckpoints && checkpoints != null)
                    ? (checkpoints.isEmpty() ? CHECKPOINT_STRIDE : checkpoints.getLast().cursor + CHECKPOINT_STRIDE)
                    : Integer.MAX_VALUE;

            while (cursor < end) {
                var event = events.get(cursor++);
                var params = event.action.params();
                var type = event.action.type();
                try {
                    PropEventParameters.validate(type, params);
                } catch (IllegalArgumentException | NullPointerException malformed) {
                    issues.add(new Issue(event.time, ActorDiagnosticReason.PROP_PARAMETERS));
                    continue;
                }
                switch (type) {
                    case ATTACH_PROP -> held.put(PropEventParameters.slot(params, "slot"), attachment(params, "propId"));
                    case DETACH_PROP -> held.remove(PropEventParameters.slot(params, "slot"));
                    case SWITCH_PROP -> {
                        if (params.containsKey("oldSlot")) held.remove(PropEventParameters.slot(params, "oldSlot"));
                        held.put(PropEventParameters.slot(params, "newSlot"), attachment(params, "newPropId"));
                    }
                    case THROW_PROP -> {
                        var slot = PropEventParameters.slot(params, "slot");
                        var attachment = held.remove(slot);
                        if (attachment == null) issues.add(new Issue(event.time, ActorDiagnosticReason.PROP_EMPTY_SLOT));
                        else thrown.add(new Thrown(event, slot, attachment));
                    }
                    default -> {}
                }
                // Record sparse checkpoint only at a complete timestamp boundary so simultaneous events are never split.
                if (recordCheckpoints && checkpoints != null
                        && cursor >= nextCheckpointCursor
                        && checkpoints.size() < MAX_CHECKPOINTS_PER_SPAWN
                        && (cursor == events.size() || events.get(cursor).time > event.time)) {
                    float cpTime = event.time;
                    List<Thrown> activeAtCp = new ArrayList<>();
                    for (Thrown t : thrown) {
                        if (cpTime - t.event.time < value(t.event.action.params(), "flightTime", 1)) {
                            activeAtCp.add(t);
                        }
                    }
                    checkpoints.add(new Checkpoint(
                            cursor,
                            cpTime,
                            Collections.unmodifiableMap(new EnumMap<>(held)),
                            List.copyOf(activeAtCp),
                            List.copyOf(issues)));
                    nextCheckpointCursor = cursor + CHECKPOINT_STRIDE;
                }
            }
            thrown.removeIf(value -> at - value.event.time >= value(value.event.action.params(), "flightTime", 1));
            return end - startCursor;
        }
    }

    /** Session-owned replay. Never shares cursors or checkpoints with project playback. */
    public static final class Preview {
        private final List<Event> events=new ArrayList<>();
        private final Map<ActorTrack,CompiledPropTimeline> cache=new IdentityHashMap<>();

        private final Set<EntityClip> excluded=new HashSet<>();

        public void exclude(Set<EntityClip> replaced) {
            if (excluded.addAll(replaced)) cache.clear();
        }

        public void add(float time, EntityActionEvent action) {
            if (!Float.isFinite(time) || !PropEventParameters.supports(action.type()))
                throw new IllegalArgumentException("Invalid rehearsal prop event");
            events.add(new Event("rehearsal:"+events.size(),time,action));
            cache.clear();
        }
    }

    private static CompiledPropTimeline compiledTimeline(ActorTrack track, float time, boolean measure, Preview preview) {
        if (track == null || !track.isEnabled()) return null;
        var deps = com.director.actor.runtime.ActorCacheDependencies.of(track);
        var epoch = new Epoch(
                track.samplingRevision(),
                com.director.actor.group.ActorGroupClipInheritance.cacheKeyForActor(track.getActorId()),
                com.director.actor.runtime.ActorCacheDependencies.animationAssetSignature(deps),
                com.director.actor.runtime.ActorCacheDependencies.builtinAnimationSignature(deps),
                com.director.actor.runtime.ActorCacheDependencies.propSignature(deps),
                com.director.actor.runtime.ActorCacheDependencies.pathSignature(deps),
                com.director.timeline.playback.entity.ActorEventSources.clockStyle(track));
        var cache = preview==null ? CACHE.get() : preview.cache;
        var cached = cache.get(track);
        if (cached != null && cached.epoch.equals(epoch)) {
            if (time <= cached.compiledTo) return cached;
            // Incremental horizon extension: compile ONLY (cached.compiledTo, nextHorizon] and append!
            float nextHorizon = (float) Math.min(Float.MAX_VALUE, (Math.floor((double) time / 5) + 1) * 5);
            var delta = compileEventsRange(track, cached.compiledTo, nextHorizon, true, preview);
            cached.indexEvents(track, delta);
            cached.compiledTo = nextHorizon;
            if (measure) {
                var metrics = ActorPerformanceMetrics.get();
                metrics.propCompileCount.incrementAndGet();
                metrics.propEventsCompiledCount.addAndGet(delta.size());
            }
            return cached;
        }
        if (measure && cached != null) {
            ActorPerformanceMetrics.get().propCacheInvalidations.incrementAndGet();
        }
        float horizon = (float) Math.min(Float.MAX_VALUE, (Math.floor((double) time / 5) + 1) * 5);
        var events = compileEventsRange(track, 0f, horizon, false, preview);
        var fresh = new CompiledPropTimeline(epoch, horizon);
        fresh.indexEvents(track, events);
        if (cache.size() >= MAX_CACHED_TRACKS && !cache.containsKey(track)) {
            cache.remove(cache.keySet().iterator().next());
        }
        cache.put(track, fresh);
        if (measure) {
            var metrics = ActorPerformanceMetrics.get();
            metrics.propCompileCount.incrementAndGet();
            metrics.propSpawnIndexRebuildCount.incrementAndGet();
            metrics.propEventsCompiledCount.addAndGet(events.size());
        }
        return fresh;
    }

    private static List<Event> compileEventsRange(ActorTrack track, float from, float to, boolean exclusiveFrom, Preview preview) {
        var events = new ArrayList<Event>();
        for (var occurrence : com.director.timeline.playback.entity.ActorEventSources.collect(
                track, from, to, PropEventParameters::supports, true, preview==null?Set.of():preview.excluded)) {
            if (exclusiveFrom && occurrence.time() <= from) continue;
            events.add(new Event(occurrence.id(), occurrence.time(), occurrence.action()));
        }
        if (preview!=null) {
            for (var event:preview.events) {
                if (event.time>to || (exclusiveFrom ? event.time<=from : event.time<from)) continue;
                events.add(event);
            }
        }
        // Simultaneous equipment operations precede throws; IDs give a stable final tie break.
        events.sort(Comparator.comparingDouble(Event::time)
                .thenComparingInt(e -> switch (e.action.type()) {
                    case ATTACH_PROP -> 0; case SWITCH_PROP -> 1; case DETACH_PROP -> 2; default -> 3;
                }).thenComparing(Event::id));
        return events;
    }

    private static int upperBound(List<Event> events, float time) {
        int lo = 0, hi = events.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (events.get(mid).time <= time) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    private static float value(Map<String, Object> p, String key, float fallback) {
        return p.containsKey(key) ? ((Number) p.get(key)).floatValue() : fallback;
    }

    private static Attachment attachment(Map<String, Object> p, String id) {
        String propId = (String) p.get(id);
        String itemPose = p.get("itemPose") instanceof String pose ? pose : null;
        if (itemPose == null) {
            ActorPropSlot slot = ActorPropSlot.MAIN_HAND;
            try {
                if (p.containsKey("slot") || p.containsKey("newSlot"))
                    slot = PropEventParameters.slot(p, p.containsKey("slot") ? "slot" : "newSlot");
            } catch (RuntimeException ignored) {
            }
            itemPose = PropHoldDefaults.forHold(slot, PropRegistry.getInstance().get(propId).orElse(null)).itemPose();
        }
        return new Attachment(propId, value(p, "offsetX", 0), value(p, "offsetY", 0), value(p, "offsetZ", 0),
                value(p, "rotationX", 0), value(p, "rotationY", 0), value(p, "rotationZ", 0),
                value(p, "propScale", 1), itemPose, ActorGripSettings.from(p));
    }
}
