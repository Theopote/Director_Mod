package com.director.ui.actor.pose;

import com.director.actor.animation.pack.EnsembleTemplate.*;
import imgui.ImGui;
import imgui.type.*;
import net.minecraft.client.resource.language.I18n;
import java.util.*;

final class EnsembleLayoutEditor {
    private final ImInt shape=new ImInt(),selected=new ImInt();
    private final float[] spacing={2},heading={0};
    private final ImBoolean inward=new ImBoolean(),ground=new ImBoolean();
    private final ArrayList<Offset> offsets=new ArrayList<>();
    private record View(float scale,float centerX,float centerZ,float height) {}
    private record Drag(int index,Offset start,float x,float y,View view) {}
    private Drag drag;
    private boolean hasDraft;
    private Formation lastPreset;
    private static final int CUSTOM=Shape.CUSTOM.ordinal()+1;
    private static final int FLAGS=imgui.flag.ImGuiSliderFlags.AlwaysClamp;

    private static String tr(String key) { return I18n.translate("gui.director.actor.assets.ensemble_"+key); }

    void load(Formation f) {
        shape.set(f==null?0:f.shape().ordinal()+1);
        spacing[0]=f==null?2:f.spacing();
        heading[0]=f==null?0:f.yaw();
        inward.set(f!=null && f.faceCenter());
        ground.set(f!=null && f.grounded());
        offsets.clear();
        hasDraft=f!=null && f.shape()==Shape.CUSTOM;
        lastPreset=null;
        if (f!=null && f.offsets()!=null) offsets.addAll(f.offsets());
        selected.set(0);
        drag=null;
    }

    static List<Offset> convert(Formation layout,int count) {
        var result=new ArrayList<Offset>();
        for (int i=0;i<count;i++) {
            var s=EnsembleFormation.slot(layout,count,i,0);
            result.add(new Offset(s.x(),s.z(),s.yaw()));
        }
        return result;
    }

    static Offset move(Offset origin,float dx,float dz,float heading) {
        double a=Math.toRadians(heading);
        float x=origin.x()+(float)(dx*Math.cos(a)+dz*Math.sin(a));
        float z=origin.z()+(float)(dz*Math.cos(a)-dx*Math.sin(a));
        return new Offset(Math.clamp(Math.round(x*100)/100f,-128,128),
                Math.clamp(Math.round(z*100)/100f,-128,128),origin.yaw());
    }

    static Offset freeSlot(List<Offset> taken,float step) {
        for (int i=0;i<=8;i++) {
            float x=i*step;
            if (taken.stream().noneMatch(p->Math.abs(p.x()-x)<step*.5f && Math.abs(p.z())<step*.5f))
                return new Offset(x,0,0);
        }
        throw new IllegalStateException("Too many roles");
    }

    private void copyPreset(int count) {
        offsets.clear();
        offsets.addAll(convert(lastPreset==null?new Formation(Shape.LINE,spacing[0],0,false):lastPreset,count));
        hasDraft=true;
    }

    private Formation value() {
        if (shape.get()==0) return null;
        boolean custom=shape.get()==CUSTOM;
        return new Formation(Shape.values()[shape.get()-1],spacing[0],heading[0],!custom && inward.get(),
                custom?offsets:null,ground.get()?Boolean.TRUE:null);
    }

    Formation current(int count) {
        if (selected.get()>=count) selected.set(count-1);
        while (offsets.size()>count) offsets.removeLast();
        while (offsets.size()<count) offsets.add(freeSlot(offsets,spacing[0]));
        return value();
    }

    Formation draw(int count) {
        var previous=current(count);
        ImGui.setNextItemWidth(-1);
        if (ImGui.combo("##ensembleFormation",shape,new String[]{tr("keep"),tr("line"),tr("column"),tr("ring"),tr("custom")})) {
            drag=null;
            if (previous!=null && previous.shape()!=Shape.CUSTOM) lastPreset=previous;
            if (shape.get()==CUSTOM && !hasDraft) copyPreset(count);
        }
        if (shape.get()==0) return null;
        boolean custom=shape.get()==CUSTOM;
        ImGui.textWrapped(tr(custom?"custom_hint":"anchor"));
        if (custom && lastPreset!=null && ImGui.button(tr("copy_layout"),-1,0)) copyPreset(count);
        if (!custom) ImGui.sliderFloat(tr("spacing"),spacing,1,12,"%.2f",FLAGS);
        ImGui.sliderFloat(tr("heading"),heading,-180,180,"%.1f°",FLAGS);
        if (!custom) ImGui.checkbox(tr("inward"),inward);
        ImGui.checkbox(tr("ground"),ground);
        if (ground.get()) ImGui.textWrapped(tr("ground_hint"));
        if (!Float.isFinite(spacing[0])) spacing[0]=2;
        if (!Float.isFinite(heading[0])) heading[0]=0;
        diagram(value(),count);
        if (custom) {
            String[] labels=new String[count];
            for (int i=0;i<count;i++) labels[i]=String.valueOf((char)('A'+i));
            ImGui.combo(tr("slot"),selected,labels);
            int i=selected.get();
            var spot=offsets.get(i);
            float[] x={spot.x()},z={spot.z()},yaw={spot.yaw()};
            ImGui.dragFloat("X##slot",x,.05f,-128,128,"%.2f",FLAGS);
            ImGui.dragFloat("Z##slot",z,.05f,-128,128,"%.2f",FLAGS);
            ImGui.sliderFloat(tr("slot_yaw"),yaw,-180,180,"%.1f°",FLAGS);
            if (Float.isFinite(x[0]) && Float.isFinite(z[0]) && Float.isFinite(yaw[0]))
                offsets.set(i,new Offset(Math.clamp(x[0],-128,128),Math.clamp(z[0],-128,128),Math.clamp(yaw[0],-180,180)));
        }
        return value();
    }

