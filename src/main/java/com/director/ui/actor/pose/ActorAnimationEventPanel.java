package com.director.ui.actor.pose;

import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.EntityActionEvent;
import com.director.actor.prop.*;
import imgui.ImGui;
import imgui.type.*;
import java.util.*;

/** Animation source events: explicit application, clock and parameter visibility. */
public final class ActorAnimationEventPanel {
    static String tr(String key) { return com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.event_editor." + key); }
    private TimelineModel sourceModel;
    private TimelineTrack sourceOwner;
    private EntityAnimationClip source;
    private List<AnimationEvent> before=List.of();
    private int index=-1;
    private final ImFloat time=new ImFloat(.5f);
    private AnimationEvent.Timing timing=AnimationEvent.Timing.CLIP;
    private EntityActionClip.ActionType type=EntityActionClip.ActionType.PLAY_SOUND;
    private Map<String,Object> params=new LinkedHashMap<>();
    private final ImString propFilter = new ImString(64);
    private String message="";
    private final ActorAnimationEventTimeline timeline = new ActorAnimationEventTimeline();
    private void load(AnimationEvent event) {
        time.set(event.getNormalizedTime());timing=event.getTiming();type=event.getAction().type();params=new LinkedHashMap<>(PropEventParameters.copy(event.getAction().params(),false));
    }
    public void render(TimelineModel model,EntityAnimationClip clip) {
        if(!ImGui.collapsingHeader(tr("title"))) { timeline.cancel(); return; }
        var owner=clip.getTimelineClip()==null?null:clip.getTimelineClip().getParentTrack();
        render(model, owner, clip, true);
    }

    void renderCanvasLane(TimelineModel model, TimelineTrack owner, EntityAnimationClip clip, float duration,
                          float start, float end, float x, float y, float width, boolean hovered) {
        timeline.renderAssetLane(model, owner, clip, duration, start, end, x, y, width, hovered, this::beginDraft);
    }

    private void beginDraft(ActorAnimationEventTimeline.DraftSeed seed) {
        index = before.size();
        time.set(seed.phase());
        timing = seed.timing();
        type = EntityActionClip.ActionType.PLAY_SOUND;
        params = defaults(type);
        message = "";
    }

    private void syncSource(TimelineModel model, TimelineTrack owner, EntityAnimationClip clip) {
        if (sourceModel == model && sourceOwner == owner && source == clip && before.equals(clip.getEvents())) return;
        sourceModel = model;
        sourceOwner = owner;
        source = clip;
        before = ActorAnimationEventEditing.copy(clip.getEvents());
        index = -1;
        propFilter.set("");
        message = "";
    }

    private void render(TimelineModel model, TimelineTrack owner, EntityAnimationClip clip, boolean showList) {
        ImGui.pushID("eventEditorTimeline");
        try { renderContents(model, owner, clip, showList); }
        finally { ImGui.popID(); }
    }

    private void renderContents(TimelineModel model, TimelineTrack owner, EntityAnimationClip clip, boolean showList) {
        syncSource(model, owner, clip);
        timeline.render(model, owner, clip, this::beginDraft);
        syncSource(model, owner, clip);
        if (showList) com.director.ui.properties.actor.ActorPropertyBreadcrumb.render(
                owner, clip, clip.getAnimationId(), index >= 0 ? List.of("Event #" + (index + 1)) : List.of());
        boolean writable=ActorAnimationEventEditing.editable(model,owner,clip)&&ActorAnimationEventTimeline.canSeek(model);
        if (showList) ImGui.textWrapped(tr("clocks"));
        for(int i=0;showList && i<before.size();i++) {
            var event=before.get(i);
            if(ImGui.selectable(String.format("%.3f · %s · %s##event%d",event.getNormalizedTime(),tr(event.getTiming()==AnimationEvent.Timing.CLIP?"clip_clock":"asset_clock"),event.getAction().type().getDisplayName(),i),index==i)) {
                index=i;load(event);
                message=ActorAnimationEventTimeline.seek(model,owner,clip,event)?"":tr("seek_failed");
            }
        }
        ImGui.beginDisabled(!writable);
        if(showList && ImGui.button(tr("add"))) {
            float seedPhase = 0.5f;
            float duration = clip.getEndTime() - clip.getStartTime();
            if (model != null && duration > 1e-4f) {
                float raw = (model.getCurrentTime() - clip.getStartTime()) / duration;
                if (Float.isFinite(raw)) seedPhase = Math.clamp(raw, 0f, 1f);
            }
            beginDraft(new ActorAnimationEventTimeline.DraftSeed(AnimationEvent.Timing.CLIP, seedPhase));
        }
        if(index>=0) {
            ImGui.inputFloat(tr("time"),time);
            if(ImGui.isItemHovered()) ImGui.setTooltip("Normalized event trigger position in [0.0, 1.0].");
            var clock=new ImInt(timing.ordinal());if(ImGui.combo(tr("clock"),clock,new String[]{tr("clip_clock"),tr("asset_clock")})) timing=AnimationEvent.Timing.values()[clock.get()];
            if(ImGui.isItemHovered()) ImGui.setTooltip("CLIP fires once per clip span; ASSET fires on each animation loop cycle.");
            renderParameters(owner,false);
            if(ImGui.button(tr("apply"))) {
                try {
                    if(!Float.isFinite(time.get())||time.get()<0||time.get()>1) throw new IllegalArgumentException(tr("invalid_time"));
                    var next=new ArrayList<>(before);var event=new AnimationEvent(time.get(),new EntityActionEvent(type,params),timing);
                    if(index==next.size()) next.add(event);else next.set(index,event);
                    ActorAnimationEventEditing.replace(model,owner,clip,before,next);
                    before = ActorAnimationEventEditing.copy(clip.getEvents());
                    index=-1;message=tr("applied");
                } catch(RuntimeException failure){message=failure.getMessage();}
            }
            if(index>=0&&index<before.size()) {ImGui.sameLine();if(ImGui.button(tr("delete"))) {
                try {var next=new ArrayList<>(before);next.remove(index);ActorAnimationEventEditing.replace(model,owner,clip,before,next);index=-1;}
                catch(RuntimeException failure){message=failure.getMessage();}
            }}
        }
        ImGui.endDisabled();
        if(index>=0) { ImGui.sameLine(); if(ImGui.button(tr("cancel"))) { index=-1; message=""; } }
        if(!message.isEmpty()) ImGui.textWrapped(message);
    }

    private void inputText(String key,String label) {
        var value=new imgui.type.ImString(params.get(key) instanceof String text?text:"",256);
        if(ImGui.inputText(label+"##event:"+key,value)) params.put(key,value.get());
    }
    private void inputFloat(String key,String label,float fallback) {
        var value=new ImFloat(params.get(key) instanceof Number n?n.floatValue():fallback);
        if(ImGui.inputFloat(label+"##event:"+key,value) || !params.containsKey(key)) params.put(key,value.get());
    }
    private static Map<String,Object> defaults(EntityActionClip.ActionType type) {
        if (PropEventParameters.supports(type)) {
            return new LinkedHashMap<>(PropEventParameters.authoringDefaults(type));
        }
        return switch(type) {
            case PLAY_SOUND -> new LinkedHashMap<>(Map.of("soundId","minecraft:entity.player.attack.sweep","volume",.8f,"pitch",1f));
            case SPAWN_PARTICLE -> new LinkedHashMap<>(Map.of("particle","POOF","count",8,"spread",.25f,"speed",.02f));
            case CAMERA_SHAKE -> new LinkedHashMap<>(Map.of("intensity",.25f,"duration",.35f,"frequency",14f));
            case SET_VISIBILITY -> new LinkedHashMap<>(Map.of("visible",true));
            default -> new LinkedHashMap<>();
        };
    }

    void setAction(EntityActionEvent action) {
        type=action==null?EntityActionClip.ActionType.PLAY_SOUND:action.type();
        params=action==null?defaults(type):new LinkedHashMap<>(action.params());
        propFilter.set("");
    }

    EntityActionEvent checkedAction() {
        AnimationEventParameters.validateActor(null,type,params);
        return new EntityActionEvent(type,Map.copyOf(params));
    }

    void renderParameters(TimelineTrack owner,boolean asset) {
            if(ImGui.beginCombo(tr("action"),type.getDisplayName())) {
                for(var candidate:AnimationEventParameters.supported())
                    if((!asset || candidate!=EntityActionClip.ActionType.SET_VISIBILITY) && ImGui.selectable(candidate.getDisplayName(),type==candidate)) {
                        type=candidate;
                        params=PropEventParameters.supports(type)
                                ? new LinkedHashMap<>(PropEventParameters.sanitizeForTypeSwitch(type, params))
                                : defaults(type);
                    }
                ImGui.endCombo();
            }
            if(ImGui.isItemHovered()) ImGui.setTooltip("Event action type triggered at the specified phase.");
            if(type==EntityActionClip.ActionType.PLAY_SOUND) {
                inputText("soundId","声音 ID");
                inputFloat("volume","音量",.8f);
                inputFloat("pitch","音调",1);
            } else if(type==EntityActionClip.ActionType.SPAWN_PARTICLE) {
                String selected=params.get("particle") instanceof String text?text:"POOF";
                if(ImGui.beginCombo("粒子类型",selected)) {
                    for(var candidate:AnimationEventParameters.PARTICLES)
                        if(ImGui.selectable(candidate,candidate.equals(selected))) params.put("particle",candidate);
                    ImGui.endCombo();
                }
                inputFloat("count","粒子数量",8);
                inputFloat("spread","扩散范围",.25f);
                inputFloat("speed","速度",.02f);
                ImGui.textWrapped(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.particles.preview_only"));
            } else if(type==EntityActionClip.ActionType.CAMERA_SHAKE) {
                inputFloat("intensity","抖动强度",.25f);
                inputFloat("duration","持续时间",.35f);
                inputFloat("frequency","抖动频率",14);
            } else if(type==EntityActionClip.ActionType.SET_VISIBILITY) {
                var visible=new imgui.type.ImBoolean(!Boolean.FALSE.equals(params.get("visible")));
                if(ImGui.checkbox("设为可见",visible)) params.put("visible",visible.get());
            } else {
            var payload = owner == null ? null : owner.getActorTrackPayload();
            var actorRef = payload == null ? null : payload.getActorRef();
            var actor = actorRef == null || actorRef.getActorId() == null ? null
                    : com.director.actor.ActorRegistryManager.getInstance().getActor(actorRef.getActorId()).orElse(null);
            String[] slots=type==EntityActionClip.ActionType.SWITCH_PROP?new String[]{"newSlot","oldSlot"}:new String[]{"slot"};
            for(String key:slots) {
                String selected=params.get(key) instanceof String text?text:"";
                String slotLabel = selected.isEmpty() ? tr("none") : selected;
                try {
                    if (!selected.isEmpty()) {
                        slotLabel = com.director.i18n.ActorPropertyAdapterI18n.tr(
                                "gui.director.actor.prop_event.slot_" + ActorPropSlot.valueOf(selected).name());
                    }
                } catch (IllegalArgumentException ignored) {}
                if(ImGui.beginCombo(tr(key)+"##"+key,slotLabel)) {
                    if(key.equals("oldSlot")&&ImGui.selectable(tr("none"), selected.isEmpty())) params.remove(key);
                    for(var slot:ActorPropSlot.values()) {
                        boolean slotAllowed = actor == null || PropEventParameters.supportsSlot(actor, slot, type);
                        ImGui.beginDisabled(!slotAllowed);
                        String candidateLabel = com.director.i18n.ActorPropertyAdapterI18n.tr(
                                "gui.director.actor.prop_event.slot_" + slot.name());
                        if(ImGui.selectable(candidateLabel + "##" + slot.name(), slot.name().equals(selected))) {
                            ActorPropSlot previousSlot = null;
                            try { if (!selected.isEmpty()) previousSlot = ActorPropSlot.valueOf(selected); }
                            catch (IllegalArgumentException ignored) {}
                            params.put(key, slot.name());
                            if (!key.equals("oldSlot") && (type == EntityActionClip.ActionType.ATTACH_PROP
                                    || type == EntityActionClip.ActionType.SWITCH_PROP)) {
                                String propKey = type == EntityActionClip.ActionType.SWITCH_PROP ? "newPropId" : "propId";
                                var descriptor = PropRegistry.getInstance()
                                        .get(params.get(propKey) instanceof String id ? id : "").orElse(null);
                                PropHoldDefaults.adaptForSlotChange(params, previousSlot, slot, descriptor);
                            }
                        }
                        ImGui.endDisabled();
                    }
                    ImGui.endCombo();
                }
            }
            if(type==EntityActionClip.ActionType.ATTACH_PROP || type==EntityActionClip.ActionType.SWITCH_PROP) {
                String key=type==EntityActionClip.ActionType.SWITCH_PROP?"newPropId":"propId";
                String selected=params.get(key) instanceof String text?text:"";
                String selectedLabel = PropRegistry.getInstance().get(selected).map(PropDescriptor::getDisplayName).orElse(selected);
                ImGui.inputText(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.prop_event.prop_search") + "##animPropFilter", propFilter);
                var candidates = PropRegistry.getInstance().suggest(propFilter.get().trim(), 48);
                if(ImGui.beginCombo(tr("prop"),selectedLabel)) {
                    for(var prop:candidates)
                        if(ImGui.selectable(prop.getDisplayName()+" ("+prop.getId()+")##"+prop.getId(),prop.getId().equals(selected)))
                            params.put(key,prop.getId());
                    ImGui.endCombo();
                }
            }
            if(type==EntityActionClip.ActionType.ATTACH_PROP || type==EntityActionClip.ActionType.SWITCH_PROP) {
                for(String key:List.of("offsetX","offsetY","offsetZ","rotationX","rotationY","rotationZ","propScale")) {
                    var value=new ImFloat(params.get(key) instanceof Number n?n.floatValue():key.equals("propScale")?1:0);
                    if(ImGui.inputFloat(tr(key)+"##"+key,value)) params.put(key,value.get());
                }
                String pose=params.get("itemPose") instanceof String text?text:"FIXED";
                ActorGripControls.render(type, params);
                if(ImGui.beginCombo(tr("orientation"),pose)) {for(String candidate:List.of("FIXED","HAND"))
                    if(ImGui.selectable(candidate,candidate.equals(pose))) params.put("itemPose",candidate);ImGui.endCombo();}
            }
            if(type==EntityActionClip.ActionType.THROW_PROP)
                for(String key:List.of("targetX","targetY","targetZ","arcHeight","flightTime")) {
                    float fallback=key.equals("flightTime")?1:key.equals("arcHeight")?1.5f:0;
                    var value=new ImFloat(params.get(key) instanceof Number n?n.floatValue():fallback);
                    if(ImGui.inputFloat(tr(key)+"##"+key,value)||!params.containsKey(key)) params.put(key,value.get());
                }
            }
            if(ImGui.collapsingHeader(tr("advanced"))) params.forEach((key,value)->ImGui.textWrapped(key+"："+value));
    }
}
