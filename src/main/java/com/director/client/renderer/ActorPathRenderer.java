package com.director.client.renderer;

import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.client.DirectorClientController;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.playback.entity.ActorRouteSampler;
import com.director.ui.actor.path.ActorPathAnchorInsert;
import com.director.ui.actor.path.ActorPathController;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.List;
import java.util.UUID;

@Environment(EnvType.CLIENT)
public final class ActorPathRenderer {

    private static final ActorPathRenderer INSTANCE = new ActorPathRenderer();
    private static final float LINE_WIDTH = 2.5f;
    private static final double ANCHOR_HALF_SIZE = 0.1;
    private static final double ENDPOINT_HALF_SIZE = 0.14;
    private static final float ARROW_SPACING = 2.25f;
    private static final float ARROW_SIZE = 0.28f;

    private static final float LIB_PATH_R = 0.25f, LIB_PATH_G = 0.78f, LIB_PATH_B = 0.88f, LIB_PATH_A = 0.45f;
    private static final float DRAFT_PATH_R = 0.2f, DRAFT_PATH_G = 0.85f, DRAFT_PATH_B = 0.88f, DRAFT_PATH_A = 0.95f;
    private static final float CONTROL_R = 0.55f, CONTROL_G = 0.55f, CONTROL_B = 0.58f, CONTROL_A = 0.55f;
    private static final float ANCHOR_R = 0.95f, ANCHOR_G = 0.95f, ANCHOR_B = 0.95f;
    private static final float SELECTED_R = 1.0f, SELECTED_G = 0.72f, SELECTED_B = 0.15f;
    private static final float HOVER_R = 1.0f, HOVER_G = 0.85f, HOVER_B = 0.35f;
    private static final float INSERT_R = 1.0f, INSERT_G = 0.55f, INSERT_B = 0.12f;

    private ActorPathRenderer() {
    }

    public static ActorPathRenderer getInstance() {
        return INSTANCE;
    }

