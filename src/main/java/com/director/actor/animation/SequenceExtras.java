package com.director.actor.animation;

import com.director.actor.animation.asset.*;
import com.director.actor.prop.PropEventParameters;
import com.director.actor.rig.skeleton.*;
import com.director.timeline.playback.entity.EntityActionEvent;
import org.joml.Vector3f;
import java.util.*;

/** Sparse local offsets, scale factors and timed effects. Keep the original props field on disk. */
public record SequenceExtras(Map<String,List<VectorKey>> translations,Map<String,List<VectorKey>> scales,
                             List<AnimationMarker> props) {
    public record VectorKey(float time,float x,float y,float z,InterpolationMode mode,BezierEase ease) {
        public VectorKey {
            if (!(time>=0 && Float.isFinite(time) && Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z))
                    || mode==null) throw new IllegalArgumentException("无效的向量关键帧");
        }
    }

    public SequenceExtras {
        translations=freeze(translations,false);
        scales=freeze(scales,true);
        props=List.copyOf(props);
        if (props.size()>256) throw new IllegalArgumentException("动作事件过多");
        var ids=new java.util.HashSet<java.util.UUID>();
        for (var marker:props) {
            if (marker.eventId()!=null && !ids.add(marker.eventId()))
                throw new IllegalArgumentException("重复的来源事件标识");
            var action=marker.resolvedAction();
            if (action==null || action.type()==null || marker.action()!=null && marker.sound()!=null)
                throw new IllegalArgumentException("每个序列标记需要一个有效事件");
            if (PropEventParameters.supports(action.type())) PropEventParameters.validate(action.type(),action.params());
            else switch (action.type()) {
                case PLAY_SOUND, SPAWN_PARTICLE, CAMERA_SHAKE ->
                        com.director.actor.prop.AnimationEventParameters.validateActor(null,action.type(),action.params());
                default -> throw new IllegalArgumentException("序列仅支持道具、音效、粒子和镜头震动");
            }
        }
    }

    private static Map<String,List<VectorKey>> freeze(Map<String,List<VectorKey>> source,boolean scale) {
        var result=new LinkedHashMap<String,List<VectorKey>>();
        for (var entry:source.entrySet()) {
            var keys=entry.getValue();
            if (ArticulatedPlayerRig.DEFINITION.findBoneIndex(entry.getKey())<0 || keys.isEmpty() || keys.size()>256)
                throw new IllegalArgumentException("无效的向量轨道");
            float last=-1;
            for (var key:keys) {
                if (key.time<=last || scale && Math.min(key.x,Math.min(key.y,key.z))<=0)
                    throw new IllegalArgumentException("缩放需为正值且关键帧须按时间排列");
                last=key.time;
            }
            result.put(entry.getKey(),List.copyOf(keys));
        }
        return Collections.unmodifiableMap(result);
    }

    int count(float duration) {
        int total=props.size();
        for (var marker:props) if (marker.time()>duration) throw new IllegalArgumentException("事件超出动作时长");
        for (var map:List.of(translations,scales)) for (var keys:map.values()) {
            if (keys.getLast().time>duration) throw new IllegalArgumentException("关键帧超出动作时长");
            total+=keys.size();
        }
        return total;
    }

    static SequenceExtras capture(AnimationAsset asset) {
        var moves=new LinkedHashMap<String,List<VectorKey>>();
        var sizes=new LinkedHashMap<String,List<VectorKey>>();
        asset.boneTracks().forEach((bone,track)->{
            var rest=asset.rig().bone(asset.rig().requireBoneIndex(bone)).restLocal();
            if (!track.translation().isEmpty()) moves.put(bone,keys(track.translation(),rest.translation(),false));
            if (!track.scale().isEmpty()) sizes.put(bone,keys(track.scale(),rest.scale(),true));
        });
        if (moves.isEmpty() && sizes.isEmpty() && asset.markers().isEmpty()) return null;
        // Match the numeric representation used by imported marker parameter maps.
        var json=new com.google.gson.Gson();
        var markers=asset.markers().stream().map(m->json.fromJson(json.toJson(m),AnimationMarker.class)).toList();
        return new SequenceExtras(moves,sizes,markers);
    }

    private static List<VectorKey> keys(KeyframeTrack<Vector3f> track,Vector3f rest,boolean scale) {
        return track.keyframes().stream().map(k->{
            var v=scale?k.value().div(rest):k.value().sub(rest);
            return new VectorKey(k.time(),v.x,v.y,v.z,k.interpolation(),k.ease());
        }).toList();
    }

    static void write(AnimationAsset asset,Set<String> bones,boolean scale,ActorPerformance.Step step,
                      float start,float amplitude,boolean mirror) {
        var extra=step==null || step.embedded()==null?null:step.embedded().extras();
        for (String bone:bones) {
            String id=SequenceMotion.target(bone,mirror);
            var rest=asset.rig().bone(asset.rig().requireBoneIndex(id)).restLocal();
            var base=scale?rest.scale():rest.translation();
            var track=asset.getOrCreateBoneTrack(id);
            var channel=scale?track.scale():track.translation();
            var keys=extra==null?null:(scale?extra.scales:extra.translations).get(bone);
            var value=base;
            if (keys==null) channel.put(start,base,InterpolationMode.SMOOTH);
            else for (var key:keys) {
                value=new Vector3f(key.x,key.y,key.z);
                if (scale) {
                    value.sub(1,1,1).mul(amplitude).add(1,1,1).max(new Vector3f(.0001f)).mul(base);
                } else {
                    if (mirror) value.x=-value.x;
                    value.mul(amplitude).add(base);
                }
                if (key==keys.getFirst() && key.time>0) channel.put(start,value,InterpolationMode.STEP);
                channel.put(start+key.time/step.speed(),value,key.mode,key.ease);
            }
            if (step!=null) {
                channel.put(start+step.duration(),value,InterpolationMode.SMOOTH);
                if (step.hold()>0) channel.put(step.endAt(start),value,InterpolationMode.SMOOTH);
            }
        }
    }

    void appendEvents(List<AnimationMarker> out,ActorPerformance.Recipe recipe,ActorPerformance.Step step,float start) {
        for (var marker:props) {
            var action=marker.action();
            float time=recipe.mapped(start+marker.time()/step.speed());
            if (marker.sound()!=null) {
                out.add(new AnimationMarker(time,marker.name(),marker.sound()));
                continue;
            }
            if (recipe.mirror() && PropEventParameters.supports(action.type())) {
                var p=new LinkedHashMap<>(action.params());
                for (String slot:List.of("slot","oldSlot","newSlot")) {
                    if ("MAIN_HAND".equals(p.get(slot))) p.put(slot,"OFF_HAND");
                    else if ("OFF_HAND".equals(p.get(slot))) p.put(slot,"MAIN_HAND");
                }
                for (String axis:List.of("X","Y","Z")) {
                    var left=p.remove("leftGrip"+axis);
                    var right=p.remove("rightGrip"+axis);
                    if (left!=null) p.put("rightGrip"+axis,left);
                    if (right!=null) p.put("leftGrip"+axis,right);
                }
                for (String key:List.of("offsetX","rotationY","rotationZ","leftGripX","rightGripX","elbowPoleX"))
                    if (p.get(key) instanceof Number n) p.put(key,-n.doubleValue());
                action=new EntityActionEvent(action.type(),p);
            }
            out.add(AnimationMarker.event(time,marker.name(),action));
        }
    }
}
