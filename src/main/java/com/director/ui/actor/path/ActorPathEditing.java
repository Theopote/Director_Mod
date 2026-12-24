package com.director.ui.actor.path;

import com.director.actor.ActorRegistryManager;
import com.director.actor.path.*;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.ActorRouteSampler;
import com.director.ui.timeline.commands.*;
import org.joml.Vector3f;
import java.util.*;
// ActorPathGroundProjection is same package

/** Path geometry transactions. Library definitions and route instances are separate targets. */
public final class ActorPathEditing {
    private ActorPathEditing() {}
    public record Geometry(List<Vector3f> points, ActorRouteClip.InterpolationMode mode, boolean closed) {
        public Geometry(List<Vector3f> points, ActorRouteClip.InterpolationMode mode) {
            this(points, mode, false);
        }
        public Geometry {
            if (points == null || mode == null || points.size() < 2 || points.size() > 2048
                    || points.stream().anyMatch(point -> point == null || !point.isFinite()))
                throw new IllegalArgumentException("路径需要 2–2048 个有效锚点");
            points = points.stream().map(Vector3f::new).toList();
            closed = closed && points.size() >= 3;
        }
        public void apply(ActorPathDefinition path) {
            path.setWaypoints(points);
            path.setInterpolationMode(mode);
            path.setClosed(closed);
        }
        public void apply(ActorRouteClip route) {
            route.setWaypoints(points);
            route.setInterpolationMode(mode);
            route.setClosed(closed);
        }
        public boolean matches(List<Vector3f> current, ActorRouteClip.InterpolationMode currentMode) {
            return mode == currentMode && points.equals(current);
        }
        public boolean matches(List<Vector3f> current, ActorRouteClip.InterpolationMode currentMode, boolean currentClosed) {
            return mode == currentMode && closed == (currentClosed && current.size() >= 3) && points.equals(current);
        }
    }

    public static final class Target {
        private final TimelineModel model;
        private final float time;
        private final com.director.ui.actor.edit.ActorGestureContext context;
        private final TimelineTrack owner;
        private final ActorTrack payload;
        private final UUID actorId;
        private final ActorRouteClip route;
        private final ActorPathLibrary library;
        private final ActorPathDefinition path;
        private final Geometry before;
        private final float start, end, speed, jumpStart, jumpDuration, jumpHeight;
        private final float sourceOffset;
        private final Float sourceLength;
        private final ActorRouteClip.LoopMode loop;
        private final boolean align, smoothTravel;
        private final float turnDuration;
        private final long terrainRevision;
        private final Runnable save;

