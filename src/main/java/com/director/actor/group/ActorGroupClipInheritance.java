package com.director.actor.group;

import com.director.actor.ActorGroup;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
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
 * <p>Rule: <b>Per-channel, per-time-window member override</b>.
 * If a group member's own {@link ActorTrack} has an active unmuted clip for a channel
 * (LookAt / Animation / Route / Relation / Prop) at {@code time}, the member's own clip wins;
 * otherwise the member seamlessly inherits the owning group's clip at {@code time}.</p>
 */
public final class ActorGroupClipInheritance {

    private static final ActorGroupController GROUP_CONTROLLER = ActorGroupController.getInstance();

    private ActorGroupClipInheritance() {}

    public static ActorGroup findOwningGroup(ActorRegistry registry, UUID actorId) {
        if (actorId == null) return null;
        ActorRegistry reg = registry != null ? registry : ActorRegistryManager.getInstance();
        if (reg == null) return null;
        for (ActorGroup group : reg.getAllGroups()) {
            if (group != null && group.containsActor(actorId)) {
                return group;
            }
        }
        return null;
    }

    /**
     * Per-actor group clip revision for precise cache invalidation (0L for independent actors).
     * Editing Group A's sub-clips only changes this revision for members of Group A.
     */
    public static long groupRevisionForActor(ActorRegistry registry, UUID actorId) {
        ActorGroup group = findOwningGroup(registry, actorId);
        return group == null ? 0L : group.groupClipsRevision();
    }

    public static long groupRevisionForActor(UUID actorId) {
        return groupRevisionForActor(null, actorId);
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
        ActorGroup group = findOwningGroup(null, actorId);
        if (group == null) return memberClipsAtTime;
        List<EntityClip> groupClips = group.getGroupClips();
        if (groupClips.isEmpty()) return memberClipsAtTime;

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
        for (EntityClip gc : groupClips) {
            if (gc == null || gc.isMuted()) continue;
            if (timeSeconds < gc.getStartTime() || timeSeconds > gc.getEndTime()) continue;

            EntityClip effective = null;
            if (gc instanceof EntityLookAtClip look) {
                if (!hasLookAt && !(look.getMode() == EntityLookAtClip.TargetMode.ENTITY_UUID
                        && actorId.equals(look.getTargetEntityUuid()))) {
                    effective = look;
                }
            } else if (gc instanceof EntityAnimationClip || gc instanceof ActorActionClip || gc instanceof ActorPoseClip) {
                if (!hasAnim) effective = gc;
            } else if (gc instanceof ActorRelationClip rel) {
                if (!hasRelation && !actorId.equals(rel.getTargetActorId())) {
                    effective = rel;
                }
            } else if (gc instanceof ActorRouteClip route) {
                if (!hasRoute) {
                    effective = offsetRouteForMember(group, actorId, route);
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
        return merged != null ? merged : memberClipsAtTime;
    }

    /**
     * Appends inherited group {@link EntityActionClip} events (props/sounds) within {@code [from, to]}
     * whenever the member track does not override the same slot at the same time.
     */
    public static void collectInheritedActions(
            ActorTrack track, float from, float to,
            Predicate<EntityActionClip.ActionType> types,
            List<ActorEventSources.Occurrence> out) {
        if (track == null || track.getActorId() == null) return;
        ActorGroup group = findOwningGroup(null, track.getActorId());
        if (group == null) return;
        List<EntityClip> groupClips = group.getGroupClips();
        if (groupClips.isEmpty()) return;

        for (EntityClip gc : groupClips) {
            if (!(gc instanceof EntityActionClip action) || action.isMuted()) continue;
            if (!types.test(action.getActionType())) continue;
            float t = action.getStartTime();
            if (t < from || t > to) continue;
            if (!ActorEventSources.present(track, t)) continue;
            if (memberOverridesActionAt(track, action, t)) continue;
            out.add(new ActorEventSources.Occurrence(
                    "grp:" + group.getGroupId() + ":" + action.getId(),
                    t,
                    new EntityActionEvent(action.getActionType(), action.getParams())));
        }
    }

    /** Returns {@code true} if {@code track} has its own unmuted clip overriding {@code groupClip}'s channel during its range. */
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
        if (a instanceof EntityActionClip && b instanceof EntityActionClip) return true;
        return (a instanceof EntityAnimationClip || a instanceof ActorActionClip || a instanceof ActorPoseClip)
                && (b instanceof EntityAnimationClip || b instanceof ActorActionClip || b instanceof ActorPoseClip);
    }

    private static boolean memberOverridesActionAt(ActorTrack track, EntityActionClip groupAction, float time) {
        Object gSlot = groupAction.getParams().get("slot");
        for (EntityClip mc : track.getClips()) {
            if (!(mc instanceof EntityActionClip memberAction) || memberAction.isMuted()) continue;
            if (Math.abs(memberAction.getStartTime() - time) > 0.05f) continue;
            if (gSlot == null || Objects.equals(gSlot, memberAction.getParams().get("slot"))) {
                return true;
            }
        }
        return false;
    }

    private static ActorRouteClip offsetRouteForMember(ActorGroup group, UUID actorId, ActorRouteClip route) {
        if (group.getFormationType() == ActorGroup.FormationType.FREE
                || group.getFormationType() == ActorGroup.FormationType.FOLLOW_LEADER
                || route.getWaypoints().isEmpty()) {
            return route;
        }
        Vector3f first = route.getWaypoints().getFirst();
        float yaw = headingYaw(route.getWaypoints());
        var formations = GROUP_CONTROLLER.calculateFormation(
                group, new Vec3d(first.x, first.y, first.z), yaw);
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
