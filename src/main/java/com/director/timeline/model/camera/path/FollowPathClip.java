package com.director.timeline.model.camera.path;

import java.util.Collections;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiFunction;
import net.minecraft.util.math.Vec3d;

/** Offset keys are normalized to clip duration, so moving or stretching preserves framing. */
public final class FollowPathClip extends CameraPathClip {
    public enum Anchor { BODY, EYES, FEET }
    public String positionBone;
    public String aimBone;

    public record Target(Vec3d feet, Vec3d eyes, float yaw,
                         com.director.actor.rig.skeleton.RigWorldPose world, Vec3d filteredPosition) {
        public Target(Vec3d feet, Vec3d eyes, float yaw) { this(feet, eyes, yaw, null, null); }

        public Vec3d anchor(Anchor fallback, String bone) {
            if (world != null && bone != null && world.rig().findBoneIndex(bone) >= 0) {
                var p = world.position(bone);
                if (p.isFinite()) return new Vec3d(p.x, p.y, p.z);
            }
            return anchor(fallback);
        }

        public Vec3d anchor(Anchor anchor) {
            return switch (anchor) {
                case FEET -> feet;
                case EYES -> eyes;
                case BODY -> feet.add(0, (eyes.y - feet.y) * .55, 0);
            };
        }
    }

    private java.util.UUID entityId;
    private final NavigableMap<Float, Target> motion = new TreeMap<>();

    public java.util.UUID entityId() { return entityId; }
    public void bindEntity(java.util.UUID id) {
        if (!java.util.Objects.equals(entityId, id)) motion.clear();
        entityId = id;
        if (id != null) setLookAtActorId(null);
    }
    public NavigableMap<Float, Target> motion() { return Collections.unmodifiableNavigableMap(motion); }
    public void record(float t, Target value) {
        if (entityId != null && t >= 0 && t <= 1 && value != null
                && Float.isFinite(value.yaw()) && Double.isFinite(value.feet().lengthSquared())
                && Double.isFinite(value.eyes().lengthSquared())) motion.put(t, value);
    }

    private UUID aimActorId;
    private float smoothing;
    public enum Easing { LINEAR, SMOOTH, HOLD }
    public Easing easing = Easing.LINEAR;

    public UUID aimActorId() { return aimActorId; }
    public void setAimActorId(UUID id) { aimActorId = id; }
    public float smoothing() { return smoothing; }
    public void setSmoothing(float seconds) {
        smoothing = Float.isFinite(seconds) ? Math.clamp(seconds, 0f, 2f) : 0;
    }

    private static Target actor(UUID id, float time) {
        return com.director.actor.runtime.ActorRuntimeController.getInstance().sampleCameraTarget(id, time);
    }

    public Target targetAt(float time) {
        return rawTarget(time, FollowPathClip::actor);
    }

    private Target rawTarget(float time, BiFunction<UUID, Float, Target> actors) {
        if (entityId == null) {
            var id = getLookAtActorId();
            return id == null ? null : actors.apply(id, Math.clamp(time, getStartTime(), getEndTime()));
        }
        if (motion.isEmpty()) return null;
        float t = getNormalizedTime(time);
        var a = motion.floorEntry(t);
        var b = motion.ceilingEntry(t);
        if (a == null) return b.getValue();
        if (b == null || a.getKey().equals(b.getKey())) return a.getValue();
        float u = (t - a.getKey()) / (b.getKey() - a.getKey());
        var from = a.getValue();
        var to = b.getValue();
        return new Target(from.feet().lerp(to.feet(), u), from.eyes().lerp(to.eyes(), u),
                from.yaw() + net.minecraft.util.math.MathHelper.wrapDegrees(to.yaw() - from.yaw()) * u);
    }

    public Anchor anchor = Anchor.BODY;
    public Anchor aim = Anchor.EYES;
    public boolean local = true;
    public Vec3d offset = new Vec3d(0, 1, -4);
    public Vec3d fallback = Vec3d.ZERO;
    private final NavigableMap<Float, Vec3d> keys = new TreeMap<>();

    public FollowPathClip(String name, float start, float end) {
        super(name, start, end);
    }

    public NavigableMap<Float, Vec3d> keys() { return Collections.unmodifiableNavigableMap(keys); }
    public void put(float t, Vec3d value) {
        if (value != null && Float.isFinite(t) && t >= 0 && t <= 1 && Double.isFinite(value.lengthSquared()))
            keys.put(t, value);
    }
    public void remove(float t) { keys.remove(t); }

