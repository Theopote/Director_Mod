package com.director.ui.actor.pose;

import com.director.actor.animation.*;
import com.director.actor.animation.asset.*;
import com.director.actor.rig.skeleton.*;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.type.ImInt;
import net.minecraft.client.resource.language.I18n;
import java.util.*;
import java.util.function.IntFunction;

/** Isolated miniature playback. Never register a preview asset or emit scene events. */
final class PerformanceCards {
    private static final RigDefinition RIG=ArticulatedPlayerRig.DEFINITION;
    private static final int FPS=12;
    // Keep the normal cache budget, but sample at least four phases of a short loop.
    static float cardTime(double elapsed,float duration) {
        if (!(duration>0)) return 0;
        double rate=Math.max(FPS,4d/duration);
        double local=Math.max(0,elapsed)%duration;
        return Math.min(Math.nextDown(duration),(float)(Math.floor(local*rate)/rate));
    }

    record Cue(int role,float start,float end,ActorPerformance.Recipe recipe,AnimationData builtin) {}
    record Demo(int roles,float speed,List<Cue> cues,float duration) {
        Demo { cues=List.copyOf(cues); }
        Cue active(int role,float time) {
            for (var c:cues) if (c.role==role && time>=c.start && time<c.end) return c;
            return null;
        }
        float cover() {
            if (cues.isEmpty()) return 0;
            var cue=cues.getFirst();
            return cue.start+(cue.end-cue.start)*.42f;
        }
    }

