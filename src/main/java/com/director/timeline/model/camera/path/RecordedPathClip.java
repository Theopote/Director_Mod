package com.director.timeline.model.camera.path;

import com.director.timeline.playback.camera.CameraSample;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.MathHelper;

import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.List;

/** Immutable source samples, shared across copies. All editing is expressed in source seconds. */
public final class RecordedPathClip extends CameraPathClip {
    public record Frame(float seconds, Vec3d position, float yaw, float pitch, float fov) {}
    public static final int LIMIT = 72000;
    private final List<Frame> frames;
    private float in, out;
    public boolean reverse;
    public boolean dynamicFov = true;
    private float stabilization;

    public RecordedPathClip(String name, float start, List<Frame> data) {
        super(name, start, start + validate(data));
        frames = List.copyOf(data);
        out = sourceDuration();
    }

    private static float validate(List<Frame> data) {
        if (data == null || data.size() < 2 || data.size() > LIMIT
                || data.getFirst() == null || data.getFirst().seconds != 0)
            throw new IllegalArgumentException("Invalid take length");
        float last = -1;
        for (var f : data) {
            if (f == null || f.position == null
                    || !(f.seconds > last) || !Float.isFinite(f.seconds) || !Double.isFinite(f.position.lengthSquared())
                    || !Float.isFinite(f.yaw) || !Float.isFinite(f.pitch) || !(f.fov > 0 && f.fov < 180))
                throw new IllegalArgumentException("Invalid recording sample");
            last = f.seconds;
        }
        return last;
    }

    public float sourceDuration() { return frames.getLast().seconds; }
    public int size() { return frames.size(); }
    public float inPoint() { return in; }
    public float outPoint() { return out; }
    public void trim(float first, float last) {
        if (first >= 0 && first < last && last <= sourceDuration()) { in = first; out = last; }
    }
    public float smoothing() { return stabilization; }
    public void smooth(float seconds) {
        stabilization = Float.isFinite(seconds) ? Math.clamp(seconds, 0f, 1f) : 0;
    }

    private Frame read(float time) {
        if (!Float.isFinite(time)) return frames.getFirst();
        int lo = 0, hi = frames.size() - 1;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (frames.get(mid).seconds <= time) lo = mid;
            else hi = mid;
        }
        var a = frames.get(lo);
        var b = frames.get(hi);
        if (time <= a.seconds) return a;
        if (time >= b.seconds) return b;
        float u = (time - a.seconds) / (b.seconds - a.seconds);
        return new Frame(time, a.position.lerp(b.position, u),
                a.yaw + MathHelper.wrapDegrees(b.yaw - a.yaw) * u,
                a.pitch + (b.pitch - a.pitch) * u, a.fov + (b.fov - a.fov) * u);
    }

    public CameraSample sampleCamera(float time) {
        float t = getNormalizedTime(time);
        float s = reverse ? out - (out - in) * t : in + (out - in) * t;
        var center = read(s);
        Vec3d pos = center.position;
        float yaw = center.yaw, pitch = center.pitch, fov = center.fov;
        float radius = Math.min(stabilization * .5f, Math.min(s - in, out - s));
        if (radius > 0) {
            for (int i = 1; i <= 4; i++) {
                var f = read(s + (i <= 2 ? -1 : 1) * (i % 2 == 0 ? radius : radius * .5f));
                pos = pos.add(f.position.subtract(center.position).multiply(.2));
                yaw += MathHelper.wrapDegrees(f.yaw - center.yaw) * .2f;
                pitch += (f.pitch - center.pitch) * .2f;
                fov += (f.fov - center.fov) * .2f;
            }
        }
        return new CameraSample(pos, yaw, pitch, 0, dynamicFov ? fov : read(in).fov,
                .05f, 1024, false, 10, 2.8f);
    }

    @Override public CameraPathSample sample(float time) {
        var camera = sampleCamera(time);
        return new CameraPathSample(camera.position(),
                camera.position().add(Vec3d.fromPolar(camera.pitch(), camera.yaw())));
    }
    @Override public CameraPathType getPathType() { return CameraPathType.RECORDED; }
    @Override public RecordedPathClip copy() {
        var copy = new RecordedPathClip(getName(), getStartTime(), frames);
        copy.setEndTime(getEndTime());
        copy.setEnabled(isEnabled());
        copy.setLookAtActorId(getLookAtActorId());
        if (getLookAtGroupId() != null) copy.setLookAtGroupId(getLookAtGroupId());
        copy.setFollowActorMovement(isFollowActorMovement());
        copy.setFovOverride(getFovOverride());
        copyProjectionTo(copy);
        copy.setMotionEasing(getMotionEasing());
        copy.setKeepLevelHorizon(isKeepLevelHorizon());
        copy.trim(in, out);
        copy.reverse = reverse;
        copy.dynamicFov = dynamicFov;
        copy.smooth(stabilization);
        return copy;
    }

    public String encode() {
        var bytes = ByteBuffer.allocate(4 + frames.size() * 40);
        bytes.putInt(1);
        for (var f : frames) bytes.putFloat(f.seconds).putDouble(f.position.x).putDouble(f.position.y)
                .putDouble(f.position.z).putFloat(f.yaw).putFloat(f.pitch).putFloat(f.fov);
        return Base64.getEncoder().encodeToString(bytes.array());
    }

    public static RecordedPathClip decode(String name, float start, String encoded) {
        if (encoded == null || encoded.length() > 4_000_000) throw new IllegalArgumentException("Invalid take");
        var bytes = ByteBuffer.wrap(Base64.getDecoder().decode(encoded));
        if (bytes.remaining() < 84 || bytes.getInt() != 1 || bytes.remaining() % 40 != 0)
            throw new IllegalArgumentException("Unsupported take");
        var data = new java.util.ArrayList<Frame>(bytes.remaining() / 40);
        while (bytes.hasRemaining()) data.add(new Frame(bytes.getFloat(),
                new Vec3d(bytes.getDouble(), bytes.getDouble(), bytes.getDouble()),
                bytes.getFloat(), bytes.getFloat(), bytes.getFloat()));
        return new RecordedPathClip(name, start, data);
    }
}
