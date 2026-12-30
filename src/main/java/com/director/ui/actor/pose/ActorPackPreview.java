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
    private boolean paused;
    private float cursor;
    private ActorMotionThumbnail.Frame frame;

    ActorPackPreview(List<AnimationAsset> motions) {
        this.motions=List.copyOf(motions);
        names=motions.stream().map(m -> m.name()+" · "+m.id()).toArray(String[]::new);
    }

    void draw() { draw(1,true); }

    void draw(float speed,boolean selector) { draw(speed,selector,false); }

    void draw(float speed,boolean selector,boolean controls) {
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
        float length=motion.duration()/speed;
        if (controls && length>0) {
            if (!paused) cursor=(float)((now-start)%length);
            String key=paused?"sequence_play":"sequence_pause";
            if (ImGui.smallButton(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.assets."+key))) {
                paused=!paused;
                start=now-cursor;
            }
            ImGui.sameLine();
            ImGui.setNextItemWidth(-1);
            float[] position={cursor};
            if (ImGui.sliderFloat("##sequenceTime",position,0,length,"%.2f s",imgui.flag.ImGuiSliderFlags.AlwaysClamp)
                    && Float.isFinite(position[0])) {
                cursor=Math.clamp(position[0],0,length);
                paused=true;
            }
        }
        float size=Math.min(96,Math.max(1,ImGui.getContentRegionAvailX()));
        float x=ImGui.getCursorScreenPosX(), y=ImGui.getCursorScreenPosY();
        ImGui.dummy(size,size);
        if (!ImGui.isItemVisible()) return;
        int next=paused?Float.floatToIntBits(-cursor):(int)((now-start)*12);
        if (tick!=next) {
            tick=next;
            try {
                frame=ActorMotionThumbnail.project(motion.sampleScaled(paused?cursor:tick/12f,speed,paused?AnimationLoopMode.ONCE:AnimationLoopMode.LOOP));
            } catch (RuntimeException invalid) {
                frame=ActorMotionThumbnail.project(null);
            }
        }
        ActorMotionThumbnail.drawFrame(frame,x,y,size);
        ImGui.sameLine();
        ImGui.textWrapped(motion.rigId()+" · "+String.format(java.util.Locale.ROOT,"%.2f s",motion.duration()/speed));
    }
}
