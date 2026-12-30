package com.director.actor.group;

import com.director.actor.ActorGroup;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.prop.PropEventParameters;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.timeline.playback.entity.EntityActionEvent;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

import java.util.*;
import java.util.function.Predicate;

/**
 * Runtime inheritance resolver for {@link ActorGroup#getGroupClips()}.
 *
 * <p>Rules:</p>
 * <ul>
 *   <li><b>Per-channel, per-time-window member override:</b> If a group member's own
 *       {@link ActorTrack} has an active unmuted clip for a channel (LookAt / Animation /
 *       Route / Relation / Prop) at {@code time}, the member's own clip wins; otherwise
 *       the member seamlessly inherits the owning group's clip at {@code time}.</li>
 *   <li><b>Deterministic multi-group shared membership (Phase 2.8-G.3.4):</b> When an actor
 *       belongs to multiple groups, owning groups are ordered deterministically by
 *       {@link ActorGroup#getGroupId()} ascending (independent of collection iteration order
 *       and stable across save/reload). For each un-overridden channel, the first group in
 *       that order with an active unmuted clip for that channel wins; disjoint channels from
 *       different groups compose cleanly.</li>
 * </ul>
 */
public final class ActorGroupClipInheritance {

    private static final ActorGroupController GROUP_CONTROLLER = ActorGroupController.getInstance();

    /**
     * Structured cache key capturing BOTH which groups an actor belongs to (membership identity)
     * and the combined revision of those groups' clips/formations. Prevents collisions when an
     * actor moves between two groups that happen to have the same revision number.
     */
    public record GroupCacheKey(long membershipHash, long clipsRevision) {
        public static final GroupCacheKey NONE = new GroupCacheKey(0L, 0L);
    }

    private ActorGroupClipInheritance() {}

    /**
     * Returns all groups containing {@code actorId} in deterministic {@code groupId} ascending order.
     */
    public static List<ActorGroup> findOwningGroups(ActorRegistry registry, UUID actorId) {
        if (actorId == null) return List.of();
        ActorRegistry reg = registry != null ? registry : ActorRegistryManager.getInstance();
        if (reg == null) return List.of();
        ActorGroup first = null;
        List<ActorGroup> multiple = null;
        for (ActorGroup group : reg.getAllGroups()) {
            if (group != null && group.containsActor(actorId)) {
                if (first == null) {
                    first = group;
                } else {
                    if (multiple == null) {
                        multiple = new ArrayList<>(2);
                        multiple.add(first);
                    }
                    multiple.add(group);
                }
            }
        }
        if (multiple != null) {
            multiple.sort(Comparator.comparing(ActorGroup::getGroupId));
            return multiple;
        }
        return first != null ? List.of(first) : List.of();
    }

    /** Returns the primary (lowest UUID) owning group for {@code actorId}, or {@code null}. */
    public static ActorGroup findOwningGroup(ActorRegistry registry, UUID actorId) {
        List<ActorGroup> groups = findOwningGroups(registry, actorId);
        return groups.isEmpty() ? null : groups.getFirst();
    }

    /**
     * Structured per-actor group cache key (identity + revision).
     * Returns {@link GroupCacheKey#NONE} for independent actors (zero invalidation when any group edits).
     */
    public static GroupCacheKey cacheKeyForActor(ActorRegistry registry, UUID actorId) {
        List<ActorGroup> groups = findOwningGroups(registry, actorId);
        if (groups.isEmpty()) return GroupCacheKey.NONE;
        long idHash = 0x9E3779B97F4A7C15L;
        long revHash = 0xBF58476D1CE4E5B9L;
        for (ActorGroup g : groups) {
            UUID gid = g.getGroupId();
            idHash = mix64(idHash ^ gid.getMostSignificantBits());
            idHash = mix64(idHash ^ gid.getLeastSignificantBits());
            revHash = mix64(revHash ^ g.groupClipsRevision());
        }
        return new GroupCacheKey(idHash, revHash);
    }

    public static GroupCacheKey cacheKeyForActor(UUID actorId) {
        return cacheKeyForActor(null, actorId);
    }

    /**
     * Per-actor group clip revision for precise cache invalidation (0L for independent actors).
     */
    public static long groupRevisionForActor(ActorRegistry registry, UUID actorId) {
        return cacheKeyForActor(registry, actorId).clipsRevision();
    }

