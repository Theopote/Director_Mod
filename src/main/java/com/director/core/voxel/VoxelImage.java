package com.director.core.voxel;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;
import static com.director.core.voxel.VoxelGraphic.*;

/** Bounded source snapshot and final material/depth pairs, independent of external files. */
public record VoxelImage(Source source, Mode mode, int threshold, int palette, boolean proportional, String columns,
                         List<Swatch> swatches, boolean dither, VoxelPattern pattern) {
    public VoxelImage(Source source, Mode mode, int threshold, int palette, boolean proportional, String columns,
                      List<Swatch> swatches, boolean dither) {
        this(source,mode,threshold,palette,proportional,columns,swatches,dither,null);
    }
    public record Swatch(VoxelStructure.State block, int rgb) {
        public Swatch {
            if (block == null || (rgb & 0xff000000) != 0) throw new IllegalArgumentException();
        }
    }

    public int previewColor(int index) {
        return swatches.isEmpty() ? rgb(index) : swatches.get(index).rgb();
    }

    private static List<Swatch> checked(List<Swatch> colors) {
        if (colors == null || colors.size() > 64 || colors.stream().anyMatch(Objects::isNull))
            throw new IllegalArgumentException();
        return List.copyOf(colors);
    }

    public enum Mode { FLAT, EXTRUDE, RELIEF }
    private static final int[] RGB = {0xcfd5d6,0x080a0f,0x8e2121,0x2c2e8f,0xf1af15,0x5ea818,0x157788,0xe06101,
            0xf6d03d,0x62ede4,0x2acb57,0xdcdcdc,0x7d7d7d,0x964f42,0xa2824e,0xb58a54};
    public static int rgb(int index) { return RGB[index]; }
    private static int nearest(int color, int palette, List<Swatch> colors) {
        int best = 0, score = Integer.MAX_VALUE;
        for (int i=0; i<(colors.isEmpty() ? RGB.length : colors.size()); i++) {
            if (colors.isEmpty() && (palette & (1<<i)) == 0) continue;
            int target = colors.isEmpty() ? RGB[i] : colors.get(i).rgb();
            int r = (color>>16&255)-(target>>16);
            int g = (color>>8&255)-(target>>8&255);
            int b = (color&255)-(target&255);
            int distance = 3*r*r + 6*g*g + 2*b*b;
            if (distance < score) { best = i; score = distance; }
        }
        return best;
    }

    public VoxelImage {
        swatches = checked(swatches);
        if (pattern!=null && (pattern.axis()==VoxelLayers.Axis.NONE || swatches.size()<2 || dither))
            throw new IllegalArgumentException();
        if (source == null || mode == null || threshold < 0 || threshold > 255 || palette < 1 || palette > 65535
                || columns == null || columns.length() > 11000) throw new IllegalArgumentException();
    }

    public byte[] data() { return Base64.getDecoder().decode(columns); }

    /** Local voxel counts before transforms and animated material overrides. */
    public int[] usage() {
        int[] counts = new int[swatches.isEmpty() ? RGB.length : swatches.size()];
        var bytes = data();
        for (int i=0; i<bytes.length; i+=2) counts[bytes[i]] += bytes[i+1];
        return counts;
    }

    public int validate(int w, int h, int depth, BitSet mask) {
        byte[] bytes = data();
        if (w > 64 || h > 64 || bytes.length != 2*w*h || mode == Mode.FLAT && depth != 1)
            throw new IllegalArgumentException();
        int total = 0;
        for (int i=0; i<w*h; i++) {
            int mat = bytes[2*i], n = bytes[2*i+1];
            if (n < 0 || n > depth || mask.get(i) != (n>0) || mat < 0 || mat >= (swatches.isEmpty() ? RGB.length : swatches.size())
                    || swatches.isEmpty() && n>0 && (palette & (1<<mat)) == 0) throw new IllegalArgumentException();
            total += n;
        }
        return total;
    }

    public static Source read(Path path) throws IOException {
        if (!Files.isRegularFile(path) || Files.size(path)>32L*1024*1024) throw new IOException();
        try (var stream = ImageIO.createImageInputStream(path.toFile())) {
            if (stream == null) throw new IOException();
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new IOException();
            var reader = readers.next();
            try {
                if (!Set.of("PNG","JPEG").contains(reader.getFormatName().toUpperCase(Locale.ROOT))) throw new IOException();
                reader.setInput(stream,true,true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w<1 || h<1 || w>8192 || h>8192 || (long)w*h>16777216) throw new IOException();
                var param = reader.getDefaultReadParam();
                int stride = Math.max(1,Math.max(w,h)/512);
                param.setSourceSubsampling(stride,stride,0,0);
                return Source.of(reader.read(0,param));
            } finally { reader.dispose(); }
        }
    }

    public record Source(int width, int height, String pixels) {
        public Source {
            if (width<1 || height<1 || width>128 || height>128 || pixels==null || pixels.length()>88000
                    || Base64.getDecoder().decode(pixels).length != width*height*4) throw new IllegalArgumentException();
        }

        public static Source of(BufferedImage image) {
            double scale = Math.min(1,128d/Math.max(image.getWidth(),image.getHeight()));
            int w = Math.max(1,(int)Math.round(image.getWidth()*scale));
            int h = Math.max(1,(int)Math.round(image.getHeight()*scale));
            var small = new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB);
            var g = small.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(image,0,0,w,h,null);
            } finally { g.dispose(); }
            var buffer = ByteBuffer.allocate(w*h*4);
            for (int p : small.getRGB(0,0,w,h,null,0,w)) buffer.putInt(p);
            return new Source(w,h,Base64.getEncoder().encodeToString(buffer.array()));
        }

        // Average covered source texels with premultiplied alpha so transparent margins
        // do not tint the outline. Enlarging pixel art keeps nearest-neighbour edges.
        private int sample(ByteBuffer pixels, int x, int y, int w, int h) {
            int x0=x*width/w, y0=y*height/h;
            int x1=Math.max(x0+1,(x+1)*width/w), y1=Math.max(y0+1,(y+1)*height/h);
            long a=0, r=0, g=0, b=0;
            for (int row=y0; row<y1; row++) for (int col=x0; col<x1; col++) {
                int pixel = pixels.getInt(4*(row*width+col)), alpha = pixel>>>24;
                a += alpha;
                r += (pixel>>16&255)*alpha;
                g += (pixel>>8&255)*alpha;
                b += (pixel&255)*alpha;
            }
            if (a==0) return 0;
            int alpha = Math.max(1,Math.round((float)a/((x1-x0)*(y1-y0))));
            return alpha<<24 | (int)(r/a)<<16 | (int)(g/a)<<8 | (int)(b/a);
        }

        public int[] samples(int w, int h) {
            if (w<1 || w>64 || h<1 || h>64) throw new IllegalArgumentException();
            var buffer = ByteBuffer.wrap(Base64.getDecoder().decode(pixels));
            var result = new int[w*h];
            for (int i=0; i<result.length; i++) result[i] = sample(buffer,i%w,i/w,w,h);
            return result;
        }

        public VoxelGraphic generate(String name, int w, int h, boolean proportional, Mode mode, int depth,
                                     int threshold, int palette, Pose a, Pose b, Anchor anchor) {
            return generate(name,w,h,proportional,mode,depth,threshold,palette,a,b,anchor,List.of());
        }

        public VoxelGraphic generate(String name, int w, int h, boolean proportional, Mode mode, int depth,
                                     int threshold, int palette, Pose a, Pose b, Anchor anchor, List<Swatch> colors) {
            return generate(name,w,h,proportional,mode,depth,threshold,palette,a,b,anchor,colors,false);
        }

        public VoxelGraphic generate(String name, int w, int h, boolean proportional, Mode mode, int depth,
                                     int threshold, int palette, Pose a, Pose b, Anchor anchor, List<Swatch> colors,
                                     boolean dither) {
            return generate(name,w,h,proportional,mode,depth,threshold,palette,a,b,anchor,colors,dither,null);
        }

        public VoxelGraphic generate(String name,int w,int h,boolean proportional,Mode mode,int depth,
                                     int threshold,int palette,Pose a,Pose b,Anchor anchor,List<Swatch> colors,
                                     boolean dither,VoxelPattern pattern) {
            colors = checked(colors);
            if (pattern!=null) dither=false;
            if (w<1 || w>64 || h<1 || h>64 || palette==0) throw new IllegalArgumentException();
            if (mode == Mode.FLAT) depth = 1;
            if (depth<1 || depth>16) throw new IllegalArgumentException();
            var source = samples(w,h);
            var errors = dither ? new float[3*w*h] : null;
            var mask = new BitSet();
            byte[] data = new byte[2*w*h];
            for (int y=0; y<h; y++) for (int x=0; x<w; x++) {
                int color = source[y*w+x];
                if ((color>>>24) < Math.max(1,threshold)) continue;
                int i = y*w+x;
                int luma = (54*(color>>16&255)+183*(color>>8&255)+19*(color&255))/256;
                mask.set(i);
                int adjusted = color;
                if (dither) {
                    adjusted = 0;
                    for (int c=0; c<3; c++) {
                        int channel = Math.round((color >> (8*c) & 255) + errors[3*i+c]);
                        adjusted |= Math.clamp(channel,0,255) << (8*c);
                    }
                }
                int thickness=mode==Mode.RELIEF ? 1+Math.round(luma*(depth-1)/255f) : depth;
                boolean relief=pattern!=null && pattern.axis()==VoxelLayers.Axis.Z;
                int index=pattern==null ? nearest(adjusted,palette,colors)
                        : pattern.index(i,relief ? thickness-1 : 0,w,h,relief ? depth : 1,colors.size());
                data[2*i] = (byte)index;
                if (dither) {
                    int target = colors.isEmpty() ? RGB[index] : colors.get(index).rgb();
                    // Floyd–Steinberg. Masked pixels discard incoming error without propagating it.
                    for (int c=0; c<3; c++) {
                        float e = ((adjusted >> (8*c) & 255) - (target >> (8*c) & 255))/16f;
                        int at = 3*i+c;
                        if (x+1<w) errors[at+3] += 7*e;
                        if (y+1<h) {
                            int below = at+3*w;
                            if (x>0) errors[below-3] += 3*e;
                            errors[below] += 5*e;
                            if (x+1<w) errors[below+3] += e;
                        }
                    }
                }
                data[2*i+1] = (byte)thickness;
            }
            var image = new VoxelImage(this,mode,threshold,palette,proportional,Base64.getEncoder().encodeToString(data),colors,dither,pattern);
            return new VoxelGraphic(name,w,h,Base64.getEncoder().encodeToString(mask.toByteArray()),depth,
                    Material.WHITE,a,b,anchor,null,null,"",image);
        }
    }
}
