package com.director.ui.timeline.render;

import com.director.core.voxel.*;
import com.director.timeline.model.TimelineModel;
import com.director.ui.properties.adapters.VoxelAnimationPreview;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.flag.ImGuiKey;
import imgui.flag.ImGuiMouseButton;
import java.util.ArrayList;
import java.util.List;

/** Bottom-edge markers own their gesture until release. Only commit a completed edit. */
final class FlowKeyInteraction {
    private static final String MENU="##voxelFlowKey";
    private record Hit(VoxelClip clip,VoxelEffects effects,int index,float x,float bottom,float start,float end) {
        VoxelFlow.Key key() { return effects.flow().keys().get(index); }
        boolean editable(TimelineModel model) {
            var track=clip.getParentTrack();
            if (com.director.ui.properties.PropertyAdapterRegistry.getAdapterFor(clip)
                    instanceof com.director.ui.properties.adapters.VoxelPropertyAdapter adapter
                    && adapter.hasPendingAnimation(clip)) return false;
            return track!=null && !track.isLocked() && model.getTracks().contains(track)
                    && track.getClips().contains(clip) && effects==clip.effects()
                    && start==clip.getStartTime() && end==clip.getEndTime()
                    && VoxelAnimationPreview.forClip(clip)==null
                    && !com.director.export.video.VideoExportManager.getInstance().isExporting();
        }
    }

    private final List<Hit> hits=new ArrayList<>();
    private Hit drag,menu;
    private float grab;
    private boolean moved,copy,restart;
    private final imgui.type.ImInt easing=new imgui.type.ImInt();
    private final float[] speed={1}, ramp={0};

    void add(VoxelClip clip,int index,float x,float bottom) {
        hits.add(new Hit(clip,clip.effects(),index,x,bottom,clip.getStartTime(),clip.getEndTime()));
    }
    void clearHits() { hits.clear(); }
    boolean dragging() { return drag!=null; }
    void cancel() { drag=menu=null; }
    private static String tr(String name) {
        return com.director.i18n.DirectorI18n.translate("gui.director.voxel."+name);
    }

    static boolean canPlace(VoxelFlow flow,int index,float start,float end,float time,boolean copy) {
        if (!(time>=start && time<end) || copy && flow.keys().size()>=VoxelFlow.LIMIT) return false;
        for (int i=0;i<flow.keys().size();i++)
            if ((copy || i!=index) && (float)(start+flow.keys().get(i).time())==time) return false;
        return true;
    }

    private void commit(TimelineModel model,Hit hit,List<VoxelFlow.Key> keys) {
        if (!hit.editable(model)) return;
        var old=hit.effects();
        var next=new VoxelEffects(old.entrance(),old.exit(),old.seed(),old.morph(),old.seconds(),
                old.paint(),old.layerPaints(),old.flow().withKeys(keys));
        if (!old.equals(next)) TimelineCommandBridge.execute(new StateChangeCommand(model,tr("flowKeys"),
                () -> hit.clip().setEffects(old),() -> hit.clip().setEffects(next)));
    }

