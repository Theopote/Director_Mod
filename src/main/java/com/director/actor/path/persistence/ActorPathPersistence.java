package com.director.actor.path.persistence;

import com.director.persistence.WorldJsonFile;
import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibrary;
import com.director.persistence.ActorLibrarySaveGuard;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.util.WorldIdentifier;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

public final class ActorPathPersistence {

    private static final Logger LOGGER = LoggerFactory.getLogger(ActorPathPersistence.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String VERSION = "1.0";
    private static final ActorLibrarySaveGuard SAVE_GUARD = new ActorLibrarySaveGuard();
    /** World-scoped lock after failed project-switch recovery (C.2.1). */
    private static final java.util.Set<Path> TRANSACTION_RECOVERY_BLOCKED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private ActorPathPersistence() {
    }

    public static boolean isTransactionRecoveryBlocked(Path pathsFile) {
        return pathsFile != null && TRANSACTION_RECOVERY_BLOCKED.contains(pathsFile.toAbsolutePath().normalize());
    }

    public static void setTransactionRecoveryBlocked(Path pathsFile, boolean blocked) {
        if (pathsFile == null) return;
        Path normalized = pathsFile.toAbsolutePath().normalize();
        if (blocked) TRANSACTION_RECOVERY_BLOCKED.add(normalized);
        else TRANSACTION_RECOVERY_BLOCKED.remove(normalized);
    }

    public static void clearTransactionRecoveryBlocksForTests() {
        TRANSACTION_RECOVERY_BLOCKED.clear();
    }

    public static boolean hasSavedData() {
        Path file = getActorPathsFile();
        return file != null && !Files.notExists(file);
    }

    public static boolean saveToFile(ActorPathLibrary library) {
        return saveToFile(library, getActorPathsFile());
    }

    public static boolean saveToFile(ActorPathLibrary library, Path file) {
        if (library == null || file == null) {
            return false;
        }
        try {
            return writeSnapshot(file, snapshot(library));
        } catch (RuntimeException e) {
            LOGGER.error("[ActorPathPersistence] 保存失败", e);
            return false;
        }
    }

    public static Path currentPathsFile() {
        return getActorPathsFile();
    }

    public static void save(Path file, ActorPathLibrary library) throws IOException {
        requireWritableForSave(file);
        WorldJsonFile.write(file, snapshot(library));
    }

    public static boolean writeSnapshot(Path file, String snapshot) {
        try {
            requireWritableForSave(file);
            WorldJsonFile.write(file, snapshot);
            return true;
        } catch (IOException | RuntimeException failure) {
            LOGGER.error("[ActorPathPersistence] Unable to save {}", file, failure);
            com.director.persistence.PersistenceSaveStatus.reportFailure(
                    com.director.persistence.PersistenceSaveStatus.Domain.ACTOR,
                    com.director.persistence.PersistenceSaveStatus.SOURCE_ACTOR_PATHS,
                    failure.getMessage(), file);
            return false;
        }
    }

    /**
     * Coordinated project-switch / reset disk write: bypasses ordinary save-queue debounce but still
     * honors recovery locks (unless {@code allowDuringRecoveryCommit} for txn rollback restore).
     */
    public static void writeSnapshotForTransaction(Path file, String snapshotJson, boolean allowDuringRecoveryCommit)
            throws IOException {
        if (file == null) throw new IOException("actor_paths.json path is null");
        if (!allowDuringRecoveryCommit && isTransactionRecoveryBlocked(file)) {
            throw new IOException("演员路径库处于工程事务恢复保护锁定，禁止覆盖: " + file);
        }
        SAVE_GUARD.requireWritable(file);
        WorldJsonFile.write(file, snapshotJson);
    }

    private static void requireWritableForSave(Path file) throws IOException {
        if (file == null) throw new IOException("actor_paths.json path is null");
        if (isTransactionRecoveryBlocked(file)) {
            throw new IOException("演员路径库处于工程事务恢复保护锁定，禁止覆盖: " + file);
        }
        SAVE_GUARD.requireWritable(file);
    }

    public static String snapshot(ActorPathLibrary library) {
        JsonObject root = new JsonObject();
        root.addProperty("version", VERSION);
        JsonArray paths = new JsonArray();
        for (ActorPathDefinition path : library.getAll()) paths.add(serializePath(path));
        root.add("paths", paths);
        return GSON.toJson(root);
    }

    public static void loadFromFile(ActorPathLibrary library) {
        loadFromFile(library, getActorPathsFile());
    }

    public static void loadFromFile(ActorPathLibrary library, Path file) {
        if (library == null) {
            return;
        }
        try {
            if (file == null || Files.notExists(file)) {
                return;
            }
            load(file, library);
            LOGGER.info("[ActorPathPersistence] 从 {} 加载 {} 条演员路径", file, library.size());
        } catch (Exception e) {
            LOGGER.error("[ActorPathPersistence] 加载失败", e);
        }
    }

    /**
     * 严格解析路径库 JSON 快照（纯内存操作，不修改任何全局状态或保存锁）。
     */
    public static List<ActorPathDefinition> parseSnapshotStrict(String json) {
        JsonObject root = GSON.fromJson(json, JsonObject.class);
        if (root == null || !root.has("paths") || !root.get("paths").isJsonArray()) {
            throw new IllegalArgumentException("Missing actor paths");
        }
        List<ActorPathDefinition> loaded = new ArrayList<>();
        var ids = new HashSet<UUID>();
        for (JsonElement element : root.getAsJsonArray("paths")) {
            if (!element.isJsonObject()) {
                throw new IllegalArgumentException("Invalid actor path entry");
            }
            ActorPathDefinition path = deserializePath(element.getAsJsonObject());
            if (path == null || path.getWaypoints().size() < 2 || !ids.add(path.getId())) {
                throw new IllegalArgumentException("Invalid or duplicate actor path");
            }
            loaded.add(path);
        }
        return loaded;
    }

    public static void load(Path file, ActorPathLibrary library) throws IOException {
        try {
            List<ActorPathDefinition> loaded = parseSnapshotStrict(WorldJsonFile.read(file));
            library.replaceAll(loaded);
            SAVE_GUARD.loaded(file);
        } catch (IOException | RuntimeException failure) {
            SAVE_GUARD.loadFailed(file);
            throw failure;
        }
    }

    private static JsonObject serializePath(ActorPathDefinition path) {
        JsonObject obj = new JsonObject();
        obj.addProperty("id", path.getId().toString());
        obj.addProperty("name", path.getName());
        obj.addProperty("interpolation", path.getInterpolationMode().name());
        if (path.isClosed()) {
            obj.addProperty("closed", true);
        }
        obj.addProperty("locked", path.isLocked());
        obj.addProperty("visible", path.isVisible());
        JsonArray waypoints = new JsonArray();
        for (Vector3f point : path.getWaypoints()) {
            JsonObject wp = new JsonObject();
            wp.addProperty("x", point.x);
            wp.addProperty("y", point.y);
            wp.addProperty("z", point.z);
            waypoints.add(wp);
        }
        obj.add("waypoints", waypoints);
        return obj;
    }

    private static ActorPathDefinition deserializePath(JsonObject obj) {
        if (obj == null || !obj.has("id") || !obj.has("name")) {
            return null;
        }
        UUID id = UUID.fromString(obj.get("id").getAsString());
        ActorPathDefinition path = new ActorPathDefinition(id, obj.get("name").getAsString());
        if (obj.has("interpolation")) {
            try {
                path.setInterpolationMode(ActorRouteClip.InterpolationMode.valueOf(obj.get("interpolation").getAsString()));
            } catch (IllegalArgumentException ignored) {
                // keep default
            }
        }
        if (obj.has("locked")) {
            path.setLocked(obj.get("locked").getAsBoolean());
        }
        if (obj.has("visible")) {
            path.setVisible(obj.get("visible").getAsBoolean());
        }
        List<Vector3f> waypoints = new ArrayList<>();
        if (obj.has("waypoints")) {
            for (JsonElement element : obj.getAsJsonArray("waypoints")) {
                JsonObject wp = element.getAsJsonObject();
                waypoints.add(new Vector3f(
                        wp.get("x").getAsFloat(),
                        wp.get("y").getAsFloat(),
                        wp.get("z").getAsFloat()
                ));
            }
        }
        path.setWaypoints(waypoints);
        if (obj.has("closed")) {
            path.setClosed(obj.get("closed").getAsBoolean());
        }
        return path;
    }

    private static Path getActorPathsFile() {
        try {
            Path savePath = WorldIdentifier.getWorldSavePath();
            if (savePath != null) {
                Path directorDir = savePath.resolve("director");
                if (!Files.exists(directorDir)) {
                    Files.createDirectories(directorDir);
                }
                return directorDir.resolve("actor_paths.json");
            }
        } catch (Exception e) {
            LOGGER.warn("[ActorPathPersistence] 无法获取世界目录", e);
        }
        return null;
    }
}