        private Target(TimelineModel model, TimelineTrack owner, ActorRouteClip route,
                       ActorPathLibrary library, ActorPathDefinition path, Runnable save) {
            this.model = Objects.requireNonNull(model); time = model.getCurrentTime();
            context=new com.director.ui.actor.edit.ActorGestureContext(model);
            this.owner = owner; this.route = route; this.library = library; this.path = path; this.save = save;
            payload = owner == null ? null : owner.getActorTrackPayload();
            actorId = payload == null || payload.getActorRef() == null ? null : payload.getActorRef().getActorId();
            before = route == null ? new Geometry(path.getWaypoints(), path.getInterpolationMode(), path.isClosed())
                    : new Geometry(route.getWaypoints(), route.getInterpolationMode(), route.isClosed());
            start = route == null ? 0 : route.getStartTime(); end = route == null ? 0 : route.getEndTime();
            speed = route == null ? 0 : route.getSpeed(); loop = route == null ? null : route.getLoopMode();
            align = route != null && route.isAlignRotationToRoute();
            smoothTravel = route != null && route.isSmoothTravel();
            turnDuration=route==null?0:route.getEndpointTurnDuration();
            jumpStart = route == null ? 0 : route.getJumpStart(); jumpDuration = route == null ? 0 : route.getJumpDuration();
            jumpHeight = route == null ? 0 : route.getJumpHeight(); terrainRevision = route == null ? 0 : route.getTerrainRevision();
            sourceOffset = route == null ? 0 : route.getSourceOffset();
            sourceLength = route == null ? null : route.getStoredSourceLength();
            if (!isCurrent()) throw new IllegalArgumentException("路径当前不可编辑，请重新选择目标");
        }
        public TimelineModel model() { return model; }
        public TimelineTrack owner() { return owner; }
        public ActorPathLibrary library() { return library; }
        public boolean isCurrent() {
            if (!context.isCurrent(model) || model.isPlaying() || model.isScrubbing() || !Float.isFinite(time) || time < 0 || Float.compare(time, model.getCurrentTime()) != 0) return false;
            if (route == null) return library.get(path.getId()) == path && !path.isLocked()
                    && before.matches(path.getWaypoints(), path.getInterpolationMode(), path.isClosed());
            return validOwner(model, owner, payload, actorId) && payload.getClips().contains(route) && !route.isMuted()
                    && route.getTimelineClip() != null && owner.getClips().contains(route.getTimelineClip())
                    && before.matches(route.getWaypoints(), route.getInterpolationMode(), route.isClosed())
                    && start == route.getStartTime() && end == route.getEndTime() && speed == route.getSpeed()
                    && loop == route.getLoopMode() && align == route.isAlignRotationToRoute() && smoothTravel == route.isSmoothTravel() && turnDuration==route.getEndpointTurnDuration()
                    && jumpStart == route.getJumpStart() && jumpDuration == route.getJumpDuration()
                    && jumpHeight == route.getJumpHeight() && terrainRevision == route.getTerrainRevision()
                    && Float.compare(sourceOffset, route.getSourceOffset()) == 0
                    && Objects.equals(sourceLength, route.getStoredSourceLength());
        }
        public boolean commit(List<Vector3f> points, ActorRouteClip.InterpolationMode mode) {
            return commit(points, mode, before.closed());
        }
        public boolean commit(List<Vector3f> points, ActorRouteClip.InterpolationMode mode, boolean closed) {
            if (!isCurrent()) return false;
            Geometry after = new Geometry(points, mode, closed);
            if (before.equals(after)) return true;
            if (route == null) {
                TimelineCommandBridge.execute(new StateChangeCommand(model, "Edit library path",
                        () -> {
                            requirePath(library, path); requireGeometry(path, after);
                            persistGeometry(path, before, after, save);
                            com.director.actor.path.ActorPathBoundGeometry.mirrorLocalFromLibrary(model, path);
                        },
                        () -> {
                            requirePath(library, path); requireGeometry(path, before);
                            persistGeometry(path, after, before, save);
                            com.director.actor.path.ActorPathBoundGeometry.mirrorLocalFromLibrary(model, path);
                        }));
            } else {
                float newEnd = end; // Geometry never changes the authored playback interval.
                rejectOverlap(payload, route, start, newEnd);
                TimelineCommandBridge.execute(new StateChangeCommand(model, "Edit actor route",
                        () -> applyRoute(after, before, newEnd, end), () -> applyRoute(before, after, end, newEnd)));
            }
            return true;
        }
        private void applyRoute(Geometry expected, Geometry next, float expectedEnd, float nextEnd) {
            requireEditing(model);
            if (!validOwner(model, owner, payload, actorId) || !payload.getClips().contains(route)
                    || route.getTimelineClip() == null || !owner.getClips().contains(route.getTimelineClip())
                    || !expected.matches(route.getWaypoints(), route.getInterpolationMode(), route.isClosed())
                    || route.getStartTime() != start || route.getEndTime() != expectedEnd
                    || route.getSpeed() != speed || route.getLoopMode() != loop
                    || route.isAlignRotationToRoute() != align || route.getJumpStart() != jumpStart
                    || route.isSmoothTravel() != smoothTravel || route.getEndpointTurnDuration()!=turnDuration || route.getJumpDuration() != jumpDuration || route.getJumpHeight() != jumpHeight)
                throw new IllegalArgumentException("路线目标或行为已变化，请重新选择");
            rejectOverlap(payload, route, start, nextEnd);
            next.apply(route); route.setTimeRange(start, nextEnd);
        }
    }

