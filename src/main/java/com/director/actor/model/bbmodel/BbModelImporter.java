package com.director.actor.model.bbmodel;

import com.director.actor.model.BoneCuboid;
import com.director.actor.model.CustomModelDefinition;
import com.director.actor.model.texture.CuboidFaceUvs;
import com.director.actor.model.texture.CustomModelItemModelResolver;
import com.director.actor.model.texture.CustomModelResourceCache;
import com.director.actor.rig.skeleton.BoneCapabilities;
import com.director.actor.rig.skeleton.BoneDefinition;
import com.director.actor.rig.skeleton.BoneTransform;
import com.director.actor.rig.skeleton.RigDefinition;
import com.director.util.WorldIdentifier;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Converts parsed Blockbench .bbmodel data into Director rig + custom model definitions. */
public final class BbModelImporter {
    private static final Logger LOGGER = LoggerFactory.getLogger(BbModelImporter.class);
    private static final float PIXELS_PER_BLOCK = 16f;
    /** Tune after calibrating against a known Blockbench export. */
    private static final boolean MIRROR_X = false;
    private static final int BONE_COUNT_WARN_THRESHOLD = 64;
    private static final float[] ZERO_ORIGIN = {0f, 0f, 0f};
    private static final Pattern BONE_ID_SANITIZER = Pattern.compile("[^a-z0-9_]");
    private static final String DATA_URL_PREFIX = "data:image/png;base64,";

    private BbModelImporter() {}

    /**
     * @param file                .bbmodel file path
     * @param rigId               generated {@link RigDefinition} id
     * @param modelId             generated {@link CustomModelDefinition} id
     * @param defaultBlockStateId placeholder block for every cuboid until the texture pipeline is wired
     */
    public static BbModelImportResult importFile(
            Path file, String rigId, String modelId, String defaultBlockStateId) throws IOException {
        if (rigId == null || rigId.isBlank()) {
            throw new BbModelImportException("骨架 id 不能为空");
        }
        if (modelId == null || modelId.isBlank()) {
            throw new BbModelImportException("模型 id 不能为空");
        }
        if (defaultBlockStateId == null || defaultBlockStateId.isBlank()) {
            throw new BbModelImportException("占位方块 id 不能为空");
        }

        BbModelFile bbModel = BbModelParser.parse(file);
        CustomModelResourceCache.getInstance().loadForCurrentWorld();
        List<String> warnings = new ArrayList<>();
        warnUnsupportedModelFormat(bbModel, warnings);

        Map<String, BbModelFile.Element> elementsByUuid = indexElements(bbModel.elements, warnings);
        OutlinerLayout layout = analyzeOutliner(bbModel.outliner, bbModel.topLevelElementRefs, elementsByUuid.keySet(), warnings);

        Map<String, String> boneRenameMap = new LinkedHashMap<>();
        Set<String> usedBoneIds = new HashSet<>();
        List<BoneDefinition> bones = new ArrayList<>();
        Map<String, String> elementToBone = new HashMap<>();
        Map<String, float[]> boneOrigins = new HashMap<>();

        if (layout.syntheticRoot()) {
            String rootId = allocateBoneId("root", usedBoneIds, boneRenameMap);
            bones.add(rootBone(rootId));
            boneOrigins.put(rootId, ZERO_ORIGIN);
            int rootIndex = 0;
            for (BbModelFile.OutlinerGroup group : layout.groups()) {
                walkGroup(group, rootIndex, ZERO_ORIGIN, bones, elementToBone, boneOrigins, usedBoneIds, boneRenameMap, warnings);
            }
            for (String elementUuid : layout.unparentedTopLevelElements()) {
                elementToBone.put(elementUuid, rootId);
            }
        } else if (layout.groups().size() == 1) {
            walkGroup(layout.groups().getFirst(), -1, ZERO_ORIGIN, bones, elementToBone, boneOrigins, usedBoneIds, boneRenameMap, warnings);
        } else {
            throw new BbModelImportException("bbmodel 文件校验失败：outliner 未定义任何骨骼");
        }

        assignUnreferencedElements(elementsByUuid.keySet(), elementToBone, bones, warnings);

        if (bones.isEmpty()) {
            throw new BbModelImportException("bbmodel 文件校验失败：未解析到任何骨骼");
        }
        appendBoneRenameWarnings(boneRenameMap, warnings);
        if (bones.size() > BONE_COUNT_WARN_THRESHOLD) {
            warnings.add("骨骼较多（" + bones.size() + " 根），可能影响预览性能");
        }

        String displayName = deriveDisplayName(file);
        RigDefinition rig = new RigDefinition(rigId, displayName, bones);
        int atlasWidth = bbModel.resolution == null ? 64 : Math.max(1, bbModel.resolution.width);
        int atlasHeight = bbModel.resolution == null ? 64 : Math.max(1, bbModel.resolution.height);
        boolean modelBoxUv = bbModel.meta != null && Boolean.TRUE.equals(bbModel.meta.box_uv);
        TextureExtraction extractedTextures = extractTextures(bbModel.textures, modelId, warnings);
        try {
            List<BoneCuboid> cuboids = buildCuboids(
                    elementsByUuid,
                    elementToBone,
                    boneOrigins,
                    defaultBlockStateId,
                    modelId,
                    bbModel.textures,
                    extractedTextures.byKey(),
                    atlasWidth,
                    atlasHeight,
                    modelBoxUv,
                    warnings);
            CustomModelDefinition model = new CustomModelDefinition(modelId, displayName, rigId, cuboids);

            return new BbModelImportResult(
                    rig,
                    model,
                    List.copyOf(warnings),
                    Map.copyOf(extractedTextures.byKey()),
                    Map.copyOf(extractedTextures.priorBytes()),
                    atlasWidth,
                    atlasHeight);
        } catch (RuntimeException failure) {
            // Restore prior bytes for overwritten paths; delete only files this import created.
            rollbackTextureWrites(extractedTextures.written(), extractedTextures.priorBytes());
            throw failure;
        }
    }

