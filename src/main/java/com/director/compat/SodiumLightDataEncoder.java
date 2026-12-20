package com.director.compat;

/**
 * Verified bit-layout encoder for Sodium 0.7.3 {@code LightDataAccess} packed integer format
 * (DIR-061-06, Minecraft 1.21.10 / Sodium 0.7.3+mc1.21.10).
 *
 * <p>Verified directly against {@code LightDataAccess.class} bytecode:
 * <ul>
 *   <li>Bits 0..3:   Block light ({@code BL & 0xF})</li>
 *   <li>Bits 4..7:   Sky light ({@code (SL & 0xF) << 4})</li>
 *   <li>Bits 8..11:  Luminance ({@code (LU & 0xF) << 8})</li>
 *   <li>Bits 12..27: Ambient occlusion ({@code ((int)(ao * 4096.0f) & 0xFFFF) << 12})</li>
 *   <li>Bit 28:      Emissive ({@code EM << 28})</li>
 *   <li>Bit 29:      Opaque ({@code OP << 29})</li>
 *   <li>Bit 30:      Full opaque ({@code FO << 30})</li>
 *   <li>Bit 31:      Full cube ({@code FC << 31})</li>
 * </ul>
 * </p>
 */
public final class SodiumLightDataEncoder {
    public static final int LIGHT_MASK = 0xF;
    public static final int AO_MASK = 0xFFFF;
    public static final float AO_SCALE = 4096.0f;
    public static final int SHIFT_BL = 0;
    public static final int SHIFT_SL = 4;
    public static final int SHIFT_LU = 8;
    public static final int SHIFT_AO = 12;
    public static final int SHIFT_EM = 28;
    public static final int SHIFT_OP = 29;
    public static final int SHIFT_FO = 30;
    public static final int SHIFT_FC = 31;

    private SodiumLightDataEncoder() {}

    public static int pack(
            int blockLight,
            int skyLight,
            int luminance,
            float ao,
            boolean emissive,
            boolean opaque,
            boolean fullOpaque,
            boolean fullCube) {
        int bl = Math.clamp(blockLight, 0, 15) & LIGHT_MASK;
        int sl = Math.clamp(skyLight, 0, 15) & LIGHT_MASK;
        int lu = Math.clamp(luminance, 0, 15) & LIGHT_MASK;
        int aoBits = ((int) (ao * AO_SCALE)) & AO_MASK;
        return (bl << SHIFT_BL)
                | (sl << SHIFT_SL)
                | (lu << SHIFT_LU)
                | (aoBits << SHIFT_AO)
                | (emissive ? (1 << SHIFT_EM) : 0)
                | (opaque ? (1 << SHIFT_OP) : 0)
                | (fullOpaque ? (1 << SHIFT_FO) : 0)
                | (fullCube ? (1 << SHIFT_FC) : 0);
    }

    /** Packs a visually suppressed cell as non-opaque air (AO=1.0f, EM=OP=FO=FC=false). */
    public static int packTransparentAirLight(int blockLight, int skyLight, int luminance) {
        return pack(blockLight, skyLight, luminance, 1.0f, false, false, false, false);
    }

    public static int unpackBL(int word) { return (word >>> SHIFT_BL) & LIGHT_MASK; }
    public static int unpackSL(int word) { return (word >>> SHIFT_SL) & LIGHT_MASK; }
    public static int unpackLU(int word) { return (word >>> SHIFT_LU) & LIGHT_MASK; }
    public static float unpackAO(int word) { return ((word >>> SHIFT_AO) & AO_MASK) / AO_SCALE; }
    public static boolean unpackEM(int word) { return ((word >>> SHIFT_EM) & 1) != 0; }
    public static boolean unpackOP(int word) { return ((word >>> SHIFT_OP) & 1) != 0; }
    public static boolean unpackFO(int word) { return ((word >>> SHIFT_FO) & 1) != 0; }
    public static boolean unpackFC(int word) { return ((word >>> SHIFT_FC) & 1) != 0; }
}
