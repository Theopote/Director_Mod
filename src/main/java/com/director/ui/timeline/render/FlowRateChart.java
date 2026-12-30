package com.director.ui.timeline.render;

import com.director.core.voxel.VoxelFlow;
import com.director.core.voxel.VoxelClip;
import com.director.timeline.model.TimelineModel;
import imgui.ImDrawList;
import imgui.ImGui;
import java.util.Locale;

/** Both views use the playback integrator, not a fixed-rate approximation. */
public final class FlowRateChart {
    private int index=-1;
    private float startX,startY;
    private VoxelFlow original;
    private VoxelClip owner;
    private boolean cancelled;

    public void cancel() {
        index=-1;
        original=null;
        owner=null;
        cancelled=false;
    }

    static VoxelFlow edit(VoxelFlow flow,int index,float start,float end,double deltaTime,double deltaRate) {
        var key=flow.keys().get(index);
        float time=(float)(start+key.time()+deltaTime);
        if (!FlowKeyInteraction.canPlace(flow,index,start,end,time,false)) return null;
        double local=time==(float)(start+key.time()) ? key.time() : (double)time-start;
        float rate=(float)Math.clamp(key.rate()+(flow.backwards() ? -deltaRate : deltaRate),-16,16);
        if (deltaRate!=0 && Math.abs(rate)<.035) rate=0;
        var keys=new java.util.ArrayList<>(flow.keys());
        keys.set(index,key.edited(local,rate,key.restart(),key.ramp(),key.easing()));
        keys.sort(java.util.Comparator.comparingDouble(VoxelFlow.Key::time));
        return flow.withKeys(keys);
    }

    static double range(VoxelFlow flow,double duration) {
        double max=Math.max(1,Math.abs(flow.initialRate()));
        for (var key:flow.keys()) {
            if (key.time()>=duration) break;
            max=Math.max(max,Math.abs(key.rate()));
        }
        return max;
    }

    private static int color(double from,double to,boolean locked) {
        int c=from==0 && to==0 ? TimelineColors.rgba(255,193,72,255)
                : from+to<0 ? TimelineColors.rgba(255,130,189,255)
                : TimelineColors.rgba(78,235,239,255);
        return locked ? TimelineColors.grayscale(c) : c;
    }

    static void draw(ImDrawList draw,VoxelFlow flow,double duration,float x,float right,
                     float top,float bottom,float minX,float maxX,boolean locked,boolean detail) {
        draw(draw,flow,duration,x,right,top,bottom,minX,maxX,locked,detail,range(flow,duration));
    }

    private static void draw(ImDrawList draw,VoxelFlow flow,double duration,float x,float right,
                     float top,float bottom,float minX,float maxX,boolean locked,boolean detail,double scale) {
        float left=Math.max(x,minX), limit=Math.min(right,maxX);
        if (limit-left<2 || bottom-top<4 || !(duration>0)) return;
        float mid=(bottom+top)*.5f;
        double unit=(bottom-top-2)*.5/scale;
        double pixels=(right-x)/duration;
        draw.pushClipRect(left,top,limit,bottom,true);
        try {
            draw.addRectFilled(left,top,limit,bottom,TimelineColors.rgba(10,14,22,detail?220:105));
            draw.addLine(left,mid,limit,mid,TimelineColors.rgba(220,230,240,90),1);
            flow.visitRates(duration,(a,b,from,to)->{
                float x1=(float)(x+a*pixels), x2=(float)(x+b*pixels);
                if (x2<left || x1>limit) return;
                float y1=(float)(mid-unit*from), y2=(float)(mid-unit*to);
                int c=a==b ? TimelineColors.rgba(209,218,228,185) : color(from,to,locked);
                draw.addLine(x1,y1,x2,y2,c,detail?2:1.25f);
            });
            if (detail) for (var key:flow.keys()) {
                if (key.time()>=duration) break;
                float at=(float)(x+key.time()*pixels);
                draw.addLine(at,top,at,bottom,TimelineColors.rgba(235,235,245,key.restart()?160:65),1);
            }
        } finally { draw.popClipRect(); }
    }

    private static String tr(String key) {
        return com.director.i18n.DirectorI18n.translate("gui.director.voxel."+key);
    }