    /**
     * Paths written during extract plus import-time prior snapshots.
     * {@code priorBytes} only records content that existed <em>before</em> this batch first touched
     * a path — never content produced earlier in the same batch.
     */
    record TextureExtraction(Map<String, Path> byKey, List<Path> written, Map<Path, byte[]> priorBytes) {
        static final TextureExtraction EMPTY = new TextureExtraction(Map.of(), List.of(), Map.of());
    }

    private record OutlinerLayout(
            boolean syntheticRoot,
            List<BbModelFile.OutlinerGroup> groups,
            List<String> unparentedTopLevelElements
    ) {}

    private static OutlinerLayout analyzeOutliner(
            List<BbModelFile.OutlinerGroup> outliner,
            List<String> topLevelElementRefs,
            Set<String> elementUuids,
            List<String> warnings) throws BbModelImportException {
        List<BbModelFile.OutlinerGroup> groups = outliner == null ? List.of() : outliner;
        List<String> topRefs = topLevelElementRefs == null ? List.of() : topLevelElementRefs;
        int topLevelNodeCount = groups.size() + topRefs.size();

        if (topLevelNodeCount == 0) {
            if (elementUuids.isEmpty()) {
                throw new BbModelImportException("bbmodel 文件校验失败：outliner 为空且没有 elements");
            }
            warnings.add("outliner 为空，已创建合成 root 骨骼承载所有元素");
            return new OutlinerLayout(true, List.of(), List.copyOf(elementUuids));
        }

        if (topLevelNodeCount > 1 || !topRefs.isEmpty()) {
            if (topLevelNodeCount > 1) {
                warnings.add("outliner 顶层有 " + topLevelNodeCount + " 个节点，已插入合成 root 骨骼");
            } else {
                warnings.add("outliner 顶层包含未分组的 element，已插入合成 root 骨骼");
            }
            return new OutlinerLayout(true, List.copyOf(groups), List.copyOf(topRefs));
        }
        return new OutlinerLayout(false, List.copyOf(groups), List.of());
    }

    private static Map<String, BbModelFile.Element> indexElements(List<BbModelFile.Element> elements, List<String> warnings) {
        Map<String, BbModelFile.Element> indexed = new LinkedHashMap<>();
        if (elements == null) {
            return indexed;
        }
        for (BbModelFile.Element element : elements) {
            if (element == null || element.uuid == null || element.uuid.isBlank()) {
                warnings.add("跳过缺少 uuid 的 element");
                continue;
            }
            if (element.type != null && !element.type.isBlank() && !"cube".equalsIgnoreCase(element.type)) {
                warnings.add("跳过不支持的 element 类型 \"" + element.type + "\"（仅支持 cube）");
                continue;
            }
            indexed.put(element.uuid, element);
        }
        return indexed;
    }

