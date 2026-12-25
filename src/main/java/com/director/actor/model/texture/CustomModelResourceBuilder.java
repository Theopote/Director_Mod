package com.director.actor.model.texture;

import com.director.actor.model.BoneCuboid;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.util.Identifier;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/** Builds Minecraft item model JSON for a single textured {@link BoneCuboid}. */
public final class CustomModelResourceBuilder {
    private static final Logger LOGGER = LoggerFactory.getLogger(CustomModelResourceBuilder.class);
    private static final float PIXELS_PER_BLOCK = 16f;
    private static final float MIN_PIXEL = -16f;
    private static final float MAX_PIXEL = 32f;
    private static final float MAX_SPAN_PIXELS = MAX_PIXEL - MIN_PIXEL; // 48 pixels (3 blocks)
    private static final float MODEL_CENTER_PIXEL = 8f;

    private CustomModelResourceBuilder() {}

    /**
     * Uniform scale factor applied to the {@code ItemDisplayEntity} when a cuboid exceeds
     * Minecraft's 48-pixel (3-block) item model span. Models <= 3 blocks use scale 1.0.
     */
    public static float itemDisplayScale(BoneCuboid cuboid) {
        if (cuboid == null) return 1.0f;
        float maxExtentPx = Math.max(cuboid.size().x, Math.max(cuboid.size().y, cuboid.size().z)) * PIXELS_PER_BLOCK;
        return maxExtentPx > MAX_SPAN_PIXELS ? (maxExtentPx / MAX_SPAN_PIXELS) : 1.0f;
    }

    public static GeneratedItemModel build(
            String modelId,
            String pieceKey,
            BoneCuboid cuboid,
            String textureKey,
            int atlasWidth,
            int atlasHeight) {
        if (!cuboid.usesCustomTexture()) {
            throw new IllegalArgumentException("Cuboid does not define a custom texture");
        }
        String safeModelId = sanitizePath(modelId);
        String safeTextureKey = sanitizePath(textureKey);
        String safePieceKey = sanitizePath(pieceKey);
        String texturePath = "custom_model/" + safeModelId + "/" + safeTextureKey;
        String modelPath = "custom_model_piece/" + safePieceKey;
        Identifier textureId = Identifier.of("director", texturePath);
        Identifier itemModelId = Identifier.of("director", modelPath);
        for (String warning : geometryWarnings(cuboid)) {
            LOGGER.warn("[CustomModelResourceBuilder] {}", warning);
        }
        String json = buildModelJson(cuboid, texturePath, atlasWidth, atlasHeight);
        return new GeneratedItemModel(itemModelId, textureId, json);
    }

    /** Returns warnings for cuboid geometry that must be clamped into Minecraft item model bounds. */
    public static List<String> geometryWarnings(BoneCuboid cuboid) {
        if (cuboid == null) {
            return List.of();
        }
        List<String> warnings = new ArrayList<>();
        Vector3f from = toPixelCorner(cuboid.offset(), cuboid.size(), false);
        Vector3f to = toPixelCorner(cuboid.offset(), cuboid.size(), true);
        recordCornerClamp(warnings, cuboid.boneId(), "from", from);
        recordCornerClamp(warnings, cuboid.boneId(), "to", to);
        return Collections.unmodifiableList(warnings);
    }

    public static String contentKey(
            BoneCuboid cuboid, int atlasWidth, int atlasHeight, String textureContentHash) {
        CuboidFaceUvs faces = cuboid.faceUvs();
        String rotations = faces != null && faces.hasAnyRotation()
                ? faces.rotation(0) + "," + faces.rotation(1) + "," + faces.rotation(2) + ","
                  + faces.rotation(3) + "," + faces.rotation(4) + "," + faces.rotation(5)
                : "-";
        String payload = "v2|" + vector(cuboid.size()) + "|"
                + face(faces == null ? null : faces.north()) + "|"
                + face(faces == null ? null : faces.south()) + "|"
                + face(faces == null ? null : faces.east()) + "|"
                + face(faces == null ? null : faces.west()) + "|"
                + face(faces == null ? null : faces.up()) + "|"
                + face(faces == null ? null : faces.down()) + "|"
                + rotations + "|"
                + atlasWidth + "|" + atlasHeight + "|" + textureContentHash;
        return sha256(payload);
    }

