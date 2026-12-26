package com.director.ui.actor.pose;

import com.director.actor.prop.ActorPropSlot;
import com.director.actor.prop.ActorPropTimelineSampler;
import com.director.actor.prop.PropDescriptor;
import com.director.actor.prop.PropEventParameters;
import com.director.actor.prop.PropRegistry;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.model.entity.EntityClip;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java read-only analyzer linking an actor's active action/preset with their held props
 * and two-hand grip settings at the current playhead (Phase 2.8-F.2 / F2-04).
 *
 * <p>Strictly read-only: never overwrites user grip parameters and never mutates other clips.</p>
 */
public final class ActorActionPropLinkage {

    public enum AdvisoryKind {
        /** Two-handed / upper-body action active while holding a single-hand prop. */
        SINGLE_HAND_PROP_WITH_TWO_HAND_ACTION,
        /** Prop is in BOTH_HANDS slot, but two-hand grip IK is disabled. */
        BOTH_HANDS_GRIP_DISABLED,
        /** Prop has BOTH_HANDS grip IK active alongside an action (hands blend with grip). */
        BOTH_HANDS_GRIP_ACTIVE_WITH_ACTION
    }

    public record HeldPropSummary(
            ActorPropSlot slot,
            String propId,
            String displayName,
            boolean gripEnabled,
            float gripWeight,
            EntityActionClip sourceClip) {}

    public record Report(
            List<HeldPropSummary> heldProps,
            List<AdvisoryKind> advisories,
            EntityActionClip primaryPropClip) {
        public boolean hasHeldProps() { return !heldProps.isEmpty(); }
    }

    private ActorActionPropLinkage() {}

    /**
     * Inspects held props on {@code track} at {@code time} and produces read-only linkage
     * advisories relative to {@code hasActiveAction} and {@code isTwoHandOrientedAction}.
     */
    public static Report inspect(ActorTrack track, float time,
                                 boolean hasActiveAction, boolean isTwoHandOrientedAction) {
        if (track == null || !Float.isFinite(time) || time < 0f) {
            return new Report(List.of(), List.of(), null);
        }
        Map<ActorPropSlot, ActorPropTimelineSampler.Attachment> held =
                ActorPropTimelineSampler.historicalHeldAt(track, time);
        if (held.isEmpty()) {
            return new Report(List.of(), List.of(), null);
        }

        List<HeldPropSummary> summaries = new ArrayList<>();
        EntityActionClip primaryClip = null;
        boolean hasBothHands = false;
        boolean hasSingleHand = false;
        boolean bothHandsGripEnabled = false;

        for (var entry : held.entrySet()) {
            ActorPropSlot slot = entry.getKey();
            var att = entry.getValue();
            String displayName = PropRegistry.getInstance().get(att.propId())
                    .map(PropDescriptor::getDisplayName)
                    .orElse(att.propId());
            boolean gripEnabled = slot == ActorPropSlot.BOTH_HANDS && att.grip() != null && att.grip().enabled();
            float gripWeight = slot == ActorPropSlot.BOTH_HANDS && att.grip() != null ? att.grip().weight() : 0f;
            EntityActionClip source = findLatestPropClipForSlot(track, slot, time);
            if (primaryClip == null || (slot == ActorPropSlot.BOTH_HANDS && source != null)) {
                primaryClip = source;
            }
            summaries.add(new HeldPropSummary(slot, att.propId(), displayName, gripEnabled, gripWeight, source));
            if (slot == ActorPropSlot.BOTH_HANDS) {
                hasBothHands = true;
                if (gripEnabled && gripWeight > 0f) bothHandsGripEnabled = true;
            } else if (slot == ActorPropSlot.MAIN_HAND || slot == ActorPropSlot.OFF_HAND) {
                hasSingleHand = true;
            }
        }

        List<AdvisoryKind> advisories = new ArrayList<>();
        if (hasBothHands && !bothHandsGripEnabled) {
            advisories.add(AdvisoryKind.BOTH_HANDS_GRIP_DISABLED);
        }
        if (hasBothHands && bothHandsGripEnabled && hasActiveAction) {
            advisories.add(AdvisoryKind.BOTH_HANDS_GRIP_ACTIVE_WITH_ACTION);
        }
        if (hasSingleHand && !hasBothHands && isTwoHandOrientedAction) {
            advisories.add(AdvisoryKind.SINGLE_HAND_PROP_WITH_TWO_HAND_ACTION);
        }

        return new Report(List.copyOf(summaries), List.copyOf(advisories), primaryClip);
    }

    /** Heuristic for whether an animation ID or name represents a two-hand / heavy tool action. */
    public static boolean isTwoHandOrientedAnimation(String animationId) {
        if (animationId == null || animationId.isBlank()) return false;
        String lower = animationId.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("two_hand") || lower.contains("both_hand")
                || lower.contains("carry") || lower.contains("lift")
                || lower.contains("heavy") || lower.contains("pickaxe")
                || lower.contains("mine") || lower.contains("dig")
                || lower.contains("hammer") || lower.contains("work")
                || lower.contains("bow");
    }

    private static EntityActionClip findLatestPropClipForSlot(ActorTrack track, ActorPropSlot slot, float time) {
        var spawn = track.findSpawnClipAt(time);
        List<EntityActionClip> candidates = new ArrayList<>();
        for (EntityClip clip : track.getClips()) {
            if (!(clip instanceof EntityActionClip action) || action.isMuted()) continue;
            if (!PropEventParameters.supports(action.getActionType())) continue;
            if (action.getActionType() == EntityActionClip.ActionType.DETACH_PROP) continue;
            if (action.getStartTime() > time) continue;
            if (spawn != null && (action.getStartTime() < spawn.getStartTime()
                    || action.getStartTime() > spawn.getEndTime())) continue;
            String slotKey = action.getActionType() == EntityActionClip.ActionType.SWITCH_PROP ? "newSlot" : "slot";
            Object rawSlot = action.getParam(slotKey);
            if (rawSlot instanceof String s && slot.name().equals(s)) {
                candidates.add(action);
            }
        }
        candidates.sort(Comparator.comparingDouble(EntityActionClip::getStartTime));
        return candidates.isEmpty() ? null : candidates.getLast();
    }
}
