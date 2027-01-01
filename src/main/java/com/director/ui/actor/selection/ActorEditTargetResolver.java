package com.director.ui.actor.selection;

import com.director.actor.Actor;
import com.director.actor.ActorGroup;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.selection.SelectionManager;
import com.director.ui.selection.SelectionType;
import com.director.core.DirectorServices;

/**
 * Resolves the primary UX.3 edit target from live Hub / SelectionManager / PCS state.
 */
public final class ActorEditTargetResolver {
    private ActorEditTargetResolver() {}

    public static ActorEditTargetKind resolve() {
        PropertyContextService pcs = PropertyContextService.get();
        SelectionManager sm = DirectorServices.get().uiSelection();
        if (sm.getSelectionType() == SelectionType.CLIP) {
            Object clip = sm.getSelectedClip();
            if (clip instanceof EntityTimelineClip wrapper) {
                EntityClip entity = wrapper.getEntityClip();
                if (entity instanceof EntitySpawnClip spawn) {
                    EntityClip interval = pcs.inspectedActorInterval(spawn);
                    if (interval != null) return kindForInterval(interval);
                    return ActorEditTargetKind.SPAWN_CLIP;
                }
                return kindForEntity(entity);
            }
            if (clip instanceof EntityClip entity) {
                if (entity instanceof EntitySpawnClip spawn) {
                    EntityClip interval = pcs.inspectedActorInterval(spawn);
                    if (interval != null) return kindForInterval(interval);
                }
                return kindForEntity(entity);
            }
        }
        if (sm.getSelectionType() == SelectionType.TRACK) {
            Object track = sm.getSelectedTrack();
            if (track instanceof TimelineTrack t && t.getType() == TrackType.ACTOR)
                return ActorEditTargetKind.ACTOR_TRACK;
        }
        Object inspection = pcs.getActorInspection();
        if (inspection instanceof Actor) return ActorEditTargetKind.ACTOR_IDENTITY;
        if (inspection instanceof ActorGroup) return ActorEditTargetKind.ACTOR_IDENTITY;
        if (ActorSelectionHub.getSelectedActorId() != null) return ActorEditTargetKind.ACTOR_IDENTITY;
        if (com.director.ui.actor.pose.ActorBoneSelectionController.getInstance().isActive())
            return ActorEditTargetKind.BONE_OR_KEYFRAME;
        return ActorEditTargetKind.UNKNOWN;
    }

    public static ActorEditTargetKind kindForEntity(EntityClip entity) {
        if (entity == null) return ActorEditTargetKind.UNKNOWN;
        if (entity instanceof EntitySpawnClip) return ActorEditTargetKind.SPAWN_CLIP;
        if (entity instanceof EntityAnimationClip) return ActorEditTargetKind.ANIMATION_CLIP;
        if (entity instanceof ActorActionClip) return ActorEditTargetKind.PRESET_ACTION;
        if (entity instanceof ActorRouteClip) return ActorEditTargetKind.ROUTE_CLIP;
        if (entity instanceof ActorRelationClip || entity instanceof EntityLookAtClip)
            return ActorEditTargetKind.RELATION_OR_INTERACTION;
        if (entity instanceof ActorPoseClip || entity instanceof EntityTransformClip)
            return ActorEditTargetKind.ANIMATION_CLIP;
        return ActorEditTargetKind.UNKNOWN;
    }

    private static ActorEditTargetKind kindForInterval(EntityClip interval) {
        if (interval instanceof ActorActionClip) return ActorEditTargetKind.PRESET_ACTION;
        if (interval instanceof EntityLookAtClip) return ActorEditTargetKind.RELATION_OR_INTERACTION;
        if (interval instanceof ActorPoseClip || interval instanceof EntityAnimationClip)
            return ActorEditTargetKind.ANIMATION_CLIP;
        if (interval instanceof EntityStateClip || interval instanceof com.director.timeline.model.entity.EntityDialogueClip) return ActorEditTargetKind.ANIMATION_CLIP;
        return ActorEditTargetKind.UNKNOWN;
    }

    /** Whether identity-only panels should hide clip-local animation parameters. */
    public static boolean shouldShowIdentityParams(ActorEditTargetKind kind) {
        return kind == ActorEditTargetKind.ACTOR_IDENTITY || kind == ActorEditTargetKind.ACTOR_TRACK;
    }

    /** Whether spawn TRS / time panels are primary. */
    public static boolean shouldShowSpawnParams(ActorEditTargetKind kind) {
        return kind == ActorEditTargetKind.SPAWN_CLIP;
    }
}