    public static long groupRevisionForActor(UUID actorId) {
        return groupRevisionForActor(null, actorId);
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /**
     * Appends inherited group clips at {@code timeSeconds} for channels not overridden by the member's
     * own {@code memberClipsAtTime}. Returns {@code memberClipsAtTime} unchanged (zero allocation) when
     * the actor has no group clips active at {@code timeSeconds}.
     */
    public static List<EntityClip> withInheritedClipsAt(
            ActorTrack track, float timeSeconds, List<EntityClip> memberClipsAtTime) {
        if (track == null || track.getActorId() == null || memberClipsAtTime == null || memberClipsAtTime.isEmpty()) {
            return memberClipsAtTime;
        }
        UUID actorId = track.getActorId();
        List<ActorGroup> groups = findOwningGroups(null, actorId);
        if (groups.isEmpty()) return memberClipsAtTime;

        // Only inherit when the member actually has a live Spawn at timeSeconds.
        boolean hasLiveSpawn = false;
        boolean hasLookAt = false;
        boolean hasAnim = false;
        boolean hasRoute = false;
        boolean hasRelation = false;
        for (EntityClip c : memberClipsAtTime) {
            if (c == null || c.isMuted()) continue;
            switch (c.getClipType()) {
                case SPAWN -> hasLiveSpawn = true;
                case LOOK_AT -> hasLookAt = true;
                case ANIMATION, ACTOR_ACTION, ACTOR_POSE -> hasAnim = true;
                case ACTOR_ROUTE -> hasRoute = true;
                case ACTOR_RELATION -> hasRelation = true;
                default -> {}
            }
        }
        if (!hasLiveSpawn) return memberClipsAtTime;

        List<EntityClip> merged = null;
        for (ActorGroup group : groups) {
            List<EntityClip> groupClips = group.getGroupClips();
            if (groupClips.isEmpty()) continue;

            for (EntityClip gc : groupClips) {
                if (gc == null || gc.isMuted()) continue;
                if (timeSeconds < gc.getStartTime() || timeSeconds > gc.getEndTime()) continue;

                EntityClip effective = null;
                if (gc instanceof EntityLookAtClip look) {
                    if (!hasLookAt && !(look.getMode() == EntityLookAtClip.TargetMode.ENTITY_UUID
                            && actorId.equals(look.getTargetEntityUuid()))) {
                        effective = look;
                        hasLookAt = true;
                    }
                } else if (gc instanceof EntityAnimationClip || gc instanceof ActorActionClip || gc instanceof ActorPoseClip) {
                    if (!hasAnim) {
                        effective = gc;
                        hasAnim = true;
                    }
                } else if (gc instanceof ActorRelationClip rel) {
                    if (!hasRelation && !actorId.equals(rel.getTargetActorId())) {
                        effective = rel;
                        hasRelation = true;
                    }
                } else if (gc instanceof ActorRouteClip route) {
                    if (!hasRoute) {
                        effective = offsetRouteForMember(group, actorId, route);
                        hasRoute = true;
                    }
                }
                if (effective != null) {
                    if (merged == null) {
                        merged = new ArrayList<>(memberClipsAtTime.size() + 2);
                        merged.addAll(memberClipsAtTime);
                    }
                    merged.add(effective);
                }
            }
        }
        return merged != null ? merged : memberClipsAtTime;
    }

    /**
     * Finds the latest completed group-owned {@link ActorRouteClip} within {@code spawn} at or before
     * {@code timeSeconds}, with the member's formation offset applied, or {@code null} if none.
     */
    public static ActorRouteClip findLastCompletedGroupRoute(
            ActorTrack track, float timeSeconds, EntitySpawnClip spawn) {
        if (track == null || track.getActorId() == null || spawn == null) return null;
        UUID actorId = track.getActorId();
        List<ActorGroup> groups = findOwningGroups(null, actorId);
        if (groups.isEmpty()) return null;

        ActorRouteClip best = null;
        ActorGroup bestGroup = null;
        for (ActorGroup group : groups) {
            for (EntityClip gc : group.getGroupClips()) {
                if (!(gc instanceof ActorRouteClip route) || route.isMuted()) continue;
                if (route.getWaypoints().size() < 2) continue;
                if (route.getEndTime() > timeSeconds) continue;
                if (route.getEndTime() < spawn.getStartTime() || route.getStartTime() > spawn.getEndTime()) continue;
                if (best == null || route.getEndTime() > best.getEndTime()) {
                    best = route;
                    bestGroup = group;
                }
            }
        }
        return best != null ? offsetRouteForMember(bestGroup, actorId, best) : null;
    }

    /**
     * Appends inherited group {@link EntityActionClip} events (props/sounds) within {@code [from, to]}
     * whenever the member track does not override the same slot/category at the same time.
     */
    public static void collectInheritedActions(
            ActorTrack track, float from, float to,
            Predicate<EntityActionClip.ActionType> types,
            List<ActorEventSources.Occurrence> out) {
        if (track == null || track.getActorId() == null) return;
        List<ActorGroup> groups = findOwningGroups(null, track.getActorId());
        if (groups.isEmpty()) return;

        // Track (slot / sound) keys already claimed by higher-priority groups at the same timestamp
        Set<String> claimedByHigherGroup = null;
        for (ActorGroup group : groups) {
            List<EntityClip> groupClips = group.getGroupClips();
            if (groupClips.isEmpty()) continue;

            for (EntityClip gc : groupClips) {
                if (!(gc instanceof EntityActionClip action) || action.isMuted()) continue;
                if (!types.test(action.getActionType())) continue;
                float t = action.getStartTime();
                if (t < from || t > to) continue;
                if (!ActorEventSources.present(track, t)) continue;
                if (memberOverridesActionAt(track, action, t)) continue;

                String dedupKey = actionChannelKey(action) + "@" + Math.round(t * 20f);
                if (claimedByHigherGroup == null) claimedByHigherGroup = new HashSet<>();
                if (!claimedByHigherGroup.add(dedupKey)) continue;

                out.add(new ActorEventSources.Occurrence(
                        "grp:" + group.getGroupId() + ":" + action.getId(),
                        t,
                        new EntityActionEvent(action.getActionType(), action.getParams())));
            }
        }
    }

    /**
     * Returns {@code true} if {@code track} has at least one unmuted member-owned clip that overlaps
     * {@code groupClip} in time on the same channel (for UI override badge counts).
     */
    public static boolean isOverriddenByMember(ActorTrack track, EntityClip groupClip) {
        if (track == null || groupClip == null) return false;
        float gs = groupClip.getStartTime();
        float ge = groupClip.getEndTime();
        for (EntityClip mc : track.getClips()) {
            if (mc == null || mc.isMuted() || mc instanceof EntitySpawnClip) continue;
            if (mc.getStartTime() >= ge - 1e-4f || mc.getEndTime() <= gs + 1e-4f) continue;
            if (sameChannel(mc, groupClip)) return true;
        }
        return false;
    }

    private static boolean sameChannel(EntityClip a, EntityClip b) {
        if (a instanceof EntityLookAtClip && b instanceof EntityLookAtClip) return true;
        if (a instanceof ActorRouteClip && b instanceof ActorRouteClip) return true;
        if (a instanceof ActorRelationClip && b instanceof ActorRelationClip) return true;
        if (a instanceof EntityActionClip ea && b instanceof EntityActionClip eb) {
            return actionChannelKey(ea).equals(actionChannelKey(eb));
        }
        return (a instanceof EntityAnimationClip || a instanceof ActorActionClip || a instanceof ActorPoseClip)
                && (b instanceof EntityAnimationClip || b instanceof ActorActionClip || b instanceof ActorPoseClip);
    }

    /**
     * Classifies an {@link EntityActionClip} into an isolated override channel key so prop slots
     * ({@code MAIN_HAND}, {@code OFF_HAND}, {@code HEAD}, {@code BACK}) never collide with each
     * other or with {@code PLAY_SOUND} events.
     */
    private static String actionChannelKey(EntityActionClip action) {
        EntityActionClip.ActionType type = action.getActionType();
        if (PropEventParameters.supports(type)) {
            Map<String, Object> params = action.getParams();
            Object rawSlot = params != null
                    ? (params.containsKey("slot") ? params.get("slot") : params.get("newSlot"))
                    : null;
            String normalizedSlot = rawSlot != null && !rawSlot.toString().isBlank()
                    ? rawSlot.toString().trim().toUpperCase(Locale.ROOT)
                    : "MAIN_HAND";
            return "PROP:" + normalizedSlot;
        }
        return "ACTION:" + (type != null ? type.name() : "UNKNOWN");
    }

    private static boolean memberOverridesActionAt(ActorTrack track, EntityActionClip groupAction, float time) {
        String groupChannel = actionChannelKey(groupAction);
        for (EntityClip mc : track.getClips()) {
            if (!(mc instanceof EntityActionClip memberAction) || memberAction.isMuted()) continue;
            if (Math.abs(memberAction.getStartTime() - time) > 0.05f) continue;
            if (groupChannel.equals(actionChannelKey(memberAction))) {
                return true;
            }
        }
        return false;
    }

    private static ActorRouteClip offsetRouteForMember(ActorGroup group, UUID actorId, ActorRouteClip route) {
        if (route.getWaypoints().isEmpty() || group.size() <= 1) {
            return route;
        }
        Vector3f first = route.getWaypoints().getFirst();
        float yaw = headingYaw(route.getWaypoints());
        // FREE formation has no geometric spread in calculateFormation (all members share center),
        // which would collapse the entire group onto 1 overlapping actor when walking a group route.
        // Fall back to a deterministic LINE (<=4) or GRID (>4) spread using the group's spacing.
        ActorGroup effectiveGroup = group;
        if (group.getFormationType() == ActorGroup.FormationType.FREE) {
            effectiveGroup = new ActorGroup(group.getGroupId(), group.getName());
            effectiveGroup.setFormationType(group.size() > 4
                    ? ActorGroup.FormationType.GRID
                    : ActorGroup.FormationType.LINE);
            effectiveGroup.setFormationSpacing(Math.max(1.0f, group.getFormationSpacing()));
            for (UUID id : group.getActorIds()) {
                effectiveGroup.addActor(id);
            }
        }
        var formations = GROUP_CONTROLLER.calculateFormation(
                effectiveGroup, new Vec3d(first.x, first.y, first.z), yaw);
        Vec3d memberPos = null;
        for (var fp : formations) {
            if (fp.actorId().equals(actorId)) {
                memberPos = fp.position();
                break;
            }
        }
        if (memberPos == null) return route;
        float ox = (float) (memberPos.x - first.x);
        float oy = (float) (memberPos.y - first.y);
        float oz = (float) (memberPos.z - first.z);
        if (Math.abs(ox) < 1e-4f && Math.abs(oy) < 1e-4f && Math.abs(oz) < 1e-4f) {
            return route;
        }
        ActorRouteClip shifted = new ActorRouteClip(route.getId(), route.getName(), route.getStartTime(), route.getEndTime());
        // Intentionally leave sourcePathId null on the transient shifted copy so getWaypoints()
        // returns the formation-offset waypoints rather than the un-offset library path.
        shifted.setSpeed(route.getSpeed());
        shifted.setInterpolationMode(route.getInterpolationMode());
        shifted.setClosed(route.isClosed());
        shifted.setLoopMode(route.getLoopMode());
        shifted.setSmoothTravel(route.isSmoothTravel());
        shifted.setEndpointTurnDuration(route.getEndpointTurnDuration());
        shifted.setEntryTurn(route.getEntryYaw(),route.getEntryTurnSeconds());
        shifted.setAlignRotationToRoute(route.isAlignRotationToRoute());
        shifted.setJumpStart(route.getJumpStart());
        shifted.setJumpDuration(route.getJumpDuration());
        shifted.setJumpHeight(route.getJumpHeight());
        List<Vector3f> pts = new ArrayList<>(route.getWaypoints().size());
        for (Vector3f p : route.getWaypoints()) {
            pts.add(new Vector3f(p.x + ox, p.y + oy, p.z + oz));
        }
        shifted.setWaypoints(pts);
        return shifted;
    }

    private static float headingYaw(List<Vector3f> pts) {
        if (pts.size() >= 2) {
            Vector3f first = pts.getFirst();
            for (int i = 1; i < pts.size(); i++) {
                Vector3f d = new Vector3f(pts.get(i)).sub(first);
                d.y = 0f;
                if (d.lengthSquared() > 1e-4f) {
                    d.normalize();
                    return (float) Math.toDegrees(Math.atan2(-d.x, d.z));
                }
            }
        }
        return 0f;
    }
}
