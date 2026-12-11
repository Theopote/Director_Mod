package com.director.lighting;

import java.util.List;

/** Pure, thread-safe sampling of an immutable snapshot. Preserves vanilla sky light. */
public final class PointLightSampler {
    private PointLightSampler() {}
    public static double level(List<PointLight> lights, double x, double y, double z) {
        double level = 0;
        for (PointLight light : lights) {
            if (!light.enabled() || light.brightness() == 0) continue;
            double distanceSquared=LightGeometry.distanceSquared(light,x,y,z);
            if (distanceSquared >= light.range()*light.range()) continue;
            double contribution=light.brightness()*Math.pow(1-Math.sqrt(distanceSquared)/light.range(), light.falloff());
            if(light.rig().spotlight()) contribution*=cone(light,x,y,z);
            level=Math.max(level, contribution);
        }
        return level;
    }
    private static double cone(PointLight light,double x,double y,double z) {
        double dx=x-light.x(),dy=y-light.y(),dz=z-light.z();
        double length=Math.sqrt(dx*dx+dy*dy+dz*dz);
        if(length<1e-8) return 1;
        double yaw=Math.toRadians(light.yaw()),pitch=Math.toRadians(light.pitch());
        double cosine=(dx*Math.sin(yaw)*Math.cos(pitch)-dy*Math.sin(pitch)+dz*Math.cos(yaw)*Math.cos(pitch))/length;
        double outer=Math.cos(Math.toRadians(light.rig().angle()*.5));
        double inner=Math.cos(Math.toRadians(light.rig().angle()*.5*(1-light.rig().softness())));
        if(cosine<=outer) return 0;
        if(cosine>=inner || inner==outer) return 1;
        double t=(cosine-outer)/(inner-outer);
        return t*t*(3-2*t);
    }
    public static int packed(List<PointLight> lights, int vanilla, double x, double y, double z) {
        int block=(int)Math.round(level(lights,x,y,z)*16);
        return (vanilla & 0xffff0000) | Math.max(vanilla & 0xffff, Math.clamp(block, 0, 240));
    }
}
