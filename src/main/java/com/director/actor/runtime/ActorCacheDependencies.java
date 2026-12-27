package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorType;
import com.director.actor.animation.AnimationLibrary;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationMarker;
import com.director.actor.path.ActorPathLibrary;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.prop.PropEventParameters;
import com.director.actor.prop.PropRegistry;
import com.director.actor.rig.skeleton.CustomRigLibrary;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.ActorEventSources;

import java.util.*;
import java.util.function.Function;

/**
 * Phase 2.8-G.2.2: Precise per-track cache dependency extraction and cycle-safe
 * cross-actor transitive invalidation signatures.
 *
 * <p>All cached {@link TrackDeps} instances store only primitive IDs / UUIDs / Strings
 * (zero references to {@link ActorTrack} or {@link EntityClip}) so the thread-local
 * {@link WeakHashMap} never retains GC-eligible tracks.</p>
 */
public final class ActorCacheDependencies {
    private static final long MISSING_TARGET_SENTINEL = 0x517CC1B727220A95L;
    private static final long CYCLE_SENTINEL = 0x9E3779B97F4A7C15L;
    private static final int MAX_CACHED_TRACKS = 512;

    /** Immutable dependency IDs extracted from an ActorTrack (and its owning groups) at a given revision. */
    public record TrackDeps(
            long trackRevision,
            com.director.actor.group.ActorGroupClipInheritance.GroupCacheKey groupKey,
            List<String> animationIds,
            List<UUID> pathIds,
            boolean usesNonUuidPath,
            List<String> directPropIds,
            List<UUID> targetActorIds) {}

    /** Provider for active tracks &amp; appearance stamps of related actors during cross-actor DFS. */
    @FunctionalInterface
    public interface RelatedTrackResolver {
        Collection<ActorTrack> activeTracksFor(UUID actorId);
    }

    private static final ThreadLocal<Map<ActorTrack, TrackDeps>> CACHE =
            ThreadLocal.withInitial(WeakHashMap::new);

    private ActorCacheDependencies() {}

    public static void clearThreadCache() {
        CACHE.get().clear();
    }

    /** Extract (or return cached) dependency IDs for {@code track}. O(1) when track &amp; owning groups are unchanged. */
    public static TrackDeps of(ActorTrack track) {
        if (track == null) {
            return new TrackDeps(0L, com.director.actor.group.ActorGroupClipInheritance.GroupCacheKey.NONE,
                    List.of(), List.of(), false, List.of(), List.of());
        }
        long rev = track.samplingRevision();
        var groupKey = com.director.actor.group.ActorGroupClipInheritance.cacheKeyForActor(track.getActorId());
        var map = CACHE.get();
        TrackDeps cached = map.get(track);
        if (cached != null && cached.trackRevision() == rev && Objects.equals(cached.groupKey(), groupKey)) {
            return cached;
        }
        TrackDeps fresh = scan(track, rev, groupKey);
        if (map.size() >= MAX_CACHED_TRACKS && !map.containsKey(track)) {
            map.remove(map.keySet().iterator().next());
        }
        map.put(track, fresh);
        return fresh;
    }

