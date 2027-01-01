package com.director.ui.actor.pose;

import com.director.actor.animation.asset.*;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.entity.EntityActionClip.ActionType;
import com.director.ui.timeline.render.TimelineColors;
import imgui.ImGui;
import imgui.flag.ImGuiKey;
import imgui.type.ImFloat;
import imgui.type.ImString;


/** Asset-local seconds. A drag changes the draft only, then commits once on release. */
final class AssetEventEditor {
    private final ActorAnimationEventPanel form=new ActorAnimationEventPanel();
    private final ImFloat seconds=new ImFloat();
    private final ImString name=new ImString(256);
    private final EventReviewPanel recovery=new EventReviewPanel();
    private AnimationAsset source;
    private TimelineModel project;
    private long revision;
    private int index=-1;
    private boolean editing;
    private Drag drag;
    private record Drag(float x,float width,float time,long context) {}

    void reset() {
        recovery.clear();
        project=null;
        source=null;
        drag=null;
        editing=false;
        index=-1;
    }

    private static String tr(String key) {
        return com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.assets.events_"+key);
    }

    static float moved(float initial,float dx,float width,float duration) {
        if (!(width>0 && duration>0)) return initial;
        return Math.clamp(initial+dx/width*duration,0,duration);
    }

    private static String title(AnimationMarker marker) {
        var action=marker.resolvedAction();
        return String.format(java.util.Locale.ROOT,"%.3fs  %s  %s",marker.time(),
                action==null?"":action.type().getDisplayName(),marker.name());
    }

    private void select(int i,float time) {
        index=i;
        drag=null;
        var marker=i<0?null:source.markers().get(i);
        seconds.set(marker==null?time:marker.time());
        name.set(marker==null?"":marker.name());
        var action=marker==null?null:marker.resolvedAction();
        editing=marker==null || action!=null && action.type()!=ActionType.SET_VISIBILITY
                && com.director.actor.prop.AnimationEventParameters.supports(action.type());
        form.setAction(editing?action:null);
    }

    private void save(AnimationAssetLibrary library,AnimationMarker marker) {
        if (marker!=null) {
            var id=index<0?null:source.markers().get(index).eventId();
            marker=marker.identified(id==null?java.util.UUID.randomUUID():id);
        }
        ActorAnimationAssetEditing.changeMarker(project,library,source,index,marker);
        revision=source.revision();
        drag=null;
        editing=false;
        index=-1;
        if (marker!=null) {
            for (int i=0;i<source.markers().size();i++)
                if (source.markers().get(i)==marker) { select(i,0); break; }
        }
    }

    void render(TimelineModel model,AnimationAssetLibrary library,AnimationAsset asset,boolean readOnly) {
        if (project!=model || source!=asset || revision!=asset.revision()) {
            recovery.clear();
            source=asset;
            project=model;
            revision=asset.revision();
            index=-1;
            editing=false;
            drag=null;
        }
        if (readOnly || !ImGui.treeNode(tr("title")+" ("+asset.markers().size()+")###assetEvents")) {
            drag=null;
            return;
        }
        try {
            ImGui.textWrapped(tr("hint"));
            if (asset.recipe()!=null) {
                ImGui.textWrapped(tr("recipe"));
                var selection=recovery.draw(null,asset,asset.recipe());
                if (!selection.restore().isEmpty() && ImGui.button(tr("restore_selected"),-1,0)) {
                    ActorAnimationAssetPanel.run(()->ActorAnimationAssetEditing.restoreEvents(model,library,asset,selection));
                    return;
                }
            }
            strip(library);
            var markers=asset.markers();
            if (!markers.isEmpty() && ImGui.beginCombo("##markerSelect",index<0?tr("choose"):title(markers.get(index)))) {
                for (int i=0;i<markers.size();i++)
                    if (ImGui.selectable(title(markers.get(i))+"##marker"+i,index==i)) select(i,0);
                ImGui.endCombo();
            }
            if (ImGui.button(tr("add"))) select(-1,0);
            if (index>=0) {
                if (editing) {
                    ImGui.sameLine();
                    if (ImGui.button(tr("copy"))) {
                        index=-1;
                        seconds.set(Math.min(asset.duration(),seconds.get()+.1f));
                    }
                }
                if (index>=0 && editing) {
                    ImGui.sameLine();
                    if (ImGui.button(ActorAnimationEventPanel.tr("delete")))
                        ActorAnimationAssetPanel.run(()->save(library,null));
                }
            }
            if (!editing) return;
            ImGui.inputText(tr("name"),name);
            ImGui.inputFloat(tr("seconds"),seconds);
            form.renderParameters(null,true);
            if (ImGui.button(ActorAnimationEventPanel.tr("apply"))) ActorAnimationAssetPanel.run(()->{
                var action=form.checkedAction();
                String label=name.get().isBlank()?action.type().getDisplayName():name.get().trim();
                var marker=AnimationMarker.event(seconds.get(),label,action);
                if (action.type()==ActionType.PLAY_SOUND && (index<0 || asset.markers().get(index).sound()!=null)) {
                    var p=action.params();
                    marker=new AnimationMarker(seconds.get(),label,new AnimationMarker.Sound((String)p.get("soundId"),
                            ((Number)p.getOrDefault("volume",.8f)).floatValue(),((Number)p.getOrDefault("pitch",1f)).floatValue()));
                }
                save(library,marker);
            });
            ImGui.sameLine();
            if (ImGui.button(ActorAnimationEventPanel.tr("cancel"))) { editing=false; index=-1; drag=null; }
        } finally { ImGui.treePop(); }
    }

