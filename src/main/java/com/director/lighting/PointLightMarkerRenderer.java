package com.director.lighting;

import com.director.ui.lighting.PointLightController;
import com.director.ui.lighting.PointLightEditor;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Editor-only markers; lighting itself remains active during video capture. */
public final class PointLightMarkerRenderer {
    private PointLightMarkerRenderer() {}

    public static boolean shouldRenderMarkers(boolean directorScreenOpen, boolean exporting, boolean programPreview) {
        return directorScreenOpen && !exporting && !programPreview;
    }

    /**
     * Visibility rule for individual world light markers:
     * - Attached lights have no standalone world marker.
     * - Selected lights (asset, clip, or keyframe) are always visible for editing.
     * - Unselected lights are only visible when the playhead is inside an active clip for that light.
     */
    public static boolean shouldRenderLightMarker(PointLight asset, PointLight selected, Set<UUID> activeClipLightIds) {
        if (asset == null || asset.rig().actorId() != null) return false;
        if (selected != null && selected.id().equals(asset.id())) return true;
        return activeClipLightIds != null && activeClipLightIds.contains(asset.id());
    }

    /** Unit forward vector matching {@link PointLightSampler}'s spotlight cone convention. */
    public static Vec3d computeSpotlightDirection(float yawDeg, float pitchDeg) {
        double yaw = Math.toRadians(Float.isFinite(yawDeg) ? yawDeg : 0f);
        double pitch = Math.toRadians(Float.isFinite(pitchDeg) ? pitchDeg : 0f);
        return new Vec3d(
                Math.sin(yaw) * Math.cos(pitch),
                -Math.sin(pitch),
                Math.cos(yaw) * Math.cos(pitch)).normalize();
    }

    /** Computes {yawDeg, pitchDeg} in {@link PointLightSampler} convention so a light aims from {@code from} to {@code to}. */
    public static float[] computeAimYawPitch(Vec3d from, Vec3d to) {
        if (from == null || to == null) return null;
        Vec3d d = to.subtract(from);
        double len = d.length();
        if (!Double.isFinite(len) || len < 1e-6) return null;
        double nx = d.x / len, ny = d.y / len, nz = d.z / len;
        float yaw = (float) Math.toDegrees(Math.atan2(nx, nz));
        float pitch = (float) Math.toDegrees(-Math.asin(Math.max(-1.0, Math.min(1.0, ny))));
        return new float[]{yaw, Math.max(-90f, Math.min(90f, pitch))};
    }

    /** Computes world-space rim vertices for a spotlight cone wireframe. */
    public static List<Vec3d> computeSpotlightConeRing(
            Vec3d origin, float yawDeg, float pitchDeg, float angleDeg, double length, int segments) {
        int segs = Math.max(8, segments);
        double halfAngleRad = Math.toRadians(Math.max(1f, Math.min(175f, angleDeg)) * 0.5);
        double axial = Math.max(0.25, length) * Math.cos(halfAngleRad);
        double radius = Math.max(0.25, length) * Math.sin(halfAngleRad);
        Vec3d forward = computeSpotlightDirection(yawDeg, pitchDeg);
        Vec3d upRef = Math.abs(forward.y) > 0.98 ? new Vec3d(1, 0, 0) : new Vec3d(0, 1, 0);
        Vec3d right = forward.crossProduct(upRef).normalize();
        Vec3d up = right.crossProduct(forward).normalize();
        Vec3d center = origin.add(forward.multiply(axial));
        List<Vec3d> ring = new ArrayList<>(segs);
        for (int i = 0; i < segs; i++) {
            double a = (i * Math.PI * 2.0) / segs;
            Vec3d offset = right.multiply(Math.cos(a) * radius).add(up.multiply(Math.sin(a) * radius));
            ring.add(center.add(offset));
        }
        return ring;
    }

