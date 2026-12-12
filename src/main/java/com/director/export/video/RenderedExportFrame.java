package com.director.export.video;
import net.minecraft.client.texture.NativeImage;

/** Color and optional radial depth from one world render and one camera sample. */
public final class RenderedExportFrame implements AutoCloseable {
    private NativeImage color;
    private final float[] depth;
    RenderedExportFrame(NativeImage color, float[] depth) { this.color = color; this.depth = depth; }
    public NativeImage color() { return color; }
    public float[] depth() { return depth; }
    NativeImage takeColor() { NativeImage result = color; color = null; return result; }
    @Override public void close() { if (color != null) { color.close(); color = null; } }
}
