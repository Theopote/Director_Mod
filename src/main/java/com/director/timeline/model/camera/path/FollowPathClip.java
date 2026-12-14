package com.director.timeline.model.camera.path;

import java.util.Collections;
import java.util.NavigableMap;
import java.util.TreeMap;
import net.minecraft.util.math.Vec3d;

/** Offset keys are normalized to clip duration, so moving or stretching preserves framing. */
public final class FollowPathClip extends CameraPathClip {
    public enum Anchor { BODY, EYES, FEET }
    public record Target(Vec3d feet, Vec3d eyes, float yaw) {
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

    public Target targetAt(float time) {
        if (entityId == null) {
            var id = getLookAtActorId();
            return id == null ? null : com.director.actor.runtime.ActorRuntimeController.getInstance()
                    .sampleCameraTarget(id, Math.clamp(time, getStartTime(), getEndTime()));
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
        if (Float.isFinite(t) && t >= 0 && t <= 1 && Double.isFinite(value.lengthSquared()))
            keys.put(t, value);
    }
    public void remove(float t) { keys.remove(t); }

    public Vec3d offsetAt(float t) {
        if (keys.isEmpty()) return offset;
        var a = keys.floorEntry(t);
        var b = keys.ceilingEntry(t);
        if (a == null) return b.getValue();
        if (b == null || a.getKey().equals(b.getKey())) return a.getValue();
        return a.getValue().lerp(b.getValue(), (t - a.getKey()) / (b.getKey() - a.getKey()));
    }

    public Vec3d relative(Vec3d camera, Target target) {
        var delta = camera.subtract(target.anchor(anchor));
        return local ? delta.rotateY((float)Math.toRadians(target.yaw())) : delta;
    }

    public CameraPathSample evaluate(float time, Target target) {
        if (target == null) return new CameraPathSample(fallback, null);
        var value = offsetAt(getNormalizedTime(time));
        if (local) value = value.rotateY((float)Math.toRadians(-target.yaw()));
        return new CameraPathSample(target.anchor(anchor).add(value), target.anchor(aim));
    }

    @Override public CameraPathSample sample(float time) {
        return evaluate(time, targetAt(time));
    }

    @Override public CameraPathType getPathType() { return CameraPathType.FOLLOW; }
    @Override public FollowPathClip copy() {
        var copy = new FollowPathClip(getName(), getStartTime(), getEndTime());
        copy.setEnabled(isEnabled());
        copy.setLookAtActorId(getLookAtActorId());
        copy.anchor = anchor;
        copy.aim = aim;
        copy.local = local;
        copy.offset = offset;
        copy.fallback = fallback;
        copy.entityId = entityId;
        copy.motion.putAll(motion);
        copy.keys.putAll(keys);
        return copy;
    }
}
