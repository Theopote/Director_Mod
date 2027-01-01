package com.director.lighting;

import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** Depth-tested, full-bright source surfaces and volumetric spotlight beams included in captured frames. */
public final class LightEmitterRenderer {
    private static final Identifier WHITE = Identifier.of("director", "textures/misc/white.png");
    private static final int BEAM_SEGMENTS = 20;
    private static final int BEAM_RINGS = 4;

    private LightEmitterRenderer() {}

    public static void render(WorldRenderContext context) {
        if (context.consumers() == null || context.matrices() == null) return;
        var client = MinecraftClient.getInstance();
        Vec3d camera = client.gameRenderer.getCamera().getPos();
        Matrix4f matrix = context.matrices().peek().getPositionMatrix();
        VertexConsumer consumer = null;

        for (var light : PointLightRuntime.visibleLights()) {
            float size = light.rig().emitterSize();
            if (size > 0f) {
                if (consumer == null) consumer = context.consumers().getBuffer(RenderLayer.getEntityTranslucent(WHITE));
                renderEmitterSurface(consumer, matrix, client, camera, light, size);
            }
            if (light.rig().spotlight() && light.rig().beamEnabled()
                    && light.brightness() > 0.01f && light.rig().beamIntensity() > 0.001f) {
                if (consumer == null) consumer = context.consumers().getBuffer(RenderLayer.getEntityTranslucent(WHITE));
                renderSpotlightBeam(consumer, matrix, camera, light);
            }
        }
    }

    private static void renderEmitterSurface(
            VertexConsumer consumer, Matrix4f matrix, MinecraftClient client, Vec3d camera, PointLight light, float size) {
        java.util.List<LightPoint> corners;
        if (light.type() == LightType.AREA) corners = LightGeometry.vertices(light);
        else {
            var right = new Vector3f(size * .5f, 0, 0).rotate(client.gameRenderer.getCamera().getRotation());
            var up = new Vector3f(0, size * .5f, 0).rotate(client.gameRenderer.getCamera().getRotation());
            corners = new java.util.ArrayList<>();
            for (int[] sign : new int[][]{{-1, -1}, {1, -1}, {1, 1}, {-1, 1}}) {
                corners.add(new LightPoint(light.x() + right.x * sign[0] + up.x * sign[1],
                        light.y() + right.y * sign[0] + up.y * sign[1], light.z() + right.z * sign[0] + up.z * sign[1]));
            }
        }
        float intensity = light.brightness() / 15f;
        // Both windings keep rectangular emitters visible from either side.
        for (int i : new int[]{0, 1, 2, 3, 3, 2, 1, 0}) {
            var point = corners.get(i);
            consumer.vertex(matrix, (float) (point.x() - camera.x), (float) (point.y() - camera.y), (float) (point.z() - camera.z))
                    .color(intensity, intensity, intensity, 1f).texture(i == 0 || i == 3 ? 0 : 1, i < 2 ? 0 : 1)
                    .overlay(OverlayTexture.DEFAULT_UV).light(LightmapTextureManager.MAX_LIGHT_COORDINATE).normal(0, 1, 0);
        }
    }

    /**
     * Renders a deterministic, two-shell soft-edged volumetric spotlight beam cone (outer halo + inner core)
     * with smooth axial falloff and view-angle Fresnel edge softening.
     */
    private static void renderSpotlightBeam(VertexConsumer consumer, Matrix4f matrix, Vec3d camera, PointLight light) {
        LightRig rig = light.rig();
        float length = rig.resolvedBeamLength(light.range());
        if (length <= 0.1f) return;

        float halfAngleRad = (float) Math.toRadians(Math.clamp(rig.angle() * 0.5f, 1.0f, 82.0f));
        float endRadius = (float) Math.tan(halfAngleRad) * length;
        float startRadius = Math.max(0.08f, rig.emitterSize() * 0.25f);

        Vec3d origin = new Vec3d(light.x(), light.y(), light.z());
        Vec3d dir = PointLightMarkerRenderer.computeSpotlightDirection(light.yaw(), light.pitch());
        Vec3d refUp = Math.abs(dir.y) > 0.96 ? new Vec3d(1, 0, 0) : new Vec3d(0, 1, 0);
        Vec3d right = dir.crossProduct(refUp).normalize();
        Vec3d up = right.crossProduct(dir).normalize();

        int rgb = rig.resolvedBeamColorRgb();
        float r = ((rgb >> 16) & 0xFF) / 255.0f;
        float g = ((rgb >> 8) & 0xFF) / 255.0f;
        float b = (rgb & 0xFF) / 255.0f;
        float brightnessScale = Math.clamp(light.brightness() / 15.0f, 0.0f, 1.0f);
        float baseAlpha = Math.clamp(rig.beamIntensity() * brightnessScale * 0.28f, 0.0f, 0.85f);
        if (baseAlpha <= 0.002f) return;

        // Outer soft cone + inner bright core for natural volumetric falloff
        renderBeamShell(consumer, matrix, camera, origin, dir, right, up,
                startRadius, endRadius, length, r, g, b, baseAlpha * 0.55f);
        renderBeamShell(consumer, matrix, camera, origin, dir, right, up,
                startRadius * 0.55f, endRadius * 0.52f, length * 0.88f,
                Math.min(1f, r * 1.08f), Math.min(1f, g * 1.08f), Math.min(1f, b * 1.08f), baseAlpha * 0.72f);
    }

