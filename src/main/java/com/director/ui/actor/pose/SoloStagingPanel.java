package com.director.ui.actor.pose;

import com.director.actor.ActorRegistryManager;
import com.director.timeline.model.TimelineModel;
import imgui.ImGui;
import imgui.flag.ImGuiSliderFlags;
import imgui.type.ImInt;
import net.minecraft.client.resource.language.I18n;
import java.util.Locale;
import java.util.UUID;

/** Bindings are local to the selected project actor, never part of a portable motion. */
final class SoloStagingPanel {
    private final ImInt timing=new ImInt();
    private final float[] strength={1};
    private UUID target;
    private boolean camera;
    private final imgui.type.ImBoolean atStops=new imgui.type.ImBoolean(false);
    boolean atStops() { return atStops.get(); }
    private String error;
    private SequenceTerrain.Blocked blocked;
    private SoloStaging.Plan blockedPlan;
    void cancelRouting() {
        detour.reset();
        blocked=null;
        blockedPlan=null;
    }
    private final SoloDetour detour=new SoloDetour();

    boolean routeControls(TimelineModel model,UUID actor,com.director.actor.animation.ActorPerformance.Recipe recipe,
                          SoloSequenceEditor editor,boolean disabled) {
        if (disabled || blocked==null || !editor.active()) { detour.reset(); return false; }
        var track=ActorAnimationAssetEditing.resolveActorTrack(model,actor);
        return detour.draw(model,track,recipe,editor,blocked,blockedPlan,terrain);
    }
    private final SequenceTerrain terrain=new SequenceTerrain();
    private final imgui.type.ImBoolean showRoutes=new imgui.type.ImBoolean(true);

    void clear() {
        cancelRouting();
        timing.set(0);
        target=null;
        camera=false;
        atStops.set(false);
        strength[0]=1;
        error=null;
    }

    private static String text(String key) { return I18n.translate("gui.director.actor.assets."+key); }
    SoloStaging.Timing timing() { return SoloStaging.Timing.values()[timing.get()]; }
    ActorCrowd.Gaze gaze() { return camera || target!=null?new ActorCrowd.Gaze(target,strength[0]):null; }
    boolean valid() { return error==null; }

    float draw(TimelineModel model,UUID actorId,com.director.actor.animation.ActorPerformance.Recipe recipe,float speed) {
        ImGui.separator();
        ImGui.textWrapped(text("solo_binding"));
        ImGui.setNextItemWidth(-1);
        ImGui.combo("##soloTiming",timing,new String[]{text("solo_playhead"),text("solo_fit"),text("solo_after")});
        var actors=ActorRegistryManager.getInstance().getAllActors().stream()
                .filter(actor->!actor.getActorId().equals(actorId)).toList();
        var choice=new ImInt(camera?1:0);
        String[] options=new String[actors.size()+2];
        options[0]=text("crowd_existing");
        options[1]=text("crowd_camera");
        for (int i=0;i<actors.size();i++) {
            var actor=actors.get(i);
            options[i+2]=text("crowd_focus")+" · "+actor.getName()+" ("+(i+1)+")";
            if (actor.getActorId().equals(target)) choice.set(i+2);
        }
        if (target!=null && choice.get()==0) {
            choice.set(options.length);
            options=java.util.Arrays.copyOf(options,options.length+1);
            options[options.length-1]=text("solo_missing");
        }
        ImGui.setNextItemWidth(-1);
        if (ImGui.combo("##soloGaze",choice,options) && choice.get()<actors.size()+2) {
            camera=choice.get()==1;
            target=choice.get()<2?null:actors.get(choice.get()-2).getActorId();
        }
        if (camera || target!=null) {
            if (recipe.hasMoves()) ImGui.checkbox(text("solo_stops"),atStops);
            ImGui.sliderFloat(text("crowd_strength")+"##solo",strength,.05f,1,"%.2f",ImGuiSliderFlags.AlwaysClamp);
            strength[0]=Float.isFinite(strength[0])?Math.clamp(strength[0],.05f,1):1;
        }
        if (recipe.hasMoves()) ImGui.checkbox(text("solo_show_routes"),showRoutes);
        error=null;
        blocked=null;
        blockedPlan=null;
        float resolvedSpeed=speed;
        try {
            if (target!=null && choice.get()>=actors.size()+2) throw new IllegalArgumentException(text("solo_missing"));
            var track=ActorAnimationAssetEditing.resolveActorTrack(model,actorId);
            var plan=SoloStaging.plan(track.getActorTrackPayload(),model.getCurrentTime(),recipe.duration(),speed,timing());
            ImGui.textWrapped(String.format(Locale.ROOT,"%.2f – %.2f s   ·   %.3f×",plan.start(),plan.end(),plan.speed()));
            resolvedSpeed=plan.speed();
            var payload=track.getActorTrackPayload();
            ActorMotionDrop.validateTrack(model,track,payload,actorId,plan.start(),plan.end(),null);
            blockedPlan=plan;
            var routes=SequenceRoutes.build(payload,plan,recipe,terrain);
            boolean allowPreview = !model.isPlaying() && !model.isScrubbing();
            if (!routes.isEmpty()) {
                if (allowPreview && showRoutes.get()) SequenceRoutePreview.show(model,routes,null);
                var first=routes.getFirst().from();
                var last=routes.getLast().to();
                ImGui.textWrapped(String.format(Locale.ROOT,text("solo_routes"),routes.size(),
                        first.x,first.y,first.z,last.x,last.y,last.z));
            }
            var focus=gaze();
            if (focus!=null) {
                var part=new ActorCrowd.Part(track,payload,actorId,"",null,null,plan.start(),plan.end(),plan.speed());
                var windows=SequenceRoutes.gazeWindows(part,routes,atStops());
                focus.validateTarget(model,windows);
                for (var window:windows) focus.checkMember(window);
            }
            return resolvedSpeed;
        } catch (IllegalArgumentException invalid) {
            if (!model.isPlaying() && !model.isScrubbing()
                    && showRoutes.get() && invalid instanceof SequenceTerrain.Blocked failure)
                SequenceRoutePreview.show(model,failure.completed,failure);
            if (invalid instanceof SequenceTerrain.Blocked failed) blocked=failed;
            error=invalid.getMessage();
            ImGui.textWrapped(error);
            return resolvedSpeed;
        }
    }
}