    private static BoneDefinition rootBone(String rootId) {
        return new BoneDefinition(
                rootId,
                rootId,
                -1,
                BoneTransform.identity(),
                BoneCapabilities.full());
    }

    private static void walkGroup(
            BbModelFile.OutlinerGroup group,
            int parentIndex,
            float[] parentOrigin,
            List<BoneDefinition> bones,
            Map<String, String> elementToBone,
            Map<String, float[]> boneOrigins,
            Set<String> usedBoneIds,
            Map<String, String> boneRenameMap,
            List<String> warnings) {
        String rawName = group.name == null || group.name.isBlank() ? "bone" : group.name;
        String boneId = allocateBoneId(rawName, usedBoneIds, boneRenameMap);
        float[] origin = group.origin != null ? group.origin : ZERO_ORIGIN;
        float[] rotation = group.rotation != null ? group.rotation : ZERO_ORIGIN;

        Vector3f localTranslation = localTranslation(origin, parentOrigin, parentIndex);
        Quaternionf localRotation = eulerDegreesToQuaternion(rotation);
        BoneCapabilities capabilities = parentIndex == -1 ? BoneCapabilities.full() : BoneCapabilities.rotationAndScale();

        int boneIndex = bones.size();
        bones.add(new BoneDefinition(
                boneId,
                rawName,
                parentIndex,
                new BoneTransform(localTranslation, localRotation, new Vector3f(1f, 1f, 1f)),
                capabilities));
        boneOrigins.put(boneId, origin);

        if (group.children != null) {
            for (BbModelFile.OutlinerChild child : group.children) {
                switch (child) {
                    case BbModelFile.OutlinerElementRef(String elementUuid) -> elementToBone.put(elementUuid, boneId);
                    case BbModelFile.OutlinerGroupChild(BbModelFile.OutlinerGroup nested) ->
                            walkGroup(nested, boneIndex, origin, bones, elementToBone, boneOrigins, usedBoneIds, boneRenameMap, warnings);
                }
            }
        }
    }

    private static void assignUnreferencedElements(
            Set<String> allElementUuids,
            Map<String, String> elementToBone,
            List<BoneDefinition> bones,
            List<String> warnings) {
        Set<String> unreferenced = new HashSet<>(allElementUuids);
        unreferenced.removeAll(elementToBone.keySet());
        if (unreferenced.isEmpty()) {
            return;
        }

        String rootBoneId = bones.getFirst().id();
        for (String elementUuid : unreferenced) {
            elementToBone.put(elementUuid, rootBoneId);
        }
        warnings.add("有 " + unreferenced.size() + " 个 element 未出现在 outliner 中，已挂到骨骼 \"" + rootBoneId + "\"");
    }