    public void render(WorldRenderContext context) {
        if (!DirectorClientController.getInstance().isDirectorModeActive()) {
            return;
        }
        if (com.director.export.video.VideoExportManager.getInstance().isExporting()) {
            return; // Never bake edit overlays into exported video frames.
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || context.consumers() == null) {
            return;
        }
        if (client.gameRenderer == null || client.gameRenderer.getCamera() == null) {
            return;
        }

        Vec3d cameraPos = client.gameRenderer.getCamera().getPos();
        MatrixStack matrices = context.matrices();
        matrices.push();
        Matrix4f matrix = matrices.peek().getPositionMatrix();

        GlStateManager._enableBlend();
        GlStateManager._blendFuncSeparate(
                org.lwjgl.opengl.GL11.GL_SRC_ALPHA,
                org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA,
                org.lwjgl.opengl.GL11.GL_ONE,
                org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA
        );
        GlStateManager._enableDepthTest();
        GlStateManager._depthMask(false);
        RenderSystem.lineWidth(LINE_WIDTH);

        VertexConsumerProvider consumers = context.consumers();
        ActorPathController controller = ActorPathController.getInstance();
        UUID editingId = controller.getEditingLibraryPathId();
        var model = com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
        for (var preview:com.director.ui.actor.pose.SequenceRoutePreview.lines(model)) {
            var points=preview.points();
            float r=preview.blocked()?1f:.12f, g=preview.blocked()?.18f:.94f, b=preview.blocked()?.12f:.82f;
            if (!preview.blocked() && preview.role()>=0) {
                int color=ROLE_COLORS[preview.role()];
                r=((color>>16)&255)/255f; g=((color>>8)&255)/255f; b=(color&255)/255f;
            }
            renderPathLine(consumers,matrix,cameraPos,points,r,g,b,1);
            if (preview.mark()) {
                var center=points.getFirst();
                var direction=points.getLast().subtract(center).normalize();
                drawArrow(consumers,matrix,cameraPos,points.getLast(),direction,r,g,b,1);
                var lines=consumers.getBuffer(RenderLayer.getLines());
                var prev=center.add(.36,0,0);
                for (int i=1;i<=24;i++) {
                    var next=center.add(.36*Math.cos(i*Math.PI/12),0,.36*Math.sin(i*Math.PI/12));
                    lineWorld(lines,matrix,cameraPos,prev,next,r,g,b,1);
                    prev=next;
                }
                drawRole(lines,matrix,cameraPos,center,preview.role(),r,g,b);
                continue;
            }
            var from=points.getFirst();
            var to=points.getLast();
            double span=from.distanceTo(to);
            if (preview.blocked()) {
                var lines=consumers.getBuffer(RenderLayer.getLines());
                lineWorld(lines,matrix,cameraPos,from,from.add(0,1.5,0),r,g,b,1);
                lineWorld(lines,matrix,cameraPos,from.add(-.25,1,0),from.add(.25,1.5,0),r,g,b,1);
                lineWorld(lines,matrix,cameraPos,from.add(.25,1,0),from.add(-.25,1.5,0),r,g,b,1);
            } else if (span>=ARROW_SPACING && span<256) {
                renderDirectionArrows(consumers,matrix,cameraPos,points,r,g,b,1);
            } else if (span>.5) {
                int mid=points.size()/2;
                var p=points.get(mid-1);
                var q=points.get(mid);
                drawArrow(consumers,matrix,cameraPos,p.lerp(q,.5),q.subtract(p).normalize(),r,g,b,1);
            }
            renderAnchorBox(consumers,matrix,cameraPos,points.getFirst(),true,r,g,b,1,true);
            renderAnchorBox(consumers,matrix,cameraPos,points.getLast(),true,r,g,b,1,true);
        }
        UUID selectedPath = com.director.ui.actor.path.ActorPathLibraryPanel.selectedPathFor(model);
        UUID actorPath = com.director.ui.actor.path.ActorPathVisibility.boundPath(model);

        for (ActorPathDefinition path : ActorPathLibraryManager.getAllPaths()) {
            if (!path.isVisible() || path.getWaypoints().size() < 2
                    || !com.director.ui.actor.path.ActorPathVisibility.shouldShow(
                            path.getId(), controller.isActive(), selectedPath, actorPath)) {
                continue;
            }
            boolean isEditing = controller.isActive() && path.getId().equals(editingId);
            if (isEditing && !controller.getAnchorPositions().isEmpty()) {
                continue;
            }
            renderStoredPath(consumers, matrix, cameraPos, path, path.getId().equals(selectedPath));
        }

        var instanceRoute = com.director.ui.actor.path.ActorPathVisibility.boundRoute(model);
        if (instanceRoute != null && instanceRoute.getSourcePathId() == null
                && instanceRoute.getWaypoints().size() >= 2) {
            boolean editingInstance = controller.isActive()
                    && controller.getEditingClip() == instanceRoute
                    && !controller.getAnchorPositions().isEmpty();
            if (!editingInstance) {
                renderInstanceRoute(consumers, matrix, cameraPos, instanceRoute);
            }
        }

        if (controller.isActive() && !controller.getAnchorPositions().isEmpty()) {
            renderDraftPath(consumers, matrix, cameraPos, controller);
        }

        GlStateManager._depthMask(true);
        GlStateManager._disableBlend();
        matrices.pop();
    }

