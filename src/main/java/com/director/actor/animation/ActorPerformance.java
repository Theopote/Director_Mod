package com.director.actor.animation;

import com.director.actor.animation.asset.*;
import com.director.actor.rig.skeleton.*;
import java.util.*;

/** Bake a short performance to ordinary animation tracks, leaving path motion untouched. */
public enum ActorPerformance {
    GREETING("nod","wave"),
    BRIEFING("point","explain","nod"),
    CELEBRATION("cheer","wave","cheer"),
    FAREWELL("wave","bow"),
    APPLAUSE("clap"),
    WATCH("look_around","listen"),
    REACT("startle","point"),
    FESTIVAL("wave","cheer"),
    LABOR("hammer","hammer","wipe_brow"),
    DIG("shovel","inspect"),
    DELIVERY("lift_box","set_down","wipe_brow"),
    WAKE_UP("stretch","breathe"),
    WAITING("check_wrist","look_around","sigh"),
    PUZZLED("scratch_head","shrug"),
    REUNION("welcome","laugh"),
    DISAPPOINTED("shake_head","dejected","sigh"),
    PANIC("startle","cower","catch_breath"),
    GUIDE("beckon","show_way"),
    SENTRY("halt","salute"),
    COUNTER("guard","dodge","jab"),
    RETALIATE("recoil","angry","power_swing");

    private static final AnimationLibrary BUILTINS=new AnimationLibrary(true);
    private static final float TRANSITION=.2f;
    private final List<String> steps;

    ActorPerformance(String... steps) { this.steps=List.of(steps); }

    public List<String> motionIds() { return steps; }

    public static final int MAX_STEPS=24;
    private static final List<AnimationData> AVAILABLE=BUILTINS.getAllAnimations().stream()
            .filter(m->m.purpose()==AnimationData.Purpose.PERFORMANCE)
            .filter(m->!Set.of("graze","roar").contains(m.getId()))
            .filter(m->Collections.disjoint(m.controlledBones(),Set.of(HumanoidRig.LEFT_LEG,HumanoidRig.RIGHT_LEG)))
            .sorted(Comparator.comparing(AnimationData::getId)).toList();

    public static List<AnimationData> availableMotions() { return AVAILABLE; }
    public List<Step> defaultSteps() { return steps.stream().map(Step::new).toList(); }

    /** Hold extends the last pose. Transition leads into the following step. */
    /** Coordinates in the horizontal start-to-goal frame. The side distance is in blocks. */
    public record Via(float fraction,float side) {
        public Via {
            if (!(fraction>=-16 && fraction<=17 && Math.abs(side)<=64))
                throw new IllegalArgumentException("路径控制点超出范围");
        }
    }

    public record Destination(boolean relative,float x,float y,float z,boolean faceTravel,float turnSeconds,boolean ground,
                              Float bend,List<Via> via) {
        public Destination(boolean relative,float x,float y,float z,boolean faceTravel,float turnSeconds,boolean ground,Float bend) {
            this(relative,x,y,z,faceTravel,turnSeconds,ground,bend,null);
        }
        public Destination withVia(List<Via> points) {
            return new Destination(relative,x,y,z,faceTravel,turnSeconds,ground,null,points);
        }
        public Destination(boolean relative,float x,float y,float z,boolean faceTravel,float turnSeconds,boolean ground) {
            this(relative,x,y,z,faceTravel,turnSeconds,ground,null);
        }
        public float lateral() { return bend==null?0:bend; }
        public Destination(boolean relative,float x,float y,float z,boolean faceTravel,float turnSeconds) {
            this(relative,x,y,z,faceTravel,turnSeconds,false);
        }
        public Destination(boolean relative,float x,float y,float z,boolean faceTravel) {
            this(relative,x,y,z,faceTravel,.35f);
        }
        public Destination {
            if (bend!=null && !(Math.abs(bend)<=8)) throw new IllegalArgumentException("绕行偏移超出范围");
            if (bend!=null && bend==0) bend=null;
            if (via!=null) {
                if (via.size()>32 || bend!=null) throw new IllegalArgumentException("路径控制点无效");
                via=via.isEmpty()?null:List.copyOf(via);
            }
            if (!(turnSeconds>=0 && turnSeconds<=2)) throw new IllegalArgumentException("转身时长无效");
            if (!(Math.abs(x)<=30000000 && Math.abs(y)<=30000000 && Math.abs(z)<=30000000))
                throw new IllegalArgumentException("移动坐标无效");
        }
    }

