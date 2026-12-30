package com.director.core.voxel;

import com.director.core.voxel.VoxelGraphic.Pose;

/** Editing policy only. Playback always interpolates the stored poses. */
public record VoxelGrid(Mode mode, float movement, float rotation, float scaling, boolean guide) {
    public enum Mode { FREE, STEP, WORLD }
    public static final VoxelGrid FREE=new VoxelGrid(Mode.FREE,1,15,.125f,false);
    public static final VoxelGrid WORLD=new VoxelGrid(Mode.WORLD,1,90,1,true);

    public VoxelGrid {
        if (mode==null || !(movement>=.0625f && movement<=8 && rotation>=1 && rotation<=90
                && scaling>=.0625f && scaling<=1)) throw new IllegalArgumentException();
    }

    public static VoxelGrid defaults(VoxelGraphic graphic) {
        return graphic.structure()!=null && graphic.structure().geometry()==null ? WORLD : FREE;
    }

    private static double round(double value,double step) {
        return Math.floor(value/step+.5)*step;
    }

    private static double position(double v,double offset,double step) {
        double result=round(v+offset,step)-offset;
        if (result>30_000_000) result-=step;
        if (result< -30_000_000) result+=step;
        return result;
    }

    private static float angle(float value,float step) {
        return (float)Math.clamp(round(value,step),-36000,36000);
    }

    public Pose snap(VoxelGraphic g,Pose p) {
        if (mode==Mode.FREE) return p;
        boolean world=mode==Mode.WORLD;
        float degrees=world ? 90 : rotation;
        float yaw=angle(p.yaw(),degrees), pitch=angle(p.pitch(),degrees), roll=angle(p.roll(),degrees);
        float unit=world ? 1 : scaling;
        float scale=(float)Math.clamp(round(p.scale(),unit),unit,64);
        float sy=(float)Math.clamp(round(p.scaleY(),unit),unit,64);
        float sz=(float)Math.clamp(round(p.scaleZ(),unit),unit,64);
        double x=0,y=0,z=0;
        if (world) {
            // Exact quarter turns preserve fractional pivots even after repeated snaps.
            x=g.offsetX()*scale;
            y=g.offsetY()*sy;
            z=g.offsetZ()*sz;
            for (int n=Math.floorMod(Math.round(roll/90),4);n>0;n--) { double old=x; x=-y; y=old; }
            for (int n=Math.floorMod(Math.round(pitch/90),4);n>0;n--) { double old=y; y=-z; z=old; }
            for (int n=Math.floorMod(Math.round(yaw/90),4);n>0;n--) { double old=z; z=-x; x=old; }
        }
        double step=world ? 1 : movement;
        return new Pose(position(p.x(),x,step),position(p.y(),y,step),position(p.z(),z,step),
                yaw,scale,pitch,roll,sy,sz);
    }

    public static Pose align(VoxelGraphic g,Pose p,boolean unit) {
        return WORLD.snap(g,unit ? new Pose(p.x(),p.y(),p.z(),p.yaw(),1,p.pitch(),p.roll()) : p);
    }

    public static boolean aligned(VoxelGraphic g,Pose p) {
        try { return WORLD.snap(g,p).equals(p); }
        catch (IllegalArgumentException outside) { return false; }
    }

    public VoxelGraphic snap(VoxelGraphic g) {
        return mode==Mode.FREE ? g : g.withPoses(snap(g,g.from()),snap(g,g.to()));
    }
}