    public static String pieceKeyFromContentKey(String contentKey) {
        return contentKey.substring(0, 16);
    }

    static String buildModelJson(BoneCuboid cuboid, String texturePath, int atlasWidth, int atlasHeight) {
        JsonObject root = new JsonObject();
        JsonObject textures = new JsonObject();
        textures.addProperty("particle", "director:" + texturePath);
        textures.addProperty("0", "director:" + texturePath);
        root.add("textures", textures);

        // Center the cuboid at Minecraft item-model origin (8, 8, 8) and scale down only if span > 48px.
        // CustomModelPreviewRenderer compensates the bone-local center offset and itemDisplayScale().
        float modelScale = itemDisplayScale(cuboid);
        float halfX = (cuboid.size().x * PIXELS_PER_BLOCK) / (2f * modelScale);
        float halfY = (cuboid.size().y * PIXELS_PER_BLOCK) / (2f * modelScale);
        float halfZ = (cuboid.size().z * PIXELS_PER_BLOCK) / (2f * modelScale);
        Vector3f fromPx = new Vector3f(MODEL_CENTER_PIXEL - halfX, MODEL_CENTER_PIXEL - halfY, MODEL_CENTER_PIXEL - halfZ);
        Vector3f toPx = new Vector3f(MODEL_CENTER_PIXEL + halfX, MODEL_CENTER_PIXEL + halfY, MODEL_CENTER_PIXEL + halfZ);

        JsonObject element = new JsonObject();
        element.add("from", pixelArray(fromPx));
        element.add("to", pixelArray(toPx));

        CuboidFaceUvs uvs = cuboid.faceUvs();
        JsonObject faces = new JsonObject();
        addFace(faces, "north", uvs == null ? null : uvs.north(), uvs == null ? 0 : uvs.rotation(CuboidFaceUvs.FACE_NORTH), atlasWidth, atlasHeight);
        addFace(faces, "south", uvs == null ? null : uvs.south(), uvs == null ? 0 : uvs.rotation(CuboidFaceUvs.FACE_SOUTH), atlasWidth, atlasHeight);
        addFace(faces, "east", uvs == null ? null : uvs.east(), uvs == null ? 0 : uvs.rotation(CuboidFaceUvs.FACE_EAST), atlasWidth, atlasHeight);
        addFace(faces, "west", uvs == null ? null : uvs.west(), uvs == null ? 0 : uvs.rotation(CuboidFaceUvs.FACE_WEST), atlasWidth, atlasHeight);
        addFace(faces, "up", uvs == null ? null : uvs.up(), uvs == null ? 0 : uvs.rotation(CuboidFaceUvs.FACE_UP), atlasWidth, atlasHeight);
        addFace(faces, "down", uvs == null ? null : uvs.down(), uvs == null ? 0 : uvs.rotation(CuboidFaceUvs.FACE_DOWN), atlasWidth, atlasHeight);
        element.add("faces", faces);

        JsonArray elements = new JsonArray();
        elements.add(element);
        root.add("elements", elements);

        // Override FIXED's default 0.5 scale so ItemDisplay matches bone-local block units.
        JsonObject fixed = new JsonObject();
        fixed.add("rotation", jsonFloats(0f, 0f, 0f));
        fixed.add("translation", jsonFloats(0f, 0f, 0f));
        fixed.add("scale", jsonFloats(1f, 1f, 1f));
        JsonObject display = new JsonObject();
        display.add("fixed", fixed);
        root.add("display", display);
        return root.toString();
    }

