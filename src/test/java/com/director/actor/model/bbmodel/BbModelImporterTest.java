package com.director.actor.model.bbmodel;

import com.director.actor.model.BoneCuboid;
import com.director.actor.rig.skeleton.BoneDefinition;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BbModelImporterTest {
    @TempDir Path tempDir;

    private static final String MINIMAL = """
            {
              "meta": { "format_version": "4.5", "model_format": "free" },
              "resolution": { "width": 64, "height": 64 },
              "elements": [
                {
                  "uuid": "e1",
                  "name": "torso_box",
                  "from": [-3, 0, -2],
                  "to": [3, 7, 2],
                  "origin": [0, 0, 0]
                },
                {
                  "uuid": "e2",
                  "name": "head_box",
                  "from": [-2, 0, -2],
                  "to": [2, 4, 2],
                  "origin": [0, 0, 0],
                  "rotation": [0, 45, 0]
                }
              ],
              "outliner": [
                {
                  "name": "root",
                  "uuid": "b0",
                  "origin": [0, 0, 0],
                  "children": [
                    {
                      "name": "torso",
                      "uuid": "b1",
                      "origin": [0, 12, 0],
                      "children": [
                        "e1",
                        {
                          "name": "head",
                          "uuid": "b2",
                          "origin": [0, 19, 0],
                          "children": ["e2"]
                        }
                      ]
                    }
                  ]
                }
              ]
            }
            """;

    private static final String MULTI_ROOT = """
            {
              "elements": [
                { "uuid": "e1", "name": "a", "from": [0, 0, 0], "to": [16, 16, 16] },
                { "uuid": "e2", "name": "b", "from": [0, 0, 0], "to": [16, 16, 16] }
              ],
              "outliner": [
                {
                  "name": "left",
                  "uuid": "b1",
                  "origin": [-8, 8, 0],
                  "children": ["e1"]
                },
                {
                  "name": "right",
                  "uuid": "b2",
                  "origin": [8, 8, 0],
                  "children": ["e2"]
                }
              ]
            }
            """;

    private static final String DUPLICATE_BONES = """
            {
              "elements": [
                { "uuid": "e1", "name": "a", "from": [0, 0, 0], "to": [16, 16, 16] },
                { "uuid": "e2", "name": "b", "from": [0, 0, 0], "to": [16, 16, 16] }
              ],
              "outliner": [
                {
                  "name": "Root",
                  "uuid": "b0",
                  "origin": [0, 0, 0],
                  "children": [
                    { "name": "Arm", "uuid": "b1", "origin": [0, 8, 0], "children": ["e1"] },
                    { "name": "Arm", "uuid": "b2", "origin": [0, 16, 0], "children": ["e2"] }
                  ]
                }
              ]
            }
            """;

    private static final String INVALID_CUBOID = """
            {
              "elements": [
                { "uuid": "e1", "name": "good", "from": [0, 0, 0], "to": [16, 16, 16] },
                { "uuid": "e2", "name": "bad", "from": [0, 0, 0], "to": [0, 16, 16] }
              ],
              "outliner": [
                {
                  "name": "root",
                  "uuid": "b0",
                  "origin": [0, 0, 0],
                  "children": ["e1", "e2"]
                }
              ]
            }
            """;

    @Test
    void convertsMinimalModel() throws Exception {
        Path file = writeModel("minimal.bbmodel", MINIMAL);
        BbModelImportResult result = BbModelImporter.importFile(
                file, "test:rig", "test:model", "minecraft:white_concrete");

        assertEquals("test:rig", result.rig().id());
        assertEquals("test:model", result.model().id());
        assertEquals("test:rig", result.model().rigId());
        assertEquals(3, result.rig().boneCount());
        assertEquals(2, result.model().cuboids().size());

        BoneDefinition root = result.rig().bone(0);
        BoneDefinition torso = result.rig().bone(1);
        BoneDefinition head = result.rig().bone(2);
        assertEquals("root", root.id());
        assertEquals(-1, root.parentIndex());
        assertEquals("torso", torso.id());
        assertEquals(0, torso.parentIndex());
        assertEquals("head", head.id());
        assertEquals(1, head.parentIndex());

        assertVector3f(new Vector3f(0f, 0.75f, 0f), torso.restLocal().translation());
        assertVector3f(new Vector3f(0f, 0.4375f, 0f), head.restLocal().translation());

        BoneCuboid torsoCuboid = findCuboid(result.model().cuboids(), "torso");
        assertVector3f(new Vector3f(-0.1875f, -0.75f, -0.125f), torsoCuboid.offset());
        assertVector3f(new Vector3f(0.375f, 0.4375f, 0.25f), torsoCuboid.size());
        assertEquals("minecraft:white_concrete", torsoCuboid.blockStateId());

        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("cuboid 自身旋转")));
    }

    @Test
    void insertsSyntheticRootForMultipleTopLevelGroups() throws Exception {
        Path file = writeModel("multi_root.bbmodel", MULTI_ROOT);
        BbModelImportResult result = BbModelImporter.importFile(
                file, "test:rig", "test:model", "minecraft:white_concrete");

        assertEquals(3, result.rig().boneCount());
        assertEquals("root", result.rig().bone(0).id());
        assertEquals(-1, result.rig().bone(0).parentIndex());
        assertEquals("left", result.rig().bone(1).id());
        assertEquals("right", result.rig().bone(2).id());
        assertEquals(0, result.rig().bone(1).parentIndex());
        assertEquals(0, result.rig().bone(2).parentIndex());
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("合成 root")));
    }

    @Test
    void renamesDuplicateBoneIds() throws Exception {
        Path file = writeModel("duplicate_bones.bbmodel", DUPLICATE_BONES);
        BbModelImportResult result = BbModelImporter.importFile(
                file, "test:rig", "test:model", "minecraft:white_concrete");

        assertEquals("arm", result.rig().bone(1).id());
        assertEquals("arm_2", result.rig().bone(2).id());
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("Arm") && w.contains("arm_2")));
    }

    @Test
    void parsesFaceUvsAndAssignsItemModelId() throws Exception {
        String textured = """
                {
                  "resolution": { "width": 64, "height": 64 },
                  "elements": [
                    {
                      "uuid": "e1",
                      "name": "torso_box",
                      "from": [-3, 0, -2],
                      "to": [3, 7, 2],
                      "faces": {
                        "north": { "uv": [0, 8, 6, 15], "texture": 0 },
                        "south": { "uv": [6, 8, 12, 15], "texture": 0 }
                      }
                    }
                  ],
                  "textures": [
                    { "id": "0", "name": "skin.png", "source": "data:image/png;base64,iVBORw0KGgo=" }
                  ],
                  "outliner": [
                    {
                      "name": "root",
                      "uuid": "b0",
                      "origin": [0, 0, 0],
                      "children": ["e1"]
                    }
                  ]
                }
                """;
        Path file = writeModel("textured.bbmodel", textured);
        BbModelImportResult result = BbModelImporter.importFile(
                file, "test:rig", "test:model", "minecraft:white_concrete");

        BoneCuboid cuboid = result.model().cuboids().getFirst();
        assertTrue(cuboid.usesCustomTexture());
        assertEquals("0", cuboid.textureId());
        assertTrue(cuboid.itemModelId().startsWith("director:custom_model_piece/"));
        assertEquals(64, result.textureAtlasWidth());
    }

    @Test
    void ignoresInvalidFaceTextureIndexAsUntextured() throws Exception {
        String json = """
                {
                  "resolution": { "width": 16, "height": 16 },
                  "elements": [
                    {
                      "uuid": "e1",
                      "name": "blank",
                      "from": [0, 0, 0],
                      "to": [8, 8, 8],
                      "faces": {
                        "north": { "uv": [0, 0, 8, 8], "texture": -1 }
                      }
                    }
                  ],
                  "textures": [
                    { "id": "0", "name": "skin.png", "source": "data:image/png;base64,iVBORw0KGgo=" }
                  ],
                  "outliner": [
                    { "name": "root", "uuid": "b0", "origin": [0, 0, 0], "children": ["e1"] }
                  ]
                }
                """;
        BbModelImportResult result = BbModelImporter.importFile(
                writeModel("no_tex.bbmodel", json), "test:rig", "test:model", "minecraft:stone");
        BoneCuboid cuboid = result.model().cuboids().getFirst();
        assertTrue(!cuboid.usesCustomTexture());
    }

    @Test
    void skipsInvalidCuboidsWithWarning() throws Exception {
        Path file = writeModel("invalid_cuboid.bbmodel", INVALID_CUBOID);
        BbModelImportResult result = BbModelImporter.importFile(
                file, "test:rig", "test:model", "minecraft:white_concrete");

        assertEquals(1, result.model().cuboids().size());
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("无效 cuboid")));
    }

    @Test
    void importsBedrockBoxUvAndInflateAndFaceRotation() throws Exception {
        String bedrock = """
                {
                  "meta": { "format_version": "4.10", "model_format": "bedrock", "box_uv": true },
                  "resolution": { "width": 64, "height": 64 },
                  "elements": [
                    {
                      "uuid": "e1",
                      "name": "head",
                      "from": [-4, 0, -4],
                      "to": [4, 8, 4],
                      "inflate": 0.5,
                      "uv_offset": [0, 0]
                    },
                    {
                      "uuid": "e2",
                      "name": "badge",
                      "from": [-2, 0, -2],
                      "to": [2, 4, 2],
                      "box_uv": false,
                      "faces": {
                        "north": { "uv": [0, 0, 4, 4], "texture": 0, "rotation": 90 }
                      }
                    }
                  ],
                  "textures": [
                    { "id": "0", "name": "mob.png", "uv_width": 128, "uv_height": 64, "source": "data:image/png;base64,iVBORw0KGgo=" }
                  ],
                  "outliner": [
                    { "name": "root", "uuid": "b0", "origin": [0, 0, 0], "children": ["e1", "e2"] }
                  ]
                }
                """;
        BbModelImportResult result = BbModelImporter.importFile(
                writeModel("bedrock.bbmodel", bedrock), "test:bedrock_rig", "test:bedrock_model", "minecraft:white_concrete");

        assertEquals(2, result.model().cuboids().size());
        BoneCuboid head = result.model().cuboids().get(0);
        assertTrue(head.usesCustomTexture());
        assertEquals("0", head.textureId());
        // Inflate 0.5px on each side expands 8px box to 9px (0.5625 blocks) and shifts offset by -0.5px (-0.28125).
        assertVector3f(new Vector3f(-0.28125f, -0.03125f, -0.28125f), head.offset());
        assertVector3f(new Vector3f(0.5625f, 0.5625f, 0.5625f), head.size());
        assertEquals(8f, head.faceUvs().north()[0], 1e-4f);
        assertEquals(8f, head.faceUvs().north()[1], 1e-4f);
        assertEquals(16f, head.faceUvs().north()[2], 1e-4f);
        assertEquals(16f, head.faceUvs().north()[3], 1e-4f);

        BoneCuboid badge = result.model().cuboids().get(1);
        assertTrue(badge.usesCustomTexture());
        assertEquals(90, badge.faceUvs().rotation(com.director.actor.model.texture.CuboidFaceUvs.FACE_NORTH));
    }

    @Test
    void rejectsNonPngTextureAndWarnsExternalTexture() throws Exception {
        String json = """
                {
                  "resolution": { "width": 16, "height": 16 },
                  "elements": [
                    { "uuid": "e1", "name": "box", "from": [0, 0, 0], "to": [8, 8, 8] }
                  ],
                  "textures": [
                    { "id": "ext", "name": "external.png", "path": "C:/textures/external.png" },
                    { "id": "bad", "name": "not_png.png", "source": "data:image/png;base64,SGVsbG8gV29ybGQ=" }
                  ],
                  "outliner": [
                    { "name": "root", "uuid": "b0", "origin": [0, 0, 0], "children": ["e1"] }
                  ]
                }
                """;
        com.director.util.WorldIdentifier.overrideWorldSavePathForTesting(tempDir);
        try {
            BbModelImportResult result = BbModelImporter.importFile(
                    writeModel("bad_tex.bbmodel", json), "test:bad_rig", "test:bad_model", "minecraft:stone");
            assertTrue(result.extractedTextures().isEmpty());
            assertTrue(result.warnings().stream().anyMatch(w -> w.contains("未嵌入")));
            assertTrue(result.warnings().stream().anyMatch(w -> w.contains("不是有效的 PNG")));
        } finally {
            com.director.util.WorldIdentifier.overrideWorldSavePathForTesting(null);
        }
    }

    private Path writeModel(String name, String json) throws Exception {
        return Files.writeString(tempDir.resolve(name), json);
    }

    private static BoneCuboid findCuboid(List<BoneCuboid> cuboids, String boneId) {
        return cuboids.stream()
                .filter(c -> c.boneId().equals(boneId))
                .findFirst()
                .orElseThrow();
    }

    private static void assertVector3f(Vector3f expected, Vector3f actual) {
        assertEquals(expected.x, actual.x, 1.0e-4f);
        assertEquals(expected.y, actual.y, 1.0e-4f);
        assertEquals(expected.z, actual.z, 1.0e-4f);
    }
}
