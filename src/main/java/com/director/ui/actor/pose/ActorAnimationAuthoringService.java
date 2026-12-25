package com.director.ui.actor.pose;

import com.director.actor.animation.asset.*;
import com.director.actor.rig.skeleton.*;
import com.director.ui.timeline.commands.*;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import java.util.*;

/** Prepares mixed-channel edits off-model, then commits the entire selection once. */
public final class ActorAnimationAuthoringService {
    private static final float EPSILON = 1.0e-5f;
    private ActorAnimationAuthoringService() {}
    public enum Channel { TRANSLATION, ROTATION, SCALE }
    public record Key(String boneId, Channel channel, float time) {}
    public record Paste(String boneId, Channel channel, float time, Object value, InterpolationMode interpolation, BezierEase ease) {
        public Paste(String boneId, Channel channel, float time, Object value, InterpolationMode interpolation) {
            this(boneId, channel, time, value, interpolation, null);
        }
        public Paste {
            if (value instanceof Vector3f vector) value = new Vector3f(vector);
            else if (value instanceof Quaternionf rotation) value = new Quaternionf(rotation);
        }
    }

    public static boolean keyPose(ActorAnimationEditContext context, RigPose pose,
                                  Collection<String> bones, InterpolationMode mode, int channels) {
        if (context == null || !context.isCurrent() || pose == null || bones == null
                || !pose.rig().id().equals(context.asset().rigId())) return false;
        List<Paste> keys = new ArrayList<>();
        for (String id : new LinkedHashSet<>(bones)) {
            if (!hasBone(context.asset(), id)) return false;
            BoneTransform value = pose.localTransform(id);
            if ((channels & RigPose.TRANSLATION) != 0 && supports(context.asset(), id, Channel.TRANSLATION))
                keys.add(new Paste(id, Channel.TRANSLATION, context.assetTime(), value.translation(), mode));
            if ((channels & RigPose.ROTATION) != 0 && supports(context.asset(), id, Channel.ROTATION))
                keys.add(new Paste(id, Channel.ROTATION, context.assetTime(), value.rotation(), mode));
            if ((channels & RigPose.SCALE) != 0 && supports(context.asset(), id, Channel.SCALE))
                keys.add(new Paste(id, Channel.SCALE, context.assetTime(), value.scale(), mode));
        }
        return write(context, keys, true, "Key actor pose");
    }

    public static boolean setValue(ActorAnimationEditContext context,Key key,Object value) {
        if(context==null || key==null) return false;
        var track=context.asset().findBoneTrack(key.boneId()).orElse(null);
        var existing=track==null?null:frame(track,key);
        return existing!=null && write(context,List.of(new Paste(key.boneId(),key.channel(),key.time(),value,existing.interpolation(),existing.ease())),true,"Edit actor key value");
    }

    public static boolean paste(ActorAnimationEditContext context, Collection<Paste> keys) {
        return write(context, keys, false, "Paste actor keyframes");
    }

    private static boolean write(ActorAnimationEditContext context, Collection<Paste> keys,
                                 boolean overwrite, String description) {
        if (context == null || !context.isCurrent() || keys == null || keys.isEmpty()) return false;
        // CoW before mutating so project edits never rewrite the shared library object.
        var editable = com.director.actor.asset.project.ProjectAssetViews
                .ensureEditableAnimation(context.asset().id());
        if (editable.isPresent() && editable.get() != context.asset()) {
            context = ActorAnimationEditContext.capture(context.model(), context.track(), context.clip());
            if (context == null || context.asset() != editable.get() || !context.isCurrent()) return false;
        }
        Draft draft = new Draft(context.asset());
        if (context.assetTime() > context.duration() && context.canExtend() && Float.isFinite(context.assetTime()))
            draft.duration = context.assetTime();
        List<Key> destinations = new ArrayList<>();
        boolean changed = false;
        for (Paste key : keys) {
            if (key == null || !valid(context.asset(), new Key(key.boneId(), key.channel(), key.time()), draft.duration)
                    || !validValue(key.channel(), key.value())) return false;
            Key destination = new Key(key.boneId(), key.channel(), key.time());
            if (destinations.stream().anyMatch(existing -> sameKey(existing, destination))) return false;
            destinations.add(destination);
            BoneTrack target = draft.track(key.boneId());
            var existing = frame(target, destination);
            if (!overwrite && existing != null) return false;
            InterpolationMode mode = key.interpolation() == null ? InterpolationMode.SMOOTH : key.interpolation();
            BezierEase ease = mode == InterpolationMode.BEZIER
                    ? Objects.requireNonNullElse(key.ease(), existing != null && existing.ease() != null ? existing.ease() : BezierEase.DEFAULT)
                    : null;
            changed |= existing == null || !existing.value().equals(key.value()) || existing.interpolation() != mode
                    || !Objects.equals(existing.ease(), ease);
            put(target, destination, key.value(), mode, ease);
        }
        return changed && draft.commit(context, description,overwrite?null:destinations);
    }