    private void renderStoredPath(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos,
                                  ActorPathDefinition path, boolean selected) {
        float a = selected ? LIB_PATH_A + 0.25f : LIB_PATH_A;
        List<Vec3d> curve = ActorRouteSampler.sampleCurvePositions(
                path.getWaypoints(), path.getInterpolationMode(), path.isClosed());
        if (curve.size() >= 2) {
            renderPathLine(consumers, matrix, cameraPos, curve, LIB_PATH_R, LIB_PATH_G, LIB_PATH_B, a);
            if (selected) renderDirectionArrows(consumers, matrix, cameraPos, curve, LIB_PATH_R, LIB_PATH_G, LIB_PATH_B, a);
        }
        if (selected) {
            for (int i = 0; i < path.getWaypoints().size(); i++) {
                Vector3f waypoint = path.getWaypoints().get(i);
                Vec3d anchor = new Vec3d(waypoint.x, waypoint.y, waypoint.z);
                boolean end = i == 0 || i == path.getWaypoints().size() - 1;
                renderAnchorBox(consumers, matrix, cameraPos, anchor, end, ANCHOR_R, ANCHOR_G, ANCHOR_B, 0.75f, end);
            }
        }
    }

    private void renderInstanceRoute(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos,
                                     ActorRouteClip route) {
        List<Vec3d> curve = ActorRouteSampler.sampleCurvePositions(
                route.getWaypoints(), route.getInterpolationMode(), route.isClosed());
        if (curve.size() >= 2) {
            renderPathLine(consumers, matrix, cameraPos, curve, DRAFT_PATH_R, DRAFT_PATH_G, DRAFT_PATH_B, 0.55f);
        }
    }

    private void renderDraftPath(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos,
                                 ActorPathController controller) {
        List<Vec3d> anchors = controller.getAnchorPositions();
        List<Vector3f> waypointVectors = controller.getWaypointVectors();
        boolean closed = controller.isClosedPath();
        boolean wholeSelected = controller.isWholePathSelected();
        List<Vec3d> curve = ActorRouteSampler.sampleCurvePositions(
                waypointVectors, controller.getInterpolationMode(), closed);

        // Control polyline (chords) vs motion curve.
        if (anchors.size() >= 2) {
            renderPathLine(consumers, matrix, cameraPos, anchors, CONTROL_R, CONTROL_G, CONTROL_B, CONTROL_A);
        }
        if (curve.size() >= 2) {
            float pr = wholeSelected ? SELECTED_R : DRAFT_PATH_R;
            float pg = wholeSelected ? SELECTED_G : DRAFT_PATH_G;
            float pb = wholeSelected ? SELECTED_B : DRAFT_PATH_B;
            renderPathLine(consumers, matrix, cameraPos, curve, pr, pg, pb, DRAFT_PATH_A);
            renderDirectionArrows(consumers, matrix, cameraPos, curve, pr, pg, pb, DRAFT_PATH_A);
        }

        int selected = controller.getSelectedAnchorIndex();
        int hovered = controller.getHoveredAnchorIndex();
        for (int i = 0; i < anchors.size(); i++) {
            boolean isSelected = wholeSelected || i == selected;
            boolean isHover = i == hovered && !isSelected;
            boolean end = i == 0 || i == anchors.size() - 1;
            float r = isSelected ? SELECTED_R : isHover ? HOVER_R : ANCHOR_R;
            float g = isSelected ? SELECTED_G : isHover ? HOVER_G : ANCHOR_G;
            float b = isSelected ? SELECTED_B : isHover ? HOVER_B : ANCHOR_B;
            float a = isSelected ? 1.0f : 0.9f;
            renderAnchorBox(consumers, matrix, cameraPos, anchors.get(i), isSelected || end, r, g, b, a, end);
        }

        ActorPathAnchorInsert.Site preview = controller.getInsertPreview();
        if (preview != null && preview.position() != null) {
            Vector3f p = preview.position();
            renderInsertPreview(consumers, matrix, cameraPos, new Vec3d(p.x, p.y, p.z));
        }
    }