    private static List<BoneCuboid> buildCuboids(
            Map<String, BbModelFile.Element> elementsByUuid,
            Map<String, String> elementToBone,
            Map<String, float[]> boneOrigins,
            String defaultBlockStateId,
            String modelId,
            List<BbModelFile.Texture> textures,
            Map<String, Path> extractedTextures,
            int atlasWidth,
            int atlasHeight,
            boolean modelBoxUv,
            List<String> warnings) {
        List<BoneCuboid> cuboids = new ArrayList<>();
        int ignoredRotations = 0;
        int invalidGeometry = 0;

        for (Map.Entry<String, String> entry : elementToBone.entrySet()) {
            BbModelFile.Element element = elementsByUuid.get(entry.getKey());
            if (element == null) {
                warnings.add("outliner 引用了不存在的 element uuid: " + entry.getKey());
                continue;
            }
            if (hasNonZeroRotation(element.rotation)) {
                ignoredRotations++;
            }

            float[] from = element.from;
            float[] to = element.to;
            if (from == null || to == null || from.length < 3 || to.length < 3) {
                invalidGeometry++;
                continue;
            }

            float inflate = (element.inflate != null && Float.isFinite(element.inflate)) ? element.inflate : 0f;
            float fx = from[0] - inflate;
            float fy = from[1] - inflate;
            float fz = from[2] - inflate;
            float tx = to[0] + inflate;
            float ty = to[1] + inflate;
            float tz = to[2] + inflate;

            Vector3f size = new Vector3f(
                    (tx - fx) / PIXELS_PER_BLOCK,
                    (ty - fy) / PIXELS_PER_BLOCK,
                    (tz - fz) / PIXELS_PER_BLOCK);
            if (size.x <= 0f || size.y <= 0f || size.z <= 0f) {
                invalidGeometry++;
                continue;
            }

            float[] boneOrigin = boneOrigins.getOrDefault(entry.getValue(), ZERO_ORIGIN);
            Vector3f offset = new Vector3f(
                    (fx - boneOrigin[0]) / PIXELS_PER_BLOCK,
                    (fy - boneOrigin[1]) / PIXELS_PER_BLOCK,
                    (fz - boneOrigin[2]) / PIXELS_PER_BLOCK);
            applyMirrorX(offset);

            try {
                boolean useBoxUv = element.box_uv != null ? element.box_uv : modelBoxUv;
                BbModelFile.Texture resolvedTexture = resolveElementTexture(element, textures, useBoxUv, warnings);
                String textureKey = resolvedTexture == null ? null : sanitizeTextureFileName(textureKey(resolvedTexture));
                CuboidFaceUvs faceUvs = parseFaceUvs(element, useBoxUv);
                int elemAtlasW = (resolvedTexture != null && resolvedTexture.uv_width != null && resolvedTexture.uv_width > 0)
                        ? resolvedTexture.uv_width : atlasWidth;
                int elemAtlasH = (resolvedTexture != null && resolvedTexture.uv_height != null && resolvedTexture.uv_height > 0)
                        ? resolvedTexture.uv_height : atlasHeight;
                if (textureKey != null && faceUvs != null && faceUvs.hasAnyFace()) {
                    BoneCuboid draft = new BoneCuboid(entry.getValue(), offset, size, defaultBlockStateId, null, textureKey, faceUvs);
                    String itemModelId = resolveItemModelId(
                            draft, modelId, textureKey, extractedTextures, elemAtlasW, elemAtlasH);
                    cuboids.add(new BoneCuboid(
                            entry.getValue(), offset, size, defaultBlockStateId, itemModelId, textureKey, faceUvs));
                } else {
                    cuboids.add(new BoneCuboid(entry.getValue(), offset, size, defaultBlockStateId));
                }
            } catch (IllegalArgumentException e) {
                invalidGeometry++;
            }
        }

        if (ignoredRotations > 0) {
            warnings.add("忽略了 " + ignoredRotations + " 个 cuboid 自身旋转（MVP 仅支持骨骼级旋转）");
        }
        if (invalidGeometry > 0) {
            warnings.add("跳过了 " + invalidGeometry + " 个无效 cuboid（尺寸必须大于 0）");
        }
        return cuboids;
    }

