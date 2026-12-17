package com.director.client.renderer;

import com.director.core.DirectorServices;
import com.director.core.voxel.VoxelClip;
import com.director.ui.properties.adapters.VoxelAnimationPreview;
import com.director.core.voxel.VoxelGraphic;
import com.director.core.voxel.VoxelStructure;
import com.director.core.voxel.VoxelSurface;
import com.director.core.voxel.StructureBlocks;
import com.director.timeline.model.TrackType;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.block.Block;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.model.BlockModelPart;
import net.minecraft.client.render.model.BakedQuad;
import com.director.core.animation.StaticSectionMeshRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Direction;
import java.util.*;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.util.math.RotationAxis;

public final class VoxelRenderer {
    private VoxelRenderer() {}
    private static final net.minecraft.util.Identifier ATLAS =
            net.minecraft.util.Identifier.ofVanilla("textures/atlas/blocks.png");
    public static boolean disableCulling;

    // END_MAIN runs after terrain submission. Use entity-format quads and flush only our own buffer.
    private static net.minecraft.client.util.BufferAllocator allocator;
    private static net.minecraft.client.render.VertexConsumerProvider.Immediate buffers() {
        if (allocator==null) allocator = new net.minecraft.client.util.BufferAllocator(786432);
        return net.minecraft.client.render.VertexConsumerProvider.immediate(allocator);
    }

    public static Block block(VoxelGraphic.Material material) {
        return switch (material) {
            case GOLD_BLOCK -> Blocks.GOLD_BLOCK;
            case DIAMOND_BLOCK -> Blocks.DIAMOND_BLOCK;
            case EMERALD_BLOCK -> Blocks.EMERALD_BLOCK;
            case IRON_BLOCK -> Blocks.IRON_BLOCK;
            case STONE -> Blocks.STONE;
            case BRICKS -> Blocks.BRICKS;
            case OAK_PLANKS -> Blocks.OAK_PLANKS;
            case GLOWSTONE -> Blocks.GLOWSTONE;
            case WHITE -> Blocks.WHITE_CONCRETE;
            case BLACK -> Blocks.BLACK_CONCRETE;
            case RED -> Blocks.RED_CONCRETE;
            case BLUE -> Blocks.BLUE_CONCRETE;
            case YELLOW -> Blocks.YELLOW_CONCRETE;
            case LIME -> Blocks.LIME_CONCRETE;
            case CYAN -> Blocks.CYAN_CONCRETE;
            case ORANGE -> Blocks.ORANGE_CONCRETE;
        };
    }

    private record Model(net.minecraft.block.BlockState state, RenderLayer layer, List<BlockModelPart> parts,
                         boolean general, Object source) {}

    private static Model parts(VoxelSurface material) {
        var result = new ArrayList<BlockModelPart>();
        net.minecraft.block.BlockState state;
        try {
            state = material instanceof VoxelStructure.State saved ? StructureBlocks.resolve(saved)
                    : block((VoxelGraphic.Material)material).getDefaultState();
        } catch (IllegalArgumentException missing) {
            // A missing registry entry stays visible. Permanent placement uses strict resolution.
            state = Blocks.MAGENTA_CONCRETE.getDefaultState();
        }
        var source = MinecraftClient.getInstance().getBlockRenderManager().getModel(state);
        source.addParts(net.minecraft.util.math.random.Random.create(0), result);
        var layer = switch (net.minecraft.client.render.RenderLayers.getBlockLayer(state)) {
            case TRANSLUCENT, TRIPWIRE -> RenderLayer.getEntityTranslucent(ATLAS);
            default -> RenderLayer.getEntityCutout(ATLAS);
        };
        return new Model(state,layer,result,result.stream().anyMatch(part -> !part.getQuads(null).isEmpty()),source);
    }

    private static void face(VertexConsumer out, MatrixStack stack, Model model, Direction direction) {
        for (var part : model.parts()) {
            for (var quad : part.getQuads(direction)) {
                float shade = shade(quad.face());
                out.quad(stack.peek(), quad, shade, shade, shade, 1f,
                        LightmapTextureManager.MAX_LIGHT_COORDINATE, OverlayTexture.DEFAULT_UV);
            }
        }
    }

    private static float shade(Direction direction) {
        return switch (direction) {
            case UP -> 1f;
            case DOWN -> .65f;
            case WEST, EAST -> .8f;
            default -> .95f;
        };
    }

    private static List<RenderLayer> orderedLayers(Set<RenderLayer> layers) {
        var ordered = new ArrayList<>(layers);
        ordered.sort(Comparator.comparing(RenderLayer::isTranslucent));
        return ordered;
    }

