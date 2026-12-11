package com.director.lighting;

import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

/** Depth-tested, full-bright source surfaces included in captured frames. */
public final class LightEmitterRenderer {
    private static final Identifier WHITE=Identifier.of("director","textures/misc/white.png");
    private LightEmitterRenderer() {}
    public static void render(WorldRenderContext context) {
        if(context.consumers()==null || context.matrices()==null) return;
        var client=MinecraftClient.getInstance();
        Vec3d camera=client.gameRenderer.getCamera().getPos();
        var matrix=context.matrices().peek().getPositionMatrix();
        for(var light:PointLightRuntime.visibleLights()) {
            float size=light.rig().emitterSize();
            if(size==0) continue;
            var consumer=context.consumers().getBuffer(RenderLayer.getEntityTranslucent(WHITE));
            java.util.List<LightPoint> corners;
            if(light.type()==LightType.AREA) corners=LightGeometry.vertices(light);
            else {
                var right=new Vector3f(size*.5f,0,0).rotate(client.gameRenderer.getCamera().getRotation());
                var up=new Vector3f(0,size*.5f,0).rotate(client.gameRenderer.getCamera().getRotation());
                corners=new java.util.ArrayList<>();
                for(int[] sign:new int[][]{{-1,-1},{1,-1},{1,1},{-1,1}}) {
                    corners.add(new LightPoint(light.x()+right.x*sign[0]+up.x*sign[1],
                            light.y()+right.y*sign[0]+up.y*sign[1],light.z()+right.z*sign[0]+up.z*sign[1]));
                }
            }
            float intensity=light.brightness()/15;
            // Both windings keep rectangular emitters visible from either side.
            for(int i:new int[]{0,1,2,3,3,2,1,0}) {
                var point=corners.get(i);
                consumer.vertex(matrix,(float)(point.x()-camera.x),(float)(point.y()-camera.y),(float)(point.z()-camera.z))
                        .color(intensity,intensity,intensity,1).texture(i==0||i==3?0:1,i<2?0:1)
                        .overlay(OverlayTexture.DEFAULT_UV).light(LightmapTextureManager.MAX_LIGHT_COORDINATE).normal(0,1,0);
            }
        }
    }
}
