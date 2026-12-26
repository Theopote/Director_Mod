package com.director.actor.prop;

import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.EntityActionEvent;
import net.minecraft.util.math.Vec3d;
import java.util.*;
import com.director.actor.runtime.ActorDiagnosticReason;
import java.util.function.Function;

/** Pure replay of prop state. Events occur once at clip/marker time, independent of render history. */
public final class ActorPropTimelineSampler {
    public record Attachment(String propId, float x, float y, float z, float rx, float ry, float rz, float scale, String itemPose,ActorGripSettings grip) {
        public Attachment(String propId,float x,float y,float z,float rx,float ry,float rz,float scale,String itemPose) {
            this(propId,x,y,z,rx,ry,rz,scale,itemPose,ActorGripSettings.DEFAULT);
        }
        public Attachment(String propId,float x,float y,float z,float rx,float ry,float rz) {
            this(propId,x,y,z,rx,ry,rz,1,"FIXED");
        }
        public RuntimeProp create(ActorPropSlot slot) {
            var prop = new RuntimeProp(PropRegistry.getInstance().get(propId).orElseThrow(),slot);
            prop.setLocalOffset(x,y,z); prop.setLocalRotation(rx,ry,rz);
            prop.setVisualScale(scale); prop.setItemPose(itemPose); prop.setGripEnabled(grip.enabled()); return prop;
        }
    }
    public record Flight(String id, ActorPropSlot slot, Attachment attachment, Vec3d position, org.joml.Matrix4f transform) {
        public Flight { transform = new org.joml.Matrix4f(transform); }
        @Override public org.joml.Matrix4f transform() { return new org.joml.Matrix4f(transform); }
    }
    public record Snapshot(Map<ActorPropSlot,Attachment> held, List<Flight> flights) {}
    private record Event(String id, float time, EntityActionEvent action) {}
    private record Epoch(long clips, long assets, long builtins, long props, long paths, int style) {}
    private static final class CompiledEvents {
        final Epoch epoch;
        final float compiledTo;
        final List<Event> events;
        final Replay replay;
        CompiledEvents(Epoch epoch, float compiledTo, List<Event> events, Replay replay) {
            this.epoch = epoch; this.compiledTo = compiledTo; this.events = events; this.replay = replay;
        }
    }
    private static final ThreadLocal<Map<ActorTrack,CompiledEvents>> CACHE =
            ThreadLocal.withInitial(WeakHashMap::new);
    private ActorPropTimelineSampler() {}
    @FunctionalInterface public interface LaunchOrigin {
        Vec3d resolve(float time, ActorPropSlot slot, Attachment attachment);
    }
    public static Snapshot sample(ActorTrack track, float time, Function<Float,Vec3d> actorPosition) {
        return sampleSockets(track,time,(at,slot,attachment) -> {
            var origin=actorPosition.apply(at);
            return origin==null?null:origin.add(attachment.x,attachment.y,attachment.z);
        });
    }
    @FunctionalInterface public interface LaunchTransform {
        org.joml.Matrix4f resolve(float time, ActorPropSlot slot, Attachment attachment);
    }
    public static Snapshot sampleSockets(ActorTrack track, float time, LaunchOrigin launchOrigin) {
        return sampleTransforms(track,time,(at,slot,attachment) -> {
            var origin=launchOrigin.resolve(at,slot,attachment);
            return origin==null?null:new org.joml.Matrix4f().translate((float)origin.x,(float)origin.y,(float)origin.z)
                    .rotateXYZ((float)Math.toRadians(attachment.rx),(float)Math.toRadians(attachment.ry),(float)Math.toRadians(attachment.rz));
        });
    }
    public static Snapshot sampleTransforms(ActorTrack track, float time, LaunchTransform launchTransform) {
        return sampleTransforms(track,time,launchTransform,(at,reason)->{});
    }
    public static Map<ActorPropSlot,Attachment> heldAt(ActorTrack track,float time) {
        return heldAt(track,time,false);
    }
    /** Independent cursor for launch-time constraints; never rewind the current replay. */
    public static Map<ActorPropSlot,Attachment> historicalHeldAt(ActorTrack track,float time) {
        return heldAt(track,time,true);
    }
    private static Map<ActorPropSlot,Attachment> heldAt(ActorTrack track,float time,boolean historical) {
        if(!Float.isFinite(time) || time<0) return Map.of();
        // Off-stage: no held props. Presence-window scoping prevents Spawn A attach leaking into Spawn B.
        if (!com.director.timeline.playback.entity.ActorEventSources.present(track, time)) return Map.of();
        var metrics = com.director.actor.runtime.ActorPerformanceMetrics.get();
        long t0 = metrics.isEnabled() ? System.nanoTime() : 0L;
        var compiled=eventsUpTo(track,time);if(compiled==null) return Map.of();
        var scoped = eventsInCurrentPresence(track, time, compiled.events);
        // Never reuse the cached forward replay for scoped windows — prior-spawn state must not carry over.
        var replay = new Replay();
        replay.advance(scoped, time);
        if (t0 != 0L) {
            metrics.propHistoryRebuildCount.incrementAndGet();
            metrics.propHistoryRebuildNanos.addAndGet(System.nanoTime() - t0);
            metrics.propEventsReplayedCount.addAndGet(replay.cursor);
        }
        return Collections.unmodifiableMap(new EnumMap<>(replay.held));
    }
    public static Snapshot sampleTransforms(ActorTrack track, float time, LaunchTransform launchTransform,
            java.util.function.BiConsumer<Float,ActorDiagnosticReason> diagnostic) {
        if (!Float.isFinite(time) || time < 0) return new Snapshot(Map.of(),List.of());
        if (!com.director.timeline.playback.entity.ActorEventSources.present(track, time))
            return new Snapshot(Map.of(),List.of());
        var metrics = com.director.actor.runtime.ActorPerformanceMetrics.get();
        long t0 = metrics.isEnabled() ? System.nanoTime() : 0L;
        var compiled = eventsUpTo(track, time);
        if (compiled == null) return new Snapshot(Map.of(),List.of());
        var scoped = eventsInCurrentPresence(track, time, compiled.events);
        var state = new Replay();
        state.advance(scoped, time);
        if (t0 != 0L) {
            metrics.propHistoryRebuildCount.incrementAndGet();
            metrics.propHistoryRebuildNanos.addAndGet(System.nanoTime() - t0);
            metrics.propEventsReplayedCount.addAndGet(state.cursor);
        }
        var held=Collections.unmodifiableMap(new EnumMap<>(state.held));
        for (var issue : state.issues) diagnostic.accept(issue.time(),issue.reason());
        var flights = new ArrayList<Flight>();
        for (var thrown : List.copyOf(state.thrown)) {
            var event = thrown.event(); var attachment = thrown.attachment(); var slot = thrown.slot();
            var params = event.action.params();
            float duration=value(params,"flightTime",1), age=time-event.time;
            if (age>=duration) continue;
            var launch=launchTransform.resolve(event.time,slot,attachment);
            if (launch==null || !launch.isFinite()) { diagnostic.accept(event.time,ActorDiagnosticReason.PROP_LAUNCH); continue; }
            var start=launch.getTranslation(new org.joml.Vector3f());
            Vec3d origin=new Vec3d(start.x,start.y,start.z);
            var target=new Vec3d(PropEventParameters.number(params,"targetX"),PropEventParameters.number(params,"targetY"),PropEventParameters.number(params,"targetZ"));
            double progress=age/duration;
            var position=origin.lerp(target,progress).add(0,Math.sin(progress*Math.PI)*value(params,"arcHeight",1.5f),0);
            var transform=new org.joml.Matrix4f(launch).setTranslation((float)position.x,(float)position.y,(float)position.z);
            flights.add(new Flight(event.id,slot,attachment,position,transform));
        }
        return new Snapshot(held,List.copyOf(flights));
    }
    /**
     * Prop ownership is scoped to the Spawn that owns each event's time
     * ({@link ActorTrack#findSpawnClipAt(float)}), not a closed wall-clock window alone.
     * Shared boundaries therefore belong to the later Spawn (same as presence); an event at the
     * shared instant does not leak into the earlier appearance's Replay.
     */
    private static List<Event> eventsInCurrentPresence(ActorTrack track, float time, List<Event> events) {
        if (events == null || events.isEmpty()) return List.of();
        var spawn = track.findSpawnClipAt(time);
        if (spawn == null) {
            // Unbound / no spawn clip: keep absolute timeline semantics for asset preview.
            return events;
        }
        var scoped = new ArrayList<Event>(events.size());
        for (var event : events) {
            if (track.findSpawnClipAt(event.time) == spawn) scoped.add(event);
        }
        return List.copyOf(scoped);
    }
    private record Thrown(Event event, ActorPropSlot slot, Attachment attachment) {}
    private record Issue(float time, ActorDiagnosticReason reason) {}
    /** Forward playback applies only new events. Rewinds rebuild deterministic state without visual side effects. */
    private static final class Replay {
        int cursor;
        float time = -1;
        final EnumMap<ActorPropSlot,Attachment> held = new EnumMap<>(ActorPropSlot.class);
        final List<Thrown> thrown = new ArrayList<>();
        final List<Issue> issues = new ArrayList<>();
        void advance(List<Event> events, float at) {
            if (at < time) { cursor=0; held.clear(); thrown.clear(); issues.clear(); }
            time = at;
            int end = upperBound(events, at);
            while (cursor < end) {
                var event = events.get(cursor++); var params = event.action.params(); var type = event.action.type();
                try { PropEventParameters.validate(type,params); }
                catch (IllegalArgumentException | NullPointerException malformed) {
                    issues.add(new Issue(event.time,ActorDiagnosticReason.PROP_PARAMETERS)); continue;
                }
                switch(type) {
                    case ATTACH_PROP -> held.put(PropEventParameters.slot(params,"slot"),attachment(params,"propId"));
                    case DETACH_PROP -> held.remove(PropEventParameters.slot(params,"slot"));
                    case SWITCH_PROP -> {
                        if (params.containsKey("oldSlot")) held.remove(PropEventParameters.slot(params,"oldSlot"));
                        held.put(PropEventParameters.slot(params,"newSlot"),attachment(params,"newPropId"));
                    }
                    case THROW_PROP -> {
                        var slot = PropEventParameters.slot(params,"slot"); var attachment = held.remove(slot);
                        if (attachment == null) issues.add(new Issue(event.time,ActorDiagnosticReason.PROP_EMPTY_SLOT));
                        else thrown.add(new Thrown(event,slot,attachment));
                    }
                    default -> {}
                }
            }
            thrown.removeIf(value -> at-value.event.time >= value(value.event.action.params(),"flightTime",1));
        }
    }
    private static CompiledEvents eventsUpTo(ActorTrack track, float time) {
        if (track == null || !track.isEnabled()) return null;
        var epoch = new Epoch(track.samplingRevision(),
                com.director.actor.animation.asset.AnimationAssetLibrary.getInstance().revision(),
                com.director.actor.animation.AnimationLibrary.getInstance().revision(), PropRegistry.getInstance().revision(),
                com.director.actor.path.ActorPathLibraryManager.getInstance().geometryRevision(),
                com.director.timeline.playback.entity.ActorEventSources.clockStyle(track));
        var cache = CACHE.get();
        var cached = cache.get(track);
        if (cached != null && cached.epoch.equals(epoch) && time <= cached.compiledTo) return cached;
        // Compile a short look-ahead window, rather than rebuilding history on every render frame.
        float horizon = (float)Math.min(Float.MAX_VALUE, (Math.floor((double)time / 5) + 1) * 5);
        var events = compileEvents(track, horizon);
        var metrics = com.director.actor.runtime.ActorPerformanceMetrics.get();
        if (metrics.isEnabled()) metrics.propEventsCompiledCount.addAndGet(events.size());
        if (cache.size() >= 256 && !cache.containsKey(track)) cache.remove(cache.keySet().iterator().next());
        var compiled = new CompiledEvents(epoch, horizon, events,
                cached != null && cached.epoch.equals(epoch) && events.size() >= cached.events.size()
                        && events.subList(0,cached.events.size()).equals(cached.events) ? cached.replay : new Replay());
        cache.put(track, compiled);
        return compiled;
    }
    private static List<Event> compileEvents(ActorTrack track, float time) {
        var events = new ArrayList<Event>();
        for (var occurrence : com.director.timeline.playback.entity.ActorEventSources.collect(
                track, 0, time, PropEventParameters::supports, true))
            events.add(new Event(occurrence.id(), occurrence.time(), occurrence.action()));
        // Simultaneous equipment operations precede throws; IDs give a stable final tie break.
        events.sort(Comparator.comparingDouble(Event::time)
                .thenComparingInt(e -> switch(e.action.type()) {
                    case ATTACH_PROP -> 0; case SWITCH_PROP -> 1; case DETACH_PROP -> 2; default -> 3;
                }).thenComparing(Event::id));
        return List.copyOf(events);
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
    private static float value(Map<String,Object> p,String key,float fallback) {
        return p.containsKey(key)?((Number)p.get(key)).floatValue():fallback;
    }
    private static Attachment attachment(Map<String,Object> p,String id) {
        String propId = (String) p.get(id);
        // Numeric offsets stay 0 unless authored — socket bones already place near the hand.
        // itemPose falls back to hold defaults so tools render in HAND without forcing offsets.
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