    private static void addFace(JsonObject faces, String name, float[] uv, int rotation, int atlasWidth, int atlasHeight) {
        if (uv == null || uv.length < 4) {
            return;
        }
        JsonObject face = new JsonObject();
        face.add("uv", uvArray(normalizeUv(uv, atlasWidth, atlasHeight)));
        face.addProperty("texture", "#0");
        if (rotation == 90 || rotation == 180 || rotation == 270) {
            face.addProperty("rotation", rotation);
        }
        faces.add(name, face);
    }

    /**
     * Blockbench and Minecraft item/block model UVs both use top-left origin with V downward.
     * BB stores atlas pixels; model JSON expects the texture mapped into [0, 16] on each axis.
     */
    static float[] normalizeUv(float[] uv, int atlasWidth, int atlasHeight) {
        if (atlasWidth <= 0 || atlasHeight <= 0) {
            return uv;
        }
        float sx = PIXELS_PER_BLOCK / atlasWidth;
        float sy = PIXELS_PER_BLOCK / atlasHeight;
        return new float[] {
                uv[0] * sx,
                uv[1] * sy,
                uv[2] * sx,
                uv[3] * sy
        };
    }

    private static JsonArray jsonFloats(float x, float y, float z) {
        JsonArray array = new JsonArray();
        array.add(x);
        array.add(y);
        array.add(z);
        return array;
    }

    private static JsonArray pixelArray(Vector3f vector) {
        JsonArray array = new JsonArray();
        array.add(clampPixel(vector.x));
        array.add(clampPixel(vector.y));
        array.add(clampPixel(vector.z));
        return array;
    }

    private static JsonArray uvArray(float[] uv) {
        JsonArray array = new JsonArray();
        array.add(uv[0]);
        array.add(uv[1]);
        array.add(uv[2]);
        array.add(uv[3]);
        return array;
    }

    private static float clampPixel(float value) {
        return Math.clamp(value, MIN_PIXEL, MAX_PIXEL);
    }

    private static void recordCornerClamp(List<String> warnings, String boneId, String corner, Vector3f vector) {
        recordAxisClamp(warnings, boneId, corner + ".x", vector.x);
        recordAxisClamp(warnings, boneId, corner + ".y", vector.y);
        recordAxisClamp(warnings, boneId, corner + ".z", vector.z);
    }

    private static void recordAxisClamp(List<String> warnings, String boneId, String axis, float value) {
        float clamped = clampPixel(value);
        if (Float.compare(clamped, value) != 0) {
            warnings.add(String.format(
                    Locale.ROOT,
                    "bone \"%s\" %s=%.3f 超出物品模型像素范围 [%.0f, %.0f]，已钳制为 %.3f",
                    boneId,
                    axis,
                    value,
                    MIN_PIXEL,
                    MAX_PIXEL,
                    clamped));
        }
    }

    private static Vector3f toPixelCorner(Vector3f offset, Vector3f size, boolean end) {
        if (!end) {
            return new Vector3f(
                    offset.x * PIXELS_PER_BLOCK,
                    offset.y * PIXELS_PER_BLOCK,
                    offset.z * PIXELS_PER_BLOCK);
        }
        return new Vector3f(
                (offset.x + size.x) * PIXELS_PER_BLOCK,
                (offset.y + size.y) * PIXELS_PER_BLOCK,
                (offset.z + size.z) * PIXELS_PER_BLOCK);
    }

    private static String vector(Vector3f vector) {
        return String.format(Locale.ROOT, "%.5f,%.5f,%.5f", vector.x, vector.y, vector.z);
    }

    private static String face(float[] uv) {
        if (uv == null || uv.length < 4) {
            return "-";
        }
        return String.format(Locale.ROOT, "%.3f,%.3f,%.3f,%.3f", uv[0], uv[1], uv[2], uv[3]);
    }

    private static String sanitizePath(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_\\-/]", "_");
    }

    private static String sha256(String payload) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
