package com.director.actor.asset.project;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Serialize / parse {@code actor_assets.json} with integrity cross-checks against file bytes. */
public final class ProjectAssetSnapshotCodec {
    /** Shared with {@link ProjectAssetSnapshotBuilder} for identical SHA-256 of JSON payloads. */
    public static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final String FORMAT = "director:actor_assets";

    private ProjectAssetSnapshotCodec() {}

    public static byte[] toJsonBytes(ProjectAssetSnapshot snapshot) {
        JsonObject root = new JsonObject();
        root.addProperty("format", FORMAT);
        root.addProperty("schemaVersion", ProjectAssetSnapshot.SCHEMA_VERSION);
        JsonArray assets = new JsonArray();
        for (ProjectAssetSnapshot.AssetEntry entry : snapshot.assets()) {
            JsonObject item = new JsonObject();
            item.addProperty("kind", entry.kind().name());
            item.addProperty("id", entry.id());
            item.addProperty("archivePath", entry.archivePath());
            item.addProperty("byteLength", entry.byteLength());
            item.addProperty("sha256", entry.sha256());
            if (entry.payload() != null) item.add("payload", entry.payload());
            assets.add(item);
        }
        root.add("assets", assets);
        if (!snapshot.suppressed().isEmpty()) {
            JsonArray suppressed = new JsonArray();
            for (ProjectAssetRef ref : snapshot.suppressed()) {
                JsonObject item = new JsonObject();
                item.addProperty("kind", ref.kind().name());
                item.addProperty("id", ref.id());
                suppressed.add(item);
            }
            root.add("suppressed", suppressed);
        }
        byte[] bytes = GSON.toJson(root).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > ProjectAssetLimits.MAX_MANIFEST_BYTES) {
            throw new IllegalArgumentException("actor_assets.json 超过上限 "
                    + ProjectAssetLimits.MAX_MANIFEST_BYTES + " 字节");
        }
        return bytes;
    }

    /**
     * Strict parse + verify file map. Empty assets array is a valid explicit empty snapshot.
     */
    public static ProjectAssetSnapshot parseStrict(byte[] manifestBytes, Map<String, byte[]> files) {
        if (manifestBytes == null || manifestBytes.length == 0) {
            throw new IllegalArgumentException("actor_assets.json 为零字节，不是合法空快照");
        }
        if (manifestBytes.length > ProjectAssetLimits.MAX_MANIFEST_BYTES) {
            throw new IllegalArgumentException("actor_assets.json 超过上限");
        }
        JsonObject root;
        try {
            root = JsonParser.parseString(new String(manifestBytes, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("actor_assets.json 损坏: " + e.getMessage(), e);
        }
        if (!FORMAT.equals(required(root, "format").getAsString())) {
            throw new IllegalArgumentException("不支持的 actor_assets 格式");
        }
        if (required(root, "schemaVersion").getAsInt() != ProjectAssetSnapshot.SCHEMA_VERSION) {
            throw new IllegalArgumentException("不支持的 actor_assets schema");
        }
        JsonArray assetsArr = required(root, "assets").getAsJsonArray();
        List<ProjectAssetSnapshot.AssetEntry> entries = new ArrayList<>();
        Set<String> seenArchivePaths = new LinkedHashSet<>();
        Set<String> seenNormalized = new LinkedHashSet<>();
        Set<String> seenKeys = new LinkedHashSet<>();
        Map<String, byte[]> safeFiles = files == null ? Map.of() : files;
        long binaryTotal = 0L;

        for (JsonElement element : assetsArr) {
            if (!element.isJsonObject()) {
                throw new IllegalArgumentException("素材条目必须是对象");
            }
            JsonObject item = element.getAsJsonObject();
            ProjectAssetKind kind;
            try {
                kind = ProjectAssetKind.valueOf(required(item, "kind").getAsString());
            } catch (IllegalArgumentException badKind) {
                throw new IllegalArgumentException("不支持的素材 kind: " + item.get("kind"), badKind);
            }
            String id = required(item, "id").getAsString();
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("素材 id 不能为空");
            }
            String key = kind.name() + ":" + id;
            if (!seenKeys.add(key)) {
                throw new IllegalArgumentException("重复素材条目: " + key);
            }
            String archivePath = optionalString(item, "archivePath");
            long byteLength = required(item, "byteLength").getAsLong();
            if (byteLength < 0) {
                throw new IllegalArgumentException("非法 byteLength: " + byteLength);
            }
            String sha256 = required(item, "sha256").getAsString();
            JsonObject payload = item.has("payload") && !item.get("payload").isJsonNull()
                    ? (item.get("payload").isJsonObject() ? item.getAsJsonObject("payload") : null)
                    : null;
            if (item.has("payload") && !item.get("payload").isJsonNull() && payload == null) {
                throw new IllegalArgumentException("payload 必须是 JSON 对象: " + key);
            }

            boolean binaryKind = kind == ProjectAssetKind.SKIN || kind == ProjectAssetKind.MODEL_TEXTURE;
            boolean jsonKind = kind == ProjectAssetKind.ANIMATION_ASSET
                    || kind == ProjectAssetKind.CUSTOM_RIG
                    || kind == ProjectAssetKind.CUSTOM_MODEL;

            if (binaryKind) {
                if (payload != null) {
                    throw new IllegalArgumentException("二进制素材不得携带 JSON payload: " + key);
                }
                if (archivePath == null || archivePath.isBlank()) {
                    throw new IllegalArgumentException("二进制素材缺少 archivePath: " + key);
                }
            } else if (jsonKind) {
                if (payload == null) {
                    throw new IllegalArgumentException("JSON 素材缺少 payload: " + key);
                }
                if (archivePath != null && !archivePath.isBlank()) {
                    throw new IllegalArgumentException("JSON 素材不得携带 archivePath: " + key);
                }
                String payloadId = payload.has("id") && payload.get("id").isJsonPrimitive()
                        ? payload.get("id").getAsString() : null;
                if (payloadId == null || !id.equals(payloadId)) {
                    throw new IllegalArgumentException(
                            "清单 id 与 payload.id 不一致: 清单=" + id + " payload=" + payloadId);
                }
            }

            if (archivePath != null && !archivePath.isBlank()) {
                String safePath = normalizeArchivePath(archivePath);
                if (!archivePath.replace('\\', '/').equals(safePath)
                        && !normalizeArchivePath(archivePath.replace('\\', '/')).equals(safePath)) {
                    // requireSafeRelativePath already normalizes; reject ambiguous forms early
                }
                if (!seenArchivePaths.add(safePath)) {
                    throw new IllegalArgumentException("重复归档文件路径: " + safePath);
                }
                String normalizedConflictKey = safePath.toLowerCase(Locale.ROOT);
                if (!seenNormalized.add(normalizedConflictKey)) {
                    throw new IllegalArgumentException("规范化路径冲突: " + safePath);
                }
                if (!safePath.startsWith("actor_files/")) {
                    throw new IllegalArgumentException("非法归档路径前缀: " + safePath);
                }
                ProjectAssetPathSafety.requireSafeRelativePath(safePath);
                byte[] fileBytes = safeFiles.get(safePath);
                if (fileBytes == null) {
                    // Also try original key in case map used pre-normalized path
                    fileBytes = safeFiles.get(archivePath);
                }
                if (fileBytes == null) {
                    throw new IllegalArgumentException("缺失归档文件: " + safePath);
                }
                if (fileBytes.length > ProjectAssetLimits.MAX_BINARY_FILE_BYTES) {
                    throw new IllegalArgumentException("归档文件超过单文件上限: " + safePath);
                }
                binaryTotal += fileBytes.length;
                if (binaryTotal > ProjectAssetLimits.MAX_BINARY_TOTAL_BYTES) {
                    throw new IllegalArgumentException("归档二进制累计超过上限 "
                            + ProjectAssetLimits.MAX_BINARY_TOTAL_BYTES);
                }
                ProjectAssetIntegrity.requireMatching(fileBytes, byteLength, sha256);
                if (binaryKind) {
                    ProjectAssetIntegrity.validatePngOrThrow(fileBytes, safePath);
                }
                archivePath = safePath;
            } else if (payload == null) {
                throw new IllegalArgumentException("素材条目缺少 payload 与 archivePath: " + key);
            } else {
                byte[] payloadBytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
                ProjectAssetIntegrity.requireMatching(payloadBytes, byteLength, sha256);
                archivePath = "";
            }
            entries.add(new ProjectAssetSnapshot.AssetEntry(kind, id, archivePath == null ? "" : archivePath,
                    byteLength, sha256, payload));
        }

        for (String path : safeFiles.keySet()) {
            String safePath = normalizeArchivePath(path);
            if (!seenArchivePaths.contains(safePath)) {
                throw new IllegalArgumentException("未声明的归档文件: " + safePath);
            }
        }
        if (safeFiles.size() > ProjectAssetLimits.MAX_FILE_ENTRIES) {
            throw new IllegalArgumentException("actor_files 条目数超过上限 " + ProjectAssetLimits.MAX_FILE_ENTRIES);
        }
        List<ProjectAssetRef> suppressed = new ArrayList<>();
        if (root.has("suppressed") && !root.get("suppressed").isJsonNull()) {
            if (!root.get("suppressed").isJsonArray()) {
                throw new IllegalArgumentException("suppressed 必须是数组");
            }
            Set<String> seenSuppressed = new LinkedHashSet<>();
            for (JsonElement element : root.getAsJsonArray("suppressed")) {
                if (!element.isJsonObject()) {
                    throw new IllegalArgumentException("suppressed 条目必须是对象");
                }
                JsonObject item = element.getAsJsonObject();
                ProjectAssetKind kind;
                try {
                    kind = ProjectAssetKind.valueOf(required(item, "kind").getAsString());
                } catch (IllegalArgumentException unknown) {
                    throw new IllegalArgumentException("不支持的 suppressed 素材类型", unknown);
                }
                if (kind == ProjectAssetKind.SKIN || kind == ProjectAssetKind.MODEL_TEXTURE) {
                    throw new IllegalArgumentException("suppressed 不支持二进制素材类型: " + kind);
                }
                String id = required(item, "id").getAsString();
                if (id == null || id.isBlank()) {
                    throw new IllegalArgumentException("suppressed id 为空");
                }
                ProjectAssetRef ref = new ProjectAssetRef(kind, id);
                if (!seenSuppressed.add(ref.stableKey())) {
                    throw new IllegalArgumentException("重复 suppressed 条目: " + ref.stableKey());
                }
                if (seenKeys.contains(ref.stableKey())) {
                    throw new IllegalArgumentException("suppressed 与 assets 冲突: " + ref.stableKey());
                }
                suppressed.add(ref);
            }
        }
        return new ProjectAssetSnapshot(entries, safeFiles, suppressed);
    }

    public static String normalizeArchivePath(String path) {
        return ProjectAssetPathSafety.requireSafeRelativePath(path.replace('\\', '/'));
    }

    private static JsonElement required(JsonObject object, String name) {
        if (object == null || !object.has(name) || object.get(name).isJsonNull()) {
            throw new IllegalArgumentException("缺少字段: " + name);
        }
        return object.get(name);
    }

    private static String optionalString(JsonObject object, String name) {
        if (object == null || !object.has(name) || object.get(name).isJsonNull()) return null;
        return object.get(name).getAsString();
    }

    public static Map<String, byte[]> emptyFiles() {
        return new LinkedHashMap<>();
    }
}