    private static final Direction[] SIDES = {Direction.WEST,Direction.EAST,Direction.UP,
            Direction.DOWN,Direction.NORTH,Direction.SOUTH};

    private static int revealPartialFaces(VoxelClip clip, Map<VoxelSurface,Model> cache,
                                          Model model, int i, int z, int mask) {
        // Only inspect occupied, currently visible neighbours. Exposed edges never wrap rows.
        int width = clip.graphic().width();
        for (int bit=0; bit<SIDES.length; bit++) {
            if ((mask & (1<<bit))!=0) continue;
            Direction d = SIDES[bit];
            var next = clip.state(i+d.getOffsetX()-width*d.getOffsetY(),z+d.getOffsetZ());
            if (next==null || Block.shouldDrawSide(model.state(),cache.get(next).state(),d))
                mask |= 1<<bit;
        }
        return mask;
    }

    // CPU mesh only. Vertex consumers and camera transforms belong to the current render pass.
    private record Mesh(VoxelStructure structure, List<Model> models,
                        Map<RenderLayer,VoxelSections<BakedQuad[]>> batches) {
        boolean current() {
            var manager = MinecraftClient.getInstance().getBlockRenderManager();
            for (var model : models)
                if (manager.getModel(model.state()) != model.source()) return false;
            return true;
        }

        void draw(net.minecraft.client.render.VertexConsumerProvider output, MatrixStack matrices, org.joml.FrustumIntersection view, VoxelRenderStats stats) {
            for (var batch : batches.entrySet()) {
                VertexConsumer out = null;
                for (var section : batch.getValue().sections()) {
                    if (!section.visible(view)) continue;
                    if (out==null) out = output.getBuffer(batch.getKey());
                    stats.submit(section.entries.size());
                    for (var entry : section.entries) {
                        var cell = entry.cell();
                        matrices.push();
                        try {
                            matrices.translate(cell.x(),cell.y(),cell.z());
                            for (var quad : entry.geometry()) {
                                float light = shade(quad.face());
                                out.quad(matrices.peek(),quad,light,light,light,1f,
                                        LightmapTextureManager.MAX_LIGHT_COORDINATE,OverlayTexture.DEFAULT_UV);
                            }
                        } finally { matrices.pop(); }
                    }
                }
            }
        }
    }

    private static final Deque<Mesh> meshes = new ArrayDeque<>();
    public static void clearCache() {
        meshes.clear();
        VoxelRenderStats.clear();
        if (allocator!=null) { allocator.close(); allocator=null; }
    }

    private static Mesh mesh(VoxelClip clip, Map<VoxelSurface,Model> cache) {
        var g = clip.graphic();
        var structure = g.structure();
        for (var it = meshes.iterator(); it.hasNext();) {
            var hit = it.next();
            if (hit.structure()!=structure) continue;
            it.remove();
            if (!hit.current()) break;
            meshes.addFirst(hit);
            VoxelRenderStats.lookup(clip,true);
            return hit;
        }
        VoxelRenderStats.lookup(clip,false);
        var models = new ArrayList<Model>();
        var layers = new LinkedHashSet<RenderLayer>();
        boolean partial = false;
        for (var state : structure.palette()) {
            var model = cache.computeIfAbsent(state,VoxelRenderer::parts);
            models.add(model);
            layers.add(model.layer());
            partial |= !model.state().isOpaqueFullCube();
        }
        var batches = new LinkedHashMap<RenderLayer,VoxelSections<BakedQuad[]>>();
        for (var layer : orderedLayers(layers)) batches.put(layer,new VoxelSections<>());
        var variants = new HashMap<Integer,BakedQuad[]>();
        int index = 0;
        for (var cell : structure.cells()) {
            var model = models.get(cell.material());
            int mask = clip.visibleFaces(index++);
            if (partial && mask!=63)
                mask = revealPartialFaces(clip,cache,model,cell.column(g.width(),g.height()),cell.z(),mask);
            if (mask==0 && !model.general()) continue;
            int faces = mask;
            var quads = variants.computeIfAbsent((cell.material()<<6)|faces, ignored -> {
                var list = new ArrayList<BakedQuad>();
                for (int bit=0; bit<SIDES.length; bit++)
                    if ((faces & (1<<bit))!=0)
                        for (var part : model.parts()) list.addAll(part.getQuads(SIDES[bit]));
                if (model.general()) for (var part : model.parts()) list.addAll(part.getQuads(null));
                return list.toArray(BakedQuad[]::new);
            });
            if (quads.length!=0) batches.get(model.layer()).add(cell,quads);
        }
        var mesh = new Mesh(structure,models,batches);
        if (meshes.size()>=8) meshes.removeLast();
        meshes.addFirst(mesh);
        return mesh;
    }

