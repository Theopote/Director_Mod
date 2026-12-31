package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance.*;
import imgui.ImGui;
import imgui.type.ImInt;
import java.util.*;

/** Local plan view. The horizontal axis is the start-to-end chord, not world X. */
final class RoutePointEditor {
    private record View(float min,float span,float side) {}
    private View drag;
    private final ImInt selected=new ImInt();
    boolean sliding;
    private static String text(String key) { return SoloSequenceEditor.text(key); }

    static Via between(List<Via> points,int insert) {
        Via a=insert==0?new Via(0,0):points.get(insert-1);
        Via b=insert==points.size()?new Via(1,0):points.get(insert);
        return new Via((a.fraction()+b.fraction())*.5f,(a.side()+b.side())*.5f);
    }

    Destination draw(Destination original,int index) {
        sliding=false;
        int count=original.via()==null?0:original.via().size();
        if (!ImGui.treeNode(text("points")+" "+(index+1)+" · "+count+"###path"+index)) {
            drag=null;
            return original;
        }
        try {
            ImGui.textWrapped(text("points_hint"));
            var points=new ArrayList<Via>();
            if (original.via()!=null) points.addAll(original.via());
            else if (original.bend()!=null) points.add(new Via(.5f,original.lateral()));
            selected.set(Math.clamp(selected.get(),0,Math.max(0,points.size()-1)));
            var before=List.copyOf(points);
            diagram(points);
            if (!points.isEmpty()) {
                String[] names=new String[points.size()];
                for (int i=0;i<names.length;i++) names[i]="#"+(i+1);
                ImGui.combo("##point",selected,names);
                int i=selected.get();
                var p=points.get(i);
                float[] along={p.fraction()*100},side={p.side()};
                boolean changed=ImGui.dragFloat(text("along"),along,.25f,-1600,1700,"%.2f%%",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
                sliding|=ImGui.isItemActive();
                changed|=ImGui.dragFloat(text("side"),side,.05f,-64,64,"%.2f",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
                sliding|=ImGui.isItemActive();
                if (changed && Float.isFinite(along[0]) && Float.isFinite(side[0]))
                    points.set(i,new Via(Math.clamp(along[0]/100,-16,17),Math.clamp(side[0],-64,64)));
            }
            if (points.size()<32 && ImGui.button(text("add_point"),-1,0)) {
                int i=points.isEmpty()?0:selected.get()+1;
                points.add(i,between(points,i));
                selected.set(i);
            }
            if (!points.isEmpty() && points.size()<32 && ImGui.button(text("before_point"),-1,0))
                points.add(selected.get(),between(points,selected.get()));
            if (!points.isEmpty() && ImGui.button(text("remove_point"),-1,0)) points.remove(selected.get());
            if (!points.isEmpty() && ImGui.button(text("straight"),-1,0)) points.clear();
            return before.equals(points)?original:original.withVia(points);
        } finally { ImGui.treePop(); }
    }

    private void diagram(List<Via> points) {
        float unit=ImGui.getTextLineHeight(),width=ImGui.getContentRegionAvailX(),height=unit*9;
        if (width<unit*5) return;
        float left=ImGui.getCursorScreenPosX(),top=ImGui.getCursorScreenPosY();
        ImGui.invisibleButton("##pathGraph",width,height);
        if (!ImGui.isItemActive() || !ImGui.isMouseDown(0)) drag=null;
        float min=0,max=1,depth=2;
        for (var p:points) {
            min=Math.min(min,p.fraction()); max=Math.max(max,p.fraction());
            depth=Math.max(depth,Math.abs(p.side())*1.2f);
        }
        var view=drag!=null?drag:new View(min,max-min,depth);
        float sx=(width-unit*2)/view.span,sy=(height/2-unit)/view.side;
        float x=left+unit-sx*view.min,y=top+height/2;
        var draw=ImGui.getWindowDrawList();
        draw.pushClipRect(left,top,left+width,top+height,true);
        try {
            draw.addRectFilled(left,top,left+width,top+height,0xff302b25,4);
            draw.addLine(left,y,left+width,y,0xff544b40);
            float px=x,py=y;
            double best=unit*.8;
            int hit=-1;
            for (int i=0;i<=points.size();i++) {
                var p=i==points.size()?new Via(1,0):points.get(i);
                float cx=x+p.fraction()*sx,cy=y-p.side()*sy;
                draw.addLine(px,py,cx,cy,0xffd5dd65,2);
                px=cx; py=cy;
                if (i==points.size()) break;
                draw.addCircleFilled(cx,cy,unit*.34f,i==selected.get()?0xff55cdff:0xffd5dd65);
                double distance=Math.hypot(ImGui.getMousePosX()-cx,ImGui.getMousePosY()-cy);
                if (distance<best) { best=distance; hit=i; }
            }
            draw.addCircleFilled(x,y,unit*.28f,0xff88e682);
            draw.addCircleFilled(x+sx,y,unit*.28f,0xff789aff);
            if (hit>=0 && ImGui.isItemHovered() && ImGui.isMouseClicked(0)) {
                selected.set(hit);
                drag=view;
            }
            if (drag!=null && !points.isEmpty() && ImGui.isMouseDragging(0)) {
                points.set(selected.get(),new Via(Math.clamp((ImGui.getMousePosX()-x)/sx,-16,17),
                        Math.clamp((y-ImGui.getMousePosY())/sy,-64,64)));
                sliding=true;
            }
        } finally { draw.popClipRect(); }
    }
}
