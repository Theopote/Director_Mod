package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.animation.asset.InterpolationMode;
import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.prop.ActorPropSlot;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.actor.rig.skeleton.PoseBlendSettings;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Deterministic S/M/L/XL performance stress-test fixture (Phase 2.8-G.1 / Task 06).
 *
 * <p>Uses a fixed PRNG seed so every run produces the exact same scene graph containing:
 * multi-actor simultaneous Spawns, multi-Spawn per actor, path movement &amp; turning, skeletal
 * animations &amp; preset blending, LookAt, FOLLOW/MIRROR/PASS_OBJECT relations, prop attach/
 * detach/switch/handoff events, independent sound events, and a camera track.</p>
 */
final class ActorPerformanceStressFixture {

    static final long DEFAULT_SEED = 20261226L;

    enum Tier {
        S(5, 10, 60f),
        M(20, 40, 180f),
        L(50, 100, 600f),
        XL(100, 200, 1200f);

        final int actors;
        final int propEvents;
        final float durationSeconds;

        Tier(int actors, int propEvents, float durationSeconds) {
            this.actors = actors;
            this.propEvents = propEvents;
            this.durationSeconds = durationSeconds;
        }
    }

    record BuiltScene(
            Tier tier,
            TimelineModel model,
            List<Actor> actors,
            List<TimelineTrack> actorTracks,
            List<ActorTrack> payloads,
            AnimationAsset sharedAnim,
            AnimationAsset secondaryAnim) {}

    private ActorPerformanceStressFixture() {}

    static BuiltScene build(Tier tier) {
        return build(tier, DEFAULT_SEED);
    }

