package com.director.actor.animation;

import com.director.actor.animation.asset.*;
import com.director.actor.animation.pack.MotionLink;
import com.director.actor.rig.skeleton.*;
import org.joml.Quaternionf;
import java.util.*;

/** A flat snapshot, or an unresolved publication step carrying only its timing and source. */
public record SequenceMotion(String name,float duration,Map<String,List<Key>> channels,MotionLink sourceLink) {
    public SequenceMotion(String name,float duration,Map<String,List<Key>> channels) {
        this(name,duration,channels,null);
    }
    private static final Set<String> SUPPORTED=Set.of("head","body","left_arm","right_arm");
    public record Key(float time,float x,float y,float z,float w,InterpolationMode mode,BezierEase ease) {
        public Key {
            float length=x*x+y*y+z*z+w*w;
            if (!(length>1e-8f && Float.isFinite(length) && time>=0 && Float.isFinite(time)) || mode==null)
                throw new IllegalArgumentException("无效的旋转关键帧");
        }
        Quaternionf rotation() { return new Quaternionf(x,y,z,w).normalize(); }
    }

    public SequenceMotion {
        if (name==null || name.isBlank() || name.length()>256 || !(duration>0 && duration<=300)
                || channels.isEmpty()!=(sourceLink!=null) || !SUPPORTED.containsAll(channels.keySet()))
            throw new IllegalArgumentException("仅支持 300 秒以内的人形上身旋转动作");
        var copy=new LinkedHashMap<String,List<Key>>();
        for (var entry:channels.entrySet()) {
            var keys=entry.getValue();
            if (keys.isEmpty() || keys.size()>256) throw new IllegalArgumentException("每个骨骼需有 1 到 256 个旋转关键帧");
            float last=-1;
            for (var key:keys) {
                if (key.time()<=last || key.time()>duration) throw new IllegalArgumentException("关键帧时间无效");
                last=key.time();
            }
            copy.put(entry.getKey(),List.copyOf(keys));
        }
        channels=Collections.unmodifiableMap(copy);
    }

    public static SequenceMotion capture(AnimationAsset asset) {
        if (asset.rig()!=HumanoidRig.DEFINITION && asset.rig()!=ArticulatedPlayerRig.DEFINITION)
            throw new IllegalArgumentException("请选择标准人形或关节玩家动作");
        if (!asset.markers().isEmpty()) throw new IllegalArgumentException("暂不支持带事件标记的动作");
        var channels=new LinkedHashMap<String,List<Key>>();
        for (var entry:asset.boneTracks().entrySet()) {
            var track=entry.getValue();
            if (track.isEmpty()) continue;
            if (!track.translation().isEmpty() || !track.scale().isEmpty())
                throw new IllegalArgumentException("暂不支持位移或缩放通道");
            var keys=new ArrayList<Key>();
            for (var frame:track.rotation().keyframes()) {
                var q=frame.value();
                keys.add(new Key(frame.time(),q.x,q.y,q.z,q.w,frame.interpolation(),frame.ease()));
            }
            channels.put(entry.getKey(),keys);
        }
        return new SequenceMotion(asset.name(),asset.duration(),channels);
    }

    void append(AnimationAsset target,Set<String> bones,float start,ActorPerformance.Step step,
                float amplitude,boolean mirror) {
        if (sourceLink!=null) throw new IllegalArgumentException("Unresolved motion reference");
        float end=start+step.duration();
        for (String bone:bones) {
            String dest=mirror?switch (bone) {
                case "left_arm" -> "right_arm";
                case "right_arm" -> "left_arm";
                default -> bone;
            }:bone;
            var track=target.getOrCreateBoneTrack(dest).rotation();
            var keys=channels.get(bone);
            var q=new Quaternionf();
            if (keys==null) track.put(start,q,InterpolationMode.SMOOTH);
            else for (var key:keys) {
                q=new Quaternionf().slerp(key.rotation(),amplitude).normalize();
                if (mirror) { q.y=-q.y; q.z=-q.z; }
                if (key==keys.getFirst() && key.time()>0) track.put(start,q,InterpolationMode.STEP);
                track.put(start+key.time()/step.speed(),q,key.mode(),key.ease());
            }
            // The outgoing segment belongs to the sequence, not the last source key.
            track.put(end,q,InterpolationMode.SMOOTH);
            if (step.hold()>0) track.put(end+step.hold(),q,InterpolationMode.SMOOTH);
        }
    }
}
