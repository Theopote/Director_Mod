package com.director.ui.properties.actor;

import com.director.actor.prop.ActorPropSlot;
import com.director.actor.prop.ActorPropTimelineSampler;
import com.director.actor.prop.PropEventParameters;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.model.entity.EntitySpawnClip;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java summary of a Spawn clip's ordinal position and prop ownership (Phase 2.8-F.3 / F-UX-02).
 *
 * <p>Strictly read-only: mirrors {@link ActorTrack#findSpawnClipAt(float)} and
 * {@link ActorPropTimelineSampler#heldAt(ActorTrack, float)} so UI never invents a second
 * prop-ownership rule and never implies props auto-inherit across Spawns.</p>
 */
public final class ActorSpawnContextSummary {

    public record Summary(
            int spawnIndex,
            int totalSpawns,
            List<EntityActionClip> ownedProps,
            int otherSpawnPropCount,
            boolean playheadInsideSpawn,
            Map<ActorPropSlot, ActorPropTimelineSampler.Attachment> activeHeldProps) {
        public boolean isMultiSpawn() { return totalSpawns > 1; }
    }

    private ActorSpawnContextSummary() {}

    public static Summary summarize(ActorTrack payload, EntitySpawnClip source, float currentTime) {
        if (payload == null || source == null) {
            return new Summary(1, 1, List.of(), 0, false, Map.of());
        }
        List<EntitySpawnClip> spawns = new ArrayList<>();
        for (EntityClip c : payload.getClips()) {
            if (c instanceof EntitySpawnClip s) spawns.add(s);
        }
        spawns.sort(Comparator.comparingDouble(EntitySpawnClip::getStartTime));
        int idx = 1;
        for (int i = 0; i < spawns.size(); i++) {
            if (spawns.get(i) == source) {
                idx = i + 1;
                break;
            }
        }
        int total = Math.max(1, spawns.size());

        List<EntityActionClip> owned = new ArrayList<>();
        int otherCount = 0;
        for (EntityClip c : payload.getClips()) {
            if (!(c instanceof EntityActionClip act) || !PropEventParameters.supports(act.getActionType())) {
                continue;
            }
            float t = act.getStartTime();
            EntitySpawnClip owner = payload.findSpawnClipAt(t);
            boolean belongsToSource = owner == source
                    || (owner == null && source.isMuted()
                        && t >= source.getStartTime() && t <= source.getEndTime());
            if (belongsToSource) {
                owned.add(act);
            } else if (owner != null) {
                otherCount++;
            }
        }
        owned.sort(Comparator.comparingDouble(EntityActionClip::getStartTime));

        boolean inside = Float.isFinite(currentTime)
                && payload.findSpawnClipAt(currentTime) == source;
        Map<ActorPropSlot, ActorPropTimelineSampler.Attachment> activeHeld = inside
                ? ActorPropTimelineSampler.historicalHeldAt(payload, currentTime)
                : Map.of();

        return new Summary(idx, total, List.copyOf(owned), otherCount, inside, activeHeld);
    }
}