    private void diagram(Formation layout,int count) {
        var slots=new EnsembleFormation.Slot[count];
        float minX=0,maxX=0,minZ=0,maxZ=0;
        for (int i=0;i<count;i++) {
            var s=EnsembleFormation.slot(layout,count,i,layout.yaw());
            slots[i]=s;
            minX=Math.min(minX,s.x()); maxX=Math.max(maxX,s.x());
            minZ=Math.min(minZ,s.z()); maxZ=Math.max(maxZ,s.z());
        }
        float unit=ImGui.getTextLineHeight(),w=ImGui.getContentRegionAvailX();
        if (w<unit*4) { drag=null; return; }
        boolean custom=layout.shape()==Shape.CUSTOM;
        if (!ImGui.isMouseDown(0)) drag=null;
        float height=unit*(custom?11:4+1.8f*(maxZ-minZ)/layout.spacing());
        float minSpan=custom?6:.01f;
        var view=drag!=null?drag.view:new View(Math.min((w-3*unit)/Math.max(minSpan,maxX-minX),
                (height-3*unit)/Math.max(minSpan,maxZ-minZ)),(minX+maxX)/2,(minZ+maxZ)/2,height);
        float h=view.height,x=ImGui.getCursorScreenPosX(),y=ImGui.getCursorScreenPosY();
        if (custom) ImGui.invisibleButton("##formationMap",w,h);
        else ImGui.dummy(w,h);
        if (!ImGui.isItemActive()) drag=null;
        var draw=ImGui.getWindowDrawList();
        draw.pushClipRect(x,y,x+w,y+h,true);
        try {
            draw.addRectFilled(x,y,x+w,y+h,0xff302b25,4);
            float ox=x+w/2-view.centerX*view.scale,oy=y+h/2-view.centerZ*view.scale;
            draw.addLine(x,oy,x+w,oy,0xff514c45);
            draw.addLine(ox,y,ox,y+h,0xff514c45);
            float radius=unit*.61f;
            double best=radius*1.5;
            int hovered=-1;
            for (int i=0;i<count;i++) {
                var s=slots[i];
                float cx=ox+s.x()*view.scale,cy=oy+s.z()*view.scale;
                double distance=Math.hypot(ImGui.getMousePosX()-cx,ImGui.getMousePosY()-cy);
                if (distance<best) { hovered=i; best=distance; }
                double radians=Math.toRadians(s.yaw());
                float dx=-(float)Math.sin(radians)*radius,dz=(float)Math.cos(radians)*radius;
                int color=i==0?0xff55cdff:0xffc8c765;
                draw.addTriangleFilled(cx+dx*1.75f,cy+dz*1.75f,cx+dx*.85f-dz*.44f,cy+dz*.85f+dx*.44f,
                        cx+dx*.85f+dz*.44f,cy+dz*.85f-dx*.44f,color);
                if (custom && selected.get()==i) draw.addCircleFilled(cx,cy,radius+2,0xffffffff);
                draw.addCircleFilled(cx,cy,radius,color);
                String label=String.valueOf((char)('A'+i));
                draw.addText(cx-ImGui.calcTextSize(label).x/2,cy-unit/2,0xff201b15,label);
            }
            if (custom && hovered>=0 && ImGui.isItemHovered() && ImGui.isMouseClicked(0)) {
                selected.set(hovered);
                drag=new Drag(hovered,offsets.get(hovered),ImGui.getMousePosX(),ImGui.getMousePosY(),view);
            }
            if (drag!=null && ImGui.isMouseDragging(0))
                offsets.set(drag.index,move(drag.start,(ImGui.getMousePosX()-drag.x)/view.scale,
                        (ImGui.getMousePosY()-drag.y)/view.scale,layout.yaw()));
        } finally { draw.popClipRect(); }
    }
}
