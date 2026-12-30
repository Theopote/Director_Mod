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

    /** Render over the existing terrain without invalidating chunks or touching the client world. */
    public static void renderReplacement(WorldRenderContext ctx,
            Map<net.minecraft.util.math.BlockPos,net.minecraft.block.BlockState> targets) {
        var client=MinecraftClient.getInstance();
        var matrices=ctx.matrices();
        if (targets.isEmpty() || client.world==null || matrices==null) return;
        var camera=client.gameRenderer.getCamera().getPos();
        var manager=client.getBlockRenderManager();
        var view=new ReplacementRenderView(client.world,targets);
        var frustum=StaticSectionMeshRenderer.activeFrustum(matrices);
        var parts=new ArrayList<BlockModelPart>();
        var random=net.minecraft.util.math.random.Random.create(0);
        var output=buffers();
        try {
            for (var entry:targets.entrySet()) {
                var pos=entry.getKey();
                float x=(float)(pos.getX()-camera.x), y=(float)(pos.getY()-camera.y), z=(float)(pos.getZ()-camera.z);
                if (frustum!=null && !frustum.testAab(x-1,y-1,z-1,x+2,y+2,z+2)) continue;
                var state=entry.getValue();
                parts.clear();
                random.setSeed(state.getRenderingSeed(pos));
                manager.getModel(state).addParts(random,parts);
                var layer=com.director.core.animation.BlockAnimationRenderer.finalWorldLayer(
                        net.minecraft.client.render.RenderLayers.getBlockLayer(state),1f);
                matrices.push();
                try {
                    // Lift surfaces slightly above the source cube to avoid coplanar flicker.
                    matrices.translate(x-.002f,y-.002f,z-.002f);
                    matrices.scale(1.004f,1.004f,1.004f);
                    manager.renderBlock(state,pos,view,matrices,output.getBuffer(layer),true,parts);
                } finally { matrices.pop(); }
            }
        } finally { output.draw(); }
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

    private static void quad(VoxelLighting lighting, VertexConsumer out, MatrixStack stack,
                             Model model, BakedQuad quad) {
        float shade = lighting.shade(quad.face(),quad.shade());
        out.quad(stack.peek(),quad,shade,shade,shade,1f,
                lighting.light(quad.face(),model.state().getLuminance()),OverlayTexture.DEFAULT_UV);
    }

    private static void face(VoxelLighting lighting, VertexConsumer out, MatrixStack stack, Model model, Direction direction) {
        for (var part : model.parts()) {
            for (var quad : part.getQuads(direction)) quad(lighting,out,stack,model,quad);
        }
    }

    private static List<RenderLayer> orderedLayers(Set<RenderLayer> layers) {
        var ordered = new ArrayList<>(layers);
        ordered.sort(Comparator.comparing(RenderLayer::isTranslucent));
        return ordered;
    }

    private static final Direction[] SIDES = {Direction.WEST,Direction.EAST,Direction.UP,
            Direction.DOWN,Direction.NORTH,Direction.SOUTH};

    private static int revealPartialFaces(VoxelClip clip, Model[] current, List<Model> palette,
                                          Model model, int i, int z, int mask) {
        // Only inspect occupied, currently visible neighbours. Exposed edges never wrap rows.
        int width = clip.graphic().width();
        for (int bit=0; bit<SIDES.length; bit++) {
            if ((mask & (1<<bit))!=0) continue;
            Direction d = SIDES[bit];
            int index=clip.cellIndex(i+d.getOffsetX()-width*d.getOffsetY(),z+d.getOffsetZ());
            if (index<0) { mask |= 1<<bit; continue; }
            var next=current!=null ? current[index]
                    : palette.get(clip.graphic().structure().cells().get(index).material());
            if (Block.shouldDrawSide(model.state(),next.state(),d))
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

        void draw(VoxelLighting lighting, VoxelGraphic graphic, net.minecraft.client.render.VertexConsumerProvider output, MatrixStack matrices, org.joml.FrustumIntersection view, VoxelRenderStats stats) {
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
                            lighting.cell(graphic,cell.x(),cell.y(),cell.z());
                            var model = models.get(cell.material());
                            for (var quad : entry.geometry()) quad(lighting,out,matrices,model,quad);
                        } finally { matrices.pop(); }
                    }
                }
            }
        }
    }

    // Reload listeners only publish a revision. Render-owned data is dropped on its own thread.
    private static final java.util.concurrent.atomic.AtomicLong resources=new java.util.concurrent.atomic.AtomicLong();
    private static long meshRevision;
    public static void invalidateResources() { resources.incrementAndGet(); }
    public static long resourceRevision() { return resources.get(); }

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
                mask = revealPartialFaces(clip,null,models,model,cell.column(g.width(),g.height()),cell.z(),mask);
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
        long revision=resourceRevision();
        if (meshRevision!=revision) {
            meshes.clear();
            meshRevision=revision;
        }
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
        if (client.world==null) return;
        var grid = VoxelLighting.world(client.world);
        var camera = client.gameRenderer.getCamera().getPos();
        float time = model.getCurrentTime();
        boolean editor=client.currentScreen instanceof com.director.ui.DirectorScreen
                && !com.director.export.video.VideoExportManager.getInstance().isExporting()
                && !com.director.export.video.VideoRenderPipeline.getInstance().isExportWorldPass();
        boolean solo = model.getTracks().stream().anyMatch(t -> t.getType() == TrackType.VOXEL
                && t.isSolo() && t.isVisible() && !t.isMuted());
        // Scope model parts to one frame so resource reloads cannot leave stale texture references.
        Map<VoxelSurface,Model> cache = null;
        for (var track : model.getTracks()) {
            if (solo && !track.isSolo()) continue;
            if (track.getType() != TrackType.VOXEL || !track.isVisible() || track.isMuted()) continue;
            for (var item : track.getClips()) {
                if (!(item instanceof VoxelClip clip) || clip.hidden() || time < clip.getStartTime() || time >= clip.getEndTime()) continue;
                var preview = com.director.ui.properties.adapters.VoxelPlacementDialog.consume(clip);
                if (preview != null && editor) {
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
                boolean previewAllowed=editor && DirectorServices.get().uiSelection().getSelectionPayload()==clip
                        && VoxelAnimationPreview.available(model,clip);
                var displayed=VoxelAnimationPreview.renderSource(clip,previewAllowed);
                boolean draft=displayed!=clip;
                var g=displayed.graphic();
                var animation=previewAllowed && !draft ? VoxelAnimationPreview.forClip(clip) : null;
                var morph = draft ? null : animation==null ? com.director.core.voxel.VoxelMorph.sample(clip,time)
                        : animation.mode()==VoxelAnimationPreview.Mode.LIVE
                        ? com.director.core.voxel.VoxelMorph.sample(clip,time,animation.draft()) : null;
                var pose = morph!=null ? morph.pose()
                        : draft ? VoxelAnimationPreview.renderPose(clip,time,true)
                        : editor ? com.director.client.gizmo.VoxelGizmo.preview(clip,time) : clip.sample(time);
                if (cache == null) cache = new HashMap<>();
                var lighting = new VoxelLighting(grid,pose);
                if (editor && displayed.grid().guide() && !model.isPlaying()
                        && com.director.client.gizmo.VoxelGizmo.showBounds(clip)) {
                    var lines=ctx.consumers().getBuffer(RenderLayer.getLines());
                    var matrix=matrices.peek().getPositionMatrix();
                    float x=(float)(Math.floor(pose.x())-camera.x);
                    float y=(float)(Math.floor(pose.y())+.003-camera.y);
                    float z=(float)(Math.floor(pose.z())-camera.z);
                    for (int i=-8;i<=8;i++) {
                        float alpha=i%4==0 ? .75f : .3f;
                        ContainerBoundsRenderer.drawLine(lines,matrix,x+i,y,z-8,x+i,y,z+8,.4f,.8f,1f,alpha);
                        ContainerBoundsRenderer.drawLine(lines,matrix,x-8,y,z+i,x+8,y,z+i,.4f,.8f,1f,alpha);
                    }
                }
                matrices.push();
                try {
                    matrices.translate(pose.x()-camera.x, pose.y()-camera.y, pose.z()-camera.z);
                    matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(pose.yaw()));
                    matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(pose.pitch()));
                    matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(pose.roll()));
                    matrices.scale(pose.scale(), pose.scaleY(), pose.scaleZ());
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
                                    lighting.center(cell.x(),cell.y(),cell.z(),cell.size());
                                    face(lighting,vertices,matrices,cache.computeIfAbsent(mat.front(),VoxelRenderer::parts),Direction.SOUTH);
                                    face(lighting,vertices,matrices,cache.computeIfAbsent(mat.back(),VoxelRenderer::parts),Direction.NORTH);
                                    face(lighting,vertices,matrices,wall,Direction.WEST);
                                    face(lighting,vertices,matrices,wall,Direction.EAST);
                                    face(lighting,vertices,matrices,wall,Direction.UP);
                                    face(lighting,vertices,matrices,wall,Direction.DOWN);
                                    if (wall.general()) face(lighting,vertices,matrices,wall,null);
                                } finally { matrices.pop(); }
                            }
                        }
                        continue;
                    }
                    matrices.translate(g.offsetX(), g.offsetY(), g.offsetZ());
                    if (editor && com.director.client.gizmo.VoxelGizmo.showBounds(clip)) {
                        ContainerBoundsRenderer.drawBoxEdges(ctx.consumers().getBuffer(net.minecraft.client.render.RenderLayer.getLines()),
                                matrices.peek().getPositionMatrix(), new net.minecraft.util.math.Box(0,0,0,g.width(),g.height(),g.depth()).expand(.03),
                                .2f, 1f, .8f, 1f);
                    }
                    long now = animation==null ? 0 : System.nanoTime();
                    var frame = draft ? null : animation==null ? clip.effects().frame(clip,time) : animation.frame(time,now);
                    var paint = draft ? null : animation==null ? clip.effects().paintAt(clip,time) : animation.paint(time,now);
                    // A fully revealed frame uses the dynamic face path without moving any cells.
                    boolean paintOnly=paint!=null && frame==null;
                    if (paintOnly)
                        frame = new com.director.core.voxel.VoxelEffects.Frame(clip,
                                new com.director.core.voxel.VoxelEffects.Phase(com.director.core.voxel.VoxelEffects.Kind.SCAN,1,0,false),
                                1,false,0);
                    var view = !disableCulling && (frame!=null || g.structure()!=null) ? StaticSectionMeshRenderer.activeFrustum(matrices) : null;
                    if (paintOnly && view!=null && !view.testAab(-1,-1,-1,g.width()+1,g.height()+1,g.depth()+1))
                        continue;
                    var delta = frame==null ? null : new org.joml.Vector3d();
                    if (g.structure()!=null && frame==null) {
                        var stats = VoxelRenderStats.begin(clip,false);
                        if (view==null || view.testAab(-1,-1,-1,g.width()+1,g.height()+1,g.depth()+1))
                            mesh(displayed,cache).draw(lighting,g,output,matrices,view,stats);
                        continue;
                    }
                    if (g.structure()!=null) {
                        var stats = VoxelRenderStats.begin(clip,true);
                        var cells = g.structure().cells();
                        var models = new Model[cells.size()];
                        var base = new Model[g.structure().palette().size()];
                        var layers = new LinkedHashSet<RenderLayer>();
                        boolean partial = false;
                        // Sample once per cell. A painted block can require a different render layer.
                        for (int index=0; index<cells.size(); index++) {
                            var cell=cells.get(index);
                            var painted=paint==null ? null : paint.at(cell.column(g.width(),g.height()),cell.z(),index);
                            Model entry;
                            if (painted!=null) entry=cache.computeIfAbsent(painted,VoxelRenderer::parts);
                            else {
                                int id=cell.material();
                                if (base[id]==null)
                                    base[id]=cache.computeIfAbsent(g.structure().palette().get(id),VoxelRenderer::parts);
                                entry=base[id];
                            }
                            models[index]=entry;
                            layers.add(entry.layer());
                            partial |= !entry.state().isOpaqueFullCube();
                        }
                        // Finish opaque geometry before blending glass. Never reuse a switched buffer.
                        for (var layer : orderedLayers(layers)) {
                            var out = output.getBuffer(layer);
                            for (int index=0; index<cells.size(); index++) {
                                var parts=models[index];
                                if (parts.layer()!=layer) continue;
                                var cell = cells.get(index);
                                int i = cell.column(g.width(),g.height());
                                if (!paintOnly && !frame.sampleInto(i,cell.z(),delta)) continue;
                                double x = cell.x()+delta.x, y = cell.y()+delta.y, z = cell.z()+delta.z;
                                if (!VoxelSections.visibleCell(view,x+.5,y+.5,z+.5,1)) continue;
                                int mask = frame.exposed(i,cell.z(),clip.visibleFaces(index));
                                if (partial && mask!=63) mask = revealPartialFaces(clip,models,null,parts,i,cell.z(),mask);
                                if (mask==0 && !parts.general()) continue;
                                stats.submit(1);
                                matrices.push();
                                try {
                                    matrices.translate(x,y,z);
                                    lighting.cell(g,x,y,z);
                                    for (int bit=0; bit<SIDES.length; bit++)
                                        if ((mask & (1<<bit))!=0) face(lighting,out,matrices,parts,SIDES[bit]);
                                    if (parts.general()) face(lighting,out,matrices,parts,null);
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
                    for (int i = displayed.nextCell(0); i >= 0; i = displayed.nextCell(i+1)) {
                        matrices.push();
                        try {
                            matrices.translate(i % g.width(), g.height()-1-i/g.width(), 0);
                            boolean border = displayed.isBorder(i);
                            var pixel = g.palette()!=null ? cache.computeIfAbsent(g.fill(i),VoxelRenderer::parts) : g.image() == null ? null : cache.computeIfAbsent(displayed.pixel(i), VoxelRenderer::parts);
                            var wall = pixel != null ? pixel : border ? edge : side;
                            if (frame != null) {
                                for (int z=0; z<displayed.layers(i); z++) {
                                    if (!paintOnly && !frame.sampleInto(i,z,delta)) continue;
                                    if (!VoxelSections.visibleCell(view,i%g.width()+.5+delta.x,
                                            g.height()-.5-i/g.width()+delta.y,z+.5+delta.z,1)) continue;
                                    VoxelSurface painted = paint==null ? null : paint.at(i,z);
                                    if (painted==null && g.layers()!=null) painted = displayed.layerMaterial(i,z);
                                    boolean replace = painted!=null;
                                    var surface = replace ? cache.computeIfAbsent(painted,VoxelRenderer::parts) : wall;
                                    int mask = frame.exposed(i,z);
                                    if (mask==0) continue;
                                    matrices.push();
                                    try {
                                        matrices.translate(delta.x(),delta.y(),z+delta.z());
                                        lighting.cell(g,i%g.width()+delta.x,g.height()-1-i/g.width()+delta.y,z+delta.z());
                                        if ((mask&16)!=0) face(lighting,out,matrices,replace || pixel!=null || border ? surface : back,Direction.NORTH);
                                        if ((mask&32)!=0) face(lighting,out,matrices,replace || pixel!=null || border ? surface : front,Direction.SOUTH);
                                        if ((mask&1)!=0) face(lighting,out,matrices,surface,Direction.WEST);
                                        if ((mask&2)!=0) face(lighting,out,matrices,surface,Direction.EAST);
                                        if ((mask&4)!=0) face(lighting,out,matrices,surface,Direction.UP);
                                        if ((mask&8)!=0) face(lighting,out,matrices,surface,Direction.DOWN);
                                    } finally { matrices.pop(); }
                                }
                                continue;
                            }
                            if (g.layers()!=null) {
                                int mask = displayed.sides(i);
                                for (int z=0; z<g.depth(); z++) {
                                    if (z>0) matrices.translate(0,0,1);
                                    int faces = mask | (z==0 ? 16 : 0) | (z==g.depth()-1 ? 32 : 0);
                                    if (faces==0) continue;
                                    lighting.cell(g,i%g.width(),g.height()-1-i/g.width(),z);
                                    var layerModel = cache.computeIfAbsent(displayed.layerMaterial(i,z),VoxelRenderer::parts);
                                    for (int bit=0; bit<6; bit++)
                                        if ((faces & (1<<bit))!=0) face(lighting,out,matrices,layerModel,SIDES[bit]);
                                }
                                continue;
                            }
                            int last = displayed.layers(i)-1;
                            boolean endsOnly = displayed.sides(i)==0 && pixel==null;
                            int previous = 0;
                            for (int z=0;z<=last;z+=endsOnly ? Math.max(1,last) : 1) {
                                int sides = displayed.sides(i,z);
                                if (z!=0 && z!=last && sides==0) continue;
                                if (z!=previous) matrices.translate(0,0,z-previous);
                                previous=z;
                                lighting.cell(g,i%g.width(),g.height()-1-i/g.width(),z);
                                if (z==0) face(lighting,out,matrices,pixel!=null ? pixel : border ? edge : back,Direction.NORTH);
                                if ((sides & 1) != 0) face(lighting,out, matrices, wall, Direction.WEST);
                                if ((sides & 2) != 0) face(lighting,out, matrices, wall, Direction.EAST);
                                if ((sides & 4) != 0) face(lighting,out, matrices, wall, Direction.UP);
                                if ((sides & 8) != 0) face(lighting,out, matrices, wall, Direction.DOWN);
                                if (z==last) face(lighting,out,matrices,pixel!=null ? pixel : border ? edge : front,Direction.SOUTH);
                            }
                        } finally { matrices.pop(); }
                    }
                } finally { matrices.pop(); }
            }
        }
    }
}
