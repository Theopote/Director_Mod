package com.director.core.voxel;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.font.TextLayout;
import java.util.BitSet;
import java.util.Base64;

/** Immutable project data. The saved mask, rather than the local font, drives playback. */
public record VoxelGraphic(String text, int width, int height, String mask, int depth,
                           Material material, Pose from, Pose to, Anchor anchor) {
    public enum Anchor { BOTTOM, CENTER, TOP, LEFT, RIGHT }

    public VoxelGraphic(String text, int width, int height, String mask, int depth,
                        Material material, Pose from, Pose to) {
        this(text, width, height, mask, depth, material, from, to, Anchor.BOTTOM);
    }

    public double offsetX() {
        return anchor == Anchor.LEFT ? 0 : anchor == Anchor.RIGHT ? -width : -width * .5;
    }

    public double offsetY() {
        return anchor == Anchor.BOTTOM ? 0 : anchor == Anchor.TOP ? -height : -height * .5;
    }

    public VoxelGraphic withAnchor(Anchor value) {
        return new VoxelGraphic(text, width, height, mask, depth, material, from, to, value);
    }

    public enum Material { WHITE, BLACK, RED, BLUE, YELLOW, LIME, CYAN, ORANGE }
    public static final int LIMIT = 4096;

    public record Pose(double x, double y, double z, float yaw, float scale, float pitch, float roll) {
        public Pose(double x, double y, double z, float yaw, float scale) {
            this(x, y, z, yaw, scale, 0, 0);
        }
        public Pose {
            if (!(Math.abs(x) <= 30_000_000 && Math.abs(y) <= 30_000_000 && Math.abs(z) <= 30_000_000
                    && Math.abs(pitch) <= 36000 && Math.abs(roll) <= 36000 && Math.abs(yaw) <= 36000 && scale >= .001f && scale <= 64)) throw new IllegalArgumentException();
        }
        public Pose interpolate(Pose end, double t) {
            if (t <= 0) return this;
            if (t >= 1) return end;
            return new Pose(x + (end.x-x)*t, y + (end.y-y)*t, z + (end.z-z)*t,
                    (float)(yaw + ((double)end.yaw-yaw)*t), (float)(scale + ((double)end.scale-scale)*t),
                    (float)(pitch + ((double)end.pitch-pitch)*t), (float)(roll + ((double)end.roll-roll)*t));
        }
    }

    public VoxelGraphic {
        if (anchor == null) anchor = Anchor.BOTTOM; // Projects predating anchors
        validate(text, height);
        if (width < 1 || width > 1024 || depth < 1 || depth > 16 || mask == null || mask.length() > 11000
                || material == null || from == null || to == null) throw new IllegalArgumentException();
        BitSet bits = BitSet.valueOf(Base64.getDecoder().decode(mask));
        if (bits.isEmpty() || bits.length() > width * height || bits.cardinality() * depth > LIMIT)
            throw new IllegalArgumentException();
    }

    private static void validate(String text, int height) {
        if (text == null || text.isBlank() || text.length() > 64 || text.chars().anyMatch(Character::isISOControl)
                || height < 4 || height > 64) throw new IllegalArgumentException();
    }

    public VoxelGraphic withPoses(Pose start, Pose end) {
        return new VoxelGraphic(text, width, height, mask, depth, material, start, end, anchor);
    }

    public BitSet cells() { return BitSet.valueOf(Base64.getDecoder().decode(mask)); }

    public static VoxelGraphic create(String text, int height, int depth, Material material, Pose a, Pose b) {
        validate(text, height);
        var font = new Font(Font.SANS_SERIF, Font.BOLD, 128);
        if (font.canDisplayUpTo(text) >= 0) throw new IllegalArgumentException();
        var outline = new TextLayout(text, font, new FontRenderContext(null, true, true)).getOutline(null);
        var bounds = outline.getBounds2D();
        if (bounds.isEmpty()) throw new IllegalArgumentException();
        double step = bounds.getHeight() / height;
        int width = (int)Math.ceil(bounds.getWidth() / step);
        if (width < 1 || width > 1024) throw new IllegalArgumentException();
        BitSet cells = new BitSet(width * height);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (outline.contains(bounds.getX() + (x+.5)*step, bounds.getY() + (y+.5)*step))
                    cells.set(y * width + x);
            }
        }
        return new VoxelGraphic(text, width, height, Base64.getEncoder().encodeToString(cells.toByteArray()),
                depth, material, a, b);
    }
}