    public record Step(String motion,float speed,float amplitude,float hold,float transition,
                       SequenceMotion embedded,Destination destination,UUID stepId) {
        public Step(String motion,float speed,float amplitude,float hold,float transition,
                    SequenceMotion embedded,Destination destination) {
            this(motion,speed,amplitude,hold,transition,embedded,destination,null);
        }
        public Step independentCopy() {
            return embedded==null?this:new Step(motion,speed,amplitude,hold,transition,embedded,destination,UUID.randomUUID());
        }

        public Step(String motion,float speed,float amplitude,float hold,float transition,SequenceMotion embedded) {
            this(motion,speed,amplitude,hold,transition,embedded,null);
        }
        public Step(String motion,float speed,float amplitude,float hold,float transition) {
            this(motion,speed,amplitude,hold,transition,null);
        }
        public Step(SequenceMotion motion) { this("embedded",1,1,0,TRANSITION,Objects.requireNonNull(motion)); }
        public Step(String motion) { this(motion,1,1,0,TRANSITION); }
        public Step {
            boolean validMotion=destination!=null
                    ? "move".equals(motion) && embedded==null && speed==1 && amplitude==1 && hold>=.2f
                    : embedded!=null ? "embedded".equals(motion) : "wait".equals(motion)
                    ? speed==1 && amplitude==1 && hold>=.05f
                    : AVAILABLE.stream().anyMatch(m->m.getId().equals(motion));
            if (!validMotion
                    || !(speed>=.25f && speed<=4 && amplitude>=.1f && amplitude<=1.5f
                    && hold>=0 && hold<=10 && transition>=.05f && transition<=2))
                throw new IllegalArgumentException("无效的表演步骤");
        }
        public static Step pause(float seconds,float transition) { return new Step("wait",1,1,seconds,transition); }
        public static Step move(Destination target,float seconds,float transition) {
            return new Step("move",1,1,seconds,transition,null,Objects.requireNonNull(target));
        }
        public boolean waiting() { return motion.equals("wait") || destination!=null; }
        public float endAt(float start) { return start+duration()+hold; }
        public AnimationData action() { return BUILTINS.get(motion).orElseThrow(); }
        public float duration() { return waiting()?0:(embedded!=null?embedded.duration():action().getDuration())/speed; }
    }

    /** Piecewise time scaling in recipe seconds. The clock is continuous at each boundary. */
    public record RateChange(float at,float scale) {
        public RateChange {
            if (!(at>0 && Float.isFinite(at) && scale>=.0625f && scale<=16))
                throw new IllegalArgumentException("Invalid linked speed");
        }
    }

