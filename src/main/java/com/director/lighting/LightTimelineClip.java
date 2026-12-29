package com.director.lighting;
import com.director.timeline.model.*;
import com.director.timeline.model.clip.ClipKeyframe;
import java.util.UUID;
import java.util.Objects;
public final class LightTimelineClip extends TimelineClip {
    private final UUID lightId;
    private LightTurnOn turnOn;
    private LightEffect effect = LightEffect.NONE;
    private float fadeIn = 0f;
    private float fadeOut = 0f;
    public LightEffect effect() { return effect; }
    public void setEffect(LightEffect effect) { this.effect = Objects.requireNonNull(effect); }
    public float fadeIn() { return fadeIn; }
    public float fadeOut() { return fadeOut; }
    public void setFadeIn(float seconds) {
        if (!Float.isFinite(seconds) || seconds < 0f) throw new IllegalArgumentException("Invalid fadeIn");
        this.fadeIn = seconds;
    }
    public void setFadeOut(float seconds) {
        if (!Float.isFinite(seconds) || seconds < 0f) throw new IllegalArgumentException("Invalid fadeOut");
        this.fadeOut = seconds;
    }
    /**
     * Phase 2.10-D.1 (D-02): Smoothstep fade-in/out multiplier with proportional normalization when
     * {@code fadeIn + fadeOut > length}. Preserves the user's configured {@code fadeIn}/{@code fadeOut}
     * values across clip trims and re-extensions.
     */
    public float fadeMultiplierAt(float time) {
        if (!Float.isFinite(time)) return 1f;
        float inDur = Float.isFinite(fadeIn) && fadeIn > 1e-5f ? fadeIn : 0f;
        float outDur = Float.isFinite(fadeOut) && fadeOut > 1e-5f ? fadeOut : 0f;
        if (inDur == 0f && outDur == 0f) return 1f;
        float length = getEndTime() - getStartTime();
        if (!Float.isFinite(length) || length <= 1e-6f) return 0f;
        float sum = inDur + outDur;
        float scale = sum > length ? (length / sum) : 1f;
        float effIn = inDur * scale;
        float effOut = outDur * scale;
        float m = 1f;
        if (effIn > 1e-6f) {
            float u = Math.max(0f, Math.min(1f, (time - getStartTime()) / effIn));
            m *= u * u * (3f - 2f * u);
        }
        if (effOut > 1e-6f) {
            float u = Math.max(0f, Math.min(1f, (getEndTime() - time) / effOut));
            m *= u * u * (3f - 2f * u);
        }
        return m;
    }
    public LightTimelineClip(String label,float start,float end,UUID id) {
        super(label,start,end,TrackType.LIGHT.getClipColor());lightId=Objects.requireNonNull(id);
    }
    public LightTimelineClip(LightTimelineClip other) {
        super(other);
        lightId = other.lightId;
        turnOn = other.turnOn;
        effect = other.effect;
        fadeIn = other.fadeIn;
        fadeOut = other.fadeOut;
    }
    public LightTurnOn turnOn() { return turnOn; }
    @Override public TimelineClip snapshot() {
        var copy=new LightTimelineClip(this);
        copy.restoreStateFrom(this);
        return copy;
    }
    @Override public void restoreStateFrom(TimelineClip source) {
        if(!(source instanceof LightTimelineClip light) || !lightId.equals(light.lightId))
            throw new IllegalArgumentException("Matching light clip required");
        super.restoreStateFrom(source);
        turnOn=light.turnOn;
        effect=light.effect;
        fadeIn=light.fadeIn;
        fadeOut=light.fadeOut;
    }
    public void setTurnOn(LightTurnOn turnOn) { this.turnOn = turnOn; }
    @Override public boolean hasSameStateAs(TimelineClip other) {
        return other instanceof LightTimelineClip light && lightId.equals(light.lightId)
                && Objects.equals(turnOn, light.turnOn) && effect.equals(light.effect)
                && Float.compare(fadeIn, light.fadeIn) == 0 && Float.compare(fadeOut, light.fadeOut) == 0
                && super.hasSameStateAs(other);
    }
    @Override public void offsetTime(float delta) {
        LightTurnOn shifted = turnOn == null ? null : turnOn.offset(delta);
        super.offsetTime(delta);
        turnOn = shifted;
    }
    public record KeyState(LightKeyframe key,float time,PointLight value,TimelineInterpolation interpolation) {}
    public record State(float start,float end,java.util.List<KeyState> keys,LightTurnOn turnOn,LightEffect effect,float fadeIn,float fadeOut) {}
    public State captureState() {
        return new State(getStartTime(),getEndTime(),getClipKeyframes().stream().map(k -> {
            var light=(LightKeyframe)k;return new KeyState(light,light.getTime(),light.value(),light.getInterpolation());
        }).toList(), turnOn, effect, fadeIn, fadeOut);
    }
    public void restoreState(State state) {
        clearKeyframes();super.setTimeRange(state.start(),state.end());
        turnOn = state.turnOn();
        effect = state.effect();
        fadeIn = state.fadeIn();
        fadeOut = state.fadeOut();
        for(var item:state.keys()) {
            item.key().setTime(item.time());item.key().setValue(item.value());item.key().setInterpolation(item.interpolation());addKeyframe(item.key());
        }
    }
    @Override public void addKeyframe(float time) { throw new IllegalArgumentException("Light keyframes require property values"); }
    public UUID lightId() { return lightId; }
    @Override public TimelineClip duplicateShallow() { return new LightTimelineClip(this); }
    @Override public void addKeyframe(ClipKeyframe key) {
        if(!(key instanceof LightKeyframe light) || !light.value().id().equals(lightId))
            throw new IllegalArgumentException("Light clips only accept matching light keyframes");
        super.addKeyframe(key);
    }
    /**
     * Phase 2.10-D.1 (P-01): Zero-allocation fast path when {@link #getClipKeyframes()} is already sorted
     * (the invariant maintained by {@code addKeyframe}/{@code moveKeyframe}), with automatic fallback sort
     * if any keyframe timestamp was mutated out-of-order mid-drag.
     */
    public PointLight sample(PointLight base, float time) {
        var raw = getClipKeyframes();
        int n = raw.size();
        if (n == 0) return base;
        LightKeyframe first = null;
        LightKeyframe prev = null;
        boolean sorted = true;
        for (int i = 0; i < n; i++) {
            if (!(raw.get(i) instanceof LightKeyframe cur)) continue;
            if (first == null) {
                first = cur;
            } else if (cur.getTime() < prev.getTime()) {
                sorted = false;
                break;
            }
            prev = cur;
        }
        if (first == null) return base;
        if (!sorted) {
            var keys = new java.util.ArrayList<LightKeyframe>(n);
            for (int i = 0; i < n; i++) {
                if (raw.get(i) instanceof LightKeyframe lk) keys.add(lk);
            }
            keys.sort(java.util.Comparator.comparing(LightKeyframe::getTime));
            return sampleSorted(keys, time);
        }
        if (time <= first.getTime()) return first.value();
        LightKeyframe a = first;
        for (int i = 0; i < n; i++) {
            if (!(raw.get(i) instanceof LightKeyframe b) || b == first) continue;
            if (time <= b.getTime()) {
                return evaluateSegment(a, b, time);
            }
            a = b;
        }
        return a.value();
    }