    static List<ActorPerformance> findSolo(String query, java.util.function.Function<ActorPerformance,String> label) {
        String needle=query.strip().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) return List.of(ActorPerformance.values());
        return Arrays.stream(ActorPerformance.values()).filter(preset->
                preset.name().toLowerCase(Locale.ROOT).contains(needle)
                || label.apply(preset).toLowerCase(Locale.ROOT).contains(needle)
                || preset.motionIds().stream().anyMatch(id->id.contains(needle))).toList();
    }

    static Demo solo(ActorPerformance.Recipe recipe,float speed) {
        float duration=recipe.duration()/speed;
        return new Demo(1,speed,List.of(new Cue(0,0,duration,recipe,null)),duration);
    }
    static Demo duet(ActorDuet.Scene scene,float speed,float pause,boolean swap) {
        var plan=ActorDuet.plan(scene,0,speed,pause,swap,false);
        var cues=plan.cues().stream().map(c->new Cue(c.second()?1:0,c.start(),c.end(),null,c.motion())).toList();
        return new Demo(2,speed,cues,plan.end());
    }
    static Demo crowd(ActorCrowd.Settings settings,List<UUID> ids) {
        var cues=new ArrayList<Cue>();
        float end=0;
        int count=ids.size()<2?3:Math.min(3,ids.size());
        for (int i=0;i<count;i++) {
            var p=ActorCrowd.assignment(i<ids.size()?ids.get(i):new UUID(0,i+1),settings);
            float until=p.delay()+p.recipe().duration()/settings.speed();
            end=Math.max(end,until);
            cues.add(new Cue(i,p.delay(),until,p.recipe(),null));
        }
        return new Demo(count,settings.speed(),cues,end);
    }
    static Demo scene(CrowdScene scene,int count,boolean unarmed) {
        var cues=new ArrayList<Cue>();
        float end=0;
        for (var c:scene.schedule(Math.min(3,count),0,Float.MAX_VALUE,i->unarmed)) {
            cues.add(new Cue(cues.size(),c.start(),c.end(),c.recipe(),null));
            end=Math.max(end,c.end());
        }
        return new Demo(cues.size(),scene.speed(),cues,end);
    }

    static final class Tile {
        Demo demo;
        ActorMotionThumbnail.Frame[] frames;
        final Map<ActorPerformance.Recipe,AnimationAsset> baked=new HashMap<>();
        int seen=-2;
        double since;
        float time;
        boolean playing;
        RigPose sample(int role,float t) {
            var cue=demo.active(role,t);
            if (cue==null) return new RigPose(RIG);
            float local=t-cue.start;
            if (cue.recipe!=null) {
                var asset=baked.computeIfAbsent(cue.recipe,r->r.bake("preview:card","Preview",RIG));
                return asset.sampleScaled(local,cue.recipe.duration()/(cue.end-cue.start),AnimationLoopMode.ONCE);
            }
            var pose=LegacyHumanoidPoseAdapter.rotations(cue.builtin.sampleAt(local*demo.speed),RIG,cue.builtin.controlledBones());
            float length=cue.end-cue.start;
            float fade=Math.min(.15f,length*.2f);
            var blend=new PoseBlendSettings(PoseBlendSettings.DEFAULT.mode(),1,RigPose.ALL_CHANNELS,true,Set.of(),fade,fade);
            float weight=blend.envelopeAt(local,length);
            var rest=new RigPose(RIG);
            for (var id:cue.builtin.controlledBones()) {
                var bone=rest.localTransform(id);
                rest.setLocalTransform(id,bone.withRotation(bone.rotation().slerp(pose.localTransform(id).rotation(),weight)));
            }
            return rest;
        }
        void update(Demo next,boolean animate) {
            int frame=ImGui.getFrameCount();
            if (!next.equals(demo) || animate!=playing || seen<frame-1) {
                if (!next.equals(demo)) {
                    baked.keySet().removeIf(recipe->next.cues.stream().noneMatch(c->recipe.equals(c.recipe)));
                }
                demo=next;
                playing=animate;
                since=ImGui.getTime();
                time=Float.NaN;
            }
            seen=frame;
            float current=animate?cardTime(ImGui.getTime()-since,demo.duration):demo.cover();
            if (current==time) return;
            time=current;
            frames=new ActorMotionThumbnail.Frame[demo.roles];
            for (int i=0;i<frames.length;i++) frames[i]=ActorMotionThumbnail.project(sample(i,time));
        }
    }

    private final Map<Integer,Tile> tiles=new HashMap<>();
    private boolean compact;
    private int previous=-1, previousColumns;
    void clear() { tiles.clear(); previous=-1; }

    static int columns(float width,float gap,float min,int count) {
        return Math.clamp((int)((width+gap)/(min+gap)),1,Math.min(4,count));
    }
    private static String label(String key) { return I18n.translate("gui.director.actor.assets."+key); }

    boolean draw(String id,ImInt choice,String[] names,IntFunction<Demo> source) {
        ImGui.pushID(id);
        try {
            if (ImGui.smallButton(label(compact?"detail_cards":"compact_list"))) {
                compact=!compact;
                previous=-1;
            }
            if (compact) {
                ImGui.setNextItemWidth(-1);
                return ImGui.combo("##choices",choice,names);
            }
            ImGui.sameLine();
            ImGui.textDisabled(label("cards_hint"));
            float gap=ImGui.getStyle().getItemSpacing().x;
            float dy=ImGui.getStyle().getItemSpacing().y;
            float height=UITheme.scaled(78)+ImGui.getTextLineHeightWithSpacing();
            float min=UITheme.scaled(112);
            float width=ImGui.getContentRegionAvailX();
            int columns=columns(width,gap,min,names.length);
            if (columns!=previousColumns) {
                previous=-1;
                previousColumns=columns;
            }
            int rows=(names.length+columns-1)/columns;
            float viewport=Math.min(2,rows)*(height+dy);
            int initial=choice.get();
            boolean show=ImGui.beginChild("##gallery",0,viewport,false);
            try {
                if (show) {
                    float available=ImGui.getContentRegionAvailX();
                    float w=Math.max(1,(available-gap*(columns-1))/columns);
                    for (int i=0;i<names.length;i++) {
                        if (i%columns!=0) ImGui.sameLine();
                        float x=ImGui.getCursorScreenPosX(),y=ImGui.getCursorScreenPosY();
                        if (ImGui.invisibleButton("##preset"+i,w,height)) choice.set(i);
                        boolean selected=i==choice.get();
                        if (selected && previous!=choice.get()) ImGui.setScrollHereY(.5f);
                        if (!ImGui.isItemVisible()) continue;
                        boolean hover=ImGui.isItemHovered();
                        var tile=tiles.computeIfAbsent(i,k->new Tile());
                        Demo demo=null;
                        String tooltip=names[i];
                        try { demo=source.apply(i); }
                        catch (IllegalArgumentException unavailable) {
                            tooltip+="\n"+unavailable.getMessage();
                        }
                        if (demo!=null) tile.update(demo,selected||hover);
                        if (hover) ImGui.setTooltip(tooltip);
                        paint(x,y,w,height,names[i],selected,hover,demo==null?null:tile);
                    }
                    previous=choice.get();
                }
            } finally { ImGui.endChild(); }
            if (choice.get()>=0) ImGui.textWrapped(names[choice.get()]);
            return initial!=choice.get();
        } finally { ImGui.popID(); }
    }

    static void paint(float x,float y,float w,float h,String name,boolean selected,boolean hover,Tile tile) {
        var draw=ImGui.getWindowDrawList();
        int accent=ImGui.getColorU32(.26f,.82f,.76f,1);
        int text=ImGui.getColorU32(ImGuiCol.Text);
        float line=ImGui.getTextLineHeightWithSpacing();
        float body=h-line-6;
        draw.pushClipRect(x,y,x+w,y+h,true);
        try {
            draw.addRectFilled(x,y,x+w,y+h,ImGui.getColorU32(hover?ImGuiCol.FrameBgHovered:ImGuiCol.FrameBg),5);
            if (selected) draw.addRect(x,y,x+w,y+h,accent,5);
            if (tile==null) {
                for (int r=-1;r<=1;r++) for (int c=-1;c<=1;c++)
                    draw.addCircleFilled(x+w/2+c*body*.2f,y+body*(.5f+.2f*r),3,accent);
            } else {
                float step=Math.min(body*.76f,w/tile.frames.length);
                float size=Math.min(body,step*1.45f);
                for (int i=0;i<tile.frames.length;i++) {
                    float cx=x+w/2+step*(i-(tile.frames.length-1)*.5f);
                    ActorMotionThumbnail.drawFrame(tile.frames[i],cx-size/2,y+(body-size)/2,size);
                    if (tile.frames.length==2) {
                        boolean active=tile.demo.active(i,tile.time)!=null;
                        draw.addText(cx-step*.44f,y+3,active?accent:ImGui.getColorU32(ImGuiCol.TextDisabled),i==0?"A":"B");
                    }
                }
                if (tile.playing) draw.addRectFilled(x+2,y+h-4,x+2+(w-4)*tile.time/tile.demo.duration,y+h-2,accent);
            }
            int cut=name.indexOf(" · ");
            String title=cut>0?name.substring(0,cut):name;
            draw.addText(x+Math.max(4,(w-ImGui.calcTextSize(title).x)/2),y+body,text,title);
        } finally { draw.popClipRect(); }
    }
}
