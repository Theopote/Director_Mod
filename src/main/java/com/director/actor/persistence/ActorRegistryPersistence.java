package com.director.actor.persistence;

import com.director.persistence.WorldJsonFile;
import com.director.actor.Actor;
import com.director.actor.ActorGroup;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorType;
import com.director.actor.rig.RigProfileStyle;
import com.director.persistence.ActorLibrarySaveGuard;
import com.director.util.WorldIdentifier;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * ActorRegistry 持久化管理器
 * 负责保存和加载 ActorRegistry 数据
 *
 * @author Director Team
 * @version 1.0
 */
public class ActorRegistryPersistence {

    private static final ActorLibrarySaveGuard SAVE_GUARD = new ActorLibrarySaveGuard();
    private static final Logger LOGGER = LoggerFactory.getLogger(ActorRegistryPersistence.class);
    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .create();
    /** World-scoped lock after failed project-switch recovery (C.2.2). */
    private static final java.util.Set<Path> TRANSACTION_RECOVERY_BLOCKED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    public static boolean isTransactionRecoveryBlocked(Path registryFile) {
        return registryFile != null && TRANSACTION_RECOVERY_BLOCKED.contains(registryFile.toAbsolutePath().normalize());
    }

    public static void setTransactionRecoveryBlocked(Path registryFile, boolean blocked) {
        if (registryFile == null) return;
        Path normalized = registryFile.toAbsolutePath().normalize();
        if (blocked) TRANSACTION_RECOVERY_BLOCKED.add(normalized);
        else TRANSACTION_RECOVERY_BLOCKED.remove(normalized);
    }

    public static void clearTransactionRecoveryBlocksForTests() {
        TRANSACTION_RECOVERY_BLOCKED.clear();
    }

    /**
     * 获取当前世界的 ActorRegistry 文件路径
     */
    private static Path getActorRegistryFile() {
        Path worldDir = getWorldDirectorDir();
        if (worldDir != null) {
            // ✅ 最佳实践：把工程文件写进世界存档目录，天然"仅绑定当前存档"
            return worldDir.resolve("actor_registry.json");
        }
        // 不再回退到全局 config，避免跨存档串状态
        return null;
    }

    /**
     * 获取当前世界的 Director 工作目录（saves/<world>/director），不存在则返回 null。
     */
    private static Path getWorldDirectorDir() {
        try {
            Path savePath = WorldIdentifier.getWorldSavePath();
            if (savePath != null) {
                Path chronoDir = savePath.resolve("director");
                if (!Files.exists(chronoDir)) {
                    Files.createDirectories(chronoDir);
                }
                return chronoDir;
            }
        } catch (Exception e) {
            LOGGER.warn("[ActorRegistryPersistence] 无法获取世界目录", e);
        }
        return null;
    }

    /**
     * 保存 ActorRegistry 到文件
     * ⭐ 性能优化：添加异常保护，防止保存失败导致崩溃
     *
     * @param registry ActorRegistry
     * @return 是否成功写入当前存档目录
     */
    public static boolean saveToFile(ActorRegistry registry) {
        return saveToFile(registry, getActorRegistryFile());
    }

    /** Saves to an explicit registry file (used when flushing the previous world after a switch). */
    public static boolean saveToFile(ActorRegistry registry, Path file) {
        if (registry == null || file == null) return false;
        try {
            return writeSnapshot(file, snapshot(registry));
        } catch (RuntimeException e) {
            LOGGER.error("[ActorRegistryPersistence] Unable to capture actor registry", e);
            return false;
        }
    }

    public static String snapshot(ActorRegistry registry) {
        return GSON.toJson(getJsonObject(registry));
    }

    public static boolean canQueueSave(Path file) {
        try {
            requireWritableForSave(file);
            return true;
        } catch (IOException blocked) {
            com.director.persistence.PersistenceSaveStatus.reportFailure(
                    com.director.persistence.PersistenceSaveStatus.Domain.ACTOR,
                    com.director.persistence.PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY,
                    blocked.getMessage(), file);
            return false;
        }
    }

