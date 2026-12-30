package com.director.ui.blocklibrary;

import java.util.function.IntSupplier;

/** Indices correspond to the localized filter menus. Zero always means unrestricted. */
final class BlockFacets {
    record Filter(String prefix,int material,int color,java.util.Set<String> members) {
        boolean matches(String id,int type,IntSupplier hue) {
            return id.startsWith(prefix) && (material==0 || type==material)
                    && (members==null || members.contains(id))
                    && (color==0 || hue.getAsInt()==color);
        }
    }

    private static final String[] DYES = {"white","light_gray","gray","black","brown","red","orange",
            "yellow","lime","green","cyan","light_blue","blue","purple","magenta","pink"};

    static int color(String path,IntSupplier mapColor) {
        for (int i=0;i<DYES.length;i++)
            if (path.startsWith(DYES[i]+"_")) return i+1;
        int rgb = mapColor.getAsInt();
        if (rgb<0) return 17;
        float[] hsv = java.awt.Color.RGBtoHSB(rgb>>16&255,rgb>>8&255,rgb&255,null);
        if (hsv[2]<.17f) return 4;
        if (hsv[1]<.16f) return hsv[2]>.87f ? 1 : hsv[2]>.58f ? 2 : 3;
        float hue = hsv[0]*360;
        if (hue>=335 && hsv[2]>.7f && hsv[1]<.58f) return 16;
        if (hue<14 || hue>=345) return 6;
        if (hue<52 && hsv[2]<.72f) return 5;
        if (hue<42) return 7;
        if (hue<70) return 8;
        if (hue<105 && hsv[2]>.55f) return 9;
        if (hue<165) return 10;
        if (hue<195) return 11;
        if (hue<222 && hsv[2]>.65f) return 12;
        if (hue<260) return 13;
        if (hue<290) return 14;
        return hue<328 ? 15 : 16;
    }

    static int material(String path,String tags) {
        if (path.contains("glass")) return 1;
        if (path.contains("concrete")) return 2;
        if (path.contains("wool") || path.contains("carpet") || tags.contains("#minecraft:wool")) return 3;
        if (path.contains("terracotta")) return 4;
        if (path.contains("leaves") || path.contains("sapling") || path.contains("grass")
                || path.contains("flower") || tags.contains("#minecraft:flowers")) return 5;
        if (path.contains("wood") || path.contains("planks") || path.endsWith("_log")
                || path.contains("bamboo") || tags.contains("#minecraft:logs")
                || tags.contains("#minecraft:planks") || tags.contains("#minecraft:wooden_")) return 6;
        if (path.contains("copper") || path.startsWith("iron_") || path.startsWith("gold_")
                || path.startsWith("netherite_") || tags.contains("#c:storage_blocks/iron")) return 7;
        if (path.contains("stone") || path.contains("brick") || path.contains("deepslate")
                || path.contains("granite") || path.contains("diorite") || path.contains("andesite")
                || path.contains("quartz") || path.contains("tuff") || path.contains("basalt")) return 8;
        if (path.contains("sand") || path.contains("dirt") || path.contains("mud")
                || path.contains("gravel") || path.contains("clay")) return 9;
        return 10;
    }
}