    private void renderDirectionArrows(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos,
                                       List<Vec3d> curve, float r, float g, float b, float a) {
        if (curve.size() < 2) return;
        double traveled = 0;
        double nextArrow = ARROW_SPACING;
        for (int i = 0; i < curve.size() - 1; i++) {
            Vec3d from = curve.get(i);
            Vec3d to = curve.get(i + 1);
            double seg = from.distanceTo(to);
            if (seg < 1e-4) continue;
            while (traveled + seg >= nextArrow) {
                double t = (nextArrow - traveled) / seg;
                Vec3d at = from.lerp(to, t);
                Vec3d dir = to.subtract(from).normalize();
                drawArrow(consumers, matrix, cameraPos, at, dir, r, g, b, a);
                nextArrow += ARROW_SPACING;
            }
            traveled += seg;
        }
    }

    private void drawArrow(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos,
                           Vec3d at, Vec3d dir, float r, float g, float b, float a) {
        Vec3d forward = dir.multiply(ARROW_SIZE);
        Vec3d side = new Vec3d(-dir.z, 0, dir.x);
        if (side.lengthSquared() < 1e-8) side = new Vec3d(0, 0, 1);
        else side = side.normalize().multiply(ARROW_SIZE * 0.45);
        Vec3d tip = at.add(forward);
        Vec3d left = at.subtract(forward.multiply(0.2)).add(side);
        Vec3d right = at.subtract(forward.multiply(0.2)).subtract(side);
        VertexConsumer consumer = consumers.getBuffer(RenderLayer.getLines());
        lineWorld(consumer, matrix, cameraPos, tip, left, r, g, b, a);
        lineWorld(consumer, matrix, cameraPos, tip, right, r, g, b, a);
    }

    private void renderInsertPreview(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos, Vec3d at) {
        double h = ANCHOR_HALF_SIZE * 1.35;
        Box box = new Box(at.x - h, at.y - h, at.z - h, at.x + h, at.y + h, at.z + h)
                .offset(-cameraPos.x, -cameraPos.y, -cameraPos.z);
        VertexConsumer consumer = consumers.getBuffer(RenderLayer.getLines());
        emitBoxEdges(consumer, matrix, box, INSERT_R, INSERT_G, INSERT_B, 0.95f);
        // Plus mark
        line(consumer, matrix, (float) (box.minX + h * 0.3), (float) ((box.minY + box.maxY) * 0.5), (float) ((box.minZ + box.maxZ) * 0.5),
                (float) (box.maxX - h * 0.3), (float) ((box.minY + box.maxY) * 0.5), (float) ((box.minZ + box.maxZ) * 0.5),
                INSERT_R, INSERT_G, INSERT_B, 0.95f);
        line(consumer, matrix, (float) ((box.minX + box.maxX) * 0.5), (float) (box.minY + h * 0.3), (float) ((box.minZ + box.maxZ) * 0.5),
                (float) ((box.minX + box.maxX) * 0.5), (float) (box.maxY - h * 0.3), (float) ((box.minZ + box.maxZ) * 0.5),
                INSERT_R, INSERT_G, INSERT_B, 0.95f);
    }

    private static final int[] ROLE_COLORS={0xffcd55,0x52eed2,0x70abff,0xf39bff,0xacf65c,0xff9352,0x91e5ff,0xe5dbff};
    // Stroke pairs on a 3 by 5 grid, facing the camera without a text rendering pass.
    private static final String[] ROLE_STROKES={
            "c11e68", "0c01155886688bbddc", "200cce", "0c01155bbddc", "200cce68",
            "200c68", "200ccee887", "0c2e68"};
    private static void drawRole(VertexConsumer lines,Matrix4f matrix,Vec3d camera,Vec3d center,
                                 int role,float r,float g,float b) {
        var side=new Vec3d(camera.z-center.z,0,center.x-camera.x).normalize().multiply(.105);
        String strokes=ROLE_STROKES[role];
        for (int i=0;i<strokes.length();i+=2) {
            int p=Character.digit(strokes.charAt(i),16),q=Character.digit(strokes.charAt(i+1),16);
            var from=center.add(side.multiply(p%3-1)).add(0,2.35-p/3*.105,0);
            var to=center.add(side.multiply(q%3-1)).add(0,2.35-q/3*.105,0);
            lineWorld(lines,matrix,camera,from,to,r,g,b,1);
        }
    }