    public static boolean delete(ActorAnimationEditContext context, Collection<Key> keys) {
        if (context == null || !context.isCurrent() || keys == null || keys.isEmpty()) return false;
        Draft draft = new Draft(context.asset());
        var source = resolveExisting(context.asset(), draft, keys);
        if (source.isEmpty()) return false;
        for (Key key : source) channel(draft.track(key.boneId()), key.channel()).removeAt(key.time());
        return draft.commit(context, "Delete actor keyframes",List.of());
    }

    // Resolve all approximate hits before changing the draft. Two hits on one key must
    // not cause the second hit to switch to a neighboring key after the first removal.
    private static Set<Key> resolveExisting(AnimationAsset asset, Draft draft, Collection<Key> keys) {
        Set<Key> resolved = new LinkedHashSet<>();
        for (Key key : keys) {
            if (!valid(asset, key)) return Set.of();
            var found = frame(draft.track(key.boneId()), key);
            if (found == null) return Set.of();
            resolved.add(new Key(key.boneId(), key.channel(), found.time()));
        }
        return resolved;
    }

    /** Change outgoing interpolation only; no new keys, time shifts or value changes. */
    public static boolean setInterpolation(ActorAnimationEditContext context, Collection<Key> keys,
                                           InterpolationMode mode) {
        return setInterpolation(context, keys, mode, null);
    }

    public static boolean setBezierEase(ActorAnimationEditContext context, Key key, BezierEase ease) {
        if (context == null || key == null || ease == null || !valid(context.asset(), key)) return false;
        var track = context.asset().findBoneTrack(key.boneId()).orElse(null);
        var existing = track == null ? null : frame(track, key);
        return existing != null && existing.interpolation() == InterpolationMode.BEZIER
                && setInterpolation(context, List.of(key), InterpolationMode.BEZIER, ease);
    }

    private static boolean setInterpolation(ActorAnimationEditContext context, Collection<Key> keys,
                                            InterpolationMode mode, BezierEase ease) {
        if(context==null || !context.isCurrent() || keys==null || keys.isEmpty() || mode==null) return false;
        Draft draft=new Draft(context.asset());
        boolean changed=false;
        for(var key:new LinkedHashSet<>(keys)) {
            if(!valid(context.asset(),key)) return false;
            var track=draft.track(key.boneId());
            var existing=frame(track,key);
            if(existing==null) return false;
            if(existing.interpolation()!=mode || ease != null && !ease.equals(existing.ease())) {
                changed=true;
                put(track,new Key(key.boneId(),key.channel(),existing.time()),existing.value(),mode,ease);
            }
        }
        return changed && draft.commit(context,"Change actor keyframe interpolation");
    }

    public static boolean moveTime(ActorAnimationEditContext context, Collection<Key> keys, float value) {
        if(context==null || !context.isCurrent() || context.distanceDriven() || keys==null || keys.isEmpty() || !Float.isFinite(value)
                || (context.loop() && context.loopMode()!=AnimationLoopMode.ONCE)) return false;
        double limit=Math.min(context.duration(),(context.end()-context.start())*(double)Math.max(.01f,context.speed()));
        return moveResolved(context, keys, value, true, limit);
    }

    public static boolean move(ActorAnimationEditContext context, Collection<Key> keys, float delta) {
        if (context == null || !context.isCurrent() || context.distanceDriven() || keys == null || keys.isEmpty()
                || !Float.isFinite(delta) || Math.abs(delta) <= EPSILON) return false;
        return moveResolved(context, keys, delta, false, context.duration());
    }

