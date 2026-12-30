package com.director.ui.actor.pose;

import com.director.actor.animation.*;
import com.director.actor.animation.asset.*;
import com.director.actor.rig.skeleton.*;
import imgui.ImGui;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import java.util.*;

/** Project isolated asset samples. No live entities, world state or event dispatch. */
final class ActorMotionThumbnail {
    record Face(Vector3f a,Vector3f b,Vector3f c,Vector3f d,float depth,int rgb,float light) {}
    record Frame(List<Face> faces,List<ActorPoseThumbnail.Segment> lines) {}
    private record Key(String id,long revision,boolean builtin,int tick) {}
    private static final Frame EMPTY=new Frame(List.of(),List.of());
    private final Map<Key,Frame> cache=new LinkedHashMap<>(128,.75f,true) {
        protected boolean removeEldestEntry(Map.Entry<Key,Frame> e) { return size()>160; }
    };
    private int frame=-1,generated;
    private String hovering;
    private double since;
    private int seen=-2;
    private static final int[][] SIDES={{0,2,3,1},{4,5,7,6},{0,4,6,2},{1,3,7,5},{0,1,5,4},{2,6,7,3}};

    void clear() { cache.clear(); hovering=null; }

    static Frame project(RigPose pose) {
        if (pose==null) return EMPTY;
        boolean jointed=pose.rig()==ArticulatedPlayerRig.DEFINITION;
        boolean quadruped=pose.rig()==QuadrupedRig.DEFINITION;
        if (!jointed && !quadruped && pose.rig()!=HumanoidRig.DEFINITION)
            return new Frame(List.of(),ActorPoseThumbnail.project(pose));
        var transforms=pose.calculateModelTransforms();
        var faces=new ArrayList<Face>();
        for (int i=0;i<transforms.length;i++) {
            var m=transforms[i];
            if (quadruped) {
                switch (pose.rig().bone(i).id()) {
                    case "body" -> box(faces,m,-.25f,.3f,.65f,1.06f,0xd7a166);
                    case "head" -> box(faces,m,-.2f,.28f,.49f,.51f,0xeebe86);
                    case "left_front_leg","right_front_leg","left_hind_leg","right_hind_leg" ->
                            box(faces,m,-.7f,0,.19f,.21f,0x956848);
                }
                continue;
            }
            switch (pose.rig().bone(i).id()) {
                case "head" -> {
                    box(faces,m,0,.50f,.5f,.5f,0xeeb58a);
                    box(faces,m,.37f,.515f,.515f,.515f,0x604337);
                }
                case "body" -> box(faces,m,jointed?0:-.375f,jointed?.75f:.375f,.5f,.25f,0x36bcb6);
                case "left_arm","right_arm" -> {
                    box(faces,m,-.25f,.125f,.25f,.25f,0x42d0c4);
                    if (!jointed) box(faces,m,-.625f,-.25f,.25f,.25f,0xeeb58a);
                }
                case "left_forearm","right_forearm" -> box(faces,m,-.375f,0,.25f,.25f,0xeeb58a);
                case "left_leg","right_leg" -> box(faces,m,jointed?-.375f:-.75f,0,.245f,.25f,0x788bd3);
                case "left_shin","right_shin" -> box(faces,m,-.375f,0,.245f,.25f,0x697dc4);
            }
        }
        faces.sort(Comparator.comparingDouble(Face::depth));
        return new Frame(List.copyOf(faces),List.of());
    }

    private static void box(List<Face> out,Matrix4f m,float low,float high,float width,float depth,int rgb) {
        var points=new Vector3f[8];
        for (int i=0;i<8;i++) {
            var p=m.transformPosition(new Vector3f((i&1)==0?-width/2:width/2,(i&2)==0?low:high,(i&4)==0?-depth/2:depth/2));
            p.y-=1;
            p.rotateY(.48f).rotateX(.18f);
            if (!p.isFinite()) return;
            points[i]=p;
        }
        for (var side:SIDES) {
            var a=points[side[0]];
            var b=points[side[1]];
            var c=points[side[2]];
            var d=points[side[3]];
            var normal=new Vector3f(b).sub(a).cross(new Vector3f(c).sub(a));
            if (!(normal.z>1e-8f)) continue;
            normal.normalize();
            float light=.72f+.28f*normal.dot(-.4f,.7f,.55f);
            out.add(new Face(a,b,c,d,(a.z+b.z+c.z+d.z)/4,rgb,light));
        }
    }

    Frame sample(String id,AnimationAsset asset,int tick) {
        var builtins=AnimationLibrary.getInstance();
        long revision=asset==null ? builtins.revisionOf(id) : AnimationAssetLibrary.getInstance().revisionOf(id);
        var key=new Key(id,revision,asset==null,tick);
        var result=cache.get(key);
        if (result!=null) return result;
        if (generated>=4 && tick<0) return EMPTY;
        generated++;
        try {
            var builtin=asset==null ? builtins.get(id).orElse(null) : null;
            float duration=asset!=null ? asset.duration() : builtin!=null ? builtin.getDuration() : 0;
            float t=tick<0 ? duration*.35f : tick/12f;
            var rig=builtin!=null && !com.director.actor.rig.ActorRigCompatibility.acceptsBuiltin(ArticulatedPlayerRig.DEFINITION,builtin)
                    ? QuadrupedRig.DEFINITION : ArticulatedPlayerRig.DEFINITION;
            result=project(asset==null ? AnimationDataSampler.sampleRig(id,rig,t,true,1)
                    : asset.sampleScaled(t,1,AnimationLoopMode.LOOP));
        } catch (RuntimeException unavailable) { result=EMPTY; }
        cache.put(key,result);
        return result;
    }

    void draw(ActorAnimationCatalog.Entry entry,AnimationAsset asset,float x,float y,float size,boolean hover) {
        int now=ImGui.getFrameCount();
        if (frame!=now) { frame=now; generated=0; }
        int tick=-1;
        if (hover && !entry.isPose()) {
            if (!entry.id().equals(hovering) || seen<now-1) since=ImGui.getTime();
            hovering=entry.id();
            seen=now;
            tick=(int)((ImGui.getTime()-since)*12);
        }
        drawFrame(sample(entry.id(),asset,tick),x,y,size);
    }

    static void drawFrame(Frame preview,float x,float y,float size) {
        var draw=ImGui.getWindowDrawList();
        draw.pushClipRect(x,y,x+size,y+size,true);
        try {
            float cx=x+size*.5f,cy=y+size*.51f,s=size*.42f;
            for (var face:preview.faces()) {
                int rgb=face.rgb();
                float k=face.light()/255;
                int color=ImGui.getColorU32((rgb>>16)*k,((rgb>>8)&255)*k,(rgb&255)*k,1);
                var a=face.a(); var b=face.b(); var c=face.c(); var d=face.d();
                draw.addQuadFilled(cx+a.x*s,cy-a.y*s,cx+d.x*s,cy-d.y*s,cx+c.x*s,cy-c.y*s,cx+b.x*s,cy-b.y*s,color);
            }
            int tint=ImGui.getColorU32(.36f,.85f,.81f,1);
            for (var line:preview.lines())
                draw.addLine(x+size*(.08f+line.x1()*.84f),y+size*(.08f+line.y1()*.84f),
                        x+size*(.08f+line.x2()*.84f),y+size*(.08f+line.y2()*.84f),tint,2);
            if (preview.faces().isEmpty() && preview.lines().isEmpty()) draw.addText(cx-4,cy-6,tint,"…");
        } finally { draw.popClipRect(); }
    }
}