    public static Target route(TimelineModel model, TimelineTrack owner, ActorRouteClip route) {
        return new Target(model, owner, Objects.requireNonNull(route), null, null, null);
    }
    public static Target library(TimelineModel model, ActorPathLibrary library, ActorPathDefinition path, Runnable save) {
        return new Target(model, null, null, Objects.requireNonNull(library), Objects.requireNonNull(path), Objects.requireNonNull(save));
    }
    private static void persistGeometry(ActorPathDefinition path, Geometry next, Geometry rollback, Runnable save) {
        next.apply(path);
        try { save.run(); }
        catch (RuntimeException failure) {
            rollback.apply(path);
            try { save.run(); } catch (RuntimeException repair) { failure.addSuppressed(repair); }
            throw failure;
        }
    }
    public static ActorPathDefinition saveNew(TimelineModel model, ActorPathLibrary library,
            List<Vector3f> points, ActorRouteClip.InterpolationMode mode, Runnable save) {
        return saveNew(model, library, library.generateUniqueName("Path"), points, mode, false, save);
    }

    public static ActorPathDefinition saveNew(TimelineModel model, ActorPathLibrary library,
            List<Vector3f> points, ActorRouteClip.InterpolationMode mode, boolean closed, Runnable save) {
        return saveNew(model, library, library.generateUniqueName("Path"), points, mode, closed, save);
    }

    public static ActorPathDefinition saveNew(TimelineModel model, ActorPathLibrary library, String name,
            List<Vector3f> points, ActorRouteClip.InterpolationMode mode, Runnable save) {
        return saveNew(model, library, name, points, mode, false, save);
    }