    private static boolean moveResolved(ActorAnimationEditContext context, Collection<Key> keys,
                                        float value, boolean numericEdit, double limit) {
        Draft draft = new Draft(context.asset());
        var source = resolveExisting(context.asset(), draft, keys);
        if (source.isEmpty()) return false;
        boolean absolute = numericEdit && source.size() == 1;
        List<Paste> moved = new ArrayList<>();
        for (Key key : source) {
            float time = absolute ? value : key.time() + value;
            if (time > limit || Math.abs(time - key.time()) <= EPSILON) return false;
            Key destination = new Key(key.boneId(), key.channel(), time);
            if (!valid(context.asset(), destination)) return false;
            BoneTrack target = draft.track(key.boneId());
            var before = frame(target, key);
            if (before == null) return false;
            moved.add(new Paste(key.boneId(), key.channel(), destination.time(), before.value(), before.interpolation(), before.ease()));
        }
        // Test against the remaining draft: a selected key and an unselected neighbor
        // can both fall within the destination's tolerance.
        for (Key key : source)
            if (!channel(draft.track(key.boneId()), key.channel()).removeAt(key.time())) return false;
        for (Paste paste : moved) {
            var target = draft.track(paste.boneId());
            var destination = new Key(paste.boneId(), paste.channel(), paste.time());
            if (frame(target, destination) != null) return false;
            put(target, destination, paste.value(), paste.interpolation(), paste.ease());
        }
        return draft.commit(context, "Move actor keyframes",moved.stream().map(p -> new Key(p.boneId(),p.channel(),p.time())).toList());
    }

    public static boolean mirror(ActorAnimationEditContext context, Collection<Float> times, InterpolationMode mode) {
        if (context == null || !context.isCurrent() || times == null || times.isEmpty()) return false;
        List<Paste> keys = new ArrayList<>();
        var rig=context.asset().rig();
        for (Float time : new LinkedHashSet<>(times)) {
            if(time==null || !Float.isFinite(time) || time<0 || time>context.asset().duration()) return false;
            var pose=context.asset().sample(time,AnimationLoopMode.ONCE);
            for(var bone:rig.bones()) {
                String target = bone.id();
                String source = opposite(rig, target);
                var sourceTrack = context.asset().findBoneTrack(source).orElse(null);
                var targetTrack = context.asset().findBoneTrack(target).orElse(null);
                var sampled = pose.localTransform(source);
                for (Channel channel : Channel.values()) {
                    if (!supports(context.asset(), target, channel)) continue;
                    if (channel != Channel.ROTATION
                            && (sourceTrack == null || channel(sourceTrack, channel).keyframes().isEmpty())
                            && (targetTrack == null || channel(targetTrack, channel).keyframes().isEmpty())) continue;
                    var sourceKey = sourceTrack == null ? null : frame(sourceTrack, new Key(source, channel, time));
                    Object value = switch (channel) {
                        case ROTATION -> sampled.rotation();
                        case TRANSLATION -> sampled.translation();
                        case SCALE -> sampled.scale();
                    };
                    keys.add(new Paste(target, channel, time, reflect(rig, source, target, channel, value),
                            sourceKey == null ? mode : sourceKey.interpolation(), sourceKey == null ? null : sourceKey.ease()));
                }
            }
        }
        return write(context, keys, true, "Mirror actor pose");
    }

    /** Copy only selected authored channels to their symmetric counterparts. */
    public static boolean mirrorSelection(ActorAnimationEditContext context,Collection<Key> selected) {
        if(context==null || !context.isCurrent() || selected==null || selected.isEmpty()) return false;
        var rig=context.asset().rig();var keys=new ArrayList<Paste>();
        for(var key:new LinkedHashSet<>(selected)) {
            if(!valid(context.asset(),key)) return false;
            var source=context.asset().findBoneTrack(key.boneId()).orElse(null);
            var value=source==null?null:frame(source,key);if(value==null) return false;
            String target=opposite(rig,key.boneId());
            if(!supports(context.asset(),target,key.channel())) return false;
            Object reflected = reflect(rig, key.boneId(), target, key.channel(), value.value());
            keys.add(new Paste(target,key.channel(),key.time(),reflected,value.interpolation(),value.ease()));
        }
        return write(context,keys,true,"Mirror selected actor keys");
    }