    private static TrackDeps scan(
            ActorTrack track,
            long rev,
            com.director.actor.group.ActorGroupClipInheritance.GroupCacheKey groupKey) {
        TreeSet<String> animIds = null;
        TreeSet<UUID> pathIds = null;
        boolean usesNonUuidPath = false;
        TreeSet<String> propIds = null;
        TreeSet<UUID> targetActors = null;

        List<EntityClip> allClips = new ArrayList<>(track.getClips());
        if (!com.director.actor.group.ActorGroupClipInheritance.GroupCacheKey.NONE.equals(groupKey)) {
            for (var group : com.director.actor.group.ActorGroupClipInheritance.findOwningGroups(null, track.getActorId())) {
                allClips.addAll(group.getGroupClips());
            }
        }

        for (EntityClip clip : allClips) {
            if (clip == null) continue;
            if (clip instanceof EntityAnimationClip anim) {
                String id = anim.getAnimationId();
                if (id != null && !id.isBlank()) {
                    if (animIds == null) animIds = new TreeSet<>();
                    animIds.add(id);
                }
            } else if (clip instanceof EntitySpawnClip spawn) {
                var p1 = spawn.getPreset();
                if (p1 != null && p1.animationId() != null && !p1.animationId().isBlank()) {
                    if (animIds == null) animIds = new TreeSet<>();
                    animIds.add(p1.animationId());
                }
                var p2 = spawn.getSecondaryPreset();
                if (p2 != null && p2.animationId() != null && !p2.animationId().isBlank()) {
                    if (animIds == null) animIds = new TreeSet<>();
                    animIds.add(p2.animationId());
                }
                var boneAnim = spawn.getBoneAnimation();
                if (boneAnim != null && boneAnim.getAnimationId() != null && !boneAnim.getAnimationId().isBlank()) {
                    if (animIds == null) animIds = new TreeSet<>();
                    animIds.add(boneAnim.getAnimationId());
                }
            } else if (clip instanceof ActorRouteClip route) {
                UUID pid = route.getSourcePathId();
                if (pid != null) {
                    if (pathIds == null) pathIds = new TreeSet<>();
                    pathIds.add(pid);
                }
            } else if (clip instanceof EntityTransformClip transform) {
                if (transform.isFollowPath()) {
                    String raw = transform.getPathId();
                    if (raw != null && !raw.isBlank()) {
                        try {
                            UUID pid = UUID.fromString(raw.trim());
                            if (pathIds == null) pathIds = new TreeSet<>();
                            pathIds.add(pid);
                        } catch (IllegalArgumentException nonUuid) {
                            usesNonUuidPath = true;
                        }
                    }
                }
            } else if (clip instanceof EntityActionClip action) {
                if (PropEventParameters.supports(action.getActionType())) {
                    var params = action.getParams();
                    if (params != null) {
                        propIds = collectPropParam(propIds, params.get("propId"));
                        propIds = collectPropParam(propIds, params.get("newPropId"));
                    }
                }
            } else if (clip instanceof ActorRelationClip relation) {
                UUID target = relation.getTargetActorId();
                if (target != null) {
                    if (targetActors == null) targetActors = new TreeSet<>();
                    targetActors.add(target);
                }
            } else if (clip instanceof EntityLookAtClip lookAt) {
                if (lookAt.getMode() == EntityLookAtClip.TargetMode.ENTITY_UUID
                        && lookAt.getTargetEntityUuid() != null) {
                    if (targetActors == null) targetActors = new TreeSet<>();
                    targetActors.add(lookAt.getTargetEntityUuid());
                }
            }
        }
        return new TrackDeps(
                rev,
                groupKey,
                animIds == null ? List.of() : List.copyOf(animIds),
                pathIds == null ? List.of() : List.copyOf(pathIds),
                usesNonUuidPath,
                propIds == null ? List.of() : List.copyOf(propIds),
                targetActors == null ? List.of() : List.copyOf(targetActors));
    }

    private static TreeSet<String> collectPropParam(TreeSet<String> set, Object value) {
        if (value instanceof String s && !s.isBlank()) {
            if (set == null) set = new TreeSet<>();
            set.add(s.trim());
        }
        return set;
    }

    public static long animationAssetSignature(TrackDeps deps) {
        if (deps.animationIds().isEmpty()) return 0L;
        AnimationAssetLibrary lib = AnimationAssetLibrary.getInstance();
        long h = 17L;
        for (String id : deps.animationIds()) {
            h = mix(h, lib.revisionOf(id));
        }
        return h;
    }

    public static long builtinAnimationSignature(TrackDeps deps) {
        if (deps.animationIds().isEmpty()) return 0L;
        AnimationLibrary lib = AnimationLibrary.getInstance();
        long h = 31L;
        for (String id : deps.animationIds()) {
            h = mix(h, lib.revisionOf(id));
        }
        return h;
    }

    public static long pathSignature(TrackDeps deps) {
        if (deps.usesNonUuidPath()) {
            return ActorPathLibraryManager.getInstance().geometryRevision();
        }
        if (deps.pathIds().isEmpty()) return 0L;
        ActorPathLibrary lib = ActorPathLibraryManager.getInstance();
        long h = 53L;
        for (UUID id : deps.pathIds()) {
            h = mix(h, lib.geometryRevisionOf(id));
        }
        return h;
    }

    public static long propSignature(TrackDeps deps) {
        boolean hasDirect = !deps.directPropIds().isEmpty();
        boolean hasAnims = !deps.animationIds().isEmpty();
        if (!hasDirect && !hasAnims) return 0L;
        PropRegistry props = PropRegistry.getInstance();
        long h = 71L;
        for (String propId : deps.directPropIds()) {
            h = mix(h, props.revisionOf(propId));
        }
        if (hasAnims) {
            AnimationAssetLibrary assets = AnimationAssetLibrary.getInstance();
            for (String animId : deps.animationIds()) {
                AnimationAsset asset = assets.find(animId).orElse(null);
                if (asset == null || asset.markers().isEmpty()) continue;
                for (AnimationMarker marker : asset.markers()) {
                    var action = marker.resolvedAction();
                    if (action == null || !PropEventParameters.supports(action.type())) continue;
                    var params = action.params();
                    if (params == null) continue;
                    if (params.get("propId") instanceof String p && !p.isBlank()) {
                        h = mix(h, props.revisionOf(p));
                    }
                    if (params.get("newPropId") instanceof String p && !p.isBlank()) {
                        h = mix(h, props.revisionOf(p));
                    }
                }
            }
        }
        return h;
    }

    public static long customRigSignature(ActorTrack track, ActorRegistry registry) {
        if (track == null || track.getActorRef() == null) return 0L;
        Actor actor = registry != null
                ? registry.getActor(track.getActorRef().getActorId()).orElse(null)
                : ActorEventSources.resolveActorForSampling(track);
        if (actor == null || actor.getType() != ActorType.CUSTOM) return 0L;
        String rigId = actor.getCustomRigId();
        if (rigId == null || rigId.isBlank()) return 0L;
        return CustomRigLibrary.getInstance().revisionOf(rigId);
    }

