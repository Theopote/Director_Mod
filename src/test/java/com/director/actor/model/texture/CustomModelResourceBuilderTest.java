package com.director.actor.model.texture;

import com.director.actor.model.BoneCuboid;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CustomModelResourceBuilderTest {
    @Test
    void buildsItemModelJsonWithElementsAndFaces() {
        CuboidFaceUvs faceUvs = new CuboidFaceUvs(
                new float[] {0, 8, 6, 15},
                new float[] {6, 8, 12, 15},
                new float[] {0, 8, 4, 15},
                new float[] {0, 8, 4, 15},
                new float[] {0, 0, 6, 4},
                new float[] {6, 0, 12, 4});
        BoneCuboid cuboid = new BoneCuboid(
                "torso",
                new Vector3f(-0.1875f, -0.75f, -0.125f),
                new Vector3f(0.375f, 0.4375f, 0.25f),
                "minecraft:white_concrete",
                "director:custom_model_piece/test",
                "0",
                faceUvs);

        GeneratedItemModel generated = CustomModelResourceBuilder.build(
                "project:robot", "test", cuboid, "0", 64, 64);
        JsonObject root = JsonParser.parseString(generated.modelJson()).getAsJsonObject();

        assertEquals("director:custom_model/project_robot/0", root.getAsJsonObject("textures").get("0").getAsString());
        assertTrue(root.getAsJsonArray("elements").size() == 1);
        JsonObject north = root.getAsJsonArray("elements").get(0).getAsJsonObject()
                .getAsJsonObject("faces").getAsJsonObject("north");
        // Atlas pixels {0,8,6,15} on 64×64 → model UV [0,16] space without V-flip.
        assertEquals(2f, north.getAsJsonArray("uv").get(1).getAsFloat(), 1.0e-4f);
        assertEquals(0f, north.getAsJsonArray("uv").get(0).getAsFloat(), 1.0e-4f);
        assertEquals(1.5f, north.getAsJsonArray("uv").get(2).getAsFloat(), 1.0e-4f);
        assertEquals(3.75f, north.getAsJsonArray("uv").get(3).getAsFloat(), 1.0e-4f);
        assertTrue(root.getAsJsonObject("display").getAsJsonObject("fixed")
                .getAsJsonArray("scale").get(0).getAsFloat() == 1f);
    }

    @Test
    void normalizeUvMapsAtlasPixelsIntoModelSpace() {
        float[] uv = CustomModelResourceBuilder.normalizeUv(new float[] {0, 8, 6, 15}, 64, 64);
        assertEquals(0f, uv[0], 1e-4f);
        assertEquals(2f, uv[1], 1e-4f);
        assertEquals(1.5f, uv[2], 1e-4f);
        assertEquals(3.75f, uv[3], 1e-4f);
    }

    @Test
    void contentKeyIsStableForSameGeometryAndTextureHash() {
        BoneCuboid cuboid = new BoneCuboid(
                "torso",
                new Vector3f(0f, 0f, 0f),
                new Vector3f(1f, 1f, 1f),
                "minecraft:white_concrete",
                "director:custom_model_piece/test",
                "0",
                CuboidFaceUvs.uniform(new float[] {0, 0, 16, 16}));
        String first = CustomModelResourceBuilder.contentKey(cuboid, 64, 64, "texture_hash");
        String second = CustomModelResourceBuilder.contentKey(cuboid, 64, 64, "texture_hash");
        assertEquals(first, second);
        assertEquals(first.substring(0, 16), CustomModelResourceBuilder.pieceKeyFromContentKey(first));
    }

    @Test
    void geometryWarningsReportClampedPixels() {
        BoneCuboid cuboid = new BoneCuboid(
                "torso",
                new Vector3f(-2f, 0f, 0f),
                new Vector3f(4f, 1f, 1f),
                "minecraft:white_concrete",
                "director:custom_model_piece/test",
                "0",
                CuboidFaceUvs.uniform(new float[] {0, 0, 16, 16}));

        var warnings = CustomModelResourceBuilder.geometryWarnings(cuboid);
        assertFalse(warnings.isEmpty());
        assertTrue(warnings.get(0).contains("torso"));
        assertTrue(warnings.get(0).contains("超出物品模型像素范围"));
    }

    @Test
    void centersModelAtItemOriginAndScalesOversizedCuboidsWithoutClamping() {
        BoneCuboid oversized = new BoneCuboid(
                "wing",
                new Vector3f(-2f, 0f, 0f),
                new Vector3f(4f, 1f, 1f),
                "minecraft:white_concrete",
                "director:custom_model_piece/wing",
                "0",
                CuboidFaceUvs.uniform(new float[] {0, 0, 16, 16}));

        assertEquals(4f / 3f, CustomModelResourceBuilder.itemDisplayScale(oversized), 1e-4f);
        GeneratedItemModel generated = CustomModelResourceBuilder.build(
                "project:dragon", "wing", oversized, "0", 64, 64);
        JsonObject element = JsonParser.parseString(generated.modelJson()).getAsJsonObject()
                .getAsJsonArray("elements").get(0).getAsJsonObject();
        var from = element.getAsJsonArray("from");
        var to = element.getAsJsonArray("to");
        // Centered at (8, 8, 8) with half-extents (24, 6, 6) → [-16, 2, 2] to [32, 14, 14]
        assertEquals(-16f, from.get(0).getAsFloat(), 1e-4f);
        assertEquals(2f, from.get(1).getAsFloat(), 1e-4f);
        assertEquals(2f, from.get(2).getAsFloat(), 1e-4f);
        assertEquals(32f, to.get(0).getAsFloat(), 1e-4f);
        assertEquals(14f, to.get(1).getAsFloat(), 1e-4f);
        assertEquals(14f, to.get(2).getAsFloat(), 1e-4f);
    }

    @Test
    void writesFaceRotationIntoItemModelJsonAndContentKey() {
        CuboidFaceUvs plain = new CuboidFaceUvs(
                new float[] {0, 0, 8, 8}, null, null, null, null, null);
        CuboidFaceUvs rotated = new CuboidFaceUvs(
                new float[] {0, 0, 8, 8}, null, null, null, null, null,
                new int[] {90, 0, 0, 0, 0, 0});
        BoneCuboid cPlain = new BoneCuboid("b", new Vector3f(), new Vector3f(1), "minecraft:stone", "director:p/1", "0", plain);
        BoneCuboid cRot = new BoneCuboid("b", new Vector3f(), new Vector3f(1), "minecraft:stone", "director:p/2", "0", rotated);

        assertFalse(CustomModelResourceBuilder.contentKey(cPlain, 64, 64, "h")
                .equals(CustomModelResourceBuilder.contentKey(cRot, 64, 64, "h")));
        GeneratedItemModel generated = CustomModelResourceBuilder.build("m", "p", cRot, "0", 64, 64);
        JsonObject north = JsonParser.parseString(generated.modelJson()).getAsJsonObject()
                .getAsJsonArray("elements").get(0).getAsJsonObject()
                .getAsJsonObject("faces").getAsJsonObject("north");
        assertEquals(90, north.get("rotation").getAsInt());
    }
}
