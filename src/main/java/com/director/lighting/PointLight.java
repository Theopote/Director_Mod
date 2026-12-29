package com.director.lighting;

import java.util.Objects;
import java.util.UUID;

/** Immutable scene light; brightness uses Minecraft's 0..15 block-light scale. */
public record PointLight(UUID id, String name, double x, double y, double z,
                         float brightness, float range, float falloff, boolean enabled,
                         LightType type, java.util.List<LightPoint> anchors,
                         float width, float height, float yaw, float pitch, String group, LightRig rig) {
    /** Compatibility constructor for the original point-light scene format. */
    public PointLight(UUID id,String name,double x,double y,double z,float brightness,float range,float falloff,boolean enabled) {
        this(id,name,x,y,z,brightness,range,falloff,enabled,LightType.POINT,java.util.List.of(),2,2,0,0);
    }
    public PointLight(UUID id, String name, double x, double y, double z,
                      float brightness, float range, float falloff, boolean enabled,
                      LightType type, java.util.List<LightPoint> anchors,
                      float width, float height, float yaw, float pitch) {
        this(id, name, x, y, z, brightness, range, falloff, enabled, type, anchors, width, height, yaw, pitch, "");
    }
    public PointLight(UUID id, String name, double x, double y, double z,
                      float brightness, float range, float falloff, boolean enabled,
                      LightType type, java.util.List<LightPoint> anchors,
                      float width, float height, float yaw, float pitch, String group) {
        this(id, name, x, y, z, brightness, range, falloff, enabled, type, anchors, width, height, yaw, pitch, group, LightRig.DEFAULT);
    }
    public PointLight withRig(LightRig rig) {
        return new PointLight(id,name,x,y,z,brightness,range,falloff,enabled,type,anchors,width,height,yaw,pitch,group,rig);
    }
    public PointLight named(String name) {
        return new PointLight(id,name,x,y,z,brightness,range,falloff,enabled,type,anchors,width,height,yaw,pitch,group,rig);
    }
    public PointLight {
        Objects.requireNonNull(id, "id");
        rig = rig == null ? LightRig.DEFAULT : rig;
        type = type==null ? LightType.POINT : type;
        anchors = anchors==null ? java.util.List.of() : java.util.List.copyOf(anchors);
        // Missing geometry fields in original point-light JSON use these defaults.
        width = width==0 ? 2 : width; height = height==0 ? 2 : height;
        if (!Float.isFinite(width) || width<.1f || width>64 || !Float.isFinite(height) || height<.1f || height>64
                || !Float.isFinite(yaw) || !Float.isFinite(pitch)) throw new IllegalArgumentException("Invalid area light geometry");
        if (type==LightType.LINE && (anchors.size()<2 || anchors.size()>128))
            throw new IllegalArgumentException("Line lights require 2..128 anchors");
        name = name == null || name.isBlank() ? "Point light" : name;
        group = group == null ? "" : group.strip();
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000 || Math.abs(y) > 30_000_000)
            throw new IllegalArgumentException("Invalid light position");
        if (!Float.isFinite(brightness) || brightness < 0 || brightness > 15
                || !Float.isFinite(range) || range < 1 || range > 32
                || !Float.isFinite(falloff) || falloff < .25f || falloff > 4)
            throw new IllegalArgumentException("Invalid light settings");
    }
    public static PointLight create(double x, double y, double z) {
        return new PointLight(UUID.randomUUID(), "Point light", x, y, z, 15, 8, 1, true);
    }
    /** Preset factory: standard point-geometry spotlight facing {@code yaw}/{@code pitch}. */
    public static PointLight createSpotlight(double x, double y, double z, float yaw, float pitch) {
        return new PointLight(UUID.randomUUID(), "Spotlight", x, y, z, 15, 8, 1, true,
                LightType.POINT, java.util.List.of(), 2, 2, yaw, pitch, "",
                new LightRig(true, 45f, 0.3f, 0f, null));
    }
    public PointLight at(double x, double y, double z) {
        return new PointLight(id, name, x, y, z, brightness, range, falloff, enabled,type,anchors,width,height,yaw,pitch,group,rig);
    }
    public PointLight settings(float brightness,float range,float falloff,boolean enabled) {
        return new PointLight(id,name,x,y,z,brightness,range,falloff,enabled,type,anchors,width,height,yaw,pitch,group,rig);
    }
    public PointLight area(float width,float height,float yaw,float pitch) {
        return new PointLight(id,name,x,y,z,brightness,range,falloff,enabled,type,anchors,width,height,yaw,pitch,group,rig);
    }
    public PointLight inGroup(String group) {
        return new PointLight(id, name, x, y, z, brightness, range, falloff, enabled, type, anchors,
                width, height, yaw, pitch, group, rig);
    }
    public static PointLight createArea(double x,double y,double z,float yaw,float pitch) {
        return new PointLight(UUID.randomUUID(),"Area light",x,y,z,15,8,1,true,LightType.AREA,java.util.List.of(),2,2,yaw,pitch);
    }
    public static PointLight createLine(java.util.List<LightPoint> points) {
        var pivot=points.getFirst();
        var local=points.stream().map(p -> new LightPoint(p.x()-pivot.x(),p.y()-pivot.y(),p.z()-pivot.z())).toList();
        return new PointLight(UUID.randomUUID(),"Line light",pivot.x(),pivot.y(),pivot.z(),15,8,1,true,LightType.LINE,local,2,2,0,0);
    }
    public PointLight withAnchor(int index,LightPoint world) {
        var copy=new java.util.ArrayList<>(anchors);
        copy.set(index,new LightPoint(world.x()-x,world.y()-y,world.z()-z));
        return new PointLight(id,name,x,y,z,brightness,range,falloff,enabled,type,copy,width,height,yaw,pitch,group,rig);
    }
    /** World-space position of line anchor {@code index}. */
    public LightPoint worldAnchor(int index) {
        if (type != LightType.LINE || index < 0 || index >= anchors.size()) {
            throw new IndexOutOfBoundsException("Invalid line anchor index: " + index);
        }
        return anchors.get(index).add(x, y, z);
    }
    /** Inserts a new world-space anchor into a LINE light (enforcing max 128 anchors). */
    public PointLight insertAnchor(int index, LightPoint world) {
        if (type != LightType.LINE) throw new IllegalStateException("Only LINE lights support anchors");
        if (anchors.size() >= 128) throw new IllegalArgumentException("Line lights support at most 128 anchors");
        int clamped = Math.max(0, Math.min(index, anchors.size()));
        var copy = new java.util.ArrayList<>(anchors);
        copy.add(clamped, new LightPoint(world.x() - x, world.y() - y, world.z() - z));
        return new PointLight(id, name, x, y, z, brightness, range, falloff, enabled, type, copy, width, height, yaw, pitch, group, rig);
    }
    /** Removes anchor {@code index} from a LINE light (enforcing min 2 anchors). */
    public PointLight removeAnchor(int index) {
        if (type != LightType.LINE) throw new IllegalStateException("Only LINE lights support anchors");
        if (anchors.size() <= 2) throw new IllegalArgumentException("Line lights require at least 2 anchors");
        if (index < 0 || index >= anchors.size()) throw new IndexOutOfBoundsException("Invalid line anchor index: " + index);
        var copy = new java.util.ArrayList<>(anchors);
        copy.remove(index);
        return new PointLight(id, name, x, y, z, brightness, range, falloff, enabled, type, copy, width, height, yaw, pitch, group, rig);
    }
}