    private void renderPathLine(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos,
                                List<Vec3d> points, float r, float g, float b, float a) {
        VertexConsumer consumer = consumers.getBuffer(RenderLayer.getLines());
        for (int i = 0; i < points.size() - 1; i++) {
            lineWorld(consumer, matrix, cameraPos, points.get(i), points.get(i + 1), r, g, b, a);
        }
    }

    private static void lineWorld(VertexConsumer consumer, Matrix4f matrix, Vec3d cameraPos,
                                  Vec3d from, Vec3d to, float r, float g, float b, float a) {
        consumer.vertex(matrix, (float) (from.x - cameraPos.x), (float) (from.y - cameraPos.y), (float) (from.z - cameraPos.z))
                .color(r, g, b, a).normal(0.0f, 1.0f, 0.0f);
        consumer.vertex(matrix, (float) (to.x - cameraPos.x), (float) (to.y - cameraPos.y), (float) (to.z - cameraPos.z))
                .color(r, g, b, a).normal(0.0f, 1.0f, 0.0f);
    }

    private void renderAnchorBox(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos,
                                 Vec3d anchor, boolean emphasize, float r, float g, float b, float a, boolean endpoint) {
        double half = endpoint ? ENDPOINT_HALF_SIZE : (emphasize ? ANCHOR_HALF_SIZE * 1.25 : ANCHOR_HALF_SIZE);
        Box box = new Box(
                anchor.x - half, anchor.y - half, anchor.z - half,
                anchor.x + half, anchor.y + half, anchor.z + half
        ).offset(-cameraPos.x, -cameraPos.y, -cameraPos.z);
        VertexConsumer consumer = consumers.getBuffer(RenderLayer.getLines());
        emitBoxEdges(consumer, matrix, box, r, g, b, a);
    }

    private static void emitBoxEdges(VertexConsumer consumer, Matrix4f matrix, Box box,
                                     float r, float g, float b, float a) {
        float x1 = (float) box.minX;
        float y1 = (float) box.minY;
        float z1 = (float) box.minZ;
        float x2 = (float) box.maxX;
        float y2 = (float) box.maxY;
        float z2 = (float) box.maxZ;

        line(consumer, matrix, x1, y1, z1, x2, y1, z1, r, g, b, a);
        line(consumer, matrix, x2, y1, z1, x2, y1, z2, r, g, b, a);
        line(consumer, matrix, x2, y1, z2, x1, y1, z2, r, g, b, a);
        line(consumer, matrix, x1, y1, z2, x1, y1, z1, r, g, b, a);
        line(consumer, matrix, x1, y2, z1, x2, y2, z1, r, g, b, a);
        line(consumer, matrix, x2, y2, z1, x2, y2, z2, r, g, b, a);
        line(consumer, matrix, x2, y2, z2, x1, y2, z2, r, g, b, a);
        line(consumer, matrix, x1, y2, z2, x1, y2, z1, r, g, b, a);
        line(consumer, matrix, x1, y1, z1, x1, y2, z1, r, g, b, a);
        line(consumer, matrix, x2, y1, z1, x2, y2, z1, r, g, b, a);
        line(consumer, matrix, x2, y1, z2, x2, y2, z2, r, g, b, a);
        line(consumer, matrix, x1, y1, z2, x1, y2, z2, r, g, b, a);
    }

    private static void line(VertexConsumer consumer, Matrix4f matrix,
                             float x1, float y1, float z1, float x2, float y2, float z2,
                             float r, float g, float b, float a) {
        consumer.vertex(matrix, x1, y1, z1).color(r, g, b, a).normal(0.0f, 1.0f, 0.0f);
        consumer.vertex(matrix, x2, y2, z2).color(r, g, b, a).normal(0.0f, 1.0f, 0.0f);
    }
}
