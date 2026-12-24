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
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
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

        for (JsonElement element : assetsArr) {
            JsonObject item = element.getAsJsonObject();
            ProjectAssetKind kind = ProjectAssetKind.valueOf(required(item, "kind").getAsString());
            String id = required(item, "id").getAsString();
            String key = kind.name() + ":" + id;
            if (!seenKeys.add(key)) {
                throw new IllegalArgumentException("重复素材条目: " + key);
            }
            String archivePath = optionalString(item, "archivePath");
            long byteLength = required(item, "byteLength").getAsLong();
            String sha256 = required(item, "sha256").getAsString();
            JsonObject payload = item.has("payload") && item.get("payload").isJsonObject()
                    ? item.getAsJsonObject("payload") : null;

            if (archivePath != null && !archivePath.isBlank()) {
                String safePath = normalizeArchivePath(archivePath);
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
                    throw new IllegalArgumentException("缺失归档文件: " + safePath);
                }
                ProjectAssetIntegrity.requireMatching(fileBytes, byteLength, sha256);
                if (kind == ProjectAssetKind.SKIN || kind == ProjectAssetKind.MODEL_TEXTURE) {
                    ProjectAssetIntegrity.validatePngOrThrow(fileBytes, safePath);
                }
            } else if (payload == null) {
                throw new IllegalArgumentException("素材条目缺少 payload 与 archivePath: " + key);
            } else {
                // JSON-payload assets: integrity over canonical payload bytes
                byte[] payloadBytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
                ProjectAssetIntegrity.requireMatching(payloadBytes, byteLength, sha256);
                archivePath = "";
            }
            entries.add(new ProjectAssetSnapshot.AssetEntry(kind, id, archivePath == null ? "" : archivePath,
                    byteLength, sha256, payload));
        }

        // Reject orphan files not listed in manifest
        for (String path : safeFiles.keySet()) {
            String safePath = normalizeArchivePath(path);
            if (!seenArchivePaths.contains(safePath)) {
                throw new IllegalArgumentException("未声明的归档文件: " + safePath);
            }
        }
        if (safeFiles.size() > ProjectAssetLimits.MAX_FILE_ENTRIES) {
            throw new IllegalArgumentException("actor_files 条目数超过上限 " + ProjectAssetLimits.MAX_FILE_ENTRIES);
        }
        return new ProjectAssetSnapshot(entries, safeFiles);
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