    static BuiltScene build(Tier tier, long seed) {
        Random rng = new Random(seed ^ tier.ordinal() * 31L);
        ActorRegistryManager.getInstance().clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        ActorPathLibraryManager.getInstance().clear();

        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(tier.durationSeconds);

        // Camera track for camera-follow realism
        TimelineTrack cameraTrack = new TimelineTrack("Camera Main", TrackType.CAMERA);
        model.addTrack(cameraTrack);

        // Shared and secondary skeletal animations
        AnimationAsset sharedAnim = createLoopAsset("g1:shared_walk_" + tier.name(), "Shared Walk", 1.2f, 0.5f);
        AnimationAsset secondaryAnim = createLoopAsset("g1:upper_work_" + tier.name(), "Upper Work", 0.9f, -0.7f);
        AnimationAssetLibrary.getEditorInstance().register(sharedAnim);
        AnimationAssetLibrary.getEditorInstance().register(secondaryAnim);

        List<Actor> actors = new ArrayList<>(tier.actors);
        List<TimelineTrack> tracks = new ArrayList<>(tier.actors);
        List<ActorTrack> payloads = new ArrayList<>(tier.actors);

        String[] propIds = {"stone", "dirt", "oak_planks"};

        for (int i = 0; i < tier.actors; i++) {
            ActorType type = (i % 5 == 0) ? ActorType.VILLAGER : ActorType.PLAYER;
            Actor actor = new Actor("StressActor_" + i, type);
            ActorRegistryManager.getInstance().registerActor(actor);
            actors.add(actor);

            TimelineTrack track = new TimelineTrack("Actor: " + actor.getName(), TrackType.ACTOR);
            ActorTrack payload = new ActorTrack(actor.getName());
            payload.setActorRef(new ActorRef(actor.getActorId()));
            track.setActorTrackPayload(payload);
            model.addTrack(track);
            tracks.add(track);
            payloads.add(payload);

            // Multi-Spawn: 2 Spawns covering [0, 48%] and [52%, 100%]
            float split1 = tier.durationSeconds * 0.48f;
            float split2 = tier.durationSeconds * 0.52f;
            EntitySpawnClip sp1 = new EntitySpawnClip("Spawn1", 0f, split1);
            sp1.setPosition(i * 2.5f, 64f, (i % 7) * 2.0f);
            sp1.setPreset(new ActorPresetBinding(sharedAnim.id(), true, 1.0f, PoseBlendSettings.DEFAULT));
            if (i % 2 == 0) {
                sp1.setSecondaryPreset(new ActorPresetBinding(secondaryAnim.id(), true, 1.0f,
                        new PoseBlendSettings(com.director.actor.rig.skeleton.PoseLayer.BlendMode.ADDITIVE,
                                0.5f, com.director.actor.rig.skeleton.RigPose.ROTATION, true, java.util.Set.of())));
            }
            EntityLookAtClip look = new EntityLookAtClip("LookCam", 1f, Math.min(split1 - 1f, 15f));
            look.setMode(EntityLookAtClip.TargetMode.WORLD_POINT);
            look.setWorldPoint(10f + i, 66f, 10f);
            sp1.addLookTarget(look);

            EntitySpawnClip sp2 = new EntitySpawnClip("Spawn2", split2, tier.durationSeconds);
            sp2.setPosition(i * 2.5f + 4f, 64f, (i % 7) * 2.0f + 4f);
            sp2.setPreset(new ActorPresetBinding(sharedAnim.id(), true, 1.0f, PoseBlendSettings.DEFAULT));

            payload.addClip(sp1);
            payload.addClip(sp2);
            track.addClip(new EntityTimelineClip(sp1, payload.getColorRgba()));
            track.addClip(new EntityTimelineClip(sp2, payload.getColorRgba()));

            // Path movement & turning for 60% of actors
            if (i % 5 != 4) {
                var pathDef = new ActorPathDefinition("Path_" + i);
                pathDef.setWaypoints(List.of(
                        new Vector3f(i * 2.5f, 64f, 0f),
                        new Vector3f(i * 2.5f + 8f, 64f, 6f),
                        new Vector3f(i * 2.5f + 2f, 64f, 14f)));
                ActorPathLibraryManager.getInstance().add(pathDef);
                ActorRouteClip route = new ActorRouteClip("Route_" + i, 0f, split1);
                route.setSourcePathId(pathDef.getId());
                payload.addClip(route);
                track.addClip(new EntityTimelineClip(route, payload.getColorRgba()));
            }

            // Relations: FOLLOW / MIRROR / PASS_OBJECT referencing previous actor
            if (i > 0 && i % 4 == 1) {
                ActorRelationClip follow = new ActorRelationClip("Follow_" + i, 2f, Math.min(split1 - 1f, 25f));
                follow.setTargetActorId(actors.get(i - 1).getActorId());
                follow.setRelationType(ActorRelationClip.RelationType.FOLLOW);
                follow.setDistance(2.0f);
                payload.addClip(follow);
                track.addClip(new EntityTimelineClip(follow, payload.getColorRgba()));
            } else if (i > 0 && i % 4 == 2) {
                ActorRelationClip mirror = new ActorRelationClip("Mirror_" + i, 2f, Math.min(split1 - 1f, 20f));
                mirror.setTargetActorId(actors.get(i - 1).getActorId());
                mirror.setRelationType(ActorRelationClip.RelationType.MIRROR);
                payload.addClip(mirror);
                track.addClip(new EntityTimelineClip(mirror, payload.getColorRgba()));
            } else if (i > 0 && i % 4 == 3) {
                ActorRelationClip pass = new ActorRelationClip("Pass_" + i, 3f, Math.min(split1 - 1f, 12f));
                pass.setTargetActorId(actors.get(i - 1).getActorId());
                pass.setRelationType(ActorRelationClip.RelationType.PASS_OBJECT);
                payload.addClip(pass);
                track.addClip(new EntityTimelineClip(pass, payload.getColorRgba()));
            }

            // Independent sound event per actor
            float soundAt = 1.5f + rng.nextFloat() * Math.max(1f, split1 - 3f);
            EntityActionClip sound = new EntityActionClip("Sound_" + i, soundAt, soundAt + 0.5f);
            sound.setActionType(EntityActionClip.ActionType.PLAY_SOUND);
            sound.setParams(Map.of("soundId", "minecraft:block.stone.break", "volume", 0.8f, "pitch", 1.0f));
            payload.addClip(sound);
            track.addClip(new EntityTimelineClip(sound, payload.getColorRgba()));
        }

        // Distribute prop events (attach / switch / detach) evenly across actors & both Spawns
        for (int p = 0; p < tier.propEvents; p++) {
            int actorIdx = p % tier.actors;
            ActorTrack payload = payloads.get(actorIdx);
            TimelineTrack track = tracks.get(actorIdx);
            boolean secondSpawn = (p / tier.actors) % 2 == 1;
            float baseStart = secondSpawn ? tier.durationSeconds * 0.53f : 0.5f;
            float span = tier.durationSeconds * 0.42f;
            float t = baseStart + (span * ((p + 1f) / (tier.propEvents + 2f)));
            EntityActionClip ev = new EntityActionClip("Prop_" + p, t, t + 0.25f);
            String propId = propIds[p % propIds.length];
            if (p % 3 == 0) {
                ev.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
                ev.setParams(Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", propId));
            } else if (p % 3 == 1) {
                ev.setActionType(EntityActionClip.ActionType.SWITCH_PROP);
                ev.setParams(Map.of("oldSlot", ActorPropSlot.MAIN_HAND.name(),
                        "newSlot", ActorPropSlot.OFF_HAND.name(), "newPropId", propId));
            } else {
                ev.setActionType(EntityActionClip.ActionType.DETACH_PROP);
                ev.setParams(Map.of("slot", ActorPropSlot.OFF_HAND.name()));
            }
            payload.addClip(ev);
            track.addClip(new EntityTimelineClip(ev, payload.getColorRgba()));
        }

        return new BuiltScene(tier, model, actors, tracks, payloads, sharedAnim, secondaryAnim);
    }

    static AnimationAsset createLoopAsset(String id, String name, float duration, float yawAngle) {
        AnimationAsset asset = new AnimationAsset(id, name, ArticulatedPlayerRig.DEFINITION, duration, AnimationLoopMode.LOOP);
        var head = asset.getOrCreateBoneTrack("head");
        head.rotation().put(0f, new Quaternionf().rotateY(0f), InterpolationMode.LINEAR);
        head.rotation().put(duration * 0.5f, new Quaternionf().rotateY(yawAngle), InterpolationMode.LINEAR);
        head.rotation().put(duration, new Quaternionf().rotateY(0f), InterpolationMode.LINEAR);
        var arm = asset.getOrCreateBoneTrack("right_arm");
        arm.rotation().put(0f, new Quaternionf().rotateX(0.2f), InterpolationMode.LINEAR);
        arm.rotation().put(duration * 0.5f, new Quaternionf().rotateX(-0.8f), InterpolationMode.LINEAR);
        return asset;
    }
}