    /**
     * Cycle-safe transitive dependency signature across FOLLOW / MIRROR / LOOK_AT / PASS_OBJECT targets.
     * Returns {@code 0L} in O(1) when the track has no cross-actor references.
     */
    public static long relatedActorsSignature(
            ActorTrack track,
            ActorRegistry registry,
            RelatedTrackResolver relatedTracks,
            Function<UUID, Integer> appearanceLookup) {
        TrackDeps deps = of(track);
        if (deps.targetActorIds().isEmpty()) return 0L;
        if (relatedTracks == null) {
            // Safe fallback for unbound standalone callers that did not supply a scene track resolver.
            return ActorTrack.globalSamplingRevision();
        }
        if (deps.targetActorIds().size() == 1) {
            UUID targetId = deps.targetActorIds().get(0);
            UUID selfId = track != null ? track.getActorId() : null;
            if (targetId.equals(selfId)) {
                return mix(mix(113L, targetId.getMostSignificantBits() ^ targetId.getLeastSignificantBits()), CYCLE_SENTINEL);
            }
            Collection<ActorTrack> active = relatedTracks.activeTracksFor(targetId);
            if (active == null || active.isEmpty()) {
                return mix(mix(113L, targetId.getMostSignificantBits() ^ targetId.getLeastSignificantBits()), MISSING_TARGET_SENTINEL);
            }
            // Fast path for single-hop relation with no transitive children: zero HashSet allocation.
            boolean hasNested = false;
            for (ActorTrack targetTrack : active) {
                if (targetTrack != null && targetTrack.isEnabled() && !of(targetTrack).targetActorIds().isEmpty()) {
                    hasNested = true;
                    break;
                }
            }
            if (!hasNested) {
                long h = mix(113L, targetId.getMostSignificantBits() ^ targetId.getLeastSignificantBits());
                int appearance = appearanceLookup != null ? appearanceLookup.apply(targetId) : 0;
                h = mix(h, appearance);
                for (ActorTrack targetTrack : active) {
                    if (targetTrack == null || !targetTrack.isEnabled()) continue;
                    TrackDeps tDeps = of(targetTrack);
                    h = mix(h, targetTrack.samplingRevision());
                    h = mix(h, animationAssetSignature(tDeps));
                    h = mix(h, builtinAnimationSignature(tDeps));
                    h = mix(h, pathSignature(tDeps));
                    h = mix(h, customRigSignature(targetTrack, registry));
                    h = mix(h, ActorEventSources.clockStyle(targetTrack, registry));
                }
                return h;
            }
        }
        Set<UUID> visited = new HashSet<>(4);
        UUID selfId = track != null ? track.getActorId() : null;
        if (selfId != null) visited.add(selfId);
        return traverseRelated(deps.targetActorIds(), registry, relatedTracks, appearanceLookup, visited, 113L);
    }

    private static long traverseRelated(
            List<UUID> targets,
            ActorRegistry registry,
            RelatedTrackResolver relatedTracks,
            Function<UUID, Integer> appearanceLookup,
            Set<UUID> visited,
            long hash) {
        long h = hash;
        for (UUID targetId : targets) {
            h = mix(h, targetId.getMostSignificantBits() ^ targetId.getLeastSignificantBits());
            if (!visited.add(targetId)) {
                h = mix(h, CYCLE_SENTINEL);
                continue;
            }
            Collection<ActorTrack> active = relatedTracks.activeTracksFor(targetId);
            if (active == null || active.isEmpty()) {
                h = mix(h, MISSING_TARGET_SENTINEL);
                continue;
            }
            int appearance = appearanceLookup != null ? appearanceLookup.apply(targetId) : 0;
            h = mix(h, appearance);
            for (ActorTrack targetTrack : active) {
                if (targetTrack == null || !targetTrack.isEnabled()) continue;
                TrackDeps tDeps = of(targetTrack);
                h = mix(h, targetTrack.samplingRevision());
                h = mix(h, animationAssetSignature(tDeps));
                h = mix(h, builtinAnimationSignature(tDeps));
                h = mix(h, pathSignature(tDeps));
                h = mix(h, customRigSignature(targetTrack, registry));
                h = mix(h, ActorEventSources.clockStyle(targetTrack, registry));
                if (!tDeps.targetActorIds().isEmpty()) {
                    h = traverseRelated(tDeps.targetActorIds(), registry, relatedTracks, appearanceLookup, visited, h);
                }
            }
        }
        return h;
    }

    private static long mix(long h, long value) {
        long x = value + 0x9E3779B97F4A7C15L;
        x = (x ^ (x >>> 30)) * 0xBF58476D1CE4E5B9L;
        x = (x ^ (x >>> 27)) * 0x94D049BB133111EBL;
        x = x ^ (x >>> 31);
        return h * 31L + x;
    }
}
