package com.director.ui.blocklibrary;

import java.util.List;
import java.util.function.IntBinaryOperator;

final class ImagePalette {
    private static final List<String> DYES = List.of("white","light_gray","gray","black","brown","red",
            "orange","yellow","lime","green","cyan","light_blue","blue","purple","magenta","pink");

    enum Preset {
        CONCRETE("concrete"), WOOL("wool"), TERRACOTTA("terracotta"), NATURAL("natural");

        final String key;
        Preset(String key) { this.key = key; }

        List<String> ids() {
            var paths = this == NATURAL ? List.of("snow_block","calcite","sandstone","birch_planks",
                    "oak_planks","spruce_planks","dark_oak_planks","mud_bricks","bricks","granite",
                    "moss_block","stone","andesite","tuff","deepslate","blackstone")
                    : DYES.stream().map(dye -> dye + "_" + key).toList();
            return paths.stream().map(path -> "minecraft:" + path).toList();
        }
    }

    // At most 1024 samples per block, including when a high resolution pack is active.
    static int average(int width, int height, IntBinaryOperator argb) {
        if (width <= 0 || height <= 0) return -1;
        int nx = Math.min(32, width), ny = Math.min(32, height);
        long alpha = 0, red = 0, green = 0, blue = 0;
        for (int j = 0; j < ny; j++) {
            int y = (2*j+1)*height/(2*ny);
            for (int i = 0; i < nx; i++) {
                int pixel = argb.applyAsInt((2*i+1)*width/(2*nx), y);
                int a = pixel >>> 24;
                alpha += a;
                red += a * (pixel >> 16 & 255);
                green += a * (pixel >> 8 & 255);
                blue += a * (pixel & 255);
            }
        }
        if (alpha == 0) return -1;
        return (int)((red+alpha/2)/alpha << 16 | (green+alpha/2)/alpha << 8 | (blue+alpha/2)/alpha);
    }
}