    /**
     * Extracts textures under the model-owned directory. Overwrites backup prior bytes so a later
     * import failure can restore foreign/previous content instead of deleting it.
     */
    static TextureExtraction extractTextures(List<BbModelFile.Texture> textures, String modelId, List<String> warnings) {
        Map<String, Path> extracted = new LinkedHashMap<>();
        Map<Path, byte[]> priorBytes = new LinkedHashMap<>();
        // Paths already claimed by this batch (whether previously existing or newly created).
        java.util.Set<Path> claimed = new HashSet<>();
        List<Path> written = new ArrayList<>();
        if (textures == null || textures.isEmpty()) {
            return TextureExtraction.EMPTY;
        }

        Path outputRoot = textureOutputRoot(modelId);
        if (outputRoot == null) {
            warnings.add("无法保存贴图：未检测到世界存档目录（贴图数据已解析但未写入磁盘）");
            return TextureExtraction.EMPTY;
        }

        try {
            Files.createDirectories(outputRoot);
        } catch (IOException e) {
            warnings.add("无法创建贴图目录：" + e.getMessage());
            return TextureExtraction.EMPTY;
        }

        for (BbModelFile.Texture texture : textures) {
            if (texture == null) {
                continue;
            }
            if (texture.source == null || texture.source.isBlank()) {
                warnings.add("贴图 \"" + textureKey(texture) + "\" 未嵌入 .bbmodel（可能为外部链接路径），请在 Blockbench 中嵌入贴图后重新导出");
                continue;
            }
            String textureKey = textureKey(texture);
            byte[] pngBytes = decodeTextureSource(texture.source);
            if (pngBytes == null) {
                warnings.add("贴图 \"" + textureKey + "\" 不是有效的 PNG Base64 数据，已跳过");
                continue;
            }
            String safeTextureKey = sanitizeTextureFileName(textureKey);
            Path target = outputRoot.resolve(safeTextureKey + ".png");
            try {
                if (!claimed.contains(target)) {
                    claimed.add(target);
                    // Snapshot import-time state once: existing → priorBytes; absent → delete on rollback.
                    if (Files.exists(target)) {
                        priorBytes.put(target, Files.readAllBytes(target));
                    }
                } else if (extracted.containsKey(safeTextureKey)
                        || extracted.values().stream().anyMatch(target::equals)) {
                    warnings.add("贴图文件名冲突：\"" + textureKey + "\" 清理后与已写入贴图指向同一文件，后写入覆盖前值");
                }
                writeTextureAtomically(target, pngBytes);
                if (!written.contains(target)) {
                    written.add(target);
                }
                // Key by sanitized id so warmup/loadFromWorld lookups match the on-disk file name.
                extracted.put(safeTextureKey, target);
            } catch (IOException e) {
                warnings.add("贴图 \"" + textureKey + "\" 写入失败，已回滚本批次全部贴图写入：" + e.getMessage());
                rollbackTextureWrites(written, priorBytes);
                return TextureExtraction.EMPTY;
            }
        }
        return new TextureExtraction(Map.copyOf(extracted), List.copyOf(written), Map.copyOf(priorBytes));
    }

