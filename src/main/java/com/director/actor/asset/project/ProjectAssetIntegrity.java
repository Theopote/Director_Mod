package com.director.actor.asset.project;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;

/** Length + SHA-256 + minimal PNG content checks. */
public final class ProjectAssetIntegrity {
    private ProjectAssetIntegrity() {}

    public static String sha256Hex(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * Size-check before allocating: refuses files larger than {@code maxBytes}.
     * Does not read unbounded then reject.
     */
    public static byte[] readBounded(java.nio.file.Path file, int maxBytes) throws IOException {
        Objects.requireNonNull(file, "file");
        if (maxBytes <= 0) throw new IllegalArgumentException("maxBytes must be positive");
        long size = java.nio.file.Files.size(file);
        if (size > maxBytes) {
            throw new IOException("文件超过上限 " + maxBytes + " 字节: " + file);
        }
        try (var in = java.nio.file.Files.newInputStream(file)) {
            byte[] bytes = in.readNBytes(maxBytes + 1);
            if (bytes.length > maxBytes) {
                throw new IOException("文件超过上限 " + maxBytes + " 字节: " + file);
            }
            return bytes;
        }
    }

    public static void requireMatching(byte[] bytes, long expectedLength, String expectedSha256) {
        if (bytes == null) throw new IllegalArgumentException("素材字节为空");
        if (bytes.length != expectedLength) {
            throw new IllegalArgumentException("素材长度不匹配：期望 " + expectedLength + "，实际 " + bytes.length);
        }
        String actual = sha256Hex(bytes);
        if (expectedSha256 == null || !expectedSha256.equalsIgnoreCase(actual)) {
            throw new IllegalArgumentException("素材 SHA-256 不匹配");
        }
    }

    public static void validatePngOrThrow(byte[] bytes, String label) {
        if (bytes == null || bytes.length < 24) {
            throw new IllegalArgumentException("PNG 过短或为空: " + label);
        }
        if (bytes.length > ProjectAssetLimits.MAX_BINARY_FILE_BYTES) {
            throw new IllegalArgumentException("PNG 超过单文件上限 "
                    + ProjectAssetLimits.MAX_BINARY_FILE_BYTES + " 字节: " + label);
        }
        // Signature
        byte[] sig = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        for (int i = 0; i < sig.length; i++) {
            if (bytes[i] != sig[i]) throw new IllegalArgumentException("非法 PNG 签名: " + label);
        }
        // IHDR width/height at bytes 16-23 (big-endian)
        int width = readInt32(bytes, 16);
        int height = readInt32(bytes, 20);
        if (width <= 0 || height <= 0
                || width > ProjectAssetLimits.MAX_PNG_DIMENSION
                || height > ProjectAssetLimits.MAX_PNG_DIMENSION) {
            throw new IllegalArgumentException("PNG 尺寸非法或超限 (" + width + "x" + height + "): " + label);
        }
        // Soft check: refuse obvious decompress-bomb ratio (compressed tiny → claim huge dims already capped)
        long pixels = (long) width * (long) height;
        if (pixels > (long) ProjectAssetLimits.MAX_PNG_DIMENSION * ProjectAssetLimits.MAX_PNG_DIMENSION) {
            throw new IllegalArgumentException("PNG 像素总量超限: " + label);
        }
    }

    private static int readInt32(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 24)
                | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8)
                | (bytes[offset + 3] & 0xFF);
    }

    public static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** Best-effort stream skip unused — keeps API open for future ImageIO use. */
    public static void drain(ByteArrayInputStream in) throws IOException {
        in.skip(in.available());
    }

    public static String contentFingerprint(ProjectAssetKind kind, String id, String sha256) {
        return kind.name().toLowerCase(Locale.ROOT) + ":" + id + ":" + sha256;
    }
}