    public static boolean writeSnapshot(Path file, String snapshot) {
        try {
            requireWritableForSave(file);
            WorldJsonFile.write(file, snapshot);
            return true;
        } catch (IOException | RuntimeException e) {
            LOGGER.error("[ActorRegistryPersistence] Unable to save {}", file, e);
            com.director.persistence.PersistenceSaveStatus.reportFailure(
                    com.director.persistence.PersistenceSaveStatus.Domain.ACTOR,
                    com.director.persistence.PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY,
                    e.getMessage(), file);
            return false;
        }
    }

    /**
     * Coordinated project-switch / reset disk write: honors recovery locks unless
     * {@code allowDuringRecoveryCommit} (txn rollback restore).
     */
    public static void writeSnapshotForTransaction(Path file, String snapshotJson, boolean allowDuringRecoveryCommit)
            throws IOException {
        if (file == null) throw new IOException("actor_registry.json path is null");
        if (!allowDuringRecoveryCommit && isTransactionRecoveryBlocked(file)) {
            throw new IOException("演员注册表处于工程事务恢复保护锁定，禁止覆盖: " + file);
        }
        SAVE_GUARD.requireWritable(file);
        WorldJsonFile.write(file, snapshotJson);
    }

    private static void requireWritableForSave(Path file) throws IOException {
        if (file == null) throw new IOException("actor_registry.json path is null");
        if (isTransactionRecoveryBlocked(file)) {
            throw new IOException("演员注册表处于工程事务恢复保护锁定，禁止覆盖: " + file);
        }
        SAVE_GUARD.requireWritable(file);
    }

