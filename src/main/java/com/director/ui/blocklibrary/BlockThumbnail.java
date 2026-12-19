package com.director.ui.blocklibrary;

import imgui.ImGui;
import net.minecraft.client.render.model.*;
import net.minecraft.util.math.Direction;
import java.util.*;

/** Isometric projection of the current resource pack model. No offscreen framebuffer required. */
final class BlockThumbnail {
    private record Face(float[] data,float depth,int shade) {}
    private final IdentityHashMap<BlockStateModel,List<Face>> cache = new IdentityHashMap<>();

    void clear() { cache.clear(); }

    private static List<Face> project(BlockStateModel model) {
        var parts = new ArrayList<BlockModelPart>();
        model.addParts(net.minecraft.util.math.random.Random.create(0),parts);
        var result = new ArrayList<Face>();
        for (var part : parts) {
            for (var side : new Direction[]{Direction.UP,Direction.SOUTH,Direction.EAST,null}) {
                for (var quad : part.getQuads(side)) {
                    int shade = switch (quad.face()) {
                        case UP -> 0xffffffff;
                        case SOUTH -> 0xffdddddd;
                        case EAST -> 0xffaaaaaa;
                        default -> 0;
                    };
                    var raw = quad.vertexData();
                    if (shade==0 || raw.length!=32) continue;
                    float[] p = new float[16];
                    float depth = 0;
                    for (int i=0;i<4;i++) {
                        float x=Float.intBitsToFloat(raw[i*8]), y=Float.intBitsToFloat(raw[i*8+1]);
                        float z=Float.intBitsToFloat(raw[i*8+2]);
                        p[i*2]=22+18*(x-z);
                        p[i*2+1]=22+9*(x+z-1)-19*(y-.5f);
                        depth+=x+y+z;
                        p[8+i*2]=Float.intBitsToFloat(raw[i*8+4]);
                        p[9+i*2]=Float.intBitsToFloat(raw[i*8+5]);
                    }
                    result.add(new Face(p,depth,shade));
                }
            }
        }
        result.sort(Comparator.comparingDouble(Face::depth));
        return result;
    }

    void draw(BlockStateModel model, int texture, float x, float y) {
        draw(model, texture, x, y, 44f);
    }

    void draw(BlockStateModel model, int texture, float x, float y, float size) {
        if (cache.size() > 512) cache.clear();
        var faces = cache.computeIfAbsent(model, key -> {
            try { return project(key); }
            catch (RuntimeException unsupported) { return List.of(); }
        });
        float scale = size / 44f;
        var list = ImGui.getWindowDrawList();
        list.pushClipRect(x, y, x + size, y + size, true);
        try {
            if (faces.isEmpty()) {
                var s = model.particleSprite();
                float pad = 5f * scale;
                list.addImage(texture, x + pad, y + pad, x + size - pad, y + size - pad,
                        s.getMinU(), s.getMinV(), s.getMaxU(), s.getMaxV());
            }
            for (var face : faces) {
                var p = face.data;
                list.addImageQuad(texture,
                        x + p[0] * scale, y + p[1] * scale,
                        x + p[2] * scale, y + p[3] * scale,
                        x + p[4] * scale, y + p[5] * scale,
                        x + p[6] * scale, y + p[7] * scale,
                        p[8], p[9], p[10], p[11], p[12], p[13], p[14], p[15], face.shade);
            }
        } finally {
            list.popClipRect();
        }
    }
}
