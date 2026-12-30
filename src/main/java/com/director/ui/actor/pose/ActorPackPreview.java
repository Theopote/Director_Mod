package com.director.ui.actor.pose;

import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationLoopMode;
import imgui.ImGui;
import imgui.type.ImInt;
import java.util.List;

/** Keep preview samples local to this archive, even when the project has a matching ID. */
final class ActorPackPreview {
    private final List<AnimationAsset> motions;
    private final String[] names;
    private final ImInt choice=new ImInt();
    private int selected=-1, tick=-1;
    private double start;
    private ActorMotionThumbnail.Frame frame;

    ActorPackPreview(List<AnimationAsset> motions) {
        this.motions=List.copyOf(motions);
        names=motions.stream().map(m -> m.name()+" · "+m.id()).toArray(String[]::new);
    }

    void draw() { draw(1,true); }

    void draw(float speed,boolean selector) {
        if (motions.isEmpty()) return;
        if (selector) {
            ImGui.setNextItemWidth(-1);
            ImGui.combo("##packMotion",choice,names);
        }
        var motion=motions.get(choice.get());
        double now=ImGui.getTime();
        if (selected!=choice.get()) {
            selected=choice.get();
            start=now;
            tick=-1;
        }
        float size=Math.min(96,Math.max(1,ImGui.getContentRegionAvailX()));
        float x=ImGui.getCursorScreenPosX(), y=ImGui.getCursorScreenPosY();
        ImGui.dummy(size,size);
        if (!ImGui.isItemVisible()) return;
        int next=(int)((now-start)*12);
        if (tick!=next) {
            tick=next;
            try {
                frame=ActorMotionThumbnail.project(motion.sampleScaled(tick/12f,speed,AnimationLoopMode.LOOP));
            } catch (RuntimeException invalid) {
                frame=ActorMotionThumbnail.project(null);
            }
        }
        ActorMotionThumbnail.drawFrame(frame,x,y,size);
        ImGui.sameLine();
        ImGui.textWrapped(motion.rigId()+" · "+String.format(java.util.Locale.ROOT,"%.2f s",motion.duration()/speed));
    }
}