    boolean handle(TimelineModel model,TimelineRenderMath math,boolean hovered) {
        float x=ImGui.getMousePosX(), y=ImGui.getMousePosY();
        boolean right=ImGui.isMouseClicked(ImGuiMouseButton.Right);
        if (drag!=null) {
            var hit=drag;
            if (right || ImGui.isKeyPressed(ImGuiKey.Escape) || !hit.editable(model)) {
                drag=null;
                return true;
            }
            moved |= ImGui.isMouseDragging(ImGuiMouseButton.Left,3);
            float time=math.xToTime(x-grab);
            boolean valid=canPlace(hit.effects().flow(),hit.index(),hit.start(),hit.end(),time,copy);
            if (moved) {
                ImGui.setTooltip(valid ? String.format(java.util.Locale.ROOT,"%s %.3f s",tr(copy?"flowCopy":"flowMove"),time)
                        : tr("flowBlocked"));
                ImGui.getWindowDrawList().addLine(x-grab,hit.bottom()-12,x-grab,hit.bottom(),
                        valid ? TimelineColors.rgba(64,255,208,255) : TimelineColors.rgba(255,90,60,255),3);
            }
            if (!ImGui.isMouseDown(ImGuiMouseButton.Left)) {
                drag=null;
                if (moved && valid && ImGui.isMouseReleased(ImGuiMouseButton.Left))
                    commit(model,hit,VoxelFlow.relocate(hit.effects().flow().keys(),hit.index(),(double)time-hit.start(),copy));
                else if (!moved) model.setCurrentTime((float)(hit.start()+hit.key().time()));
            }
            return true;
        }
        if (menu!=null && ImGui.beginPopup(MENU)) {
            try {
                if (!menu.editable(model)) ImGui.closeCurrentPopup();
                else drawMenu(model,menu);
            } finally { ImGui.endPopup(); }
            return true;
        }
        menu=null;
        if (!hovered) return false;
        Hit best=null;
        for (var hit:hits) {
            if (y<hit.bottom()-(hit.key().restart()?7:4) || y>hit.bottom()+1 || Math.abs(x-hit.x())>4) continue;
            if (best==null || Math.abs(x-hit.x())<=Math.abs(x-best.x())) best=hit;
        }
        if (best==null) return false;
        boolean left=ImGui.isMouseClicked(ImGuiMouseButton.Left);
        if (!best.editable(model)) {
            ImGui.setTooltip(tr("flowReadOnly"));
            return left || right;
        }
        if (!left && !right) {
            ImGui.setTooltip(String.format(java.util.Locale.ROOT,"%.3f s   %+.2fx   %s",
                    best.start()+best.key().time(),best.key().rate(),tr("flowDragHint")));
            return false;
        }
        model.setPlaying(false);
        if (right) {
            menu=best;
            speed[0]=menu.key().rate();
            ramp[0]=(float)menu.key().ramp();
            restart=menu.key().restart();
            easing.set(menu.key().easing().ordinal());
            ImGui.openPopup(MENU);
            if (ImGui.beginPopup(MENU)) {
                try { drawMenu(model,menu); }
                finally { ImGui.endPopup(); }
            }
        } else {
            drag=best;
            grab=x-best.x();
            moved=false;
            copy=ImGui.getIO().getKeyCtrl();
        }
        return true;
    }

    private void drawMenu(TimelineModel model,Hit hit) {
        var flow=hit.effects().flow();
        var keys=new ArrayList<>(flow.keys());
        ImGui.textUnformatted(tr("flowKeys"));
        ImGui.dragFloat(tr("flowRate"),speed,.05f,-16,16);
        ImGui.dragFloat(tr("flowRamp"),ramp,.05f,0,600);
        if (ramp[0]>0) ImGui.combo(tr("flowEasing"),easing,tr("paintCurves").split(","));
        if (ImGui.checkbox(tr("flowKeyReset"),restart)) restart=!restart;
        ImGui.beginDisabled(!(Math.abs(speed[0])<=16 && ramp[0]>=0 && ramp[0]<=600));
        if (ImGui.button(tr("flowUpdate"))) {
            keys.set(hit.index(),hit.key().edited(hit.key().time(),speed[0],restart,
                    (float)hit.key().ramp()==ramp[0] ? hit.key().ramp() : ramp[0],VoxelPaint.Easing.values()[easing.get()]));
            commit(model,hit,keys);
            ImGui.closeCurrentPopup();
        }
        ImGui.endDisabled();
        float cursor=model.getCurrentTime();
        ImGui.beginDisabled(!canPlace(flow,hit.index(),hit.start(),hit.end(),cursor,true));
        if (ImGui.button(tr("flowCopyHere"))) {
            commit(model,hit,VoxelFlow.relocate(keys,hit.index(),(double)cursor-hit.start(),true));
            ImGui.closeCurrentPopup();
        }
        ImGui.endDisabled();
        if (ImGui.button(tr("flowRemove"))) {
            keys.remove(hit.index());
            commit(model,hit,keys);
            ImGui.closeCurrentPopup();
        }
    }
}
