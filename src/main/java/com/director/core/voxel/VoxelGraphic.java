package com.director.core.voxel;

import java.awt.Font;
import java.util.BitSet;
import java.util.Base64;

/** Immutable project data. The saved mask, rather than the local font, drives playback. */
public record VoxelGraphic(String text, int width, int height, String mask, int depth,
                           Material material, Pose from, Pose to, Anchor anchor, Typography style, Finish finish, String border, VoxelImage image, String glyphs, VoxelStructure structure,
                           java.util.List<VoxelStructure.State> palette, java.util.List<Integer> weights, VoxelLayers layers, Pivot pivot) {
    public record Pivot(float x,float y,float z) {
        public Pivot {
            if (!(Math.abs(x)<=4096 && Math.abs(y)<=4096 && Math.abs(z)<=4096)) throw new IllegalArgumentException();
        }
    }
    public VoxelGraphic withPivot(Pivot p) {
        if (java.util.Objects.equals(p,pivot)) return this;
        return new VoxelGraphic(text,width,height,mask,depth,material,from,to,anchor,style,finish,border,
                image,glyphs,structure,palette,weights,layers,p);
    }
    public double offsetZ() { return pivot==null ? -depth*.5 : -pivot.z(); }

    public VoxelGraphic(String text, int width, int height, String mask, int depth,
                           Material material, Pose from, Pose to, Anchor anchor, Typography style, Finish finish, String border, VoxelImage image, String glyphs, VoxelStructure structure,
                           java.util.List<VoxelStructure.State> palette, java.util.List<Integer> weights, VoxelLayers layers) {
        this(text,width,height,mask,depth,material,from,to,anchor,style,finish,border,image,glyphs,structure,palette,weights,layers,null);
    }

    public VoxelGraphic(String text,int width,int height,String mask,int depth,Material material,
                        Pose from,Pose to,Anchor anchor,Typography style,Finish finish,String border,
                        VoxelImage image,String glyphs,VoxelStructure structure) {
        this(text,width,height,mask,depth,material,from,to,anchor,style,finish,border,image,glyphs,structure,null,null,null);
    }

    public VoxelGraphic withLayers(VoxelLayers value) {
        if (java.util.Objects.equals(layers,value)) return this;
        if (structure!=null && layers!=null) {
            var base = structure.geometry().generate(text,material,from,to,anchor).withPivot(pivot);
            if (palette!=null) base = base.withPalette(palette,weights);
            return base.withLayers(value);
        }
        if (image!=null || structure!=null && structure.geometry()==null) throw new IllegalArgumentException();
        var shape = structure==null || value==null ? structure : value.bake(this);
        return new VoxelGraphic(text,width,height,mask,depth,material,from,to,anchor,style,finish,border,
                image,glyphs,shape,palette,weights,value,pivot);
    }

    public VoxelGraphic withPalette(java.util.List<VoxelStructure.State> blocks) {
        return withPalette(blocks,null);
    }

    public VoxelGraphic withPalette(java.util.List<VoxelStructure.State> blocks,java.util.List<Integer> ratios) {
        if (layers!=null) return withLayers(null).withPalette(blocks,ratios).withLayers(layers);
        if (blocks!=null && blocks.isEmpty()) blocks = null;
        ratios = validatedWeights(blocks,ratios);
        if (blocks!=null && blocks.size()>64) throw new IllegalArgumentException();
        var shape = structure;
        if (shape!=null && shape.geometry()!=null) {
            if (blocks==null)
                return shape.geometry().generate(text,material,from,to,anchor).withPivot(pivot);
            var cells = new java.util.ArrayList<VoxelStructure.Cell>();
            for (var c : shape.cells()) {
                int index = paletteIndex(c.column(width,height),c.z(),blocks.size(),ratios);
                cells.add(new VoxelStructure.Cell(c.x(),c.y(),c.z(),index));
            }
            shape = new VoxelStructure(blocks,cells,shape.geometry());
        }
        return new VoxelGraphic(text,width,height,mask,depth,material,from,to,anchor,style,finish,border,
                image,glyphs,shape,blocks,ratios,null,pivot);
    }

    static java.util.List<Integer> validatedWeights(java.util.List<VoxelStructure.State> blocks,
                                                            java.util.List<Integer> ratios) {
        if (ratios==null || ratios.isEmpty()) return null;
        if (blocks==null || ratios.size()!=blocks.size() || ratios.stream().anyMatch(w->w==null || w<1 || w>100))
            throw new IllegalArgumentException();
        return java.util.List.copyOf(ratios);
    }

    static int paletteIndex(int i,int z,int count,java.util.List<Integer> ratios) {
        double random = VoxelEffects.random((i*257+z)^0x723af51);
        if (ratios==null) return (int)(random*count);
        int total = 0;
        for (int j=0;j<count;j++) total += ratios.get(j);
        int pick = (int)(random*total);
        for (int j=0;j<count;j++) if ((pick-=ratios.get(j))<0) return j;
        throw new IllegalStateException();
    }

    public VoxelSurface textFront(int i,boolean outline) {
        if (layers!=null) return layers.text(this,i,depth-1,outline);
        if (palette!=null) return fill(i);
        return outline ? finish.edge() : material;
    }

    public VoxelStructure.State fill(int i) {
        return palette==null ? null : palette.get(paletteIndex(i,0,palette.size(),weights));
    }
    public VoxelGraphic(String text, int width, int height, String mask, int depth, Material material,
                        Pose from, Pose to, Anchor anchor, Typography style, Finish finish, String border,
                        VoxelImage image, String glyphs) {
        this(text,width,height,mask,depth,material,from,to,anchor,style,finish,border,image,glyphs,null);
    }
    public VoxelGraphic(String text, int width, int height, String mask, int depth, Material material,
                        Pose from, Pose to, Anchor anchor, Typography style, Finish finish, String border, VoxelImage image) {
        this(text,width,height,mask,depth,material,from,to,anchor,style,finish,border,image,"");
    }
    public VoxelGraphic(String text, int width, int height, String mask, int depth, Material material,
                        Pose from, Pose to, Anchor anchor, Typography style, Finish finish, String border) {
        this(text,width,height,mask,depth,material,from,to,anchor,style,finish,border,null);
    }
    public record Finish(Material side, Material back, Material edge) {
        public Finish {
            if (side == null || back == null || edge == null) throw new IllegalArgumentException();
        }
        public static Finish solid(Material m) { return new Finish(m, m, m); }
    }

    public VoxelGraphic(String text, int width, int height, String mask, int depth,
                        Material material, Pose from, Pose to, Anchor anchor) {
        this(text, width, height, mask, depth, material, from, to, anchor, null, null, "");
    }
    public enum Anchor { BOTTOM, CENTER, TOP, LEFT, RIGHT, CUSTOM }

    public VoxelGraphic(String text, int width, int height, String mask, int depth,
                        Material material, Pose from, Pose to) {
        this(text, width, height, mask, depth, material, from, to, Anchor.BOTTOM);
    }

    public double offsetX() {
        return pivot!=null ? -pivot.x() : anchor == Anchor.LEFT ? 0 : anchor == Anchor.RIGHT ? -width : -width * .5;
    }

    public double offsetY() {
        return pivot!=null ? -pivot.y() : anchor == Anchor.BOTTOM ? 0 : anchor == Anchor.TOP ? -height : -height * .5;
    }

    public VoxelGraphic withAnchor(Anchor value) {
        return new VoxelGraphic(text, width, height, mask, depth, material, from, to, value, style, finish, border, image, glyphs, structure,palette,weights,layers,pivot);
    }

    public enum Material implements VoxelSurface { WHITE, BLACK, RED, BLUE, YELLOW, LIME, CYAN, ORANGE, GOLD_BLOCK, DIAMOND_BLOCK, EMERALD_BLOCK, IRON_BLOCK, STONE, BRICKS, OAK_PLANKS, GLOWSTONE }
    public static final int LIMIT = 4096;

    public record Pose(double x, double y, double z, float yaw, float scale, float pitch, float roll, float scaleY,float scaleZ) {
        public Pose(double x,double y,double z,float yaw,float scale,float pitch,float roll) {
            this(x,y,z,yaw,scale,pitch,roll,scale,scale);
        }
        public float scaleX() { return scale; }
        public boolean unit() { return scale==1 && scaleY==1 && scaleZ==1; }
        public org.joml.Vector3d factors() { return new org.joml.Vector3d(scale,scaleY,scaleZ); }
        public Pose(double x, double y, double z, float yaw, float scale) {
            this(x, y, z, yaw, scale, 0, 0);
        }
        public Pose {
            if (scaleY==0 && scaleZ==0) scaleY=scaleZ=scale;
            if (!(scaleY>=.001f && scaleY<=64 && scaleZ>=.001f && scaleZ<=64)) throw new IllegalArgumentException();
            if (!(Math.abs(x) <= 30_000_000 && Math.abs(y) <= 30_000_000 && Math.abs(z) <= 30_000_000
                    && Math.abs(pitch) <= 36000 && Math.abs(roll) <= 36000 && Math.abs(yaw) <= 36000 && scale >= .001f && scale <= 64)) throw new IllegalArgumentException();
        }
        public Pose interpolate(Pose end, double t) {
            if (t <= 0) return this;
            if (t >= 1) return end;
            return new Pose(x + (end.x-x)*t, y + (end.y-y)*t, z + (end.z-z)*t,
                    (float)(yaw + ((double)end.yaw-yaw)*t), (float)(scale + ((double)end.scale-scale)*t),
                    (float)(pitch + ((double)end.pitch-pitch)*t), (float)(roll + ((double)end.roll-roll)*t),
                    (float)(scaleY+((double)end.scaleY-scaleY)*t),(float)(scaleZ+((double)end.scaleZ-scaleZ)*t));
        }
    }

    public VoxelGraphic {
        if (anchor!=Anchor.CUSTOM) pivot=null;
        else if (pivot==null) pivot=new Pivot(width*.5f,height*.5f,depth*.5f);
        if (layers!=null && (image!=null || structure!=null && structure.geometry()==null))
            throw new IllegalArgumentException();
        weights = validatedWeights(palette,weights);
        if (palette!=null) {
            if (palette.isEmpty() || palette.size()>64 || image!=null || structure!=null && structure.geometry()==null)
                throw new IllegalArgumentException();
            palette = java.util.List.copyOf(palette);
        }
        if (structure!=null && (image!=null || border!=null && !border.isEmpty() || glyphs!=null && !glyphs.isEmpty()))
            throw new IllegalArgumentException();
        boolean typography = image==null && structure==null;
        if (anchor == null) anchor = Anchor.BOTTOM; // Projects predating anchors
        if (style == null) style = Typography.defaults(typography ? height : 12);
        if (finish == null) finish = Finish.solid(material);
        if (border == null) border = "";
        if (text == null || text.isBlank() || text.length() > 128 || text.lines().count() > 8
                || height < (typography ? 4 : 1) || height > 640 || border.length() > 110000) throw new IllegalArgumentException();
        if (width < 1 || width > 1024 || depth < 1 || depth > (structure==null ? 16 : VoxelStructure.SPAN) || mask == null || mask.length() > 110000
                || material == null || from == null || to == null) throw new IllegalArgumentException();
        BitSet bits = BitSet.valueOf(Base64.getDecoder().decode(mask));
        if (glyphs == null) glyphs = "";
        if (!glyphs.isEmpty() && (glyphs.length()>5500 || Base64.getDecoder().decode(glyphs).length != bits.cardinality()))
            throw new IllegalArgumentException();
        var outside = BitSet.valueOf(Base64.getDecoder().decode(border));
        outside.andNot(bits);
        if (!outside.isEmpty() || bits.isEmpty() || bits.length() > width * height || (structure!=null ? structure.validate(width,height,depth,bits) : image == null ? bits.cardinality() * depth : image.validate(width,height,depth,bits)) > (structure==null ? LIMIT : VoxelStructure.LIMIT))
            throw new IllegalArgumentException();
    }

    public VoxelGraphic withPoses(Pose start, Pose end) {
        return new VoxelGraphic(text, width, height, mask, depth, material, start, end, anchor, style, finish, border, image, glyphs, structure,palette,weights,layers,pivot);
    }

    public BitSet cells() { return BitSet.valueOf(Base64.getDecoder().decode(mask)); }

    public static VoxelGraphic create(String text, int height, int depth, Material material, Pose a, Pose b) {
        return Typography.defaults(height).generate(text, depth, material, Finish.solid(material), a, b, Anchor.BOTTOM);
    }

    public VoxelGraphic edit(String content, Typography typography, int layers, Material front, Finish surface,
                             Pose start, Pose end, Anchor pivot) {
        if (!text.equals(content) || !style.equals(typography))
            return typography.generate(content, layers, front, surface, start, end, pivot).withPivot(this.pivot);
        return new VoxelGraphic(text, width, height, mask, layers, front, start, end, pivot, style, surface, border, null, glyphs).withPivot(this.pivot);
    }
}
