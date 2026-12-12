package com.director.export.video;

import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.texture.GlTexture;
import net.minecraft.client.texture.NativeImage;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.*;
import org.lwjgl.system.MemoryUtil;
import java.nio.FloatBuffer;
import com.director.timeline.model.camera.CameraViewportProfile.PreviewScalePolicy;

/** GL readback preserves pack state and never interprets depth as sRGB color. */
final class ExportGpuReadback {
    private static final int[] PACK = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH,
            GL11.GL_PACK_SKIP_ROWS, GL11.GL_PACK_SKIP_PIXELS, GL11.GL_PACK_SWAP_BYTES};
    private static final class State implements AutoCloseable {
        final int texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        final int buffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        final int[] values = new int[PACK.length];
        State() {
            for (int i=0;i<PACK.length;i++) { values[i]=GL11.glGetInteger(PACK[i]); GL11.glPixelStorei(PACK[i],i==0?1:0); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
        }
        @Override public void close() {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture); GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, buffer);
            for (int i=0;i<PACK.length;i++) GL11.glPixelStorei(PACK[i], values[i]);
        }
    }
    static NativeImage color(Framebuffer target, boolean alpha) {
        if (!(target.getColorAttachment() instanceof GlTexture texture)) throw new IllegalStateException("导出通道需要 OpenGL 纹理");
        NativeImage image = new NativeImage(target.textureWidth,target.textureHeight,false);
        try (var state = new State()) {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D,texture.getGlId());
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D,0,GL11.GL_RGBA,GL11.GL_UNSIGNED_BYTE,
                    MemoryUtil.memByteBuffer(image.imageId(),target.textureWidth*target.textureHeight*4));
            // GL starts at the bottom; PNG starts at the top. Unpremultiply only after readback.
            for (int y=0;y<(image.getHeight()+1)/2;y++) for (int x=0;x<image.getWidth();x++) {
                int opposite=image.getHeight()-1-y;
                int top=image.getColorArgb(x,y), bottom=image.getColorArgb(x,opposite);
                image.setColorArgb(x,y,alpha?straight(bottom):bottom|0xFF000000);
                image.setColorArgb(x,opposite,alpha?straight(top):top|0xFF000000);
            }
            return image;
        } catch (RuntimeException | Error failure) { image.close(); throw failure; }
    }
    static int straight(int argb) {
        int a=argb>>>24;
        if(a==0)return 0;
        if(a==255)return argb;
        int r=Math.min(255,((argb>>>16)&255)*255/a),g=Math.min(255,((argb>>>8)&255)*255/a),b=Math.min(255,(argb&255)*255/a);
        return a<<24|r<<16|g<<8|b;
    }
    static float[] depth(Framebuffer target, Matrix4f projection, int width, int height, float aspect, PreviewScalePolicy policy) {
        if (!(target.getDepthAttachment() instanceof GlTexture texture)) throw new IllegalStateException("导出帧没有可读深度纹理");
        FloatBuffer pixels=MemoryUtil.memAllocFloat(Math.multiplyExact(target.textureWidth,target.textureHeight));
        try (var state = new State()) {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D,texture.getGlId());
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D,0,GL11.GL_DEPTH_COMPONENT,GL11.GL_FLOAT,pixels);
            return distances(pixels,target.textureWidth,target.textureHeight,new Matrix4f(projection).invert(),width,height,aspect,policy);
        } finally { MemoryUtil.memFree(pixels); }
    }
    static float[] distances(FloatBuffer pixels,int sw,int sh,Matrix4f inverse,int width,int height,float aspect,PreviewScalePolicy policy) {
        var layout=VideoFrameScaler.layout(sw,sh,width,height,aspect,policy,width/(float)height);
        float[] result=new float[width*height]; java.util.Arrays.fill(result,Float.POSITIVE_INFINITY);
        var point=new Vector3f();
        for(int y=0;y<layout.height();y++)for(int x=0;x<layout.width();x++) {
            int sx=layout.cropX()+Math.min(layout.cropWidth()-1,(int)((layout.s0()+(x+.5f)/layout.width()*(layout.s1()-layout.s0()))*layout.cropWidth()));
            int top=layout.cropY()+Math.min(layout.cropHeight()-1,(int)((layout.t0()+(y+.5f)/layout.height()*(layout.t1()-layout.t0()))*layout.cropHeight()));
            int sy=sh-1-top; float d=pixels.get(sy*sw+sx);
            if(d>=0 && d<1 && Float.isFinite(d)) {
                inverse.transformProject(point.set((sx+.5f)/sw*2-1,(sy+.5f)/sh*2-1,d*2-1));
                result[(y+layout.y())*width+x+layout.x()]=point.length();
            }
        }
        return result;
    }
}
