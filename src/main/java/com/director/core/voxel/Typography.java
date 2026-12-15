package com.director.core.voxel;

import java.awt.*;
import java.awt.font.*;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.util.*;
import static com.director.core.voxel.VoxelGraphic.*;

/** Rasterize only when layout changes. All rows share a baseline metric and pixel scale. */
public record Typography(String family, int face, int size, int tracking, int gap, int alignment,
                         int outline, boolean hollow) {
    public Typography {
        if (family == null || family.isBlank() || family.length() > 256 || face < 0 || face > 3
                || size < 4 || size > 64 || tracking < -2 || tracking > 16 || gap < 0 || gap > 16
                || alignment < 0 || alignment > 2 || outline < 0 || outline > 6) throw new IllegalArgumentException();
    }
    public static Typography defaults(int size) {
        return new Typography(Font.SANS_SERIF, Font.BOLD, size, 0, 2, 1, 0, false);
    }

    public VoxelGraphic generate(String text, int depth, Material front, Finish finish, Pose a, Pose b, Anchor anchor) {
        if (text == null || text.isBlank() || text.length() > 128 || text.chars().anyMatch(c -> c != 10 && Character.isISOControl(c)))
            throw new IllegalArgumentException();
        String[] rows = text.split("\n", -1);
        if (rows.length > 8 || Arrays.stream(rows).anyMatch(row -> row.length() > 64)) throw new IllegalArgumentException();
        Font base = new Font(family, face, 128);
        if (!base.getFamily().equalsIgnoreCase(family) && !base.getFamily(Locale.ROOT).equalsIgnoreCase(family))
            throw new IllegalArgumentException();
        var font = base.deriveFont(Map.of(TextAttribute.TRACKING, tracking * .75f / size));
        var context = new FontRenderContext(null, true, true);
        Shape[] shapes = new Shape[rows.length];
        double top = Double.MAX_VALUE, bottom = -Double.MAX_VALUE, widest = 0;
        for (int i = 0; i < rows.length; i++) {
            if (rows[i].isBlank()) continue;
            if (font.canDisplayUpTo(rows[i]) >= 0) throw new IllegalArgumentException();
            shapes[i] = new TextLayout(rows[i], font, context).getOutline(null);
            var r = shapes[i].getBounds2D();
            top = Math.min(top, r.getMinY());
            bottom = Math.max(bottom, r.getMaxY());
            widest = Math.max(widest, r.getWidth());
        }
        if (!(bottom > top)) throw new IllegalArgumentException();
        double scale = size / (bottom - top);
        int pad = hollow ? Math.max(1, outline) : outline;
        if (widest * scale > 1024 - 2 * pad) throw new IllegalArgumentException();
        int w = (int)Math.ceil(widest * scale) + 2 * pad;
        int h = rows.length * (size + gap) - gap + 2 * pad;
        var image = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            for (int i = 0; i < shapes.length; i++) {
                if (shapes[i] == null) continue;
                var bounds = shapes[i].getBounds2D();
                // Integer column offsets keep identical glyphs stable across alignments.
                int slack = w - 2*pad - (int)Math.ceil(bounds.getWidth()*scale);
                int x = pad + slack * alignment / 2;
                var transform = AffineTransform.getTranslateInstance(x, pad + i*(size+gap));
                transform.scale(scale, scale);
                transform.translate(-bounds.getX(), -top);
                graphics.fill(transform.createTransformedShape(shapes[i]));
            }
        } finally { graphics.dispose(); }
        BitSet fill = new BitSet(), edge = new BitSet();
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            if (image.getRaster().getSample(x,y,0) == 0) continue;
            fill.set(y*w+x);
            for (int dy = -pad; dy <= pad && pad > 0; dy++) {
                int row = y+dy;
                if (row >= 0 && row < h) edge.set(row*w+Math.max(0,x-pad), row*w+Math.min(w,x+pad+1));
            }
        }
        edge.andNot(fill);
        if (hollow) fill.clear();
        fill.or(edge);
        return new VoxelGraphic(text,w,h,encode(fill),depth,front,a,b,anchor,this,finish,encode(edge));
    }

    private static String encode(BitSet bits) { return Base64.getEncoder().encodeToString(bits.toByteArray()); }
}
