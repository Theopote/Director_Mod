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
    private int selected=-1;
    private float sampled=Float.NaN;
    private SequenceStrip.Range range;
    private double start;
    private boolean paused;
    private float cursor;
    private ActorMotionThumbnail.Frame frame;

    ActorPackPreview(List<AnimationAsset> motions) {
        this.motions=List.copyOf(motions);
        names=motions.stream().map(m -> m.name()+" · "+m.id()).toArray(String[]::new);
    }

    static float sampleTime(double elapsed,float speed,float offset,float length,boolean paused,float cursor) {
        float local=paused?cursor:loopCursor(elapsed,length);
        return offset+local*speed;
    }

    private static float loopCursor(double elapsed,float length) {
        return Math.min(Math.nextDown(length),(float)(Math.max(0,elapsed)%length));
    }

    void draw() { draw(1,true); }

    void draw(float speed,boolean selector) { draw(speed,selector,false); }

    void draw(float speed,boolean selector,boolean controls) { draw(speed,selector,controls,null); }

    void draw(float speed,boolean selector,boolean controls,SequenceStrip.Range nextRange) {
        if (motions.isEmpty()) return;
        if (selector) {
            ImGui.setNextItemWidth(-1);
            ImGui.combo("##packMotion",choice,names);
        }
        var motion=motions.get(choice.get());
        double now=ImGui.getTime();
        if (selected!=choice.get() || !java.util.Objects.equals(range,nextRange)) {
            range=nextRange;
            paused=false;
            cursor=0;
            selected=choice.get();
            start=now;
            sampled=Float.NaN;
        }
        float offset=range==null?0:range.start();
        float length=((range==null?motion.duration():range.end())-offset)/speed;
        if (!(length>0)) return;
        if (controls) {
            if (!paused) cursor=loopCursor(now-start,length);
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
        float next=sampleTime(Math.max(0,now-start),speed,offset,length,paused,cursor);
        if (sampled!=next) {
            sampled=next;
            try {
                frame=ActorMotionThumbnail.project(motion.sample(next,AnimationLoopMode.ONCE));
            } catch (RuntimeException invalid) {
                frame=ActorMotionThumbnail.project(null);
            }
        }
        ActorMotionThumbnail.drawFrame(frame,x,y,size);
        ImGui.sameLine();
        String title=range==null?motion.rigId():SoloSequenceEditor.text("solo");
        ImGui.textWrapped(title+" · "+String.format(java.util.Locale.ROOT,"%.2f s",length));
    }
}