    private static void renderBeamShell(
            VertexConsumer consumer, Matrix4f matrix, Vec3d camera,
            Vec3d origin, Vec3d dir, Vec3d right, Vec3d up,
            float startRadius, float endRadius, float length,
            float r, float g, float b, float shellAlpha) {

        float[] cosA = new float[BEAM_SEGMENTS + 1];
        float[] sinA = new float[BEAM_SEGMENTS + 1];
        for (int s = 0; s <= BEAM_SEGMENTS; s++) {
            double theta = (Math.PI * 2.0 * s) / BEAM_SEGMENTS;
            cosA[s] = (float) Math.cos(theta);
            sinA[s] = (float) Math.sin(theta);
        }

        for (int ring = 0; ring < BEAM_RINGS; ring++) {
            float t0 = ring / (float) BEAM_RINGS;
            float t1 = (ring + 1) / (float) BEAM_RINGS;
            float dist0 = t0 * length;
            float dist1 = t1 * length;
            float rad0 = startRadius + (endRadius - startRadius) * t0;
            float rad1 = startRadius + (endRadius - startRadius) * t1;

            // Quadratic fade to 0 at far end; gentle fade-in right at the very tip
            float axial0 = (1.0f - t0) * (1.0f - t0) * (ring == 0 ? 0.85f : 1.0f);
            float axial1 = (1.0f - t1) * (1.0f - t1);

            for (int s = 0; s < BEAM_SEGMENTS; s++) {
                float c0 = cosA[s], s0 = sinA[s];
                float c1 = cosA[s + 1], s1 = sinA[s + 1];
                float cm = (c0 + c1) * 0.5f, sm = (s0 + s1) * 0.5f;

                Vec3d radialMid = right.multiply(cm).add(up.multiply(sm));
                double radialLen = radialMid.length();
                Vec3d normal = radialLen > 1e-5 ? radialMid.multiply(1.0 / radialLen) : right;

                Vec3d midPos = origin.add(dir.multiply((dist0 + dist1) * 0.5))
                        .add(normal.multiply((rad0 + rad1) * 0.5));
                Vec3d toCam = camera.subtract(midPos);
                double camDist = toCam.length();
                // View-angle Fresnel attenuation softens silhouette edges
                float facing = camDist > 1e-4 ? (float) Math.abs(normal.dotProduct(toCam.multiply(1.0 / camDist))) : 0.5f;
                float edgeSoft = (float) Math.pow(Math.clamp(facing, 0.0f, 1.0f), 1.35);

                float a0 = shellAlpha * axial0 * edgeSoft;
                float a1 = shellAlpha * axial1 * edgeSoft;
                if (a0 <= 0.002f && a1 <= 0.002f) continue;

                Vec3d p00 = origin.add(dir.multiply(dist0)).add(right.multiply(c0 * rad0)).add(up.multiply(s0 * rad0));
                Vec3d p10 = origin.add(dir.multiply(dist0)).add(right.multiply(c1 * rad0)).add(up.multiply(s1 * rad0));
                Vec3d p11 = origin.add(dir.multiply(dist1)).add(right.multiply(c1 * rad1)).add(up.multiply(s1 * rad1));
                Vec3d p01 = origin.add(dir.multiply(dist1)).add(right.multiply(c0 * rad1)).add(up.multiply(s0 * rad1));

                emitQuadDoubleSided(consumer, matrix, camera, p00, p10, p11, p01, r, g, b, a0, a1);
            }
        }
    }

    private static void emitQuadDoubleSided(
            VertexConsumer consumer, Matrix4f matrix, Vec3d camera,
            Vec3d p00, Vec3d p10, Vec3d p11, Vec3d p01,
            float r, float g, float b, float a0, float a1) {
        emitVertex(consumer, matrix, camera, p00, r, g, b, a0, 0f, 0f);
        emitVertex(consumer, matrix, camera, p10, r, g, b, a0, 1f, 0f);
        emitVertex(consumer, matrix, camera, p11, r, g, b, a1, 1f, 1f);
        emitVertex(consumer, matrix, camera, p01, r, g, b, a1, 0f, 1f);

        emitVertex(consumer, matrix, camera, p01, r, g, b, a1, 0f, 1f);
        emitVertex(consumer, matrix, camera, p11, r, g, b, a1, 1f, 1f);
        emitVertex(consumer, matrix, camera, p10, r, g, b, a0, 1f, 0f);
        emitVertex(consumer, matrix, camera, p00, r, g, b, a0, 0f, 0f);
    }

    private static void emitVertex(
            VertexConsumer consumer, Matrix4f matrix, Vec3d camera, Vec3d p,
            float r, float g, float b, float a, float u, float v) {
        consumer.vertex(matrix, (float) (p.x - camera.x), (float) (p.y - camera.y), (float) (p.z - camera.z))
                .color(r, g, b, a)
                .texture(u, v)
                .overlay(OverlayTexture.DEFAULT_UV)
                .light(LightmapTextureManager.MAX_LIGHT_COORDINATE)
                .normal(0, 1, 0);
    }
}