    private static PointLight sampleSorted(java.util.List<LightKeyframe> keys, float time) {
        LightKeyframe a = keys.getFirst();
        if (time <= a.getTime()) return a.value();
        for (int i = 1; i < keys.size(); i++) {
            LightKeyframe b = keys.get(i);
            if (time <= b.getTime()) {
                return evaluateSegment(a, b, time);
            }
            a = b;
        }
        return keys.getLast().value();
    }

    private static PointLight evaluateSegment(LightKeyframe a, LightKeyframe b, float time) {
        float span = b.getTime() - a.getTime();
        if (span <= 1e-7f) return b.value();
        float t = (time - a.getTime()) / span;
        if (a.getInterpolation() == TimelineInterpolation.STEP) return time < b.getTime() ? a.value() : b.value();
        if (a.getInterpolation() == TimelineInterpolation.SMOOTH) t = t * t * (3 - 2 * t);
        return interpolate(a.value(), b.value(), t);
    }

    public static PointLight interpolate(PointLight a, PointLight b, double t) {
        if (!Double.isFinite(t)) return b;
        t = Math.max(0, Math.min(1, t));
        double u = 1 - t;
        if (a.type() != b.type()) return t < 1 ? a : b;
        var anchors = a.anchors();
        if (a.type() == LightType.LINE) {
            if (anchors.size() == b.anchors().size()) {
                var list = new java.util.ArrayList<LightPoint>(anchors.size());
                for (int i = 0; i < anchors.size(); i++) {
                    var p = anchors.get(i);
                    var q = b.anchors().get(i);
                    list.add(new LightPoint(u * p.x() + t * q.x(), u * p.y() + t * q.y(), u * p.z() + t * q.z()));
                }
                anchors = java.util.List.copyOf(list);
            } else {
                // D-07: Deterministic discrete switch when anchor counts differ
                anchors = t < 1.0 ? a.anchors() : b.anchors();
            }
        }
        float yaw = a.yaw() + (float) t * angleDelta(a.yaw(), b.yaw());
        // Phase 2.10-D.1: Interpolate spotlight cone angle & softness while keeping structural rig fields discrete
        LightRig baseRig = t < 1.0 ? a.rig() : b.rig();
        float animAngle = (float) (u * a.rig().angle() + t * b.rig().angle());
        float animSoftness = (float) (u * a.rig().softness() + t * b.rig().softness());
        LightRig rig = baseRig.withCone(animAngle, animSoftness);
        return new PointLight(a.id(), a.name(), u * a.x() + t * b.x(), u * a.y() + t * b.y(), u * a.z() + t * b.z(),
                (float) (u * a.brightness() + t * b.brightness()), (float) (u * a.range() + t * b.range()), (float) (u * a.falloff() + t * b.falloff()),
                t < 1 ? a.enabled() : b.enabled(), a.type(), anchors, (float) (u * a.width() + t * b.width()), (float) (u * a.height() + t * b.height()),
                yaw, (float) (u * a.pitch() + t * b.pitch()), a.group(), rig);
    }
    private static float angleDelta(float a,float b) { return (float)(((b-a+180)%360+360)%360-180); }
    @Override public void setTimeRange(float start,float end) {
        if(!Float.isFinite(start)||!Float.isFinite(end)||start>end) throw new IllegalArgumentException("Invalid clip interval");
        if(Math.abs((end-start)-getLength())<1e-5f) {offsetTime(start-getStartTime());return;}
        float oldStart = getStartTime(), oldEnd = getEndTime();
        boolean trimmedLeft = start > oldStart + 1e-5f;
        boolean trimmedRight = end < oldEnd - 1e-5f;
        var keys=getClipKeyframes();
        var interpolation=TimelineInterpolation.LINEAR;
        for(var key:keys) if(key.getTime()<=start) interpolation=key.getInterpolation();
        PointLight left = (!keys.isEmpty() && trimmedLeft) ? sample(null, start) : null;
        PointLight right = (!keys.isEmpty() && trimmedRight) ? sample(null, end) : null;
        super.setTimeRange(start,end);
        // Only synthesize boundary keyframes when trimming inward so extending a clip never adds stray keyframes.
        if(left!=null && findKeyframeAt(start,1e-5f)==null) {
            var key=new LightKeyframe(start,left);key.setInterpolation(interpolation);addKeyframe(key);
        }
        if(right!=null && findKeyframeAt(end,1e-5f)==null) addKeyframe(new LightKeyframe(end,right));
    }
    @Override public void setStartTime(float start) { setTimeRange(start,getEndTime()); }
    @Override public void setEndTime(float end) { setTimeRange(getStartTime(),end); }
    @Override public void setLength(float length) { setTimeRange(getStartTime(),getStartTime()+Math.max(.05f,length)); }
}