    private static Object reflect(RigDefinition rig, String source, String target, Channel channel, Object value) {
        return switch (channel) {
            case ROTATION -> ActorAnimationKeyframeEditing.mirrorAcrossX((Quaternionf) value);
            case SCALE -> value;
            case TRANSLATION -> {
                var delta = new Vector3f((Vector3f) value).sub(rig.bone(rig.requireBoneIndex(source)).restLocal().translation());
                delta.x = -delta.x;
                yield rig.bone(rig.requireBoneIndex(target)).restLocal().translation().add(delta);
            }
        };
    }
    private static String opposite(RigDefinition rig,String id) {
        String result;
        if (ArticulatedPlayerRig.PROP_MAIN_HAND.equals(id)) result = ArticulatedPlayerRig.PROP_OFF_HAND;
        else if (ArticulatedPlayerRig.PROP_OFF_HAND.equals(id)) result = ArticulatedPlayerRig.PROP_MAIN_HAND;
        else result = id.startsWith("left_")?"right_"+id.substring(5):id.startsWith("right_")?"left_"+id.substring(6):id;
        return rig.findBoneIndex(result)>=0?result:id;
    }

    private static boolean sameKey(Key a, Key b) {
        return Objects.equals(a.boneId(), b.boneId()) && a.channel() == b.channel()
                && Math.abs(a.time() - b.time()) <= EPSILON;
    }
    private static boolean hasBone(AnimationAsset asset, String id) {
        return id != null && asset.rig().bones().stream().anyMatch(bone -> bone.id().equals(id));
    }
    private static boolean valid(AnimationAsset asset, Key key) {
        return valid(asset, key, asset.duration());
    }
    private static boolean valid(AnimationAsset asset, Key key, float duration) {
        return key != null && key.channel() != null && Float.isFinite(key.time()) && key.time() >= 0
                && key.time() <= duration && hasBone(asset, key.boneId())
                && supports(asset, key.boneId(), key.channel());
    }
    private static boolean supports(AnimationAsset asset, String id, Channel channel) {
        var capability = asset.rig().bone(asset.rig().requireBoneIndex(id)).capabilities();
        return switch (channel) {
            case TRANSLATION -> capability.translation();
            case SCALE -> capability.scale();
            case ROTATION -> capability.rotation()
                    && !(HumanoidTopology.matches(asset.rig()) && HumanoidRig.ROOT.equals(id));
        };
    }
    private static boolean validValue(Channel channel, Object value) {
        if (channel == Channel.ROTATION) return value instanceof Quaternionf q && q.isFinite() && q.lengthSquared() > 0;
        return value instanceof Vector3f v && v.isFinite()
                && (channel != Channel.SCALE || v.x > 0 && v.y > 0 && v.z > 0);
    }
    private static KeyframeTrack<?> channel(BoneTrack track, Channel channel) {
        return switch (channel) {
            case TRANSLATION -> track.translation();
            case ROTATION -> track.rotation();
            case SCALE -> track.scale();
        };
    }
    private static ChannelKeyframe<?> frame(BoneTrack track, Key key) {
        return channel(track, key.channel()).findAt(key.time()).orElse(null);
    }
    private static void put(BoneTrack track, Key key, Object value, InterpolationMode mode, BezierEase ease) {
        switch (key.channel()) {
            case TRANSLATION -> track.translation().put(key.time(), (Vector3f)value, mode, ease);
            case ROTATION -> track.rotation().put(key.time(), (Quaternionf)value, mode, ease);
            case SCALE -> track.scale().put(key.time(), (Vector3f)value, mode, ease);
        }
    }

