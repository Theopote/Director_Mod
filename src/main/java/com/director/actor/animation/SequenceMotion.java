package com.director.actor.animation;

import com.director.actor.animation.asset.*;
import com.director.actor.animation.pack.MotionLink;
import com.director.actor.rig.skeleton.*;
import org.joml.Quaternionf;
import java.util.*;

/** A flat snapshot, or an unresolved publication step carrying only its timing and source. */
public record SequenceMotion(String name,float duration,Map<String,List<Key>> channels,MotionLink sourceLink,SequenceExtras extras) {
    public SequenceMotion(String name,float duration,Map<String,List<Key>> channels,MotionLink sourceLink) {
        this(name,duration,channels,sourceLink,null);
    }
    public SequenceMotion(String name,float duration,Map<String,List<Key>> channels) {
        this(name,duration,channels,null);
    }
    static String target(String bone,boolean mirror) {
        if (!mirror) return bone;
        if (bone.startsWith("left_")) return "right_"+bone.substring(5);
        if (bone.startsWith("right_")) return "left_"+bone.substring(6);
        return bone;
    }
    public record Key(float time,float x,float y,float z,float w,InterpolationMode mode,BezierEase ease) {
        public Key {
            float length=x*x+y*y+z*z+w*w;
            if (!(length>1e-8f && Float.isFinite(length) && time>=0 && Float.isFinite(time)) || mode==null)
                throw new IllegalArgumentException("无效的旋转关键帧");
        }
        Quaternionf rotation() { return new Quaternionf(x,y,z,w).normalize(); }
    }

    public SequenceMotion {
        int extraCount=extras==null?0:extras.count(duration);
        if (name==null || name.isBlank() || name.length()>256 || !(duration>0 && duration<=300)
                || (sourceLink!=null && (extras!=null || !channels.isEmpty()))
                || (sourceLink==null && channels.isEmpty() && extraCount==0)
                || channels.keySet().stream().anyMatch(id->ArticulatedPlayerRig.DEFINITION.findBoneIndex(id)<0))
            throw new IllegalArgumentException("仅支持 300 秒以内的非空人形动作");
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

        var channels=new LinkedHashMap<String,List<Key>>();
        for (var entry:asset.boneTracks().entrySet()) {
            var track=entry.getValue();
            if (track.rotation().isEmpty()) continue;
            var keys=new ArrayList<Key>();
            for (var frame:track.rotation().keyframes()) {
                var q=frame.value();
                keys.add(new Key(frame.time(),q.x,q.y,q.z,q.w,frame.interpolation(),frame.ease()));
            }
            channels.put(entry.getKey(),keys);
        }
        return new SequenceMotion(asset.name(),asset.duration(),channels,null,SequenceExtras.capture(asset));
    }

    public int keyCount() {
        return channels.values().stream().mapToInt(List::size).sum()+(extras==null?0:extras.count(duration));
    }

    void append(AnimationAsset target,Set<String> bones,float start,ActorPerformance.Step step,
                float amplitude,boolean mirror) {
        if (sourceLink!=null) throw new IllegalArgumentException("Unresolved motion reference");
        float end=start+step.duration();
        for (String bone:bones) {
            String dest=target(bone,mirror);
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