    public static void render(WorldRenderContext context) {
        var client=MinecraftClient.getInstance();
        if (!shouldRenderMarkers(
                client.currentScreen instanceof com.director.ui.DirectorScreen,
                com.director.export.video.VideoExportManager.getInstance().isExporting(),
                com.director.timeline.playback.camera.TimelineCameraController.getInstance().isProgramPreviewMode())
                || context.consumers()==null || context.matrices()==null) return;
        var model=PointLightEditor.model();if(model==null) return;
        var matrix=context.matrices().peek().getPositionMatrix();
        var consumer=context.consumers().getBuffer(RenderLayer.getLines());
        Vec3d camera=client.gameRenderer.getCamera().getPos();
        var selected=PointLightEditor.selected();
        var selectedIds = PointLightEditor.selectedIds(model);
        boolean multiSelected = selectedIds.size() > 1;
        int selectedAnchor = PointLightController.get().selectedAnchorIndex();
        Object selectionPayload = com.director.core.DirectorServices.isInitialized()
                ? com.director.core.DirectorServices.get().uiSelection().getSelectionPayload() : null;
        float currentTime = model.getCurrentTime();
        var activeClipLightIds = new HashSet<UUID>();
        for (var activeClip : LightTimelineSampler.activeClips(model, currentTime)) {
            activeClipLightIds.add(activeClip.lightId());
        }
        for(var asset:model.getPointLights()) {
            boolean isSelected = selectedIds.contains(asset.id())
                    || (selected != null && selected.id().equals(asset.id()));
            // Attached lights: render read-only indicator ONLY when explicitly single-selected
            if (asset.rig().actorId() != null) {
                if (isSelected && !multiSelected) {
                    var effective = LightEditContext.resolveEffectiveLight(model, asset.id(), selectionPayload, currentTime);
                    var attached = effective != null ? LightAttachments.resolve(model, effective) : null;
                    if (attached != null) {
                        Vec3d ap = PointLightController.position(attached).subtract(camera);
                        if (ap.lengthSquared() <= 256 * 256) {
                            diamond(consumer, matrix, ap, 0.35, 0.35f, 0.95f, 1f, 0.9f);
                            if (attached.rig().spotlight() && attached.type() != LightType.LINE) {
                                renderSpotlightCone(consumer, matrix, ap, attached);
                            } else if (attached.type() == LightType.AREA) {
                                renderAreaFacingVector(consumer, matrix, ap, attached);
                            }
                        }
                    }
                }
                continue;
            }
            if (!isSelected && !shouldRenderLightMarker(asset, selected, activeClipLightIds)) continue;
            var light = LightEditContext.resolveEffectiveLight(model, asset.id(), selectionPayload, currentTime);
            if (light == null) continue;
            Vec3d p=PointLightController.position(light).subtract(camera);
            if(p.lengthSquared()>256*256) continue;
            float red=light.enabled()?1f:.45f, green=isSelected?1f:.65f, blue=light.enabled()?.2f:.45f;
            var vertices=LightGeometry.vertices(light);
            for(int i=0;i<vertices.size();i++) {
                var v=vertices.get(i);Vec3d at=new Vec3d(v.x(),v.y(),v.z()).subtract(camera);
                cross(consumer,matrix,at,red,green,blue);
                // LS-06: Distinctly highlight actively selected LINE anchor
                if (isSelected && !multiSelected && light.type() == LightType.LINE && i == selectedAnchor) {
                    diamond(consumer, matrix, at, 0.38, 0.35f, 0.95f, 1f, 0.95f);
                }
                if(i>0) {
                    var previous=vertices.get(i-1);
                    line(consumer,matrix,new Vec3d(previous.x(),previous.y(),previous.z()).subtract(camera),at,red,green,blue,1);
                }
            }
            if(light.type()==LightType.AREA) {
                var first=vertices.getFirst();var last=vertices.getLast();
                line(consumer,matrix,new Vec3d(first.x(),first.y(),first.z()).subtract(camera),new Vec3d(last.x(),last.y(),last.z()).subtract(camera),red,green,blue,1);
            }
            double size=isSelected ? .30 : .25;
            line(consumer,matrix,p.add(-size,0,0),p.add(size,0,0),red,green,blue,1);
            line(consumer,matrix,p.add(0,-size,0),p.add(0,size,0),red,green,blue,1);
            line(consumer,matrix,p.add(0,0,-size),p.add(0,0,size),red,green,blue,1);
            // LS-04 / LS-05: Detailed range/cone/facing overlays only when single-selected
            if (isSelected && !multiSelected) {
                if (light.rig().spotlight() && light.type() != LightType.LINE) {
                    renderSpotlightCone(consumer, matrix, p, light);
                } else {
                    if (light.type() == LightType.AREA) {
                        renderAreaFacingVector(consumer, matrix, p, light);
                    }
                    for (int plane = 0; plane < 3; plane++) for (int i = 0; i < 48; i++) {
                        double a = i * Math.PI * 2 / 48, b = (i + 1) * Math.PI * 2 / 48, r = light.range();
                        line(consumer, matrix, p.add(circle(plane, a, r)), p.add(circle(plane, b, r)), 1, 1, .2f, .35f);
                    }
                }
            } else if (isSelected) {
                // Multi-selected lightweight highlight diamond (no full range sphere clutter)
                diamond(consumer, matrix, p, 0.38, 1f, 0.95f, 0.25f, 0.85f);
            }
        }
        var draft=PointLightController.get().draft();
        Vec3d previous=null;
        for(var vertex:draft) {
            Vec3d p=new Vec3d(vertex.x(),vertex.y(),vertex.z()).subtract(camera);cross(consumer,matrix,p,1,1,.2f);
            if(previous!=null) line(consumer,matrix,previous,p,1,1,.2f,1);previous=p;
        }
        // Live world placement drop-point preview
        Vec3d previewWorld = PointLightController.get().placementPreviewPos();
        if (previewWorld != null) {
            Vec3d previewRel = previewWorld.subtract(camera);
            if (previewRel.lengthSquared() <= 256 * 256) {
                cross(consumer, matrix, previewRel, 0.35f, 1f, 0.55f);
                for (int i = 0; i < 24; i++) {
                    double a = i * Math.PI * 2 / 24, b = (i + 1) * Math.PI * 2 / 24;
                    line(consumer, matrix, previewRel.add(circle(1, a, 0.4)), previewRel.add(circle(1, b, 0.4)), 0.35f, 1f, 0.55f, 0.75f);
                }
                if (previous != null && PointLightController.get().placementType() == LightType.LINE) {
                    line(consumer, matrix, previous, previewRel, 0.35f, 1f, 0.55f, 0.65f);
                }
            }
        }
    }