    public java.util.List<VoxelFlow.Key> inspector(TimelineModel model,VoxelClip clip,VoxelFlow flow) {
        double duration=(double)clip.getEndTime()-clip.getStartTime();
        float width=ImGui.getContentRegionAvailX();
        if (!(duration>0) || width<40) { cancel(); return null; }
        double scale=range(flow,duration)*1.15;
        ImGui.textUnformatted(String.format(Locale.ROOT,"%s  ±%.2fx",tr("flowChart"),scale));
        float x=ImGui.getCursorScreenPosX(), y=ImGui.getCursorScreenPosY();
        float height=ImGui.getTextLineHeightWithSpacing()*6;
        float middle=y+height*.5f;
        double unit=(height-2)*.5/scale;
        ImGui.invisibleButton("##flowRateChart",width,height);
        boolean active=ImGui.isItemActive(), hovered=ImGui.isItemHovered(), released=ImGui.isItemDeactivated();
        float mx=ImGui.getMousePosX(), my=ImGui.getMousePosY();
        int hit=-1;
        double nearest=49;
        if (hovered) for (int i=0;i<flow.keys().size();i++) {
            var key=flow.keys().get(i);
            if (key.time()>=duration) break;
            double dx=mx-(x+key.time()*width/duration);
            double dy=my-(middle-unit*key.rate()*(flow.backwards()?-1:1));
            double distance=dx*dx+dy*dy;
            if (distance<=nearest) { nearest=distance; hit=i; }
        }
        if (ImGui.isItemActivated()) {
            cancel();
            if (hit>=0) {
                index=hit;
                owner=clip;
                original=flow;
                startX=mx;
                startY=my;
                model.setPlaying(false);
            }
        }
        VoxelFlow shown=flow;
        java.util.List<VoxelFlow.Key> result=null;
        boolean editing=index>=0;
        if (editing) {
            cancelled |= owner!=clip || !flow.equals(original) || ImGui.isKeyPressed(imgui.flag.ImGuiKey.Escape)
                    || ImGui.isMouseClicked(1) || (!active && !released);
            if (!cancelled) {
                var key=flow.keys().get(index);
                double dt=Math.abs(mx-startX)<2 ? 0 : (mx-startX)*duration/width;
                double dr=Math.abs(my-startY)<2 ? 0 : (startY-my)/unit;
                var updated=edit(flow,index,clip.getStartTime(),clip.getEndTime(),dt,dr);
                if (updated==null) ImGui.setTooltip(tr("flowBlocked"));
                else {
                    shown=updated;
                    float time=(float)(clip.getStartTime()+key.time()+dt);
                    double rate=key.rate()*(flow.backwards()?-1:1)+dr;
                    if (dr!=0 && Math.abs(rate)<.035) rate=0;
                    ImGui.setTooltip(String.format(Locale.ROOT,"%.3f s   %+.3fx",time,Math.clamp(rate,-16,16)));
                    if (released && ImGui.isMouseReleased(0)) {
                        model.setCurrentTime(time);
                        if (!flow.equals(updated)) result=updated.keys();
                    }
                }
            }
            if (!active) cancel();
        }
        var draw=ImGui.getWindowDrawList();
        draw(draw,shown,duration,x,x+width,y,y+height,x,x+width,false,true,scale);
        for (var key:shown.keys()) {
            if (key.time()>=duration) break;
            float px=(float)(x+key.time()*width/duration);
            float py=(float)Math.clamp(middle-unit*key.rate()*(flow.backwards()?-1:1),y+3,y+height-3);
            draw.addCircleFilled(px,py,4,TimelineColors.rgba(14,21,30,255));
            draw.addCircleFilled(px,py,3,TimelineColors.rgba(255,234,174,255));
        }
        if (!editing && hit>=0 && !active) {
            var key=flow.keys().get(hit);
            ImGui.setTooltip(String.format(Locale.ROOT,"%.3f s   %+.3fx   %.2f s",
                    clip.getStartTime()+key.time(),key.rate()*(flow.backwards()?-1:1),key.ramp()));
        } else if (!editing && (hovered || active)) {
            double t=Math.clamp((ImGui.getMousePosX()-x)/width,0,1)*duration;
            float time=Math.min(Math.nextDown(clip.getEndTime()),(float)(clip.getStartTime()+t));
            if (ImGui.isItemActive() && ImGui.isMouseDown(0)) {
                model.setPlaying(false);
                model.setCurrentTime(time);
            }
            float at=(float)(x+t*width/duration);
            draw.addLine(at,y,at,y+height,TimelineColors.rgba(235,235,245,120),1);
            ImGui.setTooltip(String.format(Locale.ROOT,"%.3f s   %+.3fx",time,
                    flow.rateAt((double)time-clip.getStartTime())));
        }
        double elapsed=(double)model.getCurrentTime()-clip.getStartTime();
        if (elapsed>=0 && elapsed<duration) {
            float at=(float)(x+elapsed*width/duration);
            draw.addLine(at,y,at,y+height,TimelineColors.rgba(255,255,255,255),1.5f);
        }
        ImGui.textWrapped(tr("flowChartHint"));
        return result;
    }
}
