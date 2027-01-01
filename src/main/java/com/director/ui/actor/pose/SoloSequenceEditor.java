package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance;
import com.director.actor.animation.ActorPerformance.Step;
import com.director.actor.animation.SequenceMotion;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import imgui.ImGui;
import com.director.ui.camera.path.CameraLookAtTargetPicker;
import com.director.client.gizmo.GizmoManager;
import net.minecraft.util.math.Vec3d;
import imgui.flag.ImGuiSliderFlags;
import imgui.type.ImInt;
import imgui.type.ImString;
import net.minecraft.client.resource.language.I18n;
import net.minecraft.util.Language;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class SoloSequenceEditor {
    private final List<Step> steps=new ArrayList<>();
    private final ImString title=new ImString(520);
    private static final String DROP="DIRECTOR_SOLO_STEP";
    private Integer dragging;
    private static final String PICK="soloMovePoint";
    private int moveFrame=-1;

    static Step atPoint(Step old,Vec3d point) {
        var d=old.destination();
        return Step.move(new ActorPerformance.Destination(false,(float)point.x,(float)point.y,(float)point.z,
                d.faceTravel(),d.turnSeconds(),d.ground(),d.bend(),d.via()),old.hold(),old.transition());
    }

    void cancelPick() {
        var picker=CameraLookAtTargetPicker.getInstance();
        if (picker.isDraftPick(PICK)) picker.cancel();
    }

    private void pickControls(Step step) {
        moveFrame=ImGui.getFrameCount();
        var picker=CameraLookAtTargetPicker.getInstance();
        if (picker.isDraftPick(PICK)) {
            if (ImGui.smallButton(text("cancel_pick"))) picker.cancel();
            ImGui.textWrapped(text("pick_hint"));
            return;
        }
        if (button("pick",picker.isPicking())) {
            int index=current;
            picker.beginDraftPick(PICK,()->active && current==index && index<steps.size()
                    && step.equals(steps.get(index)) && moveFrame==ImGui.getFrameCount(),point->{
                var before=new SequenceHistory.State(steps,index);
                steps.set(index,atPoint(step,point));
                history.record(before,steps,false);
            });
        }
        var gizmo=GizmoManager.get();
        var pivot=gizmo.isVisible() && !gizmo.isDraggingHandle()?gizmo.getPivot():null;
        besideIfFits("pivot");
        if (button("pivot",pivot==null)) steps.set(current,atPoint(step,pivot));
    }
    private int current;
    private final SequenceHistory history=new SequenceHistory();
    private String issue="";
    private boolean sliding;
    private final RoutePointEditor routeEditor=new RoutePointEditor();
    private final SequenceStrip strip=new SequenceStrip();
    private final imgui.type.ImBoolean solo=new imgui.type.ImBoolean(false);

    SequenceStrip.Range previewRange(float fadeIn) {
        return active && solo.get()?SequenceStrip.range(steps,current,fadeIn):null;
    }

    static void move(List<Step> steps,int from,int to) {
        if (from!=to && from>=0 && from<steps.size() && to>=0 && to<steps.size())
            steps.add(to,steps.remove(from));
    }
    private boolean reveal;
    private ActorPerformance source;
    private boolean active;

    void applyRoute(ActorPerformance.Recipe recipe,int move) {
        var before=new SequenceHistory.State(steps,current);
        steps.clear();
        steps.addAll(recipe.sequence());
        for (int i=0;i<steps.size();i++) if (steps.get(i).destination()!=null && move--==0) {
            current=i;
            break;
        }
        reveal=true;
        history.record(before,steps,false);
    }

    ActorPerformance preset(ActorPerformance fallback) { return active?source:fallback; }

    static ActorPerformance.Recipe restoreTiming(ActorPerformance.Recipe draft,ActorPerformance.Recipe loaded) {
        if (loaded==null || loaded.clock()==null || draft.preset()!=loaded.preset()
                || draft.fadeIn()!=loaded.fadeIn() || !java.util.Objects.equals(draft.customSteps(),loaded.customSteps()))
            return draft;
        return draft.withClock(loaded.clock());
    }

    SequenceStrip.Range previewRange(ActorPerformance.Recipe recipe) {
        var raw=previewRange(recipe.fadeIn());
        return raw==null?null:new SequenceStrip.Range(recipe.mapped(raw.start()),recipe.mapped(raw.end()));
    }

    boolean active() { return active; }
    List<Step> snapshot() { return List.copyOf(steps); }
    String name() { return title.get().strip(); }
    void clear() {
        cancelPick();
        dragging=null;
        history.reset();
        strip.reset();
        solo.set(false);
        issue="";
        steps.clear();
        current=0;
        reveal=true;
        title.set("");
        active=false;
        source=null;
    }
    void load(ActorPerformance preset,List<Step> sequence,String name) {
        clear();
        source=preset;
        title.set(name);
        steps.addAll(sequence);
        active=true;
    }

    static String text(String key) {
        return I18n.translate("gui.director.actor.assets.sequence_"+key);
    }

    ActorPerformance controls(ActorPerformance preset,AnimationAssetLibrary library) {
        if (!active) {
            if (!steps.isEmpty() && ImGui.button(text("resume")+" · "+name()+"###resumeSequence",-1,0))
                active=true;
            if (ImGui.button(text(steps.isEmpty()?"start":"replace"),-1,0))
                load(preset,preset.defaultSteps(),text("title"));
        } else if (ImGui.smallButton(text("back"))) {
            cancelPick();
            active=false;
        }
        if (!active) return preset;
        ImGui.setNextItemWidth(-1);
        ImGui.inputTextWithHint("##sequenceName",text("title"),title);
        ImGui.textWrapped(text("hint"));
        boolean undo=button("undo",!history.canUndo());
        besideIfFits("redo");
        boolean redo=button("redo",!history.canRedo());
        if (undo || redo) {
            var state=history.restore(new SequenceHistory.State(steps,current),undo);
            steps.clear();
            steps.addAll(state.steps());
            current=state.index();
            issue="";
            reveal=true;
        }
        var before=new SequenceHistory.State(steps,current);
        sliding=false;
        drawSteps(library);
        history.record(before,steps,sliding);
        ImGui.separator();
        return source;
    }

    private void drawSteps(AnimationAssetLibrary library) {
        var motions=ActorPerformance.availableMotions();
        String[] labels=motions.stream().map(m->Language.getInstance().get(
                "gui.director.actor.motion."+m.getId(),m.getName())).toArray(String[]::new);
        java.util.function.IntFunction<String> stepName=i->{
            var s=steps.get(i);
            return s.destination()!=null?text("move"):s.waiting()?text("wait"):s.embedded()!=null?s.embedded().name():labels[motions.indexOf(s.action())];
        };
        ImGui.textWrapped(text("strip"));
        int selected=strip.draw(steps,current,stepName);
        sliding=strip.dragging();
        if (selected!=current) {
            current=selected;
            reveal=true;
        }
        ImGui.checkbox(text("solo"),solo);
        float height=ImGui.getTextLineHeightWithSpacing()*Math.min(6,steps.size())+6;
        int previous=current,from=-1,to=-1;
        boolean visible=ImGui.beginChild("##sequenceSteps",0,height,true);
        try {
            if (visible) for (int i=0;i<steps.size();i++) {
                var step=steps.get(i);
                String row=String.format(java.util.Locale.ROOT,"%02d  %s   %.2f s",i+1,
                        stepName.apply(i),step.duration()+step.hold());
                if (ImGui.selectable(row+"###step"+i,i==current)) current=i;
                if (ImGui.beginDragDropSource()) {
                    try {
                        dragging=i;
                        ImGui.setDragDropPayload(DROP,dragging);
                        ImGui.textUnformatted(row);
                    } finally { ImGui.endDragDropSource(); }
                }
                if (ImGui.beginDragDropTarget()) {
                    try {
                        if (ImGui.acceptDragDropPayload(DROP) instanceof Integer index && index.equals(dragging)) {
                            from=index;
                            to=i;
                        }
                    } finally { ImGui.endDragDropTarget(); }
                }
                if (reveal && i==current) {
                    ImGui.setScrollHereY(.5f);
                    reveal=false;
                }
            }
        } finally { ImGui.endChild(); }

        if (from>=0) {
            move(steps,from,to);
            current=to;
            dragging=null;
            reveal=true;
        }
        boolean full=steps.size()>=ActorPerformance.MAX_STEPS;
        if (button("add",full)) steps.add(++current,new Step("nod"));
        besideIfFits("wait");
        if (button("wait",full)) steps.add(++current,Step.pause(1,.2f));
        besideIfFits("copy");
        if (button("copy",full)) {
            steps.add(current+1,steps.get(current).independentCopy());
            current++;
        }
        besideIfFits("delete");
        boolean lastAction=!steps.get(current).waiting() && steps.stream().filter(s->!s.waiting()).count()==1;
        if (button("delete",lastAction)) {
            steps.remove(current);
            current=Math.min(current,steps.size()-1);
        }
        if (button("move",full))
            steps.add(++current,Step.move(new ActorPerformance.Destination(true,0,0,2,true),1,.2f));
        besideIfFits("project");
        if (button("project",full)) {
            issue="";
            ImGui.openPopup("##sequenceAssets");
        }
        if (ImGui.beginPopup("##sequenceAssets")) {
            try {
                ImGui.textWrapped(text("snapshot"));
                var assets=library.all();
                if (assets.isEmpty()) ImGui.textDisabled(text("empty"));
                for (var asset:assets) {
                    if (ImGui.selectable(asset.name()+" · "+asset.id()+"###seq"+asset.id(),false)) {
                        try {
                            var snapshot=SequenceMotion.capture(asset);
                            steps.add(current+1,new Step(snapshot).independentCopy());
                            current++;
                        } catch (IllegalArgumentException invalid) { issue=invalid.getMessage(); }
                    }
                }
            } finally { ImGui.endPopup(); }
        }
        if (!issue.isEmpty()) ImGui.textWrapped(issue);
        if (button("up",current==0)) {
            Collections.swap(steps,current,current-1);
            current--;
        }
        besideIfFits("down");
        if (button("down",current==steps.size()-1)) {
            Collections.swap(steps,current,current+1);
            current++;
        }
        ImGui.textDisabled((current+1)+" / "+steps.size()+" · "+stepName.apply(current));
        if (previous!=current) reveal=true;
        var old=steps.get(current);
        float transition=current+1==steps.size()?old.transition():
                slider("blend",old.transition(),.05f,2,"%.2f s");
        if (old.destination()!=null) {
            var d=old.destination();
            var relative=new imgui.type.ImBoolean(d.relative());
            var facing=new imgui.type.ImBoolean(d.faceTravel());
            ImGui.checkbox(text("relative"),relative);
            ImGui.textWrapped(text(relative.get()?"delta_hint":"point_hint"));
            float[] xyz={d.x(),d.y(),d.z()};
            ImGui.setNextItemWidth(-1);
            ImGui.dragFloat3("##movePoint",xyz,.05f,-30000000f,30000000f,"%.3f");
            sliding|=ImGui.isItemActive();
            var ground=new imgui.type.ImBoolean(d.ground());
            ImGui.checkbox(text("ground"),ground);
            if (ground.get()) ImGui.textWrapped(text("ground_hint"));
            ImGui.checkbox(text("face"),facing);
            float turn=facing.get()?slider("turn",d.turnSeconds(),0,2,"%.2f s"):d.turnSeconds();
            float lateral=d.via()==null?slider("bend",d.lateral(),-8,8,"%.2f"):0;
            float seconds=slider("travel_time",old.hold(),.2f,10,"%.2f s");
            if (java.util.Arrays.stream(new double[]{xyz[0],xyz[1],xyz[2]}).allMatch(v->Math.abs(v)<=30000000)) {
                var next=new ActorPerformance.Destination(relative.get(),xyz[0],xyz[1],xyz[2],
                        facing.get(),turn,ground.get(),lateral==0?null:lateral,d.via());
                steps.set(current,Step.move(routeEditor.draw(next,current),seconds,transition));
                sliding|=routeEditor.sliding;
            }
            pickControls(steps.get(current));
            return;
        }
        if (old.waiting()) {
            steps.set(current,Step.pause(slider("wait_time",old.hold(),.05f,10,"%.2f s"),transition));
            return;
        }
        String motion=old.motion();
        if (old.embedded()!=null) ImGui.textWrapped(text("embedded")+" · "+old.embedded().name());
        else {
            var index=new ImInt(motions.indexOf(old.action()));
            ImGui.setNextItemWidth(-1);
            ImGui.combo("##sequenceMotion",index,labels);
            motion=motions.get(index.get()).getId();
        }
        float speed=slider("speed",old.speed(),.25f,4,"%.2fx");
        float scale=slider("scale",old.amplitude(),.1f,1.5f,"%.2fx");
        float hold=slider("hold",old.hold(),0,10,"%.2f s");
        steps.set(current,new Step(motion,speed,scale,hold,transition,old.embedded(),null,old.stepId()));
    }

    private float slider(String key,float value,float min,float max,String format) {
        float[] v={value};
        ImGui.sliderFloat(text(key),v,min,max,format,ImGuiSliderFlags.AlwaysClamp);
        sliding|=ImGui.isItemActive();
        return Float.isFinite(v[0])?Math.clamp(v[0],min,max):value;
    }

    private static void besideIfFits(String key) {
        float needed=ImGui.calcTextSize(text(key)).x+2*ImGui.getStyle().getFramePadding().x;
        float remaining=ImGui.getContentRegionAvailX()-(ImGui.getItemRectMaxX()-ImGui.getCursorScreenPosX());
        if (remaining>=needed+ImGui.getStyle().getItemSpacing().x) ImGui.sameLine();
    }

    private static boolean button(String key,boolean disabled) {
        ImGui.beginDisabled(disabled);
        boolean clicked=ImGui.smallButton(text(key));
        ImGui.endDisabled();
        return clicked;
    }
}
