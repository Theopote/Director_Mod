package com.director.ui.actor.pose;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.actor.animation.asset.*;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.ActorRegistryManager;
import com.director.ui.timeline.commands.*;
import java.util.*;

/** Spawn owns the animation reference; no extra visible timeline clip is authored. */
public final class ActorEmbeddedAnimation {
    private ActorEmbeddedAnimation() {}
    /** The command owns detached state; an unbound Spawn itself retains no hidden data. */
    public static ActorAnimationAssetCommand.Change bindingChange(EntitySpawnClip spawn,String id) {
        EntityAnimationClip[] reference={null};
        return new ActorAnimationAssetCommand.Change(()->spawn.setBoneAnimationId(null),()->{
            if(reference[0]==null) {spawn.setBoneAnimationId(id);reference[0]=spawn.getBoneAnimation();}
            else spawn.restoreBoneAnimation(reference[0]);
        });
    }
    public static com.director.actor.rig.skeleton.RigPose authoringInput(TimelineModel model, TimelineTrack owner) {
        if (model == null || owner == null || owner.getActorTrackPayload() == null
                || owner.getActorTrackPayload().getActorRef() == null) return null;
        var actor=ActorRegistryManager.getInstance().getActor(owner.getActorTrackPayload().getActorRef().getActorId()).orElse(null);
        return com.director.actor.runtime.ActorRuntimeController.authoringInput(actor,owner.getActorTrackPayload(),model.getCurrentTime());
    }
    /** Only the selected visible wrapper may own key commands; never fall back to an active clip. */
    public static EntityAnimationClip selectedReference(TimelineModel model,TimelineTrack track) {
        if(model==null || track==null) return null;
        var selected=model.getSelectedClip();
        if(!(selected instanceof EntityTimelineClip wrapper) || wrapper.getParentTrack()!=track
                || !track.getClips().contains(wrapper) || track.getActorTrackPayload()==null) return null;
        EntityAnimationClip animation=wrapper.getEntityClip() instanceof EntityAnimationClip direct?direct
                :wrapper.getEntityClip() instanceof EntitySpawnClip spawn?spawn.getBoneAnimation():null;
        return animation!=null && visibleOwner(track,animation)==wrapper?animation:null;
    }
    public static List<EntityClip> clips(ActorTrack payload) {
        var clips=new ArrayList<EntityClip>(payload.getClips());
        for(var c:payload.getClips())if(c instanceof EntitySpawnClip spawn && spawn.getBoneAnimation()!=null)clips.add(spawn.getBoneAnimation());
        return clips;
    }
    /** Resolve derived animation references back to the existing visible owner; never create a wrapper. */
    public static EntityTimelineClip visibleOwner(TimelineTrack track,EntityAnimationClip animation) {
        if(track==null || animation==null || track.getActorTrackPayload()==null) return null;
        EntityClip owner=null;
        for(var clip:track.getActorTrackPayload().getClips()) {
            if(clip==animation || clip instanceof EntitySpawnClip spawn && spawn.getBoneAnimation()==animation) { owner=clip;break; }
        }
        var wrapper=owner==null?null:owner.getTimelineClip();
        return wrapper!=null && wrapper.getParentTrack()==track && track.getClips().contains(wrapper)?wrapper:null;
    }
    public static boolean bound(ActorTrack payload,EntityAnimationClip clip) {
        return clips(payload).contains(clip);
    }
    public static EntitySpawnClip target(TimelineModel model,TimelineTrack track) {
        if(model==null || track==null || track.getActorTrackPayload()==null)return null;
        return resolveSpawn(model,track);
    }
    private static EntitySpawnClip resolveSpawn(TimelineModel model,TimelineTrack track) {
        var spawn=com.director.ui.actor.gizmo.ActorTransformEditSession.resolveInitialSpawn(track.getActorTrackPayload(),model.getCurrentTime());
        return spawn!=null && ActorRootKeyframeEditing.editable(model,track,spawn)?spawn:null;
    }
    /** New channels follow the visible pose; already-authored channels retain asset-local values. */
    public static com.director.actor.rig.skeleton.RigPose seedNewChannels(AnimationAsset asset,float time,
            com.director.actor.rig.skeleton.PoseBlendSettings settings,com.director.actor.rig.skeleton.RigPose visible) {
        var pose=asset.sample(time,AnimationLoopMode.ONCE);
        if(settings.mode()!=com.director.actor.rig.skeleton.PoseLayer.BlendMode.OVERRIDE || visible==null
                || !com.director.actor.rig.skeleton.RigPoseComposer.sameLayout(asset.rig(),visible.rig())) return pose;
        for(int i=0;i<asset.rig().boneCount();i++) {
            int missing=com.director.actor.rig.skeleton.RigPose.ALL_CHANNELS & ~pose.authoredChannels(i);
            pose.setLocalTransform(i,visible.localTransform(i),missing);
        }
        return pose;
    }
    public static boolean keyFromPreview(ActorAnimationEditContext context,Collection<String> bones,
            InterpolationMode mode,int channels) {
        if(context==null || !context.isCurrent()) return false;
        var visible=authoringInput(context.model(),context.track());
        return ActorAnimationAuthoringService.keyPose(context,
                seedNewChannels(context.asset(),context.assetTime(),context.blendSettings(),visible),bones,mode,channels);
    }
    /** UI entry: capture the pose the user currently sees, before creating any authored channel. */
    public static boolean firstKeyFromPreview(TimelineModel model,TimelineTrack owner,String bone,int channel,InterpolationMode interpolation) {
        com.director.actor.rig.skeleton.RigPose visible=null;
        if(owner!=null && owner.getActorTrackPayload()!=null && owner.getActorTrackPayload().getActorRef()!=null) {
            var entity=com.director.actor.preview.ActorPreviewManager.getInstance().getPreview(owner.getActorTrackPayload().getActorRef().getActorId());
            if(entity instanceof com.director.actor.preview.ActorPosePreview preview) visible=preview.getFinalRigPose();
        }
        return firstKey(model,owner,bone,channel,interpolation,visible);
    }
    public static boolean firstKey(TimelineModel model,TimelineTrack owner,String bone,int channel,InterpolationMode interpolation) {
        return firstKey(model,owner,bone,channel,interpolation,null);
    }
    public static boolean firstKey(TimelineModel model,TimelineTrack owner,String bone,int channel,InterpolationMode interpolation,
            com.director.actor.rig.skeleton.RigPose visible) {
        if(bone==null || channel!=1 && channel!=2 && channel!=4)return false;
        return firstKeys(model,owner,List.of(bone),channel,interpolation,visible);
    }
    /** Create the selected channels and their binding as one undoable edit. */
    public static boolean firstKeys(TimelineModel model,TimelineTrack owner,Collection<String> bones,int channels,InterpolationMode interpolation,
            com.director.actor.rig.skeleton.RigPose visible) {
        if(bones==null || bones.isEmpty() || channels<=0 || (channels & ~7)!=0)return false;
        var spawn=target(model,owner);if(spawn==null || spawn.getBoneAnimationId()!=null)return false;
        var actor=ActorRegistryManager.getInstance().getActor(owner.getActorTrackPayload().getActorRef().getActorId()).orElse(null);
        var rig=actor==null?null:ActorRigCompatibility.resolveRig(actor).orElse(null);
        if(rig==null || bones.stream().anyMatch(bone->bone==null || rig.findBoneIndex(bone)<0))return false;
        String id="project:actor_"+UUID.randomUUID();
        var asset=new AnimationAsset(id,spawn.getName()+" 骨骼动作",rig,Math.max(.1f,spawn.getSourceOffset()+spawn.getLength()),AnimationLoopMode.ONCE);
        var pose=asset.sample(0,AnimationLoopMode.ONCE);
        // Final preview includes constraints. Only lower animation layers belong in new keys.
        visible=authoringInput(model,owner);
        if(spawn.getBlendSettings().mode()==com.director.actor.rig.skeleton.PoseLayer.BlendMode.OVERRIDE
                && visible!=null && com.director.actor.rig.skeleton.RigPoseComposer.sameLayout(rig,visible.rig()))
            pose=visible;
        float time=spawn.sourceTime(model.getCurrentTime());
        for(String bone:new LinkedHashSet<>(bones)) {
            var value=pose.localTransform(bone);
            for(int channel:new int[]{1,2,4}) if((channels & channel)!=0 && ActorBoneInspector.supports(rig,bone,channel)) {
                var track=asset.getOrCreateBoneTrack(bone);
                if(channel==1)track.translation().put(time,value.translation(),interpolation);
                else if(channel==2)track.rotation().put(time,value.rotation(),interpolation);
                else track.scale().put(time,value.scale(),interpolation);
            }
        }
        if(asset.boneTracks().isEmpty())return false;
        var library=AnimationAssetLibrary.getInstance();
        TimelineCommandBridge.execute(new ActorAnimationAssetCommand(model,"First actor bone keyframe",
                ()->{if(!model.getAllTracks().contains(owner) || owner.isLocked() || owner.isMuted() || model.isPlaying() || model.isScrubbing() || !owner.getActorTrackPayload().getClips().contains(spawn) || spawn.getBoneAnimationId()!=null)throw new IllegalArgumentException("演员动画目标已变化");},
                List.of(new ActorAnimationAssetCommand.Change(()->library.remove(id),()->{if(!library.addIfAbsent(asset))throw new IllegalArgumentException("动画资源冲突");}),
                        bindingChange(spawn,id))));
        return true;
    }
}