    public static void render(WorldRenderContext ctx) {
        VoxelRenderStats.nextPass();
        var matrices = ctx.matrices();
        if (matrices == null || ctx.consumers() == null || !DirectorServices.isInitialized()) return;
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) return;
        var output = buffers();
        try { renderClips(ctx,model,matrices,output); }
        finally { output.draw(); }
    }

    private static void renderClips(WorldRenderContext ctx, com.director.timeline.model.TimelineModel model,
                                    MatrixStack matrices, net.minecraft.client.render.VertexConsumerProvider output) {
        var client = MinecraftClient.getInstance();
        var camera = client.gameRenderer.getCamera().getPos();
        float time = model.getCurrentTime();
        boolean solo = model.getTracks().stream().anyMatch(t -> t.getType() == TrackType.VOXEL
                && t.isSolo() && t.isVisible() && !t.isMuted());
        // Scope model parts to one frame so resource reloads cannot leave stale texture references.
        Map<VoxelSurface,Model> cache = null;
        for (var track : model.getTracks()) {
            if (solo && !track.isSolo()) continue;
            if (track.getType() != TrackType.VOXEL || !track.isVisible() || track.isMuted()) continue;
            for (var item : track.getClips()) {
                if (!(item instanceof VoxelClip clip) || time < clip.getStartTime() || time >= clip.getEndTime()) continue;
                var preview = com.director.ui.properties.adapters.VoxelPlacementDialog.consume(clip);
                if (preview != null && client.currentScreen instanceof com.director.ui.DirectorScreen
                        && !com.director.export.video.VideoExportManager.getInstance().isExporting()) {
                    var lines = ctx.consumers().getBuffer(RenderLayer.getLines());
                    var matrix = matrices.peek().getPositionMatrix();
                    for (var p : preview.targets().keySet())
                        ContainerBoundsRenderer.drawBoxEdges(lines,matrix,new net.minecraft.util.math.Box(p)
                                .offset(-camera.x,-camera.y,-camera.z).expand(.003),.2f,1f,.65f,1f);
                    for (var p : preview.skipped())
                        ContainerBoundsRenderer.drawBoxEdges(lines,matrix,new net.minecraft.util.math.Box(p)
                                .offset(-camera.x,-camera.y,-camera.z).expand(.005),1f,.3f,.15f,1f);
                    continue;
                }
                var geometry = VoxelAnimationPreview.geometryFor(clip);
                if (geometry!=null && (!(client.currentScreen instanceof com.director.ui.DirectorScreen)
                        || com.director.export.video.VideoExportManager.getInstance().isExporting()
                        || !VoxelAnimationPreview.available(model,clip)
                        || DirectorServices.get().uiSelection().getSelectionPayload()!=clip)) geometry = null;
                var g = geometry==null ? clip.graphic() : geometry.graphic();
                var animation = VoxelAnimationPreview.forClip(clip);
                if (animation!=null && (!(client.currentScreen instanceof com.director.ui.DirectorScreen)
                        || com.director.export.video.VideoExportManager.getInstance().isExporting()
                        || !VoxelAnimationPreview.available(model,clip)
                        || DirectorServices.get().uiSelection().getSelectionPayload()!=clip)) animation = null;
                var morph = geometry!=null ? null : animation==null ? com.director.core.voxel.VoxelMorph.sample(clip,time)
                        : animation.mode()==VoxelAnimationPreview.Mode.LIVE
                        ? com.director.core.voxel.VoxelMorph.sample(clip,time,animation.draft()) : null;
                var pose = morph == null ? com.director.client.gizmo.VoxelGizmo.preview(clip, time) : morph.pose();
                if (cache == null) cache = new HashMap<>();
                matrices.push();
                try {
                    matrices.translate(pose.x()-camera.x, pose.y()-camera.y, pose.z()-camera.z);
                    matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(pose.yaw()));
                    matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(pose.pitch()));
                    matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(pose.roll()));
                    matrices.scale(pose.scale(), pose.scale(), pose.scale());
                    if (morph != null) {
                        var stats = g.structure()!=null ? VoxelRenderStats.begin(clip,true) : null;
                        var view = disableCulling ? null : StaticSectionMeshRenderer.activeFrustum(matrices);
                        var batches = new LinkedHashMap<RenderLayer,List<com.director.core.voxel.VoxelMorph.Block>>();
                        for (var cell : morph.blocks()) {
                            if (!VoxelSections.visibleCell(view,cell.x(),cell.y(),cell.z(),cell.size())) continue;
                            var layer = cache.computeIfAbsent(cell.surface().side(),VoxelRenderer::parts).layer();
                            batches.computeIfAbsent(layer,ignored -> new ArrayList<>()).add(cell);
                        }
                        for (var layer : orderedLayers(batches.keySet())) {
                            var vertices = output.getBuffer(layer);
                            var batch = batches.get(layer);
                            if (stats!=null) stats.submit(batch.size());
                            for (var cell : batch) {
                                var mat = cell.surface();
                                var wall = cache.get(mat.side());
                                matrices.push();
                                try {
                                    matrices.translate(cell.x(),cell.y(),cell.z());
                                    float scale = (float)cell.size();
                                    matrices.scale(scale,scale,scale);
                                    matrices.translate(-.5,-.5,-.5);
                                    face(vertices,matrices,cache.computeIfAbsent(mat.front(),VoxelRenderer::parts),Direction.SOUTH);
                                    face(vertices,matrices,cache.computeIfAbsent(mat.back(),VoxelRenderer::parts),Direction.NORTH);
                                    face(vertices,matrices,wall,Direction.WEST);
                                    face(vertices,matrices,wall,Direction.EAST);
                                    face(vertices,matrices,wall,Direction.UP);
                                    face(vertices,matrices,wall,Direction.DOWN);
                                    if (wall.general()) face(vertices,matrices,wall,null);
                                } finally { matrices.pop(); }
                            }
                        }
                        continue;
                    }
                    matrices.translate(g.offsetX(), g.offsetY(), -g.depth()*.5);
                    if (com.director.client.gizmo.VoxelGizmo.showBounds(clip)) {
                        ContainerBoundsRenderer.drawBoxEdges(ctx.consumers().getBuffer(net.minecraft.client.render.RenderLayer.getLines()),
                                matrices.peek().getPositionMatrix(), new net.minecraft.util.math.Box(0,0,0,g.width(),g.height(),g.depth()).expand(.03),
                                .2f, 1f, .8f, 1f);
                    }
                    var frame = geometry!=null ? null : animation==null ? clip.effects().frame(clip,time) : animation.frame(time,System.nanoTime());
                    var paint = geometry!=null ? null : (animation==null ? clip.effects() : animation.draft()).paintAt(clip,time);
                    // A fully revealed frame uses the dynamic face path without moving any cells.
                    if (paint!=null && frame==null)
                        frame = new com.director.core.voxel.VoxelEffects.Frame(clip,
                                new com.director.core.voxel.VoxelEffects.Phase(com.director.core.voxel.VoxelEffects.Kind.SCAN,1,0,false),
                                1,false,0);
                    var view = !disableCulling && (frame!=null || g.structure()!=null) ? StaticSectionMeshRenderer.activeFrustum(matrices) : null;
                    var delta = frame==null ? null : new org.joml.Vector3d();
                    if (g.structure()!=null && frame==null) {
                        var stats = VoxelRenderStats.begin(clip,false);
                        if (view==null || view.testAab(-1,-1,-1,g.width()+1,g.height()+1,g.depth()+1))
                            mesh(geometry==null ? clip : geometry,cache).draw(output,matrices,view,stats);
                        continue;
                    }
                    if (g.structure()!=null) {
                        var stats = VoxelRenderStats.begin(clip,true);
                        var palette = new ArrayList<Model>();
                        var layers = new LinkedHashSet<RenderLayer>();
                        boolean partial = false;
                        for (var material : g.structure().palette()) {
                            var entry = cache.computeIfAbsent(material,VoxelRenderer::parts);
                            palette.add(entry);
                            layers.add(entry.layer());
                            partial |= !entry.state().isOpaqueFullCube();
                        }
                        // Finish opaque geometry before blending glass. Never reuse a switched buffer.
                        for (var layer : orderedLayers(layers)) {
                            var out = output.getBuffer(layer);
                            var cells = g.structure().cells();
                            for (int index=0; index<cells.size(); index++) {
                                var cell = cells.get(index);
                                var parts = palette.get(cell.material());
                                if (parts.layer()!=layer) continue;
                                int i = cell.column(g.width(),g.height());
                                var painted = paint==null ? null : paint.at(i,cell.z());
                                if (painted!=null) parts = cache.computeIfAbsent(painted,VoxelRenderer::parts);
                                if (!frame.sampleInto(i,cell.z(),delta)) continue;
                                double x = cell.x()+delta.x, y = cell.y()+delta.y, z = cell.z()+delta.z;
                                if (!VoxelSections.visibleCell(view,x+.5,y+.5,z+.5,1)) continue;
                                int mask = frame.exposed(i,cell.z(),clip.visibleFaces(index));
                                if (partial && mask!=63) mask = revealPartialFaces(clip,cache,parts,i,cell.z(),mask);
                                if (mask==0 && !parts.general()) continue;
                                stats.submit(1);
                                matrices.push();
                                try {
                                    matrices.translate(x,y,z);
                                    for (int bit=0; bit<SIDES.length; bit++)
                                        if ((mask & (1<<bit))!=0) face(out,matrices,parts,SIDES[bit]);
                                    if (parts.general()) face(out,matrices,parts,null);
                                } finally { matrices.pop(); }
                            }
                        }
                        continue;
                    }
                    var front = cache.computeIfAbsent(g.material(), VoxelRenderer::parts);
                    var back = cache.computeIfAbsent(g.finish().back(), VoxelRenderer::parts);
                    var side = cache.computeIfAbsent(g.finish().side(), VoxelRenderer::parts);
                    var edge = cache.computeIfAbsent(g.finish().edge(), VoxelRenderer::parts);
                    var out = output.getBuffer(RenderLayer.getEntityCutout(ATLAS));
                    for (int i = clip.nextCell(0); i >= 0; i = clip.nextCell(i+1)) {
                        matrices.push();
                        try {
                            matrices.translate(i % g.width(), g.height()-1-i/g.width(), 0);
                            boolean border = clip.isBorder(i);
                            var pixel = g.palette()!=null ? cache.computeIfAbsent(g.fill(i),VoxelRenderer::parts) : g.image() == null ? null : cache.computeIfAbsent(clip.pixel(i), VoxelRenderer::parts);
                            var wall = pixel != null ? pixel : border ? edge : side;
                            if (frame != null) {
                                for (int z=0; z<clip.layers(i); z++) {
                                    if (!frame.sampleInto(i,z,delta)) continue;
                                    if (!VoxelSections.visibleCell(view,i%g.width()+.5+delta.x,
                                            g.height()-.5-i/g.width()+delta.y,z+.5+delta.z,1)) continue;
                                    var painted = paint==null ? null : paint.at(i,z);
                                    boolean replace = painted!=null;
                                    var surface = replace ? cache.computeIfAbsent(painted,VoxelRenderer::parts) : wall;
                                    int mask = frame.exposed(i,z);
                                    if (mask==0) continue;
                                    matrices.push();
                                    try {
                                        matrices.translate(delta.x(),delta.y(),z+delta.z());
                                        if ((mask&16)!=0) face(out,matrices,replace || pixel!=null || border ? surface : back,Direction.NORTH);
                                        if ((mask&32)!=0) face(out,matrices,replace || pixel!=null || border ? surface : front,Direction.SOUTH);
                                        if ((mask&1)!=0) face(out,matrices,surface,Direction.WEST);
                                        if ((mask&2)!=0) face(out,matrices,surface,Direction.EAST);
                                        if ((mask&4)!=0) face(out,matrices,surface,Direction.UP);
                                        if ((mask&8)!=0) face(out,matrices,surface,Direction.DOWN);
                                    } finally { matrices.pop(); }
                                }
                                continue;
                            }
                            int sides = clip.sides(i);
                            face(out, matrices, pixel != null ? pixel : border ? edge : back, Direction.NORTH);
                            if (sides == 0 && pixel == null) matrices.translate(0, 0, g.depth()-1);
                            else for (int z = 0; z < clip.layers(i); z++) {
                                sides = clip.sides(i,z);
                                if (z > 0) matrices.translate(0, 0, 1);
                                if ((sides & 1) != 0) face(out, matrices, wall, Direction.WEST);
                                if ((sides & 2) != 0) face(out, matrices, wall, Direction.EAST);
                                if ((sides & 4) != 0) face(out, matrices, wall, Direction.UP);
                                if ((sides & 8) != 0) face(out, matrices, wall, Direction.DOWN);
                            }
                            face(out, matrices, pixel != null ? pixel : border ? edge : front, Direction.SOUTH);
                        } finally { matrices.pop(); }
                    }
                } finally { matrices.pop(); }
            }
        }
    }
}
