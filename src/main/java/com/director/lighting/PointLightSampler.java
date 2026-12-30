package com.director.lighting;

import com.director.client.debug.DirectorPerformanceDiagnostics;

import java.util.List;

/** Pure, thread-safe sampling of an immutable snapshot. Preserves vanilla sky light. */
public final class PointLightSampler {
    private PointLightSampler() {}

    /** Prepares an immutable spatial snapshot for fast repeated sampling (Phase 2.10-G.2). */
    public static PreparedLightSnapshot prepare(List<PointLight> lights) {
        return PreparedLightSnapshot.of(lights);
    }

    public static double level(PreparedLightSnapshot snapshot, double x, double y, double z) {
        if (snapshot == null) return 0.0;
        PreparedLightSnapshot.PreparedLight[] active = snapshot.activeLights;
        int len = active.length;
        if (len == 0) return 0.0;
        var diag = DirectorPerformanceDiagnostics.get();
        if (diag.isEnabled()) {
            diag.recordLightSpatialSample();
        }
        double level = 0.0;
        for (int i = 0; i < len; i++) {
            PreparedLightSnapshot.PreparedLight light = active[i];
            if (x < light.minX || x > light.maxX
                    || y < light.minY || y > light.maxY
                    || z < light.minZ || z > light.maxZ) {
                continue;
            }
            double distanceSquared = light.distanceSquared(x, y, z);
            if (distanceSquared >= light.rangeSq) continue;
            double u = 1.0 - Math.sqrt(distanceSquared) * light.invRange;
            double atten;
            if (light.linearFalloff) {
                atten = u;
            } else if (light.quadraticFalloff) {
                atten = u * u;
            } else {
                atten = Math.pow(u, light.falloff);
            }
            double contribution = light.brightness * atten;
            if (light.spotlight) {
                contribution *= light.cone(x, y, z);
            }
            if (contribution > level) {
                level = contribution;
            }
        }
        return level;
    }

    public static int packed(PreparedLightSnapshot snapshot, int vanilla, double x, double y, double z) {
        if (snapshot == null || snapshot.activeLights.length == 0) {
            return vanilla;
        }
        int block = (int) Math.round(level(snapshot, x, y, z) * 16.0);
        return (vanilla & 0xffff0000) | Math.max(vanilla & 0xffff, Math.clamp(block, 0, 240));
    }

    public static double level(List<PointLight> lights, double x, double y, double z) {
        if (lights == null || lights.isEmpty()) return 0.0;
        double level = 0;
        for (int i = 0; i < lights.size(); i++) {
            PointLight light = lights.get(i);
            if (!light.enabled() || light.brightness() == 0) continue;
            double distanceSquared=LightGeometry.distanceSquared(light,x,y,z);
            double range = light.range();
            if (distanceSquared >= range*range) continue;
            double contribution=light.brightness()*Math.pow(1-Math.sqrt(distanceSquared)/range, light.falloff());
            if(light.rig().spotlight()) contribution*=cone(light,x,y,z);
            if (contribution > level) level = contribution;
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
        if (lights == null || lights.isEmpty()) return vanilla;
        int block=(int)Math.round(level(lights,x,y,z)*16);
        return (vanilla & 0xffff0000) | Math.max(vanilla & 0xffff, Math.clamp(block, 0, 240));
    }
}