    private void strip(AnimationAssetLibrary library) {
        float width=ImGui.getContentRegionAvailX()-16;
        float duration=source.duration();
        if (width<20 || duration<=0) { drag=null; return; }
        float x=ImGui.getCursorScreenPosX()+8,y=ImGui.getCursorScreenPosY();
        ImGui.invisibleButton("##eventStrip",width+16,50);
        var draw=ImGui.getWindowDrawList();
        draw.addRectFilled(x-8,y,x+width+8,y+50,TimelineColors.rgba(24,27,32,255),4);
        for (int n=0;n<=4;n++) {
            float tick=x+n*width/4;
            draw.addLine(tick,y+3,tick,y+47,TimelineColors.rgba(62,68,78,255));
        }
        float mx=ImGui.getMousePosX();
        int hit=-1;
        float nearest=8;
        var markers=source.markers();
        for (int i=0;i<markers.size();i++) {
            var marker=markers.get(i);
            var action=marker.resolvedAction();
            int row=action==null?3:switch(action.type()) {
                case PLAY_SOUND -> 0;
                case SPAWN_PARTICLE -> 1;
                case CAMERA_SHAKE -> 2;
                default -> 3;
            };
            float at=drag!=null && i==index?moved(drag.time(),mx-drag.x(),width,duration):marker.time();
            float px=x+width*at/duration,py=y+7+row*12;
            int color=switch(row) {
                case 0 -> TimelineColors.rgba(99,194,250,255);
                case 1 -> TimelineColors.rgba(130,214,155,255);
                case 2 -> TimelineColors.rgba(235,140,193,255);
                default -> TimelineColors.rgba(255,188,87,255);
            };
            if (index==i) draw.addRectFilled(px-6,py-6,px+6,py+6,0xffffffff,3);
            draw.addRectFilled(px-4,py-4,px+4,py+4,color,2);
            if (Math.abs(ImGui.getMousePosY()-py)<=6 && Math.abs(mx-px)<nearest) {
                hit=i;
                nearest=Math.abs(mx-px);
            }
        }
        if (ImGui.isItemHovered() && drag==null) {
            if (hit>=0) ImGui.setTooltip(title(markers.get(hit)));
            if (ImGui.isMouseClicked(0)) {
                select(hit,moved(0,mx-x,width,duration));
                if (hit>=0 && editing) drag=new Drag(mx,width,seconds.get(),project.getActorEditContextRevision());
            }
        }
        if (drag==null) return;
        boolean released=ImGui.isMouseReleased(0);
        if (ImGui.isKeyPressed(ImGuiKey.Escape) || drag.width()!=width ||
                drag.context()!=project.getActorEditContextRevision() ||
                !released && (!ImGui.isItemActive() || !ImGui.isMouseDown(0))) { drag=null; return; }
        float time=moved(drag.time(),mx-drag.x(),width,duration);
        ImGui.setTooltip(String.format(java.util.Locale.ROOT,"%.3fs",time));
        if (released) {
            var old=markers.get(index);
            boolean changed=Math.abs(mx-drag.x())>=2 && old.time()!=time;
            drag=null;
            if (changed) ActorAnimationAssetPanel.run(()->save(library,
                    new AnimationMarker(time,old.name(),old.sound(),old.action())));
        }
    }
}