    public Vec3d offsetAt(float t) {
        if (keys.isEmpty()) return offset;
        var a = keys.floorEntry(t);
        var b = keys.ceilingEntry(t);
        if (a == null) return b.getValue();
        if (b == null || a.getKey().equals(b.getKey())) return a.getValue();
        float u = (t - a.getKey()) / (b.getKey() - a.getKey());
        return switch (easing) {
            case HOLD -> a.getValue();
            case LINEAR -> a.getValue().lerp(b.getValue(), u);
            case SMOOTH -> a.getValue().lerp(b.getValue(), u * u * (3 - 2 * u));
        };
    }

    private Vec3d origin(Target target) {
        return target.filteredPosition() != null ? target.filteredPosition() : target.anchor(anchor, positionBone);
    }

    public Vec3d relative(Vec3d camera, Target target) {
        var delta = camera.subtract(origin(target));
        return local ? delta.rotateY((float)Math.toRadians(target.yaw())) : delta;
    }

    public CameraPathSample evaluate(float time, Target target) {
        if (target == null) {
            // Phase 2.9-C.4: 缺失目标时禁止默认跳回世界原点 (0,0,0)；仅在显式配置了非零 fallback 时使用，否则交由采样器确定性回退
            if (fallback != null && !fallback.equals(Vec3d.ZERO) && Double.isFinite(fallback.lengthSquared())) {
                return new CameraPathSample(fallback, null);
            }
            return null;
        }
        var value = offsetAt(getNormalizedTime(time));
        if (local) value = value.rotateY((float)Math.toRadians(-target.yaw()));
        return new CameraPathSample(origin(target).add(value), target.anchor(aim, aimBone));
    }

    @Override public CameraPathSample sample(float time) {
        return sample(time, FollowPathClip::actor);
    }

    // A bounded trailing window, independent of playback order and render frame rate.
    private Target filtered(float time, Target current, BiFunction<UUID, Float, Target> actors) {
        float window = Math.min(smoothing, time - getStartTime());
        if (window <= 0 || current == null) return current;
        var result = current;
        int weight = 5;
        float previous = current.yaw();
        float unwrapped = previous;
        for (int i = 1; i <= 4; i++) {
            var older = rawTarget(Math.max(getStartTime(), time - window * i / 4), actors);
            if (older == null) break;
            unwrapped += net.minecraft.util.math.MathHelper.wrapDegrees(older.yaw() - previous);
            previous = older.yaw();
            int w = 5 - i;
            weight += w;
            float fraction = (float) w / weight;
            result = new Target(result.feet().lerp(older.feet(), fraction),
                    result.eyes().lerp(older.eyes(), fraction),
                    result.yaw() + (unwrapped - result.yaw()) * fraction, null,
                    origin(result).lerp(origin(older), fraction));
        }
        return result;
    }

    public Target positionTargetAt(float time) {
        float at = Math.clamp(time, getStartTime(), getEndTime());
        return filtered(at, targetAt(at), FollowPathClip::actor);
    }

    public CameraPathSample sample(float time, BiFunction<UUID, Float, Target> actors) {
        float at = Math.clamp(time, getStartTime(), getEndTime());
        var current = rawTarget(at, actors);
        var reference = filtered(at, current, actors);
        var aimTarget = aimActorId == null || aimActorId.equals(getLookAtActorId())
                ? current : actors.apply(aimActorId, at);
        if (aimTarget == null) aimTarget = current;
        var shot = evaluate(at, reference);
        return aimTarget == null ? shot : new CameraPathSample(shot.getPosition(), aimTarget.anchor(aim, aimBone));
    }

    @Override public CameraPathType getPathType() { return CameraPathType.FOLLOW; }
    @Override public FollowPathClip copy() {
        var copy = new FollowPathClip(getName(), getStartTime(), getEndTime());
        copy.setEnabled(isEnabled());
        copy.setLookAtActorId(getLookAtActorId());
        if (getLookAtGroupId() != null) copy.setLookAtGroupId(getLookAtGroupId());
        copy.setFollowActorMovement(isFollowActorMovement());
        copy.setFovOverride(getFovOverride());
        copyProjectionTo(copy);
        copy.setMotionEasing(getMotionEasing());
        copy.setKeepLevelHorizon(isKeepLevelHorizon());
        copy.positionBone = positionBone;
        copy.aimBone = aimBone;
        copy.anchor = anchor;
        copy.aim = aim;
        copy.aimActorId = aimActorId;
        copy.smoothing = smoothing;
        copy.easing = easing;
        copy.local = local;
        copy.offset = offset;
        copy.fallback = fallback;
        copy.entityId = entityId;
        copy.motion.putAll(motion);
        copy.keys.putAll(keys);
        return copy;
    }
}
