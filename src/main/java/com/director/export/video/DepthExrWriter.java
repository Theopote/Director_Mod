package com.director.export.video;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/** Uncompressed OpenEXR: FLOAT32 radial Z plus identical Y for general image readers. */
final class DepthExrWriter {
    private static ByteBuffer bytes(int size) { return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN); }
    private static void string(OutputStream out, String value) throws IOException {
        out.write(value.getBytes(StandardCharsets.US_ASCII)); out.write(0);
    }
    private static void attribute(OutputStream out, String name, String type, byte[] value) throws IOException {
        string(out, name); string(out, type); out.write(bytes(4).putInt(value.length).array()); out.write(value);
    }
    static void write(Path path, int width, int height, float[] depth) throws IOException {
        if (width < 1 || height < 1 || depth.length != Math.multiplyExact(width, height)) throw new IOException("Invalid depth dimensions");
        var header = new ByteArrayOutputStream(); header.write(bytes(8).putInt(20000630).putInt(2).array());
        var channel = new ByteArrayOutputStream();
        for(String name:new String[]{"Y","Z"}) {
            string(channel,name);channel.write(bytes(16).putInt(2).putInt(0).putInt(1).putInt(1).array());
        }
        channel.write(0);
        attribute(header, "channels", "chlist", channel.toByteArray());
        attribute(header, "compression", "compression", new byte[] {0});
        byte[] box = bytes(16).putInt(0).putInt(0).putInt(width-1).putInt(height-1).array();
        attribute(header, "dataWindow", "box2i", box); attribute(header, "displayWindow", "box2i", box);
        attribute(header, "lineOrder", "lineOrder", new byte[] {0});
        attribute(header, "pixelAspectRatio", "float", bytes(4).putFloat(1).array());
        attribute(header, "screenWindowCenter", "v2f", new byte[8]);
        attribute(header, "screenWindowWidth", "float", bytes(4).putFloat(1).array()); header.write(0);
        try (var out = new BufferedOutputStream(Files.newOutputStream(path))) {
            out.write(header.toByteArray()); long offset = header.size() + height * 8L;
            for (int y=0;y<height;y++) { out.write(bytes(8).putLong(offset).array()); offset += 8L + width*8L; }
            ByteBuffer row = bytes(8 + width*8);
            for (int y=0;y<height;y++) {
                row.clear(); row.putInt(y).putInt(width*8);
                for(int channelIndex=0;channelIndex<2;channelIndex++)
                    for (int x=0;x<width;x++) row.putFloat(depth[y*width+x]);
                out.write(row.array());
            }
        }
    }
}