    private static void writeTextureAtomically(Path target, byte[] pngBytes) throws IOException {
        Path temporary = Files.createTempFile(target.getParent(), "director-bbmodel-texture-", ".tmp");
        try {
            Files.write(temporary, pngBytes);
            try {
                Files.move(temporary, target,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * Restores prior content for overwritten paths; deletes only paths that did not previously exist.
     * Incomplete rollback throws so callers cannot treat partial restore as success.
     */
    static void rollbackTextureWrites(List<Path> written, Map<Path, byte[]> priorBytes) {
        if (written == null) {
            return;
        }
        List<String> failures = new ArrayList<>();
        for (int i = written.size() - 1; i >= 0; i--) {
            Path path = written.get(i);
            if (path == null) {
                continue;
            }
            byte[] prior = priorBytes != null ? priorBytes.get(path) : null;
            try {
                if (prior != null) {
                    Files.write(path, prior);
                } else {
                    Files.deleteIfExists(path);
                }
            } catch (IOException rollbackFailure) {
                LOGGER.error("[BbModelImporter] texture rollback failed for {}", path, rollbackFailure);
                failures.add(path + ": " + rollbackFailure.getMessage());
            }
        }
        if (!failures.isEmpty()) {
            throw new java.io.UncheckedIOException(
                    new IOException("Texture rollback incomplete: " + String.join("; ", failures)));
        }
    }

    private static Path textureOutputRoot(String modelId) {
        Path worldSave = WorldIdentifier.getWorldSavePath();
        if (worldSave == null) {
            return null;
        }
        return worldSave.resolve("director").resolve("custom_model_textures")
                .resolve(com.director.actor.model.texture.DirectorRuntimeResourcePack.sanitize(modelId));
    }

    private static byte[] decodeTextureSource(String source) {
        String trimmed = source.trim();
        String payload = trimmed;
        if (trimmed.startsWith("data:")) {
            int marker = trimmed.indexOf(";base64,");
            if (marker < 0) {
                return null;
            }
            payload = trimmed.substring(marker + ";base64,".length());
        }
        try {
            byte[] bytes = Base64.getMimeDecoder().decode(payload);
            return isPngBytes(bytes) ? bytes : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean isPngBytes(byte[] bytes) {
        return bytes != null && bytes.length >= 8
                && bytes[0] == (byte) 0x89
                && bytes[1] == (byte) 0x50
                && bytes[2] == (byte) 0x4E
                && bytes[3] == (byte) 0x47
                && bytes[4] == (byte) 0x0D
                && bytes[5] == (byte) 0x0A
                && bytes[6] == (byte) 0x1A
                && bytes[7] == (byte) 0x0A;
    }

    private static String textureKey(BbModelFile.Texture texture) {
        if (texture.id != null && !texture.id.isBlank()) {
            return texture.id;
        }
        if (texture.uuid != null && !texture.uuid.isBlank()) {
            return texture.uuid;
        }
        if (texture.name != null && !texture.name.isBlank()) {
            return texture.name;
        }
        return "texture";
    }

    private static String sanitizeTextureFileName(String value) {
        return com.director.actor.model.texture.DirectorRuntimeResourcePack.sanitize(value);
    }

    private static Vector3f localTranslation(float[] origin, float[] parentOrigin, int parentIndex) {
        float dx = origin[0];
        float dy = origin[1];
        float dz = origin[2];
        if (parentIndex != -1) {
            dx -= parentOrigin[0];
            dy -= parentOrigin[1];
            dz -= parentOrigin[2];
        }
        Vector3f translation = new Vector3f(dx / PIXELS_PER_BLOCK, dy / PIXELS_PER_BLOCK, dz / PIXELS_PER_BLOCK);
        applyMirrorX(translation);
        return translation;
    }

    private static Quaternionf eulerDegreesToQuaternion(float[] rotationDegrees) {
        float x = (float) Math.toRadians(rotationDegrees[0]);
        float y = (float) Math.toRadians(rotationDegrees[1]);
        float z = (float) Math.toRadians(rotationDegrees[2]);
        return new Quaternionf().rotateXYZ(x, y, z);
    }

    private static boolean hasNonZeroRotation(float[] rotation) {
        if (rotation == null || rotation.length < 3) {
            return false;
        }
        return Math.abs(rotation[0]) > 1.0e-4f
                || Math.abs(rotation[1]) > 1.0e-4f
                || Math.abs(rotation[2]) > 1.0e-4f;
    }

    private static void applyMirrorX(Vector3f vector) {
        if (MIRROR_X) {
            vector.x = -vector.x;
        }
    }

    private static String allocateBoneId(String rawName, Set<String> usedBoneIds, Map<String, String> boneRenameMap) {
        String sanitized = sanitizeBoneId(rawName);
        if (sanitized.isBlank()) {
            sanitized = "bone";
        }
        String candidate = sanitized;
        int suffix = 2;
        while (!usedBoneIds.add(candidate)) {
            candidate = sanitized + "_" + suffix++;
        }
        if (!candidate.equals(rawName)) {
            boneRenameMap.put(rawName, candidate);
        }
        return candidate;
    }

    private static String sanitizeBoneId(String rawName) {
        String normalized = rawName.toLowerCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        return BONE_ID_SANITIZER.matcher(normalized).replaceAll("");
    }

    private static void appendBoneRenameWarnings(Map<String, String> boneRenameMap, List<String> warnings) {
        if (boneRenameMap.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> entry : boneRenameMap.entrySet()) {
            warnings.add("骨骼 \"" + entry.getKey() + "\" 已重命名为 \"" + entry.getValue() + "\"");
        }
    }

    private static void warnUnsupportedModelFormat(BbModelFile bbModel, List<String> warnings) {
        if (bbModel.meta == null || bbModel.meta.model_format == null || bbModel.meta.model_format.isBlank()) {
            return;
        }
        String format = bbModel.meta.model_format.toLowerCase(Locale.ROOT);
        if (!"free".equals(format) && !"bedrock".equals(format)) {
            warnings.add("model_format=\"" + bbModel.meta.model_format + "\" 将按 free 模型处理");
        }
    }

    private static String resolveItemModelId(
            BoneCuboid draft,
            String modelId,
            String textureKey,
            Map<String, Path> extractedTextures,
            int atlasWidth,
            int atlasHeight) {
        return CustomModelItemModelResolver.resolve(
                draft, modelId, textureKey, extractedTextures, atlasWidth, atlasHeight);
    }

    private static CuboidFaceUvs parseFaceUvs(BbModelFile.Element element, boolean useBoxUv) {
        if (element.faces != null && !element.faces.isEmpty()) {
            float[] north = readFaceUv(element.faces.get("north"));
            float[] south = readFaceUv(element.faces.get("south"));
            float[] east = readFaceUv(element.faces.get("east"));
            float[] west = readFaceUv(element.faces.get("west"));
            float[] up = readFaceUv(element.faces.get("up"));
            float[] down = readFaceUv(element.faces.get("down"));
            int[] rotations = new int[] {
                    readFaceRotation(element.faces.get("north")),
                    readFaceRotation(element.faces.get("south")),
                    readFaceRotation(element.faces.get("east")),
                    readFaceRotation(element.faces.get("west")),
                    readFaceRotation(element.faces.get("up")),
                    readFaceRotation(element.faces.get("down"))
            };
            CuboidFaceUvs perFace = new CuboidFaceUvs(north, south, east, west, up, down, rotations);
            if (perFace.hasAnyFace()) {
                return perFace;
            }
        }
        if (useBoxUv && element.uv_offset != null && element.uv_offset.length >= 2
                && element.from != null && element.to != null && element.from.length >= 3 && element.to.length >= 3) {
            float u = element.uv_offset[0];
            float v = element.uv_offset[1];
            float w = Math.abs(element.to[0] - element.from[0]);
            float h = Math.abs(element.to[1] - element.from[1]);
            float d = Math.abs(element.to[2] - element.from[2]);
            if (w > 0f || h > 0f || d > 0f) {
                return new CuboidFaceUvs(
                        new float[] {u + d, v + d, u + d + w, v + d + h},
                        new float[] {u + d + w + d, v + d, u + d + w + d + w, v + d + h},
                        new float[] {u, v + d, u + d, v + d + h},
                        new float[] {u + d + w, v + d, u + d + w + d, v + d + h},
                        new float[] {u + d, v, u + d + w, v + d},
                        new float[] {u + d + w, v + d, u + d + w + w, v});
            }
        }
        return null;
    }

    private static float[] readFaceUv(BbModelFile.Face face) {
        if (face == null || face.uv == null || face.uv.length < 4) {
            return null;
        }
        return new float[] {face.uv[0], face.uv[1], face.uv[2], face.uv[3]};
    }

    private static int readFaceRotation(BbModelFile.Face face) {
        return (face == null || face.rotation == null) ? 0 : face.rotation;
    }

    private static BbModelFile.Texture resolveElementTexture(
            BbModelFile.Element element, List<BbModelFile.Texture> textures, boolean useBoxUv, List<String> warnings) {
        if (textures == null || textures.isEmpty()) {
            return null;
        }
        Integer firstValid = null;
        Integer otherValid = null;
        if (element.faces != null && !element.faces.isEmpty()) {
            for (BbModelFile.Face face : element.faces.values()) {
                if (face == null || face.texture == null) continue;
                int index = parseTextureIndex(face.texture);
                if (index < 0 || index >= textures.size()) continue;
                if (firstValid == null) firstValid = index;
                else if (!firstValid.equals(index)) otherValid = index;
            }
        }
        if (firstValid == null) {
            // Box UV elements in Bedrock/Modded Entity models omit per-face texture indices and use texture 0.
            if (useBoxUv && element.uv_offset != null && element.uv_offset.length >= 2) {
                return textures.getFirst();
            }
            return null;
        }
        if (otherValid != null) {
            // MVP: one texture per cuboid; multi-atlas cubes keep the first face's texture.
            String message = "cuboid \"" + element.name + "\" 使用了多张贴图，MVP 仅保留首个有效面";
            warnings.add(message);
            LOGGER.warn("[BbModelImporter] {}", message);
        }
        return textures.get(firstValid);
    }

    private static int parseTextureIndex(Object textureRef) {
        if (textureRef instanceof Number number) {
            return number.intValue();
        }
        if (textureRef instanceof String string) {
            try {
                return Integer.parseInt(string);
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }
        return -1;
    }

    private static String deriveDisplayName(Path file) {
        Path fileName = file.getFileName();
        if (fileName == null) {
            return "Imported Model";
        }
        String name = fileName.toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