    private static void renderAreaFacingVector(VertexConsumer consumer, Matrix4f matrix, Vec3d origin, PointLight light) {
        Vec3d normal = computeSpotlightDirection(light.yaw(), light.pitch());
        double len = Math.max(1.0, Math.min(2.5, light.range() * 0.35));
        Vec3d tip = origin.add(normal.multiply(len));
        line(consumer, matrix, origin, tip, 0.35f, 0.95f, 1f, 0.9f);
        Vec3d upRef = Math.abs(normal.y) > 0.98 ? new Vec3d(1, 0, 0) : new Vec3d(0, 1, 0);
        Vec3d right = normal.crossProduct(upRef).normalize();
        Vec3d back = tip.subtract(normal.multiply(0.28));
        line(consumer, matrix, tip, back.add(right.multiply(0.16)), 0.35f, 0.95f, 1f, 0.9f);
        line(consumer, matrix, tip, back.subtract(right.multiply(0.16)), 0.35f, 0.95f, 1f, 0.9f);
    }

    private static void diamond(VertexConsumer c, Matrix4f m, Vec3d p, double r, float cr, float cg, float cb, float alpha) {
        Vec3d top = p.add(0, r, 0), bot = p.add(0, -r, 0);
        Vec3d px = p.add(r, 0, 0), nx = p.add(-r, 0, 0), pz = p.add(0, 0, r), nz = p.add(0, 0, -r);
        line(c, m, top, px, cr, cg, cb, alpha); line(c, m, top, nx, cr, cg, cb, alpha);
        line(c, m, top, pz, cr, cg, cb, alpha); line(c, m, top, nz, cr, cg, cb, alpha);
        line(c, m, bot, px, cr, cg, cb, alpha); line(c, m, bot, nx, cr, cg, cb, alpha);
        line(c, m, bot, pz, cr, cg, cb, alpha); line(c, m, bot, nz, cr, cg, cb, alpha);
    }

    private static void renderSpotlightCone(VertexConsumer consumer, Matrix4f matrix, Vec3d origin, PointLight light) {
        double coneLen = Math.max(1.0, light.range());
        Vec3d forward = computeSpotlightDirection(light.yaw(), light.pitch());
        Vec3d tip = origin.add(forward.multiply(coneLen));
        // Center aim axis
        line(consumer, matrix, origin, tip, 1f, 0.95f, 0.25f, 0.95f);

        // Outer cone rim + 8 ribs
        int segs = 32;
        List<Vec3d> outerRing = computeSpotlightConeRing(origin, light.yaw(), light.pitch(), light.rig().angle(), coneLen, segs);
        for (int i = 0; i < segs; i++) {
            Vec3d a = outerRing.get(i);
            Vec3d b = outerRing.get((i + 1) % segs);
            line(consumer, matrix, a, b, 1f, 0.85f, 0.2f, 0.7f);
            if (i % 4 == 0) {
                line(consumer, matrix, origin, a, 1f, 0.85f, 0.2f, 0.5f);
            }
        }

        // Inner softness cone rim (if softness > 0)
        float innerAngle = light.rig().angle() * (1f - light.rig().softness());
        if (light.rig().softness() > 0.01f && innerAngle >= 1f) {
            List<Vec3d> innerRing = computeSpotlightConeRing(origin, light.yaw(), light.pitch(), innerAngle, coneLen, segs);
            for (int i = 0; i < segs; i++) {
                line(consumer, matrix, innerRing.get(i), innerRing.get((i + 1) % segs), 0.4f, 0.95f, 1f, 0.45f);
            }
        }
    }

    private static void cross(VertexConsumer c,Matrix4f m,Vec3d p,float r,float g,float b) {
        double s=.25;
        line(c,m,p.add(-s,0,0),p.add(s,0,0),r,g,b,1);
        line(c,m,p.add(0,-s,0),p.add(0,s,0),r,g,b,1);
        line(c,m,p.add(0,0,-s),p.add(0,0,s),r,g,b,1);
    }
    private static Vec3d circle(int plane,double a,double r) {
        double x=Math.cos(a)*r,y=Math.sin(a)*r;
        return switch(plane) { case 0 -> new Vec3d(x,y,0);case 1 -> new Vec3d(x,0,y);default -> new Vec3d(0,x,y); };
    }
    private static void line(VertexConsumer consumer,Matrix4f matrix,Vec3d from,Vec3d to,float r,float g,float b,float alpha) {
        Vec3d normal=to.subtract(from).normalize();
        consumer.vertex(matrix,(float)from.x,(float)from.y,(float)from.z).color(r,g,b,alpha).normal((float)normal.x,(float)normal.y,(float)normal.z);
        consumer.vertex(matrix,(float)to.x,(float)to.y,(float)to.z).color(r,g,b,alpha).normal((float)normal.x,(float)normal.y,(float)normal.z);
    }
}
