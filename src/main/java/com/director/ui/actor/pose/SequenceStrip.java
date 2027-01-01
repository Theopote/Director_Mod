package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance.Step;
import imgui.ImGui;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.IntFunction;

/** One pass of the sequence, before global speed, fades and repeats. */
final class SequenceStrip {
    enum Part { MOTION, HOLD, WAIT, MOVE, BLEND }
    record Span(int index,Part part,float start,float end) {}
    record Range(float start,float end) {}
    private record Drag(Span span,Step original,float x,float secondsPerPixel) {}
    private Drag drag;

    static List<Span> layout(List<Step> steps) {
        var spans=new ArrayList<Span>();
        float time=0;
        for (int i=0;i<steps.size();i++) {
            Step step=steps.get(i);
            float motionEnd=time+step.duration();
            float holdEnd=step.endAt(time);
            if (!step.waiting()) spans.add(new Span(i,Part.MOTION,time,motionEnd));
            if (step.hold()>0) spans.add(new Span(i,step.destination()!=null?Part.MOVE:step.waiting()?Part.WAIT:Part.HOLD,motionEnd,holdEnd));
            time=holdEnd;
            if (i+1<steps.size()) {
                spans.add(new Span(i,Part.BLEND,time,time+step.transition()));
                time+=step.transition();
            }
        }
        return spans;
    }

    static Range range(List<Step> steps,int index,float fadeIn) {
        float start=fadeIn;
        for (int i=0;i<index;i++) {
            Step s=steps.get(i);
            start=s.endAt(start)+s.transition();
        }
        return new Range(start,steps.get(index).endAt(start));
    }

    static Step resize(Step step,Part part,float delta) {
        if (!Float.isFinite(delta) || delta==0) return step;
        float speed=step.speed(),hold=step.hold(),blend=step.transition();
        switch (part) {
            case MOTION -> {
                float base=step.embedded()==null?step.action().getDuration():step.embedded().duration();
                speed=Math.clamp(base/Math.max(base/4,step.duration()+delta),.25f,4);
            }
            case MOVE -> hold=Math.clamp(hold+delta,.2f,10);
            case WAIT, HOLD -> hold=Math.clamp(hold+delta,step.waiting()?.05f:0,10);
            case BLEND -> blend=Math.clamp(blend+delta,.05f,2);
        }
        return new Step(step.motion(),speed,step.amplitude(),hold,blend,step.embedded(),null,step.stepId());
    }

    void reset() { drag=null; }
    boolean dragging() { return drag!=null; }

    int draw(List<Step> steps,int current,IntFunction<String> names) {
        var spans=layout(steps);
        float length=spans.getLast().end();
        float width=Math.max(1,ImGui.getContentRegionAvailX());
        float h=ImGui.getTextLineHeightWithSpacing()*1.45f;
        float x=ImGui.getCursorScreenPosX(),y=ImGui.getCursorScreenPosY();
        ImGui.invisibleButton("##sequenceStrip",width,h);
        float mouse=ImGui.getMousePosX();
        boolean hover=ImGui.isItemHovered();
        boolean pressed=hover && ImGui.isMouseClicked(0);
        if (!ImGui.isItemActive() || !ImGui.isMouseDown(0)) drag=null;
        var draw=ImGui.getWindowDrawList();
        int white=ImGui.getColorU32(1,1,1,1);
        float left=x+width,right=x;
        for (var span:spans) {
            float a=x+width*(span.start/length),b=x+width*(span.end/length);
            int color=switch (span.part) {
                case MOTION -> ImGui.getColorU32(.08f,.45f,.48f,1);
                case MOVE -> ImGui.getColorU32(.18f,.36f,.74f,1);
                case WAIT, HOLD -> ImGui.getColorU32(.69f,.42f,.1f,1);
                case BLEND -> ImGui.getColorU32(.44f,.32f,.66f,1);
            };
            draw.addRectFilled(a,y,Math.max(a,b-1),y+h,color);
            String number=Integer.toString(span.index+1);
            if (span.part!=Part.BLEND && span.part!=Part.HOLD && b-a>ImGui.calcTextSize(number).x+6)
                draw.addText(a+3,y+(h-ImGui.getTextLineHeight())/2,white,number);
            if (hover && mouse>=a && mouse<b && drag==null) {
                if (pressed) {
                    current=span.index;
                    drag=new Drag(span,steps.get(current),mouse,length/width);
                } else tooltip(span.index,span.part,names.apply(span.index),span.end-span.start);
            }
            if (span.index==current) { left=Math.min(left,a); right=Math.max(right,b); }
        }
        if (right>left) draw.addRect(left,y,right,y+h,white,2);
        if (drag!=null && ImGui.isMouseDragging(0,3f)) {
            var part=drag.span.part;
            current=drag.span.index;
            var next=resize(drag.original,part,(mouse-drag.x)*drag.secondsPerPixel);
            steps.set(current,next);
            float seconds=switch(part) {
                case MOTION -> next.duration();
                case HOLD, WAIT, MOVE -> next.hold();
                case BLEND -> next.transition();
            };
            tooltip(current,part,names.apply(current),seconds);
        }
        return current;
    }

    private static void tooltip(int index,Part part,String name,float seconds) {
        String key=switch (part) {
            case MOTION -> "motion";
            case MOVE -> "move";
            case WAIT -> "wait";
            case HOLD -> "hold";
            case BLEND -> "blend";
        };
        ImGui.setTooltip(String.format(Locale.ROOT,"%02d  %s · %s  %.2f s",index+1,name,
                SoloSequenceEditor.text(key),seconds));
    }
}