    private static BoneTrack copy(BoneTrack source) {
        BoneTrack target = new BoneTrack();
        if (source != null) copyInto(source, target);
        return target;
    }
    private static void copyInto(BoneTrack source, BoneTrack target) {
        copyChannel(source.translation(), target.translation());
        copyChannel(source.rotation(), target.rotation());
        copyChannel(source.scale(), target.scale());
    }
    private static <T> void copyChannel(KeyframeTrack<T> source, KeyframeTrack<T> target) {
        for (var key : List.copyOf(target.keyframes())) target.removeAt(key.time());
        for (var key : source.keyframes()) target.put(key.time(), key.value(), key.interpolation(), key.ease());
    }
    private static final class Draft {
        private final AnimationAsset asset;
        private final float beforeDuration;
        private float duration;
        private final Map<String, BoneTrack> original = new LinkedHashMap<>();
        private final Map<String, BoneTrack> before = new LinkedHashMap<>();
        private final Map<String, BoneTrack> after = new LinkedHashMap<>();
        Draft(AnimationAsset asset) { this.asset = asset; beforeDuration = duration = asset.duration(); }
        BoneTrack track(String id) {
            return after.computeIfAbsent(id, ignored -> {
                BoneTrack existing = asset.findBoneTrack(id).orElse(null);
                original.put(id, existing);
                before.put(id, copy(existing));
                return copy(existing);
            });
        }
        private void requireCommandSource(ActorAnimationEditContext context,Map<String,BoneTrack> expected,
                                          Map<String,BoneTrack> identities, float expectedDuration) {
            if(!context.isBoundAtDuration(expectedDuration)) throw new IllegalArgumentException("Animation target changed or is read-only");
            for(String id:after.keySet()) {
                var actual=asset.findBoneTrack(id).orElse(null);
                var value=expected.get(id);
                if(actual!=identities.get(id) || (actual!=null && (value==null
                        || !actual.translation().keyframes().equals(value.translation().keyframes())
                        || !actual.rotation().keyframes().equals(value.rotation().keyframes())
                        || !actual.scale().keyframes().equals(value.scale().keyframes()))))
                    throw new IllegalArgumentException("Bone keyframes changed; refusing to overwrite them");
            }
        }
        private void restoreSelection(ActorAnimationEditContext context,List<Key> keys) {
            var selection=ActorKeyframeSelection.getInstance();
            var current=selection.snapshot(context.model());
            if(current!=null && current.focused() && current.owner()==context.track()
                    && current.clip()==context.clip() && current.asset()==asset)
                selection.replace(context.model(),context.track(),context.clip(),asset,keys,true);
        }
        boolean commit(ActorAnimationEditContext context, String description) { return commit(context,description,null); }
        boolean commit(ActorAnimationEditContext context, String description,Collection<Key> selectedAfter) {
            if (!context.isCurrent()) return false;
            var selection=ActorKeyframeSelection.getInstance();
            var selectedBefore=selection.snapshot(context.model());
            boolean ownsSelection=selectedBefore!=null && selectedBefore.owner()==context.track()
                    && selectedBefore.clip()==context.clip() && selectedBefore.asset()==asset && selectedBefore.focused();
            var beforeKeys=ownsSelection?selectedBefore.keys():List.<Key>of();
            var afterKeys=selectedAfter==null?beforeKeys:List.copyOf(selectedAfter);
            boolean[] initial={true};
            Map<String, BoneTrack> targets = new LinkedHashMap<>();
            after.forEach((id, value) -> targets.put(id, original.get(id) == null ? new BoneTrack() : original.get(id)));
            TimelineCommandBridge.execute(new StateChangeCommand(context.model(), description,
                    () -> { requireCommandSource(context,after,targets,duration);
                        ActorAnimationEditingLifecycle.cancelTransientWork();
                        before.forEach((id, value) -> {
                        if (original.get(id) == null) asset.removeBoneTrack(id);
                        else { copyInto(value, targets.get(id)); asset.attachBoneTrack(id, targets.get(id)); }
                    }); asset.setDuration(beforeDuration); if(ownsSelection) restoreSelection(context,beforeKeys); },
                    () -> { requireCommandSource(context,before,original,beforeDuration);
                        if(!initial[0]) ActorAnimationEditingLifecycle.cancelTransientWork();
                        asset.setDuration(duration);
                        after.forEach((id, value) -> {
                        copyInto(value, targets.get(id));
                        asset.attachBoneTrack(id, targets.get(id));
                    }); if(ownsSelection) restoreSelection(context,afterKeys); initial[0]=false; }));
            return true;
        }
    }
}