    /**
     * Strict archive/txn parse: rejects duplicate UUIDs, invalid types, and non-finite style values.
     * Does not mutate global registry or save guards.
     */
    public static ActorRegistry parseSnapshotStrict(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("演员注册表快照为空");
        }
        JsonObject root = GSON.fromJson(json, JsonObject.class);
        if (root == null || !root.isJsonObject()) {
            throw new IllegalArgumentException("演员注册表根节点必须是 JSON 对象");
        }
        if (!root.has("actors") || !root.get("actors").isJsonArray()) {
            throw new IllegalArgumentException("演员注册表缺少 actors 数组");
        }
        if (root.has("groups") && !root.get("groups").isJsonArray()) {
            throw new IllegalArgumentException("演员注册表 groups 必须是数组");
        }
        ActorRegistry loaded = new ActorRegistry();
        loadFromJsonStrict(loaded, root);
        int declaredActors = root.getAsJsonArray("actors").size();
        int declaredGroups = root.has("groups") ? root.getAsJsonArray("groups").size() : 0;
        if (loaded.size() != declaredActors || loaded.groupSize() != declaredGroups) {
            throw new IllegalArgumentException("演员注册表包含损坏或重复记录（有效演员 "
                    + loaded.size() + "/" + declaredActors + "，分组 "
                    + loaded.groupSize() + "/" + declaredGroups + "）");
        }
        return loaded;
    }

    /** Empty but valid project snapshot (PRESENT empty ≠ ABSENT). */
    public static String emptySnapshot() {
        return snapshot(new ActorRegistry());
    }

    public static Path currentRegistryFile() {
        return getActorRegistryFile();
    }

    static @NotNull JsonObject getJsonObject(ActorRegistry registry) {
        JsonObject root = new JsonObject();
        root.addProperty("version", "1.0");

        JsonArray actorsArray = new JsonArray();
        for (Actor actor : registry.getAllActors()) {
            JsonObject actorObj = new JsonObject();
            actorObj.addProperty("actorId", actor.getActorId().toString());
            actorObj.addProperty("name", actor.getName());
            actorObj.addProperty("type", actor.getType().name());
            actorObj.addProperty("playerModel", actor.getPlayerModel().name());
            actorObj.addProperty("limbBendMode", actor.getLimbBendMode().name());
            actorObj.addProperty("showNameTag", actor.isShowNameTag());
            if (actor.getSkinFileName() != null) {
                actorObj.addProperty("skinFileName", actor.getSkinFileName());
            }
            if (actor.getCustomRigId() != null) {
                actorObj.addProperty("customRigId", actor.getCustomRigId());
            }
            if (actor.getCustomModelId() != null) {
                actorObj.addProperty("customModelId", actor.getCustomModelId());
            }
            actorObj.add("style", writeStyle(actor.getRigProfile().getStyle()));
            actorsArray.add(actorObj);
        }
        root.add("actors", actorsArray);

        JsonArray groupsArray = new JsonArray();
        for (ActorGroup group : registry.getAllGroups()) {
            JsonObject groupObj = new JsonObject();
            groupObj.addProperty("groupId", group.getGroupId().toString());
            groupObj.addProperty("name", group.getName());
            groupObj.addProperty("formationType", group.getFormationType().name());
            groupObj.addProperty("formationSpacing", group.getFormationSpacing());
            groupObj.addProperty("delayPolicy", group.getDelayPolicy().name());
            groupObj.addProperty("delayStepSeconds", group.getDelayStepSeconds());
            groupObj.addProperty("randomSeed", group.getRandomSeed());

            JsonArray memberArray = new JsonArray();
            for (UUID actorId : group.getActorIds()) {
                memberArray.add(actorId.toString());
            }
            groupObj.add("actorIds", memberArray);
            var gClips = group.getGroupClips();
            if (!gClips.isEmpty()) {
                JsonArray clipsArray = new JsonArray();
                for (var gClip : gClips) {
                    var dto = com.director.timeline.persistence.TimelineModelPersistence.entityClipToDTO(gClip);
                    clipsArray.add(GSON.toJsonTree(dto));
                }
                groupObj.add("groupClips", clipsArray);
            }
            groupsArray.add(groupObj);
        }
        root.add("groups", groupsArray);
        root.addProperty("actorCount", actorsArray.size());
        root.addProperty("groupCount", groupsArray.size());
        return root;
    }

    /**
     * 从文件加载 ActorRegistry
     *
     * @param registry ActorRegistry（将加载的数据填充到此实例）
     */
    public static void loadFromFile(ActorRegistry registry) {
        loadFromFile(registry, getActorRegistryFile());
    }

    public static void loadFromFile(ActorRegistry registry, Path file) {
        loadLatest(registry, file, null);
    }

    public static void loadLatest(ActorRegistry registry, Path file, String pendingSnapshot) {
        if (registry == null) {
            LOGGER.warn("[ActorRegistryPersistence] 尝试加载到 null ActorRegistry");
            return;
        }

        if (file == null || (pendingSnapshot == null && Files.notExists(file))) {
            return;
        }
        try {
            String json = pendingSnapshot != null ? pendingSnapshot : WorldJsonFile.read(file);
            JsonObject root = GSON.fromJson(json, JsonObject.class);
            if (root == null || !root.isJsonObject()) {
                throw new IllegalArgumentException("Actor registry root must be a JSON object");
            }
            if (!root.has("actors") || !root.get("actors").isJsonArray()
                    || (root.has("groups") && !root.get("groups").isJsonArray())) {
                throw new IllegalArgumentException("Invalid actor registry collections");
            }
            int actorCount = root.getAsJsonArray("actors").size();
            int groupCount = root.has("groups") ? root.getAsJsonArray("groups").size() : 0;
            ActorRegistry loaded = new ActorRegistry();
            loadFromJson(loaded, root);
            boolean partial = loaded.size() != actorCount || loaded.groupSize() != groupCount;
            if (partial) {
                SAVE_GUARD.loadFailed(file);
                String detail = "演员库包含损坏或重复记录，已禁止写回。有效演员 " + loaded.size()
                        + "/" + actorCount + "，有效分组 " + loaded.groupSize() + "/" + groupCount;
                if (pendingSnapshot == null) {
                    try {
                        com.director.persistence.JsonRecoveryCopy.preserve(file, json);
                    } catch (IOException | RuntimeException failure) {
                        detail += "，恢复副本创建失败";
                        LOGGER.error("Unable to preserve actor registry {}", file, failure);
                    }
                }
                LOGGER.warn("{} {}", detail, file);
                com.director.persistence.PersistenceSaveStatus.reportFailure(
                        com.director.persistence.PersistenceSaveStatus.Domain.ACTOR,
                        com.director.persistence.PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY, detail, file);
                if (loaded.size() == 0 && actorCount > 0) return;
            }
            registry.clear();
            loaded.getAllActors().forEach(registry::registerActor);
            loaded.getAllGroups().forEach(registry::registerGroup);
            if (!partial && pendingSnapshot == null) SAVE_GUARD.loaded(file);
        } catch (IOException e) {
            SAVE_GUARD.loadFailed(file);
            LOGGER.error("[ActorRegistryPersistence] 加载 ActorRegistry 失败", e);
            com.director.persistence.PersistenceSaveStatus.reportFailure(
                    com.director.persistence.PersistenceSaveStatus.Domain.ACTOR,
                    com.director.persistence.PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY,
                    e.getMessage(), file);
        } catch (RuntimeException e) {
            SAVE_GUARD.loadFailed(file);
            LOGGER.error("[ActorRegistryPersistence] 解析 ActorRegistry 文件失败", e);
            com.director.persistence.PersistenceSaveStatus.reportFailure(
                    com.director.persistence.PersistenceSaveStatus.Domain.ACTOR,
                    com.director.persistence.PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY,
                    e.getMessage(), file);
        }
    }

    public static ActorRegistry copy(ActorRegistry source) {
        ActorRegistry copy = new ActorRegistry();
        loadFromJson(copy, GSON.fromJson(snapshot(source), JsonObject.class));
        if (copy.size() != source.size() || copy.groupSize() != source.groupSize()) {
            throw new IllegalArgumentException("Unable to snapshot the complete actor registry");
        }
        return copy;
    }

    /** Strict load for archive/txn: any invalid actor/group entry fails the whole snapshot. */
    static void loadFromJsonStrict(ActorRegistry registry, JsonObject root) {
        if (root.has("actors")) {
            JsonArray actorsArray = root.getAsJsonArray("actors");
            var seenActors = new java.util.HashSet<UUID>();
            for (JsonElement element : actorsArray) {
                if (!element.isJsonObject()) {
                    throw new IllegalArgumentException("非法演员条目");
                }
                JsonObject actorObj = element.getAsJsonObject();
                UUID actorId = UUID.fromString(actorObj.get("actorId").getAsString());
                if (!seenActors.add(actorId)) {
                    throw new IllegalArgumentException("重复演员 UUID: " + actorId);
                }
                String name = actorObj.get("name").getAsString();
                if (name == null || name.isBlank()) {
                    throw new IllegalArgumentException("演员名称为空: " + actorId);
                }
                ActorType type = ActorType.valueOf(actorObj.get("type").getAsString());
                Actor actor = new Actor(actorId, name, type);
                if (actorObj.has("limbBendMode")) {
                    actor.setLimbBendMode(com.director.actor.rig.skeleton.LimbBendMode.valueOf(
                            actorObj.get("limbBendMode").getAsString()));
                }
                if (actorObj.has("playerModel") && !actorObj.get("playerModel").isJsonNull()) {
                    actor.setPlayerModel(Actor.PlayerModel.valueOf(actorObj.get("playerModel").getAsString()));
                }
                if (actorObj.has("showNameTag") && !actorObj.get("showNameTag").isJsonNull()) {
                    actor.setShowNameTag(actorObj.get("showNameTag").getAsBoolean());
                }
                if (actorObj.has("skinFileName") && !actorObj.get("skinFileName").isJsonNull()) {
                    String skin = actorObj.get("skinFileName").getAsString();
                    requireSafeSkinReference(skin);
                    actor.setSkinFileName(skin);
                }
                if (actorObj.has("customRigId") && !actorObj.get("customRigId").isJsonNull()) {
                    actor.setCustomRigId(actorObj.get("customRigId").getAsString());
                }
                if (actorObj.has("customModelId") && !actorObj.get("customModelId").isJsonNull()) {
                    actor.setCustomModelId(actorObj.get("customModelId").getAsString());
                }
                if (actorObj.has("style") && actorObj.get("style").isJsonObject()) {
                    readStyleStrict(actor.getRigProfile().getStyle(), actorObj.getAsJsonObject("style"));
                }
                registry.registerActor(actor);
            }
        }
        if (root.has("groups")) {
            JsonArray groupsArray = root.getAsJsonArray("groups");
            var seenGroups = new java.util.HashSet<UUID>();
            for (JsonElement element : groupsArray) {
                if (!element.isJsonObject()) {
                    throw new IllegalArgumentException("非法演员组条目");
                }
                JsonObject groupObj = element.getAsJsonObject();
                UUID groupId = UUID.fromString(groupObj.get("groupId").getAsString());
                if (!seenGroups.add(groupId)) {
                    throw new IllegalArgumentException("重复演员组 UUID: " + groupId);
                }
                String name = groupObj.has("name") ? groupObj.get("name").getAsString() : "Actor Group";
                ActorGroup group = new ActorGroup(groupId, name);
                if (groupObj.has("randomSeed")) group.setRandomSeed(groupObj.get("randomSeed").getAsLong());
                if (groupObj.has("formationType")) {
                    group.setFormationType(ActorGroup.FormationType.valueOf(groupObj.get("formationType").getAsString()));
                }
                if (groupObj.has("formationSpacing")) {
                    float spacing = groupObj.get("formationSpacing").getAsFloat();
                    if (!Float.isFinite(spacing)) throw new IllegalArgumentException("非法阵型间距");
                    group.setFormationSpacing(spacing);
                }
                if (groupObj.has("delayPolicy")) {
                    group.setDelayPolicy(ActorGroup.DelayPolicy.valueOf(groupObj.get("delayPolicy").getAsString()));
                }
                if (groupObj.has("delayStepSeconds")) {
                    float step = groupObj.get("delayStepSeconds").getAsFloat();
                    if (!Float.isFinite(step)) throw new IllegalArgumentException("非法延迟步进");
                    group.setDelayStepSeconds(step);
                }
                if (groupObj.has("actorIds")) {
                    var seenMembers = new java.util.HashSet<UUID>();
                    for (JsonElement actorIdElement : groupObj.getAsJsonArray("actorIds")) {
                        UUID actorId = UUID.fromString(actorIdElement.getAsString());
                        if (!registry.contains(actorId)) {
                            throw new IllegalArgumentException("演员组引用不存在的演员: " + actorId);
                        }
                        if (!seenMembers.add(actorId)) {
                            throw new IllegalArgumentException("演员组包含重复成员: " + actorId);
                        }
                        group.addActor(actorId);
                    }
                }
                if (groupObj.has("groupClips") && groupObj.get("groupClips").isJsonArray()) {
                    for (JsonElement clipEl : groupObj.getAsJsonArray("groupClips")) {
                        if (!clipEl.isJsonObject()) continue;
                        var dto = GSON.fromJson(clipEl, com.director.timeline.persistence.TimelineModelPersistence.EntityClipDTO.class);
                        var restored = com.director.timeline.persistence.TimelineModelPersistence.entityClipFromDTO(dto);
                        if (restored != null) group.addGroupClip(restored);
                    }
                }
                registry.registerGroup(group);
            }
        }
    }

    /**
     * Reject path traversal and absolute paths; allow relative skin refs such as {@code skins/id.png}.
     */
    public static void requireSafeSkinReference(String skin) {
        if (skin == null || skin.isBlank()) {
            throw new IllegalArgumentException("皮肤路径为空");
        }
        String normalized = skin.replace('\\', '/').trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("皮肤路径为空");
        }
        if (normalized.startsWith("/") || normalized.matches("^[A-Za-z]:.*")) {
            throw new IllegalArgumentException("非法绝对皮肤路径: " + skin);
        }
        for (String segment : normalized.split("/")) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw new IllegalArgumentException("非法皮肤路径穿越: " + skin);
            }
        }
    }

    static void loadFromJson(ActorRegistry registry, JsonObject root) {
        String version = root.has("version") ? root.get("version").getAsString() : "1.0";
        LOGGER.debug("[ActorRegistryPersistence] 加载 ActorRegistry 版本: {}", version);

        if (root.has("actors")) {
            JsonArray actorsArray = root.getAsJsonArray("actors");
            var seenActors = new java.util.HashSet<UUID>();
            int loadedCount = 0;

            for (JsonElement element : actorsArray) {
                try {
                    JsonObject actorObj = element.getAsJsonObject();
                    UUID actorId = UUID.fromString(actorObj.get("actorId").getAsString());
                    String name = actorObj.get("name").getAsString();
                    String typeStr = actorObj.get("type").getAsString();
                    ActorType type = ActorType.valueOf(typeStr);

                    Actor actor = new Actor(actorId, name, type);
                    if (actorObj.has("limbBendMode")) {
                        try {
                            actor.setLimbBendMode(com.director.actor.rig.skeleton.LimbBendMode.valueOf(
                                    actorObj.get("limbBendMode").getAsString()));
                        } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException invalid) {
                            LOGGER.warn("[ActorRegistryPersistence] 演员 {} 的肢体弯曲模式无效，使用默认值", actorId);
                        }
                    }
                    if (actorObj.has("playerModel") && !actorObj.get("playerModel").isJsonNull()) {
                        try {
                            actor.setPlayerModel(Actor.PlayerModel.valueOf(actorObj.get("playerModel").getAsString()));
                        } catch (IllegalArgumentException | IllegalStateException ignored) {
                            // Unknown model values retain the legacy default appearance.
                        }
                    }
                    if (actorObj.has("showNameTag") && !actorObj.get("showNameTag").isJsonNull()) {
                        try {
                            actor.setShowNameTag(actorObj.get("showNameTag").getAsBoolean());
                        } catch (Exception ignored) {
                        }
                    }
                    if (actorObj.has("skinFileName")) {
                        try {
                            String skinFileName = actorObj.get("skinFileName").getAsString();
                            actor.setSkinFileName(skinFileName);
                        } catch (Exception ignored) {
                            // 旧版本或异常字段时忽略皮肤信息，保证兼容性
                        }
                    }
                    if (actorObj.has("customRigId")) {
                        try {
                            actor.setCustomRigId(actorObj.get("customRigId").getAsString());
                        } catch (Exception ignored) {
                            // 旧版本或异常字段时忽略自定义骨架绑定
                        }
                    }
                    if (actorObj.has("customModelId")) {
                        try {
                            actor.setCustomModelId(actorObj.get("customModelId").getAsString());
                        } catch (Exception ignored) {
                            // 旧版本或异常字段时忽略自定义模型绑定
                        }
                    }
                    if (actorObj.has("style") && actorObj.get("style").isJsonObject()) {
                        readStyle(actor.getRigProfile().getStyle(), actorObj.getAsJsonObject("style"));
                    }
                    if (!seenActors.add(actorId)) continue;
                    registry.registerActor(actor);
                    loadedCount++;

                } catch (Exception e) {
                    LOGGER.warn("[ActorRegistryPersistence] 加载 Actor 失败，跳过", e);
                }
            }

            LOGGER.info("[ActorRegistryPersistence] 加载 ActorRegistry: {} 个 Actor", loadedCount);
        }

        if (root.has("groups")) {
            JsonArray groupsArray = root.getAsJsonArray("groups");
            var seenGroups = new java.util.HashSet<UUID>();
            int loadedGroupCount = 0;
            for (JsonElement element : groupsArray) {
                try {
                    JsonObject groupObj = element.getAsJsonObject();
                    UUID groupId = UUID.fromString(groupObj.get("groupId").getAsString());
                    String name = groupObj.has("name") ? groupObj.get("name").getAsString() : "Actor Group";
                    ActorGroup group = new ActorGroup(groupId, name);
                    if (groupObj.has("randomSeed")) group.setRandomSeed(groupObj.get("randomSeed").getAsLong());

                    if (groupObj.has("formationType")) {
                        try {
                            group.setFormationType(ActorGroup.FormationType.valueOf(groupObj.get("formationType").getAsString()));
                        } catch (Exception ignored) {
                        }
                    }
                    if (groupObj.has("formationSpacing")) {
                        try {
                            float spacing = groupObj.get("formationSpacing").getAsFloat();
                            if (Float.isFinite(spacing)) group.setFormationSpacing(spacing);
                        } catch (Exception ignored) {
                        }
                    }
                    if (groupObj.has("delayPolicy")) {
                        try {
                            group.setDelayPolicy(ActorGroup.DelayPolicy.valueOf(groupObj.get("delayPolicy").getAsString()));
                        } catch (Exception ignored) {
                        }
                    }
                    if (groupObj.has("delayStepSeconds")) {
                        try {
                            float step = groupObj.get("delayStepSeconds").getAsFloat();
                            if (Float.isFinite(step)) group.setDelayStepSeconds(step);
                        } catch (Exception ignored) {
                        }
                    }
                    if (groupObj.has("actorIds")) {
                        for (JsonElement actorIdElement : groupObj.getAsJsonArray("actorIds")) {
                            try {
                                UUID actorId = UUID.fromString(actorIdElement.getAsString());
                                if (registry.contains(actorId)) {
                                    group.addActor(actorId);
                                }
                            } catch (Exception ignored) {
                            }
                        }
                    }
                    if (groupObj.has("groupClips") && groupObj.get("groupClips").isJsonArray()) {
                        for (JsonElement clipEl : groupObj.getAsJsonArray("groupClips")) {
                            try {
                                if (!clipEl.isJsonObject()) continue;
                                var dto = GSON.fromJson(clipEl, com.director.timeline.persistence.TimelineModelPersistence.EntityClipDTO.class);
                                var restored = com.director.timeline.persistence.TimelineModelPersistence.entityClipFromDTO(dto);
                                if (restored != null) group.addGroupClip(restored);
                            } catch (Exception ignored) {
                            }
                        }
                    }

                    if (!seenGroups.add(groupId)) continue;
                    registry.registerGroup(group);
                    loadedGroupCount++;
                } catch (Exception e) {
                    LOGGER.warn("[ActorRegistryPersistence] 加载 ActorGroup 失败，跳过", e);
                }
            }
            LOGGER.info("[ActorRegistryPersistence] 从文件加载 ActorGroup: {} 个", loadedGroupCount);
        }

    }

    /**
     * 检查是否有保存的 ActorRegistry 文件
     *
     * @return 如果文件存在则返回 true
     */
    public static boolean hasSavedData() {
        Path file = getActorRegistryFile();
        return file != null && !Files.notExists(file);
    }

    private static JsonObject writeStyle(RigProfileStyle style) {
        JsonObject out = new JsonObject();
        out.addProperty("motionScale", style.motionScale);
        out.addProperty("tempo", style.tempo);
        out.addProperty("leanBias", style.leanBias);
        out.addProperty("armExpressiveness", style.armExpressiveness);
        out.addProperty("legExpressiveness", style.legExpressiveness);
        return out;
    }

    private static void readStyle(RigProfileStyle style, JsonObject in) {
        style.motionScale = readStyleFloat(in, "motionScale", style.motionScale, 0.5f, 1.5f);
        style.tempo = readStyleFloat(in, "tempo", style.tempo, 0.7f, 1.3f);
        style.leanBias = readStyleFloat(in, "leanBias", style.leanBias, 0.5f, 1.5f);
        style.armExpressiveness = readStyleFloat(in, "armExpressiveness", style.armExpressiveness, 0.3f, 1.5f);
        style.legExpressiveness = readStyleFloat(in, "legExpressiveness", style.legExpressiveness, 0.3f, 1.5f);
    }

    /** Archive/txn strict style: non-finite values reject the whole snapshot. */
    private static void readStyleStrict(RigProfileStyle style, JsonObject in) {
        style.motionScale = readStyleFloatStrict(in, "motionScale", style.motionScale, 0.5f, 1.5f);
        style.tempo = readStyleFloatStrict(in, "tempo", style.tempo, 0.7f, 1.3f);
        style.leanBias = readStyleFloatStrict(in, "leanBias", style.leanBias, 0.5f, 1.5f);
        style.armExpressiveness = readStyleFloatStrict(in, "armExpressiveness", style.armExpressiveness, 0.3f, 1.5f);
        style.legExpressiveness = readStyleFloatStrict(in, "legExpressiveness", style.legExpressiveness, 0.3f, 1.5f);
    }

    private static float readStyleFloat(JsonObject in, String key, float fallback, float min, float max) {
        if (!in.has(key) || !in.get(key).isJsonPrimitive()) return fallback;
        try {
            float value = in.get(key).getAsFloat();
            if (!Float.isFinite(value)) return fallback;
            return Math.clamp(value, min, max);
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static float readStyleFloatStrict(JsonObject in, String key, float fallback, float min, float max) {
        if (!in.has(key) || in.get(key).isJsonNull()) return fallback;
        if (!in.get(key).isJsonPrimitive()) {
            throw new IllegalArgumentException("演员 style." + key + " 必须是数值");
        }
        float value;
        try {
            value = in.get(key).getAsFloat();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("演员 style." + key + " 无法解析为数值");
        }
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException("演员 style." + key + " 必须为有限数值");
        }
        return Math.clamp(value, min, max);
    }
}