    public record Recipe(ActorPerformance preset,float amplitude,int repeats,boolean mirror,int seed,
                         float fadeIn,float fadeOut,List<Step> customSteps,List<RateChange> clock) {
        public Recipe(ActorPerformance preset,float amplitude,int repeats,boolean mirror,int seed,
                      float fadeIn,float fadeOut,List<Step> customSteps) {
            this(preset,amplitude,repeats,mirror,seed,fadeIn,fadeOut,customSteps,null);
        }
        public Recipe withClock(List<RateChange> value) {
            return Objects.equals(value,clock)?this:new Recipe(preset,amplitude,repeats,mirror,seed,fadeIn,fadeOut,customSteps,value);
        }
        public float mapped(float time) {
            if (clock==null) return time;
            float start=0,result=0,scale=1;
            for (var change:clock) {
                if (time<=change.at()) break;
                result+=(change.at()-start)*scale;
                start=change.at();
                scale=change.scale();
            }
            return result+(time-start)*scale;
        }
        public Recipe(ActorPerformance preset,float amplitude,int repeats,boolean mirror,int seed,
                      float fadeIn,float fadeOut) {
            this(preset,amplitude,repeats,mirror,seed,fadeIn,fadeOut,null);
        }
        public Recipe {
            Objects.requireNonNull(preset);
            if (clock!=null) {
                clock=List.copyOf(clock);
                if (clock.isEmpty() || clock.size()>6) throw new IllegalArgumentException("Invalid rate count");
                float last=0;
                for (var change:clock) {
                    if (change.at()<=last) throw new IllegalArgumentException("Reversed ensemble cues");
                    last=change.at();
                }
            }
            if (customSteps!=null) {
                if (customSteps.isEmpty() || customSteps.size()>MAX_STEPS)
                    throw new IllegalArgumentException("表演步骤数量超出范围");
                customSteps=List.copyOf(customSteps);
                var identities=new HashSet<UUID>();
                for (var step:customSteps) if (step.stepId()!=null && !identities.add(step.stepId()))
                    throw new IllegalArgumentException("重复的动作步骤标识");
                if (customSteps.stream().allMatch(Step::waiting))
                    throw new IllegalArgumentException("至少保留一个动作");
            }
            if (!(amplitude>=.1f && amplitude<=1.5f) || repeats<1 || repeats>8 ||
                    !(fadeIn>=0 && fadeIn<=2 && fadeOut>=0 && fadeOut<=2) || seed<0 || seed>9999)
                throw new IllegalArgumentException("表演参数超出范围");
        }

        public List<Step> sequence() { return customSteps==null ? preset.defaultSteps() : customSteps; }

        // One clock for the duration readout and the generated keys.
        private float schedule(java.util.function.BiConsumer<Step,Float> emit) {
            var sequence=sequence();
            float time=0;
            for (int cycle=0;cycle<repeats;cycle++) {
                time+=fadeIn;
                for (int i=0;i<sequence.size();i++) {
                    var step=sequence.get(i);
                    if (emit!=null) emit.accept(step,time);
                    time=step.endAt(time);
                    if (i+1<sequence.size()) time+=step.transition();
                }
                time+=fadeOut;
                if (emit!=null && (fadeOut>0 || (cycle+1<repeats && fadeIn>0))) emit.accept(null,time);
            }
            return time;
        }

        public float duration() { return mapped(rawDuration()); }

        public float rawDuration() { return schedule(null); }

        public float unmapped(float seconds) {
            if (clock==null) return seconds;
            float start=0,elapsed=0,scale=1;
            for (var change:clock) {
                float end=elapsed+(change.at()-start)*scale;
                if (seconds<=end) break;
                elapsed=end;
                start=change.at();
                scale=change.scale();
            }
            return start+(seconds-elapsed)/scale;
        }

        public record EventOrigin(String step,int occurrence,String marker,int duplicate) {
            UUID id() {
                return UUID.nameUUIDFromBytes(("director/event/"+step+"/"+occurrence+"/"+marker+"/"+duplicate)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        }

        private static String markerKey(AnimationMarker marker) {
            if (marker.eventId()!=null) return "id:"+marker.eventId();
            var action=marker.resolvedAction();
            // Legacy inputs have no persistent identity. Match the source, before mirroring or retiming.
            var signature=List.of(marker.name(),marker.time(),action.type(),new TreeMap<>(action.params()));
            return "legacy:"+UUID.nameUUIDFromBytes(EVENT_JSON.toJson(signature)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        private static final com.google.gson.Gson EVENT_JSON=new com.google.gson.Gson();

        /** Derive one stable ID per step instance, repetition and source marker. */
        public Map<EventOrigin,AnimationMarker> eventOrigins() {
            var result=new LinkedHashMap<EventOrigin,AnimationMarker>();
            var counts=new HashMap<String,Integer>();
            schedule((step,start)->{
                if (step==null || step.embedded()==null || step.embedded().extras()==null) return;
                var extras=step.embedded().extras();
                if (extras.props().isEmpty()) return;
                var events=new ArrayList<AnimationMarker>();
                extras.appendEvents(events,this,step,start);
                var keys=extras.props().stream().map(Recipe::markerKey).toList();
                String key=step.stepId()!=null?"id:"+step.stepId():
                        "legacy:"+UUID.nameUUIDFromBytes(EVENT_JSON.toJson(keys.stream().sorted().toList())
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                int occurrence=counts.merge(key,1,Integer::sum);
                var duplicates=new HashMap<String,Integer>();
                for (int i=0;i<events.size();i++) {
                    String marker=keys.get(i);
                    var origin=new EventOrigin(key,occurrence,marker,duplicates.merge(marker,1,Integer::sum));
                    var event=events.get(i);
                    if (step.stepId()!=null || extras.props().get(i).eventId()!=null)
                        event=event.identified(origin.id());
                    result.put(origin,event);
                }
            });
            return result;
        }

        /** Seconds from clip start to a point within a first-cycle step, excluding its trailing hold. */
        public float cueTime(int index,float progress) {
            var steps=sequence();
            var target=steps.get(index);
            if (!(progress>=0 && progress<=1)) throw new IllegalArgumentException("Invalid cue progress");
            float start=fadeIn;
            for (int i=0;i<index;i++) {
                var step=steps.get(i);
                start=step.endAt(start)+step.transition();
            }
            return mapped(start+progress*(target.waiting()?target.hold():target.duration()));
        }

        public boolean hasMoves() {
            return customSteps!=null && customSteps.stream().anyMatch(step->step.destination()!=null);
        }

        public void forEachMove(java.util.function.BiConsumer<Step,Float> visitor) {
            if (hasMoves()) schedule((step,time)->{
                if (step!=null && step.destination()!=null) visitor.accept(step,time);
            });
        }

        public AnimationAsset bake(String id,String name,RigDefinition rig) {
            return preset.generate(id,name,rig,this);
        }
    }

    public AnimationAsset bake(String id,String name,RigDefinition rig,float amplitude,int repeats) {
        return new Recipe(this,amplitude,repeats,false,0,TRANSITION,TRANSITION).bake(id,name,rig);
    }

    private AnimationAsset generate(String id,String name,RigDefinition rig,Recipe recipe) {
        var random=new Random(recipe.seed());
        if (rig!=HumanoidRig.DEFINITION && rig!=ArticulatedPlayerRig.DEFINITION)
            throw new IllegalArgumentException("表演需要标准人形或关节玩家骨骼");
        var bones=new LinkedHashSet<String>();
        var moves=new LinkedHashSet<String>();
        var sizes=new LinkedHashSet<String>();
        for (var step:recipe.sequence()) {
            if (step.embedded()!=null) {
                if (step.embedded().sourceLink()!=null) throw new IllegalArgumentException("动作引用尚未解析");
                bones.addAll(step.embedded().channels().keySet());
                var extra=step.embedded().extras();
                if (extra!=null) {
                    moves.addAll(extra.translations().keySet());
                    sizes.addAll(extra.scales().keySet());
                }
            }
            else if (!step.waiting()) bones.addAll(step.action().controlledBones());
        }
        for (var ids:List.of(bones,moves,sizes)) for (String bone:ids)
            if (rig.findBoneIndex(bone)<0) throw new IllegalArgumentException("当前骨骼缺少 "+bone+"，请选择关节玩家");
        var rest=new RigPose(rig);
        var asset=new AnimationAsset(id,name,rig,1,AnimationLoopMode.ONCE);
        asset.setRecipe(recipe);
        asset.setCategory("Performance");
        asset.setPurpose(AnimationData.Purpose.PERFORMANCE);
        write(asset,bones,rest,rest,0,recipe.amplitude(),recipe.mirror());
        SequenceExtras.write(asset,moves,false,null,0,1,recipe.mirror());
        SequenceExtras.write(asset,sizes,true,null,0,1,recipe.mirror());
        float duration=recipe.schedule((step,time)->{
            float amplitude=step==null || step.waiting()?1:Math.min(1.5f,recipe.amplitude()*step.amplitude())
                    *(recipe.seed()==0 ? 1f : .82f+.18f*random.nextFloat());
            SequenceExtras.write(asset,moves,false,step,time,amplitude,recipe.mirror());
            SequenceExtras.write(asset,sizes,true,step,time,amplitude,recipe.mirror());
            if (step==null) {
                write(asset,bones,rest,rest,time,recipe.amplitude(),recipe.mirror());
                return;
            }
            if (step.waiting()) {
                write(asset,bones,rest,rest,time,1,recipe.mirror());
                write(asset,bones,rest,rest,time+step.hold(),1,recipe.mirror());
                return;
            }
            if (step.embedded()!=null) {
                step.embedded().append(asset,bones,time,step,amplitude,recipe.mirror());
                return;
            }
            var action=step.action();
            RigPose pose=rest;
            for (var key:action.getKeyframes()) {
                pose=LegacyHumanoidPoseAdapter.rotations(action.sampleAt(key.getTime()),rig,action.controlledBones());
                write(asset,bones,rest,pose,time+key.getTime()/step.speed(),amplitude,recipe.mirror());
            }
            if (step.hold()>0)
                write(asset,bones,rest,pose,time+step.duration()+step.hold(),amplitude,recipe.mirror());
        });
        // Sample boundaries on the unmodified channels before retiming. A rate change can
        // fall between source keys, including inside an embedded animation.
        if (recipe.clock()!=null) {
            for (var entry:List.copyOf(asset.boneTracks().entrySet())) {
                var original=entry.getValue();
                var result=new BoneTrack();
                retime(recipe,original.rotation(),result.rotation());
                retime(recipe,original.translation(),result.translation());
                retime(recipe,original.scale(),result.scale());
                asset.attachBoneTrack(entry.getKey(),result);
            }
        }
        asset.setDuration(recipe.mapped(duration));
        var markers=recipe.eventOrigins();
        if (!markers.isEmpty()) asset.setMarkers(List.copyOf(markers.values()));
        return asset;
    }

    private static <T> void retime(Recipe recipe,KeyframeTrack<T> original,KeyframeTrack<T> result) {
        var keys=original.keyframes();
        for (var key:keys)
            result.put(recipe.mapped(key.time()),key.value(),key.interpolation(),key.ease());
        for (var change:recipe.clock()) {
            float at=change.at();
            if (keys.isEmpty() || at<=keys.getFirst().time() || at>=keys.getLast().time()
                    || original.findAt(at).isPresent()) continue;
            var previous=keys.getFirst();
            for (var key:keys) {
                if (key.time()>=at) break;
                previous=key;
            }
            result.put(recipe.mapped(at),original.sample(at,previous.value()),
                    previous.interpolation(),previous.ease());
        }
    }

    private static void write(AnimationAsset asset,Set<String> bones,RigPose rest,RigPose pose,float time,float amplitude,boolean mirror) {
        for (String bone:bones) {
            var rotation=rest.localTransform(bone).rotation().slerp(pose.localTransform(bone).rotation(),amplitude).normalize();
            String target=SequenceMotion.target(bone,mirror);
            if (mirror) {
                rotation.y=-rotation.y;
                rotation.z=-rotation.z;
            }
            asset.getOrCreateBoneTrack(target).rotation().put(time,rotation,InterpolationMode.SMOOTH);
        }
    }
}
