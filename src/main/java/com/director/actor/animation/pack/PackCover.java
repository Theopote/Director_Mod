package com.director.actor.animation.pack;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** An optional archive-local PNG. Only the bounded thumbnail is retained by the global catalog. */
public final class PackCover {
    static final int LIMIT=2*1024*1024;
    private final byte[] png;
    private final Thumbnail thumbnail;
    private PackCover(byte[] png,Thumbnail thumbnail) {
        this.png=png;
        this.thumbnail=thumbnail;
    }
    public static final class Thumbnail {
        private final int width,height;
        private final int[] pixels;
        private Thumbnail(int width,int height) {
            this.width=width;
            this.height=height;
            pixels=new int[width*height];
        }
        public int width() { return width; }
        public int height() { return height; }
        public int color(int x,int y) { return pixels[y*width+x]; }
    }
    public Thumbnail thumbnail() { return thumbnail; }
    public byte[] bytes() { return png.clone(); }
    public static PackCover read(Path path) throws IOException {
        try (var input=Files.newInputStream(path)) {
            return decode(input.readNBytes(LIMIT+1));
        }
    }
    // ImageIO can decode a truncated PNG without seeing IEND. Verify the complete file first.
    private static void checkChunks(byte[] data) throws IOException {
        var input=java.nio.ByteBuffer.wrap(data);
        if (input.remaining()<8 || input.getLong()!=0x89504e470d0a1a0aL) throw new IOException("Invalid PNG signature");
        var crc=new java.util.zip.CRC32();
        while (input.remaining()>=12) {
            int length=input.getInt();
            if (length<0 || length>input.remaining()-8) throw new IOException("Incomplete PNG chunk");
            crc.reset();
            crc.update(data,input.position(),length+4);
            int type=input.getInt();
            input.position(input.position()+length);
            if (input.getInt()!=(int)crc.getValue()) throw new IOException("Invalid PNG checksum");
            if (type==0x49454e44 && length==0 && !input.hasRemaining()) return;
        }
        throw new IOException("Incomplete PNG cover");
    }

    public static PackCover decode(byte[] data) throws IOException {
        if (data.length>LIMIT) throw new IOException("PNG cover exceeds 2 MiB");
        checkChunks(data);
        var reader=ImageIO.getImageReadersByFormatName("PNG").next();
        try (var input=new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
            reader.setInput(input,true,true);
            int w=reader.getWidth(0),h=reader.getHeight(0);
            if (w<1 || h<1 || w>2048 || h>2048) throw new IOException("Invalid PNG dimensions (max 2048 × 2048)");
            var params=reader.getDefaultReadParam();
            int stride=Math.max(1,Math.max(w/112,h/72));
            params.setSourceSubsampling(stride,stride,0,0);
            var image=reader.read(0,params);
            double scale=Math.min(1,Math.min(112d/w,72d/h));
            var thumb=new Thumbnail(Math.max(1,(int)Math.round(w*scale)),Math.max(1,(int)Math.round(h*scale)));
            for (int y=0;y<thumb.height;y++) for (int x=0;x<thumb.width;x++) {
                int c=image.getRGB(x*image.getWidth()/thumb.width,y*image.getHeight()/thumb.height);
                thumb.pixels[y*thumb.width+x]=(c&0xff00ff00)|((c&255)<<16)|((c>>>16)&255);
            }
            return new PackCover(data.clone(),thumb);
        } catch (RuntimeException malformed) {
            throw new IOException("Invalid PNG cover",malformed);
        } finally { reader.dispose(); }
    }
}