    public static ActorPathDefinition saveNew(TimelineModel model, ActorPathLibrary library, String name,
            List<Vector3f> points, ActorRouteClip.InterpolationMode mode, boolean closed, Runnable save) {
        requireEditing(model);
        var next = name == null ? "" : name.trim();
        if (next.isEmpty() || !library.isNameAvailable(next, null))
            throw new IllegalArgumentException("路径名称为空或已存在");
        Geometry geometry = new Geometry(points, mode, closed);
        var path = new ActorPathDefinition(next);
        geometry.apply(path);
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Save actor path", () -> {
            if (library.get(path.getId()) != path) throw new IllegalArgumentException("路径资源已被替换");
            requireGeometry(path, geometry);
            library.remove(path.getId());
            try { save.run(); } catch (RuntimeException failure) { library.add(path); throw failure; }
        }, () -> {
            if (library.get(path.getId()) != null) throw new IllegalArgumentException("路径 ID 已存在");
            if (!library.isNameAvailable(path.getName(), null)) throw new IllegalArgumentException("路径名称已存在");
            library.add(path);
            try { save.run(); } catch (RuntimeException failure) { library.remove(path.getId()); throw failure; }
        }));
        return path;
    }
    public static void rename(TimelineModel model, ActorPathLibrary library, ActorPathDefinition path, String name, Runnable save) {
        requireEditing(model); requirePath(library, path);
        if (path.isLocked()) throw new IllegalArgumentException("路径已锁定");
        var next = name == null ? "" : name.trim(); var old = path.getName();
        if (next.isEmpty() || !library.isNameAvailable(next, path.getId())) throw new IllegalArgumentException("路径名称为空或已存在");
        if (old.equals(next)) return;
        libraryChange(model, library, path, "Rename actor path", () -> renameChecked(library, path, old),
                () -> renameChecked(library, path, next), save);
    }
    private static void renameChecked(ActorPathLibrary library, ActorPathDefinition path, String name) {
        if (!library.isNameAvailable(name, path.getId())) throw new IllegalArgumentException("路径名称已存在");
        path.setName(name);
    }
    public static void setLocked(TimelineModel model, ActorPathLibrary library, ActorPathDefinition path, boolean value, Runnable save) {
        requireEditing(model); requirePath(library, path); boolean old = path.isLocked();
        if (old == value) return;
        libraryChange(model, library, path, "Lock actor path", () -> path.setLocked(old), () -> path.setLocked(value), save);
    }
    public static void setVisible(TimelineModel model, ActorPathLibrary library, ActorPathDefinition path, boolean value, Runnable save) {
        requireEditing(model); requirePath(library, path); boolean old = path.isVisible();
        if (old == value) return;
        libraryChange(model, library, path, "Show actor path", () -> path.setVisible(old), () -> path.setVisible(value), save);
    }
    public static void remove(TimelineModel model, ActorPathLibrary library, ActorPathDefinition path, Runnable save) {
        requireEditing(model); requirePath(library, path);
        requireDeletable(model, library, path);
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Delete actor path", () -> {
            if (library.get(path.getId()) != null || !library.isNameAvailable(path.getName(), null))
                throw new IllegalArgumentException("路径恢复位置已被其他资源占用");
            library.add(path);
            try { save.run(); } catch (RuntimeException failure) { library.remove(path.getId()); throw failure; }
        }, () -> {
            // Re-validate on every execute/redo so a later route binding cannot leave a dangling id.
            requireDeletable(model, library, path);
            library.remove(path.getId());
            try { save.run(); } catch (RuntimeException failure) { library.add(path); throw failure; }
        }));
    }

    private static void requireDeletable(TimelineModel model, ActorPathLibrary library, ActorPathDefinition path) {
        requirePath(library, path);
        if (path.isLocked()) throw new IllegalArgumentException("路径已锁定");
        if (com.director.actor.query.ActorPathReferences.referenceCount(model, path.getId()) > 0) {
            throw new IllegalArgumentException("路径仍被时间线引用，请先解除片段中的路径绑定");
        }
    }
    private static void libraryChange(TimelineModel model, ActorPathLibrary library, ActorPathDefinition path,
            String description, Runnable before, Runnable after, Runnable save) {
        TimelineCommandBridge.execute(new StateChangeCommand(model, description,
                () -> { requirePath(library, path); changeAndSave(before, after, save); },
                () -> { requirePath(library, path); changeAndSave(after, before, save); }));
    }
    private static void changeAndSave(Runnable next, Runnable rollback, Runnable save) {
        next.run();
        try { save.run(); }
        catch (RuntimeException failure) { rollback.run(); throw failure; }
    }
    private static void requirePath(ActorPathLibrary library, ActorPathDefinition path) {
        if (path == null || library.get(path.getId()) != path) throw new IllegalArgumentException("路径资源已删除或替换");
    }
    private static void requireGeometry(ActorPathDefinition path, Geometry expected) {
        if (!expected.matches(path.getWaypoints(), path.getInterpolationMode(), path.isClosed())) throw new IllegalArgumentException("路径几何已变化");
    }
    public static EntityTimelineClip attach(TimelineModel model, TimelineTrack owner, List<Vector3f> points,
            ActorRouteClip.InterpolationMode mode, String name) {
        return attach(model, owner, points, mode, name, null, false);
    }
    public static EntityTimelineClip attach(TimelineModel model, TimelineTrack owner, List<Vector3f> points,
            ActorRouteClip.InterpolationMode mode, String name, UUID sourcePathId) {
        return attach(model, owner, points, mode, name, sourcePathId, false);
    }
    public static EntityTimelineClip attach(TimelineModel model, TimelineTrack owner, List<Vector3f> points,
            ActorRouteClip.InterpolationMode mode, String name, UUID sourcePathId, boolean closed) {
        requireEditing(model);
        var payload = owner == null ? null : owner.getActorTrackPayload();
        UUID actorId = payload == null || payload.getActorRef() == null ? null : payload.getActorRef().getActorId();
        if (!validOwner(model, owner, payload, actorId)) throw new IllegalArgumentException("请先选择可编辑的演员轨道");
        Geometry geometry = new Geometry(points, mode, closed);
        float desiredDuration = duration(geometry, 2);
        float start = model.getCurrentTime();
        float end = start + desiredDuration;
        // 约束在所属演员出场片段（EntitySpawnClip）范围内，防止路径片段左右冒出导致超出部分不可见
        EntitySpawnClip anchorSpawn = findSpawnForRouteAttach(payload, start);
        if (anchorSpawn != null) {
            float spawnStart = anchorSpawn.getStartTime();
            float spawnEnd = anchorSpawn.getEndTime();
            if (spawnEnd - spawnStart > 1.0e-4f) {
                start = Math.clamp(start, spawnStart, spawnEnd);
                if (spawnEnd - start < 0.1f) {
                    start = Math.max(spawnStart, spawnEnd - Math.min(desiredDuration, spawnEnd - spawnStart));
                }
                end = Math.min(spawnEnd, start + desiredDuration);
                if (end <= start) {
                    start = spawnStart;
                    end = spawnEnd;
                }
            }
        }
        final float finalStart = start;
        final float finalEnd = end;
        rejectOverlap(payload, null, finalStart, finalEnd);
        var route = new ActorRouteClip(name, finalStart, finalEnd); geometry.apply(route); route.setSourcePathId(sourcePathId);
        route.setSpeed(2); route.setLoopMode(ActorRouteClip.LoopMode.ONCE); route.setAlignRotationToRoute(true);
        var wrapper = new EntityTimelineClip(route, payload.getColorRgba());
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Apply actor path", () -> {
            if (owner.getActorTrackPayload() != payload || !payload.getClips().contains(route)
                    || !owner.getClips().contains(wrapper)) throw new IllegalArgumentException("路线绑定已变化");
            owner.removeClip(wrapper); payload.removeClip(route.getId());
        }, () -> {
            requireEditing(model);
            if (!validOwner(model, owner, payload, actorId) || payload.getClips().contains(route) || owner.getClips().contains(wrapper))
                throw new IllegalArgumentException("路线目标已变化");
            rejectOverlap(payload, null, finalStart, finalEnd);
            payload.addClip(route);
            try { if (!owner.addClip(wrapper)) throw new IllegalStateException("无法添加路线片段"); }
            catch (RuntimeException failure) { owner.removeClip(wrapper); payload.removeClip(route.getId()); throw failure; }
        }));
        com.director.ui.timeline.render.TimelineRenderer.requestActorRowExpand(owner);
        return wrapper;
    }
    public static void switchPath(TimelineModel model, TimelineTrack owner, ActorRouteClip route, ActorPathDefinition path) {
        requireEditing(model);
        var payload = owner == null ? null : owner.getActorTrackPayload();
        var actorId = payload == null || payload.getActorRef() == null ? null : payload.getActorRef().getActorId();
        if (!validOwner(model, owner, payload, actorId) || route == null || route.isMuted()
                || !payload.getClips().contains(route) || route.getTimelineClip() == null
                || !owner.getClips().contains(route.getTimelineClip()) || path == null
                || ActorPathLibraryManager.getPath(path.getId()) != path) throw new IllegalArgumentException("路径切换目标不可编辑");
        var after = new Geometry(path.getWaypoints(), path.getInterpolationMode(), path.isClosed());
        UUID beforeId = route.getSourcePathId();
        if (path.getId().equals(beforeId)) return;
        var before = new Geometry(route.getWaypoints(), route.getInterpolationMode(), route.isClosed());
        String beforeName = route.getName();
        String afterName = path.getName();
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Switch actor path", () -> {
            if (owner.getActorTrackPayload() != payload || !payload.getClips().contains(route)
                    || !Objects.equals(route.getSourcePathId(), path.getId())) throw new IllegalArgumentException("路径绑定已变化");
            before.apply(route); route.setSourcePathId(beforeId); route.setName(beforeName);
        }, () -> {
            if (owner.getActorTrackPayload() != payload || !payload.getClips().contains(route)
                    || !Objects.equals(route.getSourcePathId(), beforeId)
                    || ActorPathLibraryManager.getPath(path.getId()) != path) throw new IllegalArgumentException("路径绑定已变化");
            after.apply(route); route.setSourcePathId(path.getId()); route.setName(afterName);
        }));
        com.director.ui.timeline.render.TimelineRenderer.requestActorRowExpand(owner);
    }

    /**
     * Bake the currently effective path geometry into the route clip and clear {@code sourcePathId}.
     * Other clips that still reference the library path are unchanged.
     * After success, if the path tool was editing that library path, rebind it to this independent clip.
     */
    public static void makeIndependent(TimelineModel model, TimelineTrack owner, ActorRouteClip route) {
        requireEditing(model);
        var payload = owner == null ? null : owner.getActorTrackPayload();
        var actorId = payload == null || payload.getActorRef() == null ? null : payload.getActorRef().getActorId();
        if (!validOwner(model, owner, payload, actorId) || route == null || route.isMuted()
                || !payload.getClips().contains(route) || route.getTimelineClip() == null
                || !owner.getClips().contains(route.getTimelineClip()))
            throw new IllegalArgumentException("路线目标不可编辑");
        UUID linkedId = route.getSourcePathId();
        if (linkedId == null) return;
        var baked = new Geometry(route.getWaypoints(), route.getInterpolationMode(), route.isClosed());
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Make actor route independent", () -> {
            if (owner.getActorTrackPayload() != payload || !payload.getClips().contains(route)
                    || route.getSourcePathId() != null) throw new IllegalArgumentException("路径绑定已变化");
            // Library gone → keep independent bake; do not resurrect a missing reference.
            if (ActorPathLibraryManager.getPath(linkedId) == null) return;
            route.setSourcePathId(linkedId);
        }, () -> {
            if (owner.getActorTrackPayload() != payload || !payload.getClips().contains(route)
                    || !Objects.equals(route.getSourcePathId(), linkedId))
                throw new IllegalArgumentException("路径绑定已变化");
            baked.apply(route);
            route.setSourcePathId(null);
        }));
        ActorRouteMotionParams.invalidateLengthCache();
        rebindPathToolAfterMakeIndependent(route, linkedId);
    }

    /**
     * If the path tool is still bound to the former shared library path (or this clip),
     * switch it to independent route-clip editing so anchor edits no longer mutate the library.
     */
    public static void rebindPathToolAfterMakeIndependent(ActorRouteClip route, UUID previousLibraryId) {
        if (route == null) return;
        try {
            var controller = ActorPathController.getInstance();
            if (!controller.isActive()) return;
            boolean wasLibrary = previousLibraryId != null
                    && previousLibraryId.equals(controller.getEditingLibraryPathId());
            boolean wasThisClip = controller.getEditingClip() == route;
            if (wasLibrary || wasThisClip) controller.loadRouteClipForEditing(route);
        } catch (Throwable ignored) {
            // Tool rebind is best-effort; independence itself already committed.
        }
    }

    /**
     * Project {@code source} onto standable ground and save a <strong>new</strong> library path.
     * Original geometry is unchanged. Uses LINEAR interpolation so the baked surface is preserved.
     */
    public static GroundProjectResult projectToGround(TimelineModel model, ActorPathLibrary library,
            ActorPathDefinition source, GroundRoute.Terrain terrain, Runnable save) {
        requireEditing(model);
        requirePath(library, source);
        if (source.getWaypoints().size() < 2) throw new IllegalArgumentException("路径至少需要两个锚点");
        var projected = ActorPathGroundProjection.project(
                source.getWaypoints(), source.getInterpolationMode(), source.isClosed(), terrain);
        if (!projected.valid())
            throw new IllegalArgumentException(projected.warning().isEmpty()
                    ? "无法投影到可站立地面" : projected.warning());
        String base = source.getName() + " (ground)";
        String candidate = base;
        for (int suffix = 2; !library.isNameAvailable(candidate, null); suffix++)
            candidate = base + " " + suffix;
        ActorPathDefinition created = saveNew(model, library, candidate, projected.waypoints(),
                ActorRouteClip.InterpolationMode.LINEAR, source.isClosed(), save);
        return new GroundProjectResult(created, projected.warning(), projected.truncated());
    }

    public record GroundProjectResult(ActorPathDefinition path, String warning, boolean truncated) {}

    /** Undoable library duplicate (geometry + visibility; not locked). */
    public static ActorPathDefinition duplicate(TimelineModel model, ActorPathLibrary library,
            ActorPathDefinition source, String name, Runnable save) {
        requireEditing(model);
        requirePath(library, source);
        var next = name == null ? "" : name.trim();
        if (next.isEmpty() || !library.isNameAvailable(next, null))
            throw new IllegalArgumentException("路径名称为空或已存在");
        Geometry geometry = new Geometry(source.getWaypoints(), source.getInterpolationMode(), source.isClosed());
        var path = new ActorPathDefinition(next);
        geometry.apply(path);
        path.setVisible(source.isVisible());
        TimelineCommandBridge.execute(new StateChangeCommand(model, "Duplicate actor path", () -> {
            if (library.get(path.getId()) != path) throw new IllegalArgumentException("路径资源已被替换");
            requireGeometry(path, geometry);
            library.remove(path.getId());
            try { save.run(); } catch (RuntimeException failure) { library.add(path); throw failure; }
        }, () -> {
            if (library.get(path.getId()) != null) throw new IllegalArgumentException("路径 ID 已存在");
            if (!library.isNameAvailable(path.getName(), null)) throw new IllegalArgumentException("路径名称已存在");
            library.add(path);
            try { save.run(); } catch (RuntimeException failure) { library.remove(path.getId()); throw failure; }
        }));
        return path;
    }
    static boolean validOwner(TimelineModel model, TimelineTrack owner, ActorTrack payload, UUID actorId) {
        return owner != null && payload != null && actorId != null && model.getAllTracks().contains(owner)
                && owner.getType() == TrackType.ACTOR && !owner.isLocked() && !owner.isMuted()
                && owner.getActorTrackPayload() == payload && payload.getActorRef() != null
                && actorId.equals(payload.getActorRef().getActorId())
                && ActorRegistryManager.getInstance().getActor(actorId).isPresent();
    }
    static void requireEditing(TimelineModel model) {
        if (model == null || model.isPlaying() || model.isScrubbing() || !Float.isFinite(model.getCurrentTime()) || model.getCurrentTime() < 0)
            throw new IllegalArgumentException("请先暂停时间线再编辑路径");
    }
    private static EntitySpawnClip findSpawnForRouteAttach(ActorTrack payload, float currentTime) {
        EntitySpawnClip covering = payload.findSpawnClipAt(currentTime);
        if (covering != null) return covering;
        EntitySpawnClip nearest = null;
        float bestDist = Float.POSITIVE_INFINITY;
        for (EntityClip clip : payload.getClips()) {
            if (!(clip instanceof EntitySpawnClip spawn) || spawn.isMuted()) continue;
            float dist = currentTime < spawn.getStartTime()
                    ? spawn.getStartTime() - currentTime
                    : currentTime > spawn.getEndTime() ? currentTime - spawn.getEndTime() : 0f;
            if (dist < bestDist) {
                bestDist = dist;
                nearest = spawn;
            }
        }
        return nearest;
    }

    private static float duration(Geometry geometry, float speed) {
        float duration = Math.max(.1f, ActorRouteSampler.computeCurveLength(geometry.points, geometry.mode, geometry.closed) / Math.max(.05f, speed));
        if (!Float.isFinite(duration)) throw new IllegalArgumentException("路径长度超出有效范围");
        return duration;
    }
    static void rejectOverlap(ActorTrack payload, ActorRouteClip excluded, float start, float end) {
        if (!Float.isFinite(end)) throw new IllegalArgumentException("路径时间范围无效");
        for (var clip : payload.getClips()) if (clip != excluded && !clip.isMuted()
                && com.director.timeline.layout.TimelineClipLayoutResolver.actorRangesConflict(
                        com.director.timeline.model.entity.EntityClipType.ACTOR_ROUTE, clip.getClipType())
                && clip.getEndTime() > start && clip.getStartTime() < end)
            throw new IllegalArgumentException("路线与已有移动片段重叠，请调整播放头或片段时间");
    }
}
