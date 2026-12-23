package com.director.core.container.persistence;

import com.director.core.container.AnimationMode;
import com.director.core.container.BlockStore;
import com.director.core.container.Container;
import com.director.core.container.ContainerAnimationPreset;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerState;
import com.director.core.container.ContainerType;
import com.director.persistence.AtomicFileWriter;
import com.director.persistence.PersistenceSaveStatus;
import com.director.timeline.container.ContainerTimelineService;
import com.director.util.WorldIdentifier;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtLong;
import net.minecraft.nbt.NbtSizeTracker;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Property;
import net.minecraft.util.Identifier;
import net.minecraft.util.Uuids;
import net.minecraft.util.math.BlockPos;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

/**
 * 容器持久化管理：按存档（世界）保存/加载容器与方块数据。
 */
public final class ContainerPersistence {
    private static final Logger LOGGER = LoggerFactory.getLogger(ContainerPersistence.class);
    private static final Path CONFIG_DIR = Paths.get("config", "director", "containers");
    private static final int SCHEMA_VERSION = 1;
    private static final int MAX_CONTAINERS = 10_000;
    public static final int MAX_ENTRIES_PER_CONTAINER = 1_000_000;
    private static final long MAX_TOTAL_BLOCK_ENTRIES = 4_000_000;
    private static final long MAX_TRACKED_NBT_BYTES = 512L * 1024 * 1024;
    private static final long AUTO_SAVE_DELAY_MS = 1200L;
    /** 单次服务端 tick 用于补齐脏容器编码的时间。一个脏容器仍会在本次 tick 里编码完。 */
    private static final long ENCODE_BUDGET_NS = 2_000_000L;
    private static final Object ENCODE_LOCK = new Object();
    /**
     * 串行化容器集合替换与容器磁盘写入的统一外层锁（B-R1-03）。
     * 严格锁顺序：{@code PERSISTENCE_WRITE_LOCK -> AUTO_SAVE_LOCK / ENCODE_LOCK}（无环、绝不在锁内等待其他线程）。
     */
    private static final Object PERSISTENCE_WRITE_LOCK = new Object();
    private static final Object AUTO_SAVE_LOCK = new Object();
    private static final int MAX_DEFERRED_EXIT_SNAPSHOTS = 4;
    private static final Map<UUID, EncodedContainer> encodedContainers = new HashMap<>();
    private static int encodedCompoundBuilds;
    private static volatile boolean loading = false;
    private static final java.util.concurrent.atomic.AtomicLong CONTAINER_REVISION = new java.util.concurrent.atomic.AtomicLong(1L);
    private static final java.util.concurrent.atomic.AtomicLong AUTO_SAVE_SEQ = new java.util.concurrent.atomic.AtomicLong(0L);
    private static volatile PendingAutoSaveRequest pendingAutoSaveRequest = null;
    /** B-R1-01: 导出尚未完全结束时退出世界捕获的有界、显式归属不可变快照，绝不写入其他世界。 */
    private static final Map<Path, DeferredExitSnapshot> DEFERRED_EXIT_SNAPSHOTS = new LinkedHashMap<>();
    /** 测试注入钩子（默认直连 VideoExportManager.getInstance().isExporting()）。 */
    private static volatile java.util.function.BooleanSupplier exportActiveChecker =
            () -> com.director.export.video.VideoExportManager.getInstance().isExporting();
    /** 测试注入钩子：仅在并发写盘回归测试中用于确定性触发写盘期间并发请求（生产始终为 null）。 */
    private static volatile Runnable beforeWriteVerifiedTestHook = null;

    /** 带世界与工程归属信息的延迟自动保存请求（LC-F03 / B-R1-02）。 */
    private record PendingAutoSaveRequest(
            Path targetFile,
            String worldIdentity,
            long worldSessionGen,
            long containerRevision,
            long requestSeq,
            long requestedAtMs
    ) {}

    /** 世界退出时因导出守卫暂缓而捕获的不可变压缩 NBT 快照（B-R1-01）。 */
    private record DeferredExitSnapshot(
            Path targetFile,
            byte[] compressedNbtBytes,
            long capturedSeq
    ) {}
    /** 恢复映射所属世界；同一世界重复加载时保留尚未被时间线消费的映射。 */
    private static Path recoveryMappingWorldPath = null;
    private static Path lastLoadedWorldFile = null;
    private static Path failedLoadFile = null;
    /** 按世界路径隔离的事务恢复写保护锁（ARC-R1-04：绝不扩大为全局锁影响其他正常世界）。 */
    private static final Set<Path> TRANSACTION_RECOVERY_BLOCKED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private ContainerPersistence() {}

    private static Path getContainerFile() {
        Path worldDir = getWorldDirectorDir();
        if (worldDir != null) {
            return worldDir.resolve("containers.dat");
        }
        return null;
    }

    private static Path getLegacyContainerFile() {
        String worldId = WorldIdentifier.getCurrentWorldId();
        if (worldId == null || worldId.isEmpty() || "default".equals(worldId)) {
            return null;
        }
        return CONFIG_DIR.resolve(worldId + "_containers.dat");
    }

    private static Path getWorldDirectorDir() {
        try {
            Path savePath = WorldIdentifier.getWorldSavePath();
            if (savePath != null) {
                return savePath.resolve("director");
            }
        } catch (Exception e) {
            LOGGER.debug("[ContainerPersistence] 无法解析当前世界存档目录", e);
        }
        return null;
    }

    /**
     * @return 是否成功写入当前存档目录；跳过保存时视为无失败
     */
    public static boolean saveForCurrentWorld(ContainerManager manager) {
        return saveForCurrentWorld(manager, -1L);
    }

    /**
     * 工程包容器字节流严格校验结果（纯只读）。
     */
    public record ArchiveValidation(
            int containerCount,
            Set<UUID> containerIds,
            Set<String> dimensionKeys
    ) {}

    /**
     * 将当前内存中的全部容器编码为压缩 NBT 字节流，供 {@code .director} 工程包另存为使用。
     * 不修改当前世界的磁盘容器存档；与加载端对称执行解码预算校验。
     */
    public static byte[] exportToBytes(ContainerManager manager) throws java.io.IOException {
        if (manager == null) {
            return new byte[0];
        }
        synchronized (PERSISTENCE_WRITE_LOCK) {
            List<Container> ordered = collectContainersInHierarchyOrder(manager);
            encodeDirtyWithinBudget(ordered, -1L);
            NbtCompound root = new NbtCompound();
            root.putInt("schemaVersion", SCHEMA_VERSION);
            root.putLong("timestamp", System.currentTimeMillis());
            NbtList list = new NbtList();
            for (Container c : ordered) {
                list.add(compoundForSave(c));
            }
            validateDecodeBudget(list);
            root.put("containers", list);
            var baos = new java.io.ByteArrayOutputStream();
            NbtIo.writeCompressed(root, baos);
            return baos.toByteArray();
        }
    }

    /**
     * 事务进入后等待任何已在执行中的容器自动保存写盘完成（配合 {@code TRANSACTION_ACTIVE} 消除 TOCTOU 竞态，LC-F03）。
     */
    public static void awaitActiveWriteCompletion() {
        synchronized (PERSISTENCE_WRITE_LOCK) {
            // 仅作内存与写锁屏障：此时 TRANSACTION_ACTIVE 已置位，后续自动保存不会再进入写盘。
        }
    }

    /**
     * 将容器管理器原子保存到显式目标路径（供协调事务提交与回滚使用）。
     */
    public static void saveToFile(ContainerManager manager, Path targetFile) throws java.io.IOException {
        Objects.requireNonNull(targetFile, "targetFile");
        Path absoluteTarget = targetFile.toAbsolutePath().normalize();
        synchronized (PERSISTENCE_WRITE_LOCK) {
            long capturedSeq;
            synchronized (AUTO_SAVE_LOCK) {
                capturedSeq = AUTO_SAVE_SEQ.get();
            }
            if (absoluteTarget.getParent() != null && !Files.exists(absoluteTarget.getParent())) {
                Files.createDirectories(absoluteTarget.getParent());
            }
            List<Container> ordered = manager == null ? List.of() : collectContainersInHierarchyOrder(manager);
            encodeDirtyWithinBudget(ordered, -1L);
            NbtCompound root = new NbtCompound();
            root.putInt("schemaVersion", SCHEMA_VERSION);
            root.putLong("timestamp", System.currentTimeMillis());
            NbtList list = new NbtList();
            for (Container c : ordered) {
                list.add(compoundForSave(c));
            }
            root.put("containers", list);
            Runnable testHook = beforeWriteVerifiedTestHook;
            if (testHook != null) {
                testHook.run();
            }
            writeVerified(absoluteTarget, root);
            clearPendingRequestIfCapturedVersionMatches(capturedSeq, absoluteTarget);
        }
    }

    /**
     * 校验压缩 NBT 字节流并返回解码结果（纯只读，不修改当前 ContainerManager）。
     */
    public static int validateArchiveBytes(byte[] bytes) throws java.io.IOException {
        return validateArchiveBytesStrict(bytes, MAX_TRACKED_NBT_BYTES).containerCount();
    }

    /**
     * 严格校验工程包容器压缩 NBT（ARC-05 / ARC-07 / ARC-09）：
     * <ul>
     *   <li>校验 NBT 解码追踪预算与容器/方块数量预算；</li>
     *   <li>拒绝重复容器 ID（不允许静默重分配）；</li>
     *   <li>拒绝非法父引用（悬空父节点、自引用或环）；</li>
     *   <li>拒绝非法或无法解析的方块状态 ID（不静默回退为空气）；</li>
     *   <li>收集全部容器 ID 与空间维度键供工程包一致性校验。</li>
     * </ul>
     */
    public static ArchiveValidation validateArchiveBytesStrict(byte[] bytes, long maxTrackedNbtBytes)
            throws java.io.IOException {
        if (bytes == null || bytes.length == 0) {
            return new ArchiveValidation(0, Set.of(), Set.of());
        }
        long trackerBudget = maxTrackedNbtBytes > 0 ? maxTrackedNbtBytes : MAX_TRACKED_NBT_BYTES;
        NbtCompound root = NbtIo.readCompressed(
                new java.io.ByteArrayInputStream(bytes),
                NbtSizeTracker.of(trackerBudget));
        NbtList list = containerList(root);
        validateDecodeBudget(list);
        validateArchiveRawEntries(list);
        DecodedContainers decoded = decodeContainers(list);
        if (decoded.repairedDuplicateIds() > 0) {
            throw new IllegalArgumentException("工程包包含 " + decoded.repairedDuplicateIds() + " 个重复容器 ID，已拒绝加载");
        }
        if (decoded.isolatedParentReferences() > 0) {
            throw new IllegalArgumentException("工程包包含非法容器父级引用，已拒绝加载");
        }
        Set<UUID> ids = new LinkedHashSet<>();
        Set<String> dims = new LinkedHashSet<>();
        for (Container c : decoded.orderedContainers()) {
            ids.add(c.getId());
            if (c.getLevelKey() != null && c.getLevelKey().getValue() != null) {
                dims.add(c.getLevelKey().getValue().toString());
            }
        }
        return new ArchiveValidation(
                decoded.orderedContainers().size(),
                Collections.unmodifiableSet(ids),
                Collections.unmodifiableSet(dims));
    }

    private static void validateArchiveRawEntries(NbtList list) {
        Map<UUID, UUID> parentMap = new LinkedHashMap<>();
        Set<UUID> seenIds = new LinkedHashSet<>();
        boolean registryReady = false;
        try {
            registryReady = Registries.BLOCK != null && Registries.BLOCK.size() > 0;
        } catch (Throwable ignored) {
            registryReady = false;
        }

        for (int i = 0; i < list.size(); i++) {
            final int idx = i;
            NbtCompound tag = list.getCompound(i).orElseThrow(
                    () -> new IllegalArgumentException("容器条目 " + idx + " 格式无效"));
            UUID id = tag.getIntArray("id").map(Uuids::toUuid).orElseThrow(
                    () -> new IllegalArgumentException("容器条目 " + idx + " 缺少合法 UUID"));
            if (!seenIds.add(id)) {
                throw new IllegalArgumentException("工程包包含重复容器 ID: " + id);
            }
            tag.getIntArray("parent").map(Uuids::toUuid).ifPresent(parentId -> parentMap.put(id, parentId));

            if (tag.contains("snapshots")) {
                NbtList snaps = tag.getList("snapshots").orElseGet(NbtList::new);
                for (int s = 0; s < snaps.size(); s++) {
                    NbtCompound snap = snaps.getCompound(s).orElse(null);
                    if (snap == null) continue;
                    NbtCompound stateTag = snap.getCompound("state").orElse(null);
                    String blockName = stateTag != null ? stateTag.getString("name", "") : "";
                    Identifier blockId = Identifier.tryParse(blockName);
                    if (blockId == null || blockName.isBlank()) {
                        throw new IllegalArgumentException("容器快照包含非法方块状态名称: '" + blockName + "'");
                    }
                    if (registryReady && !"minecraft:air".equals(blockId.toString()) && !Registries.BLOCK.containsId(blockId)) {
                        throw new IllegalArgumentException("工程包包含当前运行环境无法解析的方块状态（缺少对应模组/注册表项）: " + blockId);
                    }
                }
            }
        }

        // 检查父级引用是否存在悬空、自引用或循环
        for (Map.Entry<UUID, UUID> entry : parentMap.entrySet()) {
            UUID childId = entry.getKey();
            UUID parentId = entry.getValue();
            if (!seenIds.contains(parentId)) {
                throw new IllegalArgumentException("容器 " + childId + " 引用了不存在的父容器: " + parentId);
            }
            if (childId.equals(parentId)) {
                throw new IllegalArgumentException("容器层级存在自引用: " + childId);
            }
            Set<UUID> visited = new HashSet<>();
            UUID cursor = childId;
            while (cursor != null) {
                if (!visited.add(cursor)) {
                    throw new IllegalArgumentException("容器层级存在循环引用: " + cursor);
                }
                cursor = parentMap.get(cursor);
            }
        }
    }

    /**
     * 从压缩 NBT 字节流恢复容器层级到指定 ContainerManager（供加载 {@code .director} 工程包使用）。
     * 先完整解码校验，通过后再替换内存容器。
     */
    public static int importFromBytes(byte[] bytes, ContainerManager manager) throws java.io.IOException {
        if (manager == null || bytes == null || bytes.length == 0) {
            return 0;
        }
        NbtCompound root = NbtIo.readCompressed(
                new java.io.ByteArrayInputStream(bytes),
                NbtSizeTracker.of(MAX_TRACKED_NBT_BYTES));
        DecodedContainers decoded = decodeContainers(containerList(root));
        synchronized (PERSISTENCE_WRITE_LOCK) {
            clearEncodedCache();
            invalidatePendingAutoSaveOnContainerReplacement();
            loading = true;
            try {
                manager.clear();
                manager.restoreHierarchyBulk(decoded.roots());
            } finally {
                loading = false;
            }
        }
        return decoded.orderedContainers().size();
    }

    /**
     * 完整替换语义的容器导入（ARC-02）：
     * 当 {@code bytes} 为空时清空当前 {@code ContainerManager}（在 {@code loading=true} 下不修改世界方块）；
     * 非空时解码并整体替换。
     */
    public static int importFromBytesOrClear(byte[] bytes, ContainerManager manager) throws java.io.IOException {
        if (manager == null) {
            return 0;
        }
        if (bytes == null || bytes.length == 0) {
            synchronized (PERSISTENCE_WRITE_LOCK) {
                clearEncodedCache();
                invalidatePendingAutoSaveOnContainerReplacement();
                loading = true;
                try {
                    manager.clear();
                } finally {
                    loading = false;
                }
            }
            return 0;
        }
        return importFromBytes(bytes, manager);
    }

    /**
     * @param encodeBudgetNanos 小于 0 时把所有脏容器编码完。非负时，编完一个容器后若已超过预算且后面还有脏容器，则留到下一 tick。
     */
    private static boolean saveForCurrentWorld(ContainerManager manager, long encodeBudgetNanos) {
        if (manager == null || loading) {
            return true;
        }
        Path file = getContainerFile();
        if (file == null) {
            LOGGER.debug("[ContainerPersistence] 当前无活动存档目录，跳过保存");
            return false;
        }
        return saveToTargetInternal(manager, file.toAbsolutePath().normalize(), encodeBudgetNanos, null);
    }

    private static boolean saveToTargetInternal(ContainerManager manager,
                                                Path normalizedFile,
                                                long encodeBudgetNanos,
                                                PendingAutoSaveRequest expectedRequest) {
        if (manager == null || loading || normalizedFile == null) {
            return true;
        }
        synchronized (PERSISTENCE_WRITE_LOCK) {
            long capturedSeq;
            synchronized (AUTO_SAVE_LOCK) {
                capturedSeq = expectedRequest != null ? expectedRequest.requestSeq() : AUTO_SAVE_SEQ.get();
            }
            try {
                if (normalizedFile.equals(failedLoadFile)
                        || isTransactionRecoveryBlocked(normalizedFile)) {
                    PersistenceSaveStatus.reportFailure(PersistenceSaveStatus.Domain.CONTAINER,
                            PersistenceSaveStatus.SOURCE_CONTAINER,
                            "gui.director.status.save_container_locked", normalizedFile);
                    LOGGER.warn("[ContainerPersistence] 当前容器存档处于恢复保护锁定状态，保留原文件: {}", normalizedFile);
                    return false;
                }
                if (normalizedFile.getParent() != null && !Files.exists(normalizedFile.getParent())) {
                    Files.createDirectories(normalizedFile.getParent());
                }
                List<Container> ordered = collectContainersInHierarchyOrder(manager);
                if (!encodeDirtyWithinBudget(ordered, encodeBudgetNanos)) {
                    return false;
                }
                NbtCompound root = new NbtCompound();
                root.putInt("schemaVersion", SCHEMA_VERSION);
                root.putLong("timestamp", System.currentTimeMillis());
                NbtList list = new NbtList();
                for (Container c : ordered) {
                    list.add(compoundForSave(c));
                }
                root.put("containers", list);
                ContainerTimelineService.initialize();
                Map<UUID, Map<UUID, String>> recoveryTargets =
                    ContainerTimelineService.requireInitialized().getContainerRecoveryMapping();
                if (!recoveryTargets.isEmpty()) {
                    root.put("uuidRecovery", encodeRecoveryTargets(recoveryTargets));
                }
                Runnable testHook = beforeWriteVerifiedTestHook;
                if (testHook != null) {
                    testHook.run();
                }
                writeVerified(normalizedFile, root);
                LOGGER.debug("[ContainerPersistence] 已保存容器数据: {}", normalizedFile);
                clearPendingRequestIfCapturedVersionMatches(capturedSeq, normalizedFile);
                synchronized (AUTO_SAVE_LOCK) {
                    DeferredExitSnapshot deferred = DEFERRED_EXIT_SNAPSHOTS.get(normalizedFile);
                    if (deferred != null && deferred.capturedSeq() <= capturedSeq) {
                        DEFERRED_EXIT_SNAPSHOTS.remove(normalizedFile);
                    }
                }
                PersistenceSaveStatus.reportSuccess(PersistenceSaveStatus.Domain.CONTAINER,
                        PersistenceSaveStatus.SOURCE_CONTAINER);
                return true;
            } catch (Exception e) {
                LOGGER.warn("[ContainerPersistence] 保存容器数据失败: {}", e.getMessage(), e);
                PersistenceSaveStatus.reportFailure(PersistenceSaveStatus.Domain.CONTAINER,
                        PersistenceSaveStatus.SOURCE_CONTAINER, e.getMessage(), normalizedFile);
                return false;
            }
        }
    }

    public static void loadForCurrentWorld(ContainerManager manager) {
        if (manager == null) {
            return;
        }
        Path file = getContainerFile();
        Path legacy = getLegacyContainerFile();
        if (file == null) {
            ContainerTimelineService.initialize();
            ContainerTimelineService.requireInitialized().clearContainerRecoveryMapping();
            recoveryMappingWorldPath = null;
            LOGGER.debug("[ContainerPersistence] 当前无活动存档目录，跳过加载");
            return;
        }

        // 加载期间置位，避免 clear() 触发时间线片段删除并回写覆盖存档。
        Path worldFile = file.toAbsolutePath().normalize();
        // R1-06: 在读取容器数据之前先完成未完成事务恢复，防止先读旧数据再恢复磁盘导致内存与磁盘分裂
        if (worldFile.getParent() != null) {
            var txRecovery = com.director.persistence.ProjectLoadTransaction.recoverIncompleteTransaction(worldFile.getParent());
            if (txRecovery == com.director.persistence.ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED) {
                failedLoadFile = worldFile;
                setTransactionRecoveryBlocked(worldFile, true);
                LOGGER.error("[ContainerPersistence] 检测到未完成工程事务恢复失败，拒绝加载半提交容器并锁定写入: {}", worldFile);
                return;
            }
        }
        // B-R1-01: 先尝试将之前因导出守卫暂存的世界退出不可变快照落盘到各自原世界目录（绝不写入当前新世界）
        drainDeferredExitSnapshots();

        boolean saveAfterLoad = false;
        synchronized (PERSISTENCE_WRITE_LOCK) {
            clearEncodedCache();
            invalidatePendingAutoSaveOnContainerReplacement();
            loading = true;
            try {
            ContainerTimelineService.initialize();
            boolean sameWorld = file.equals(recoveryMappingWorldPath);
            if (!sameWorld) {
                ContainerTimelineService.requireInitialized().setContainerRecoveryMapping(Map.of());
                recoveryMappingWorldPath = file;
            }
            boolean retainingCurrentWorld = worldFile.equals(lastLoadedWorldFile) || worldFile.equals(failedLoadFile);
            if (!retainingCurrentWorld) {
                manager.clear();
            }

            // 自动迁移：世界目录优先；若世界目录没有但旧 config 存在，迁移一次
            if (!Files.exists(file) && legacy != null && Files.exists(legacy) && !legacy.equals(file)) {
                try {
                    if (!Files.exists(file.getParent())) {
                        Files.createDirectories(file.getParent());
                    }
                    Files.copy(legacy, file);
                    LOGGER.info("[ContainerPersistence] 已迁移容器存档到世界目录: {} -> {}", legacy, file);
                } catch (Exception e) {
                    LOGGER.warn("[ContainerPersistence] 迁移容器存档失败: {}", e.getMessage(), e);
                }
            }
            if (Files.notExists(file)) {
                if (retainingCurrentWorld && worldFile.equals(failedLoadFile)) {
                    LOGGER.warn("[ContainerPersistence] 待恢复的容器存档不存在: {}", file);
                    return;
                }
                if (retainingCurrentWorld) manager.clear();
                ContainerTimelineService.requireInitialized().clearContainerRecoveryMapping();
                recoveryMappingWorldPath = null;
                lastLoadedWorldFile = worldFile;
                failedLoadFile = null;
                LOGGER.info("[ContainerPersistence] 未找到容器存档，使用默认容器 (世界: {})", WorldIdentifier.getCurrentWorldId());
                return;
            }

            NbtCompound root = NbtIo.readCompressed(file, NbtSizeTracker.of(MAX_TRACKED_NBT_BYTES));
            NbtList list = containerList(root);
            DecodedContainers decoded = decodeContainers(list);
            Map<UUID, Map<UUID, String>> recoveryTargets = mergeRecoveryTargets(
                decodeRecoveryTargets(root.getCompound("uuidRecovery").orElseGet(NbtCompound::new)),
                decoded.recoveryTargets());
            if (retainingCurrentWorld) manager.clear();
            manager.restoreHierarchyBulk(decoded.roots());
            int conflicts = manager.countOwnershipConflicts();
            long unbound = decoded.orderedContainers().stream()
                    .filter(c -> !c.isGroup() && c.getBlockCount() > 0 && c.getLevelKey() == null).count();
            if (conflicts > 0 || unbound > 0) {
                LOGGER.warn("[ContainerPersistence] 归属重叠坐标 {} 个，未绑定维度的非空容器 {} 个。保留原归属，请检查维度绑定。", conflicts, unbound);
            }
            // DIR-040-02: non-destructive load-time audit for historical snow pollution in container snapshots.
            for (Container loaded : decoded.orderedContainers()) {
                if (loaded == null || loaded.isGroup() || loaded.getBlockStore().isEmpty()) {
                    continue;
                }
                var snowAudit = com.director.season.SeasonComposition.auditContainerSnow(loaded);
                if (!snowAudit.cleanablePositions().isEmpty()) {
                    LOGGER.warn(
                            "[ContainerPersistence] 容器 '{}' 快照中检测到 {} 个积雪方块（1层={}，多层={}）",
                            loaded.getName(),
                            snowAudit.cleanablePositions().size(),
                            snowAudit.singleLayerCount(),
                            snowAudit.multiLayerCount());
                }
            }

            // 容器存档先于时间线加载。映射保留在服务中，时间线模型绑定或重载时再统一应用。
            // 修复后的容器存档可能在同一世界初始化流程中再次加载；此时不能丢掉仍待时间线消费的映射。
            if (!sameWorld || !recoveryTargets.isEmpty()) {
                ContainerTimelineService.requireInitialized().setContainerRecoveryMapping(recoveryTargets);
            }

            if (decoded.repairedDuplicateIds() > 0) {
                LOGGER.warn("[ContainerPersistence] 加载时修复了 {} 个重复容器 ID", decoded.repairedDuplicateIds());
                saveAfterLoad = true;
            }
            if (decoded.isolatedParentReferences() > 0) {
                LOGGER.warn("[ContainerPersistence] {} 个父引用指向重复 ID，因目标不唯一已隔离为根容器",
                    decoded.isolatedParentReferences());
            }
            LOGGER.info("[ContainerPersistence] 已加载 {} 个容器 (世界: {})", decoded.orderedContainers().size(), WorldIdentifier.getCurrentWorldId());
            lastLoadedWorldFile = worldFile;
            failedLoadFile = null;
        } catch (Exception e) {
            failedLoadFile = worldFile;
            lastLoadedWorldFile = null;
            ContainerTimelineService.requireInitialized().clearContainerRecoveryMapping();
            recoveryMappingWorldPath = null;
            LOGGER.warn("[ContainerPersistence] 加载容器数据失败: {}", e.getMessage(), e);
        } finally {
            loading = false;
        }
        }
        if (saveAfterLoad) {
            saveForCurrentWorld(manager);
        }
    }

    /**
     * Loads only after the active world file changes. Useful at UI/server lifecycle
     * boundaries where several components may request the same synchronization.
     */
    public static void loadForCurrentWorldIfChanged(ContainerManager manager) {
        Path file = getContainerFile();
        if (file != null && file.toAbsolutePath().normalize().equals(lastLoadedWorldFile)) {
            return;
        }
        loadForCurrentWorld(manager);
    }

    public static boolean hasFailedLoadForCurrentWorld() {
        Path file = getContainerFile();
        return file != null && (file.toAbsolutePath().normalize().equals(failedLoadFile)
                || isTransactionRecoveryBlocked(file));
    }

    public static boolean isTransactionRecoveryBlocked(Path containersFile) {
        return containersFile != null && TRANSACTION_RECOVERY_BLOCKED.contains(containersFile.toAbsolutePath().normalize());
    }

    public static void setTransactionRecoveryBlocked(Path containersFile, boolean blocked) {
        if (containersFile == null) {
            return;
        }
        Path normalized = containersFile.toAbsolutePath().normalize();
        if (blocked) {
            TRANSACTION_RECOVERY_BLOCKED.add(normalized);
        } else {
            TRANSACTION_RECOVERY_BLOCKED.remove(normalized);
        }
    }

    /** 当前容器域是否存在属于当前世界且尚未落盘的修改（用于打开工程前的完整未保存检查，ARC-R1-07 / LC-F03 / B-R1-02）。 */
    public static boolean isPendingAutoSave() {
        PendingAutoSaveRequest req;
        long currentRev;
        synchronized (AUTO_SAVE_LOCK) {
            req = pendingAutoSaveRequest;
            currentRev = CONTAINER_REVISION.get();
        }
        if (req == null || req.containerRevision() != currentRev) {
            return false;
        }
        Path currentFile = getContainerFile();
        if (currentFile == null || !currentFile.toAbsolutePath().normalize().equals(req.targetFile())) {
            return false;
        }
        if (req.worldIdentity() != null) {
            String currentIdentity = currentReliableWorldIdentityOrNull();
            if (currentIdentity == null || !req.worldIdentity().equals(currentIdentity)) {
                return false;
            }
        }
        return true;
    }

    public static boolean isLoading() {
        return loading;
    }

    /** C3-01: 只读暴露单调递增的容器自动保存请求序号（供归档 dirty 判定，不改变现有自动保存语义）。 */
    public static long getAutoSaveRequestSeq() {
        return AUTO_SAVE_SEQ.get();
    }

    public static void requestAutoSave() {
        if (loading) {
            return;
        }
        // 如果ContainerManager正在初始化，跳过自动保存以避免无限递归
        if (ContainerManager.isInitializing()) {
            return;
        }
        Path file = getContainerFile();
        if (file == null) {
            LOGGER.debug("[ContainerPersistence] 无有效世界存档路径，跳过注册自动保存请求");
            return;
        }
        Path normalized = file.toAbsolutePath().normalize();
        String worldIdentity = currentReliableWorldIdentityOrNull();
        long sessionGen = com.director.client.WorldPlaySession.currentGeneration();
        // B-R1-02: 请求序号生成与发布在 AUTO_SAVE_LOCK 内原子完成，杜绝并发版本倒退
        synchronized (AUTO_SAVE_LOCK) {
            long rev = CONTAINER_REVISION.get();
            long seq = AUTO_SAVE_SEQ.incrementAndGet();
            pendingAutoSaveRequest = new PendingAutoSaveRequest(
                    normalized, worldIdentity, sessionGen, rev, seq, System.currentTimeMillis());
        }
    }

    public static void tickAutoSave(ContainerManager manager) {
        drainDeferredExitSnapshots();
        PendingAutoSaveRequest req = pendingAutoSaveRequest;
        if (req == null || loading || manager == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - req.requestedAtMs() < AUTO_SAVE_DELAY_MS) {
            return;
        }
        executePendingAutoSave(manager, ENCODE_BUDGET_NS, null);
    }

    public static void flushPendingAutoSave(ContainerManager manager) {
        drainDeferredExitSnapshots();
        if (pendingAutoSaveRequest == null || loading || manager == null) {
            return;
        }
        executePendingAutoSave(manager, -1L, null);
    }

    /**
     * 在服务端停止等显式世界退出边界落盘待保存的容器修改（LC-F03 / B-R1-01）：
     * <ul>
     *   <li>即使客户端已先清理 {@link WorldIdentifier} 缓存或轮换会话，只要目标路径与容器代次仍匹配，即可完成原世界落盘；</li>
     *   <li>若此时工程事务仍在进行，绝不绕过事务保护强行写入，明确记录失败状态并返回 {@code false}；</li>
     *   <li>若此时视频导出尚未完全结束，仍尊重导出守卫返回 {@code false}，同时捕获归属明确的不可变压缩快照，
     *       待导出结束后自动落盘至原世界目录，绝不在切入新世界时静默丢失原世界唯一未保存数据。</li>
     * </ul>
     */
    public static boolean flushPendingAutoSaveForWorld(ContainerManager manager, Path expectedContainersFile) {
        if (pendingAutoSaveRequest == null || loading || manager == null || expectedContainersFile == null) {
            return true;
        }
        return executePendingAutoSave(manager, -1L, expectedContainersFile.toAbsolutePath().normalize());
    }

    /**
     * 将导出期间退出世界所暂存的不可变快照安全落盘至各自原始世界目录（B-R1-01）。
     *
     * @return 成功落盘的暂存快照数量
     */
    public static int drainDeferredExitSnapshots() {
        if (com.director.persistence.ProjectLoadTransaction.isTransactionActive()
                || exportActiveChecker.getAsBoolean()) {
            return 0;
        }
        List<DeferredExitSnapshot> snapshots;
        synchronized (AUTO_SAVE_LOCK) {
            if (DEFERRED_EXIT_SNAPSHOTS.isEmpty()) {
                return 0;
            }
            snapshots = new ArrayList<>(DEFERRED_EXIT_SNAPSHOTS.values());
        }
        int drained = 0;
        synchronized (PERSISTENCE_WRITE_LOCK) {
            if (com.director.persistence.ProjectLoadTransaction.isTransactionActive()
                    || exportActiveChecker.getAsBoolean()) {
                return 0;
            }
            for (DeferredExitSnapshot snap : snapshots) {
                Path target = snap.targetFile();
                if (target.equals(failedLoadFile) || isTransactionRecoveryBlocked(target)) {
                    LOGGER.warn("[ContainerPersistence] 暂存退出快照目标处于恢复保护锁定状态，跳过写入: {}", target);
                    continue;
                }
                try {
                    if (target.getParent() != null && !Files.exists(target.getParent())) {
                        Files.createDirectories(target.getParent());
                    }
                    final byte[] bytes = snap.compressedNbtBytes();
                    AtomicFileWriter.write(target, tmp -> Files.write(tmp, bytes));
                    synchronized (AUTO_SAVE_LOCK) {
                        DeferredExitSnapshot current = DEFERRED_EXIT_SNAPSHOTS.get(target);
                        if (current != null && current.capturedSeq() <= snap.capturedSeq()) {
                            DEFERRED_EXIT_SNAPSHOTS.remove(target);
                        }
                    }
                    drained++;
                    LOGGER.info("[ContainerPersistence] 已完成暂存世界退出容器快照落盘: {}", target);
                } catch (Exception e) {
                    LOGGER.warn("[ContainerPersistence] 暂存世界退出快照落盘失败 {}: {}", target, e.getMessage());
                    PersistenceSaveStatus.reportFailure(PersistenceSaveStatus.Domain.CONTAINER,
                            PersistenceSaveStatus.SOURCE_CONTAINER, e.getMessage(), target);
                }
            }
        }
        return drained;
    }

    /** 当前是否存在待落盘的退出世界暂存快照（用于状态诊断与回归测试，B-R1-01）。 */
    public static int deferredExitSnapshotCount() {
        synchronized (AUTO_SAVE_LOCK) {
            return DEFERRED_EXIT_SNAPSHOTS.size();
        }
    }

    private static boolean executePendingAutoSave(ContainerManager manager,
                                                  long encodeBudgetNanos,
                                                  Path explicitExpectedTarget) {
        synchronized (PERSISTENCE_WRITE_LOCK) {
            PendingAutoSaveRequest req;
            long currentRev;
            synchronized (AUTO_SAVE_LOCK) {
                req = pendingAutoSaveRequest;
                currentRev = CONTAINER_REVISION.get();
            }
            if (req == null || loading || manager == null) {
                return true;
            }
            if (req.containerRevision() != currentRev) {
                LOGGER.warn("[ContainerPersistence] 拒绝过期容器代次的自动保存请求（reqRev={}, currentRev={}）",
                        req.containerRevision(), currentRev);
                clearPendingRequestExact(req);
                return false;
            }

            boolean txActive = com.director.persistence.ProjectLoadTransaction.isTransactionActive();
            boolean exporting = exportActiveChecker.getAsBoolean();
            if (txActive) {
                if (explicitExpectedTarget != null) {
                    LOGGER.warn("[ContainerPersistence] 退出世界时工程事务仍在进行，尊重事务边界拒绝覆盖写入: {}", explicitExpectedTarget);
                    PersistenceSaveStatus.reportFailure(PersistenceSaveStatus.Domain.CONTAINER,
                            PersistenceSaveStatus.SOURCE_CONTAINER,
                            "退出世界时工程切换事务仍在进行，未覆盖事务写入", explicitExpectedTarget);
                } else {
                    LOGGER.debug("[ContainerPersistence] 工程事务进行中，暂缓容器自动保存并保留脏状态");
                }
                return false;
            }
            if (exporting) {
                if (explicitExpectedTarget != null && explicitExpectedTarget.equals(req.targetFile())) {
                    // B-R1-01: 尊重导出守卫返回 false，但捕获归属明确的不可变压缩快照，防止切入新世界后丢失原世界修改
                    try {
                        byte[] snapshotBytes = exportToBytes(manager);
                        synchronized (AUTO_SAVE_LOCK) {
                            while (DEFERRED_EXIT_SNAPSHOTS.size() >= MAX_DEFERRED_EXIT_SNAPSHOTS
                                    && !DEFERRED_EXIT_SNAPSHOTS.containsKey(req.targetFile())) {
                                Path oldest = DEFERRED_EXIT_SNAPSHOTS.keySet().iterator().next();
                                DEFERRED_EXIT_SNAPSHOTS.remove(oldest);
                            }
                            DEFERRED_EXIT_SNAPSHOTS.put(req.targetFile(),
                                    new DeferredExitSnapshot(req.targetFile(), snapshotBytes, req.requestSeq()));
                        }
                        LOGGER.warn("[ContainerPersistence] 退出世界时视频导出尚未结束，已捕获原世界不可变容器快照等待导出结束后落盘: {}",
                                req.targetFile());
                        PersistenceSaveStatus.reportFailure(PersistenceSaveStatus.Domain.CONTAINER,
                                PersistenceSaveStatus.SOURCE_CONTAINER,
                                "视频导出尚未结束，已暂存退出容器快照等待落盘", req.targetFile());
                    } catch (Exception e) {
                        LOGGER.error("[ContainerPersistence] 捕获退出世界容器快照失败: {}", e.getMessage(), e);
                        PersistenceSaveStatus.reportFailure(PersistenceSaveStatus.Domain.CONTAINER,
                                PersistenceSaveStatus.SOURCE_CONTAINER,
                                "捕获退出世界容器快照失败: " + e.getMessage(), req.targetFile());
                    }
                    return false;
                }
                LOGGER.debug("[ContainerPersistence] 视频导出进行中，暂缓容器自动保存并保留脏状态");
                return false;
            }

            if (explicitExpectedTarget != null) {
                if (!explicitExpectedTarget.equals(req.targetFile())) {
                    LOGGER.warn("[ContainerPersistence] 拒绝跨世界退出落盘（reqTarget={}, expectedTarget={}）",
                            req.targetFile(), explicitExpectedTarget);
                    clearPendingRequestExact(req);
                    return false;
                }
                return saveToTargetInternal(manager, req.targetFile(), encodeBudgetNanos, req);
            }

            Path currentFile = getContainerFile();
            if (currentFile == null) {
                LOGGER.warn("[ContainerPersistence] 当前无活动世界目录，拒绝执行旧世界容器自动保存（reqTarget={}）",
                        req.targetFile());
                return false;
            }
            Path normalizedCurrent = currentFile.toAbsolutePath().normalize();
            if (!normalizedCurrent.equals(req.targetFile())) {
                LOGGER.warn("[ContainerPersistence] 拦截跨世界容器自动保存污染（reqTarget={}, currentTarget={}）",
                        req.targetFile(), normalizedCurrent);
                clearPendingRequestExact(req);
                return false;
            }
            long currentSessionGen = com.director.client.WorldPlaySession.currentGeneration();
            if (req.worldSessionGen() != currentSessionGen) {
                LOGGER.warn("[ContainerPersistence] 拦截过期会话的容器自动保存（reqSession={}, currentSession={}）",
                        req.worldSessionGen(), currentSessionGen);
                clearPendingRequestExact(req);
                return false;
            }
            String currentIdentity = currentReliableWorldIdentityOrNull();
            if (req.worldIdentity() != null && (currentIdentity == null || !req.worldIdentity().equals(currentIdentity))) {
                LOGGER.warn("[ContainerPersistence] 拦截世界身份不匹配或不可用的容器自动保存（reqId={}, currentId={}）",
                        req.worldIdentity(), currentIdentity);
                clearPendingRequestExact(req);
                return false;
            }
            return saveToTargetInternal(manager, req.targetFile(), encodeBudgetNanos, req);
        }
    }

    private static void invalidatePendingAutoSaveOnContainerReplacement() {
        synchronized (AUTO_SAVE_LOCK) {
            CONTAINER_REVISION.incrementAndGet();
            pendingAutoSaveRequest = null;
        }
    }

    /**
     * B-R1-02: 仅按捕获的版本序号清除待保存请求，绝不因目标路径相同而清除写盘期间新产生的请求。
     */
    private static void clearPendingRequestIfCapturedVersionMatches(long capturedSeq, Path savedTarget) {
        synchronized (AUTO_SAVE_LOCK) {
            PendingAutoSaveRequest current = pendingAutoSaveRequest;
            if (current == null) {
                return;
            }
            if (current.requestSeq() <= capturedSeq
                    && savedTarget != null && savedTarget.equals(current.targetFile())) {
                pendingAutoSaveRequest = null;
            }
        }
    }

    private static void clearPendingRequestExact(PendingAutoSaveRequest expected) {
        if (expected == null) {
            return;
        }
        synchronized (AUTO_SAVE_LOCK) {
            if (pendingAutoSaveRequest != null && pendingAutoSaveRequest.requestSeq() == expected.requestSeq()) {
                pendingAutoSaveRequest = null;
            }
        }
    }

    /** 仅供自动化回归测试注入导出状态检测器（传 null 恢复默认 VideoExportManager 检测）。 */
    public static void setExportActiveCheckerForTests(java.util.function.BooleanSupplier checker) {
        exportActiveChecker = checker != null
                ? checker
                : () -> com.director.export.video.VideoExportManager.getInstance().isExporting();
    }

    /** 仅供确定性并发测试在写盘前注入回调（生产始终为 null）。 */
    public static void setBeforeWriteVerifiedTestHook(Runnable hook) {
        beforeWriteVerifiedTestHook = hook;
    }

    /** 仅供测试清理暂存的退出快照。 */
    public static void clearDeferredExitSnapshotsForTests() {
        synchronized (AUTO_SAVE_LOCK) {
            DEFERRED_EXIT_SNAPSHOTS.clear();
        }
    }

    private static String currentReliableWorldIdentityOrNull() {
        try {
            var binding = com.director.persistence.ProjectWorldBinding.captureCurrent();
            return (binding != null && binding.reliable()) ? binding.worldIdentity() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    record DecodedContainers(
            List<Container> orderedContainers,
            List<Container> roots,
            Map<UUID, Map<UUID, String>> recoveryTargets,
            int repairedDuplicateIds,
            int isolatedParentReferences) {}

    private record PersistedTimestamps(long created, long modified) {}

    private static NbtCompound encodeRecoveryTargets(Map<UUID, Map<UUID, String>> recoveryTargets) {
        NbtCompound root = new NbtCompound();
        recoveryTargets.forEach((originalId, targets) -> {
            if (originalId == null || targets == null || targets.size() < 2) {
                return;
            }
            NbtCompound encodedTargets = new NbtCompound();
            targets.forEach((recoveredId, name) -> {
                if (recoveredId != null) {
                    encodedTargets.putString(recoveredId.toString(), Objects.requireNonNullElse(name, ""));
                }
            });
            if (encodedTargets.getKeys().size() >= 2) {
                root.put(originalId.toString(), encodedTargets);
            }
        });
        return root;
    }

    private static Map<UUID, Map<UUID, String>> decodeRecoveryTargets(NbtCompound root) {
        Map<UUID, Map<UUID, String>> recoveryTargets = new LinkedHashMap<>();
        for (String originalKey : root.getKeys()) {
            try {
                UUID originalId = UUID.fromString(originalKey);
                NbtCompound encodedTargets = root.getCompound(originalKey).orElse(null);
                if (encodedTargets == null) {
                    continue;
                }
                Map<UUID, String> targets = new LinkedHashMap<>();
                for (String recoveredKey : encodedTargets.getKeys()) {
                    try {
                        targets.put(UUID.fromString(recoveredKey),
                            encodedTargets.getString(recoveredKey, ""));
                    } catch (IllegalArgumentException e) {
                        LOGGER.warn("[ContainerPersistence] 忽略无效的恢复目标 UUID: {}", recoveredKey);
                    }
                }
                if (targets.size() >= 2) {
                    recoveryTargets.put(originalId, targets);
                }
            } catch (IllegalArgumentException e) {
                LOGGER.warn("[ContainerPersistence] 忽略无效的原始重复 UUID: {}", originalKey);
            }
        }
        return recoveryTargets;
    }

    private static Map<UUID, Map<UUID, String>> mergeRecoveryTargets(
            Map<UUID, Map<UUID, String>> persisted,
            Map<UUID, Map<UUID, String>> decoded) {
        Map<UUID, Map<UUID, String>> merged = new LinkedHashMap<>();
        persisted.forEach((id, targets) -> merged.put(id, new LinkedHashMap<>(targets)));
        decoded.forEach((id, targets) -> merged.put(id, new LinkedHashMap<>(targets)));
        return merged;
    }

    static NbtList containerList(NbtCompound root) {
        if (root.contains("schemaVersion") && !(root.get("schemaVersion") instanceof net.minecraft.nbt.NbtInt))
            throw new IllegalArgumentException("Invalid container schema version");
        int version = root.getInt("schemaVersion", 0);
        if (version < 0 || version > SCHEMA_VERSION)
            throw new IllegalArgumentException("Unsupported container schema: " + version);
        return root.getList("containers").orElseThrow(() ->
                new IllegalArgumentException("Missing or invalid containers list"));
    }

    static void writeVerified(Path file, NbtCompound root) throws java.io.IOException {
        writeVerified(file, root, MAX_TRACKED_NBT_BYTES);
    }

    static void writeVerified(Path file, NbtCompound root, long byteLimit) throws java.io.IOException {
        validateDecodeBudget(containerList(root));
        AtomicFileWriter.write(file, temporary -> {
            NbtIo.writeCompressed(root, temporary);
            // Check the same decompressed NBT budget as load, before replacing the last good file.
            var restored = NbtIo.readCompressed(temporary, NbtSizeTracker.of(byteLimit));
            if (!root.equals(restored)) throw new java.io.IOException("Container NBT round-trip mismatch");
        });
    }

    private static int checkedEntries(NbtCompound tag, String key, int index) {
        if (!tag.contains(key)) return 0; // Groups and legacy files may omit these lists.
        var entries = tag.getList(key).orElseThrow(() ->
                new IllegalArgumentException("Invalid " + key + " list in container " + index));
        if (entries.size() > MAX_ENTRIES_PER_CONTAINER)
            throw new IllegalArgumentException("Too many " + key + " in container " + index);
        boolean blocks = key.equals("blocks");
        for (var element : entries) {
            if (blocks ? !(element instanceof NbtLong)
                    : !(element instanceof NbtCompound snap && snap.get("pos") instanceof NbtLong
                        && snap.get("state") instanceof NbtCompound state && state.getString("name").isPresent()
                        && (!snap.contains("be") || snap.get("be") instanceof NbtCompound)))
                throw new IllegalArgumentException("Invalid " + key + " entry in container " + index);
        }
        return entries.size();
    }

    private static void validateDecodeBudget(NbtList list) {
        if (list.size() > MAX_CONTAINERS) {
            throw new IllegalArgumentException("Too many containers in save: " + list.size());
        }
        long totalEntries = 0;
        for (int i = 0; i < list.size(); i++) {
            NbtCompound tag = list.getCompound(i).orElse(null);
            if (tag == null) throw new IllegalArgumentException("Invalid container at index " + i);
            int blocks = checkedEntries(tag, "blocks", i);
            int snapshots = checkedEntries(tag, "snapshots", i);
            totalEntries += (long) blocks + snapshots;
            if (totalEntries > MAX_TOTAL_BLOCK_ENTRIES) {
                throw new IllegalArgumentException("Too many block entries in container save");
            }
        }
    }

    /**
     * 解码整份容器列表并显式记录重复 ID 的恢复目标。
     * <p>父引用只有 UUID，没有 occurrence 信息；若父 ID 重复，则无法唯一确定目标，
     * 因此将子节点隔离为根节点，而不是随机挂到某个同 ID 容器下。</p>
     */
    static DecodedContainers decodeContainers(NbtList list) {
        validateDecodeBudget(list);
        Map<UUID, Container> containersById = new LinkedHashMap<>();
        Map<UUID, List<Container>> occurrencesById = new LinkedHashMap<>();
        Map<UUID, UUID> parentById = new HashMap<>();
        Map<UUID, PersistedTimestamps> timestampsById = new HashMap<>();
        List<Container> orderedContainers = new ArrayList<>(list.size());
        int repairedDuplicateIds = 0;

        for (int i = 0; i < list.size(); i++) {
            NbtCompound tag = list.getCompound(i).orElse(null);
            if (tag == null) {
                continue;
            }
            Container container = decodeContainer(tag);
            UUID originalId = container.getId();
            occurrencesById.computeIfAbsent(originalId, ignored -> new ArrayList<>()).add(container);
            if (containersById.containsKey(originalId)) {
                UUID recoveredId;
                do {
                    recoveredId = UUID.randomUUID();
                } while (containersById.containsKey(recoveredId));
                container.replaceIdForRecovery(recoveredId);
                repairedDuplicateIds++;
                LOGGER.warn("[ContainerPersistence] 容器存档存在重复 ID，已修复: {} -> {} ({})",
                    originalId, recoveredId, container.getName());
            }
            containersById.put(container.getId(), container);
            orderedContainers.add(container);
            timestampsById.put(container.getId(), new PersistedTimestamps(
                tag.getLong("created", container.getCreatedTime()),
                tag.getLong("modified", container.getModifiedTime())));
            tag.getIntArray("parent").ifPresent(parent -> parentById.put(container.getId(), Uuids.toUuid(parent)));
        }

        Map<UUID, Map<UUID, String>> recoveryTargets = new LinkedHashMap<>();
        for (Map.Entry<UUID, List<Container>> entry : occurrencesById.entrySet()) {
            if (entry.getValue().size() < 2) {
                continue;
            }
            Map<UUID, String> targets = new LinkedHashMap<>();
            for (Container container : entry.getValue()) {
                targets.put(container.getId(), container.getName());
            }
            recoveryTargets.put(entry.getKey(), Collections.unmodifiableMap(targets));
        }

        // 严格按文件顺序回放层级，避免 HashMap 遍历导致顺序漂移。
        List<Container> roots = new ArrayList<>();
        int isolatedParentReferences = 0;
        for (Container container : orderedContainers) {
            UUID parentId = parentById.get(container.getId());
            if (parentId == null) {
                roots.add(container);
                continue;
            }
            if (recoveryTargets.containsKey(parentId)) {
                roots.add(container);
                isolatedParentReferences++;
                LOGGER.warn("[ContainerPersistence] 容器 {} 的父引用 {} 指向重复 ID，已隔离为根容器",
                    container.getName(), parentId);
                continue;
            }
            Container parent = containersById.get(parentId);
            if (parent != null && parent != container && !parent.isDescendantOf(container)) {
                parent.addChild(container);
            } else {
                roots.add(container);
            }
        }
        // addChild/removeFromParent 会刷新父容器的 modifiedTime；层级回放完成后再恢复审计时间。
        for (Container container : orderedContainers) {
            PersistedTimestamps timestamps = timestampsById.get(container.getId());
            container.restoreTimestampsForRecovery(timestamps.created(), timestamps.modified());
        }

        return new DecodedContainers(
            Collections.unmodifiableList(orderedContainers),
            Collections.unmodifiableList(roots),
            Collections.unmodifiableMap(recoveryTargets),
            repairedDuplicateIds,
            isolatedParentReferences);
    }

    private static List<Container> collectContainersInHierarchyOrder(ContainerManager manager) {
        List<Container> ordered = new ArrayList<>();
        for (Container root : manager.getRootContainersView()) {
            collectPreOrder(root, ordered);
        }
        return ordered;
    }

    private static void collectPreOrder(Container container, List<Container> out) {
        out.add(container);
        for (Container child : container.getChildren()) {
            collectPreOrder(child, out);
        }
    }

    private record EncodedContainer(java.lang.ref.WeakReference<Container> ownerRef,
                                    long modifiedTime, long editGeneration, long geometryRevision,
                                    long storeRevision, UUID parentId, int blockCount, NbtCompound compound) {}

    static void clearEncodedCache() {
        synchronized (ENCODE_LOCK) {
            encodedContainers.clear();
        }
    }

    static int encodedCompoundBuilds() {
        synchronized (ENCODE_LOCK) {
            return encodedCompoundBuilds;
        }
    }

    /** 印章未变时返回上一次编码出的化合物，不重新遍历方块。 */
    static NbtCompound compoundForSave(Container container) {
        synchronized (ENCODE_LOCK) {
            return compoundForSaveLocked(container);
        }
    }

    /**
     * @return 列表里的每个容器都已有与当前印章一致的编码
     */
    static boolean encodeDirtyWithinBudget(List<Container> containers, long budgetNanos) {
        synchronized (ENCODE_LOCK) {
            if (containers == null) return true;
            Set<UUID> live = new HashSet<>();
            boolean budgetUsed = false;
            long start = System.nanoTime();
            for (Container container : containers) {
                if (container == null) continue;
                live.add(container.getId());
                EncodedContainer cached = encodedContainers.get(container.getId());
                if (cached != null && stampMatches(container, cached)) continue;
                if (budgetUsed) return false;
                compoundForSaveLocked(container);
                if (budgetNanos >= 0 && System.nanoTime() - start >= budgetNanos) budgetUsed = true;
            }
            encodedContainers.keySet().retainAll(live);
            return true;
        }
    }

    private static NbtCompound compoundForSaveLocked(Container container) {
        EncodedContainer cached = encodedContainers.get(container.getId());
        if (cached != null && stampMatches(container, cached)) return cached.compound;
        NbtCompound compound = encodeContainer(container);
        encodedCompoundBuilds++;
        UUID parentId = container.getParent() == null ? null : container.getParent().getId();
        encodedContainers.put(container.getId(), new EncodedContainer(
                new java.lang.ref.WeakReference<>(container),
                container.getModifiedTime(), container.getEditGeneration(), container.getGeometryRevision(),
                container.getBlockStore().getRevision(), parentId, container.getBlockCount(), compound));
        return compound;
    }

    private static boolean stampMatches(Container container, EncodedContainer cached) {
        if (cached.ownerRef == null || cached.ownerRef.get() != container) {
            return false;
        }
        UUID parentId = container.getParent() == null ? null : container.getParent().getId();
        return cached.modifiedTime == container.getModifiedTime()
                && cached.editGeneration == container.getEditGeneration()
                && cached.geometryRevision == container.getGeometryRevision()
                && cached.storeRevision == container.getBlockStore().getRevision()
                && cached.blockCount == container.getBlockCount()
                && java.util.Objects.equals(cached.parentId, parentId);
    }

    static NbtCompound encodeContainer(Container c) {
        NbtCompound tag = getNbtCompound(c);
        if (c.isGroup()) {
            return tag;
        }

        // 坐标集合
        NbtList blocks = new NbtList();
        for (BlockPos pos : c.getBlocksView()) {
            blocks.add(NbtLong.of(pos.asLong()));
        }
        tag.put("blocks", blocks);

        // blockStore（快照）
        NbtList snapshots = new NbtList();
        for (Map.Entry<BlockPos, BlockStore.Entry> e : c.getBlockStore().raw().entrySet()) {
            BlockPos pos = e.getKey();
            BlockStore.Entry entry = e.getValue();
            if (pos == null || entry == null || entry.state == null) {
                continue;
            }
            // DIR-040-02: never persist temporary seasonal snow/ice as container base data.
            BlockState baseState = com.director.season.SeasonComposition.baseStateForPersistence(
                    pos, entry.state, c.getId());
            NbtCompound snap = new NbtCompound();
            snap.putLong("pos", pos.asLong());
            snap.put("state", encodeBlockState(baseState));
            if (entry.beNbt != null && baseState == entry.state) {
                snap.put("be", entry.beNbt);
            }
            snapshots.add(snap);
        }
        tag.put("snapshots", snapshots);

        return tag;
    }

    private static @NotNull NbtCompound getNbtCompound(Container c) {
        NbtCompound tag = new NbtCompound();
        tag.putIntArray("id", Uuids.toIntArray(c.getId()));
        tag.putString("name", c.getName());
        tag.putString("type", c.getType().name());
        if (c.getParent() != null) {
            tag.putIntArray("parent", Uuids.toIntArray(c.getParent().getId()));
        }
        tag.putInt("color", c.getColor());
        tag.putFloat("opacity", c.getOpacity());
        tag.putBoolean("locked", c.isLocked());
        tag.putString("state", c.getState().name());
        tag.putBoolean("intake", c.isIntakeEnabled());
        tag.putLong("created", c.getCreatedTime());
        tag.putLong("modified", c.getModifiedTime());
        if (c.getLevelKey() != null) {
            tag.putString("level", c.getLevelKey().getValue().toString());
        }
        tag.put("metadata", encodeValues(c.getMetadataView()));
        tag.put("defaultAnimationPreset", encodeAnimationPreset(c.getDefaultAnimationPreset()));
        return tag;
    }

    private static NbtCompound encodeAnimationPreset(ContainerAnimationPreset preset) {
        NbtCompound tag = new NbtCompound();
        ContainerAnimationPreset value = preset != null ? preset : ContainerAnimationPreset.defaultPreset();
        tag.putString("mode", value.getMode().name());
        tag.putFloat("suggestedDuration", value.getSuggestedDuration());
        tag.putFloat("delay", value.getDelay());
        tag.putString("easing", value.getEasing());
        tag.put("params", encodeValues(value.getParams()));
        return tag;
    }

    private static ContainerAnimationPreset decodeAnimationPreset(NbtCompound tag) {
        AnimationMode mode;
        try {
            mode = AnimationMode.valueOf(tag.getString("mode", AnimationMode.INSTANT.name()));
        } catch (IllegalArgumentException e) {
            LOGGER.warn("[ContainerPersistence] 无效的容器默认动画模式 '{}'，使用默认值",
                tag.getString("mode", AnimationMode.INSTANT.name()));
            mode = AnimationMode.INSTANT;
        }
        ContainerAnimationPreset preset = new ContainerAnimationPreset(
            mode,
            tag.getFloat("suggestedDuration", ContainerAnimationPreset.DEFAULT_SUGGESTED_DURATION),
            tag.getFloat("delay", 0.0f),
            com.director.core.animation.easing.EasingFunction.fromString(tag.getString("easing", "LINEAR")).name());
        decodeValues(tag.getCompound("params").orElseGet(NbtCompound::new)).forEach(preset::setParam);
        return preset;
    }

    private static NbtCompound encodeValues(Map<String, Object> values) {
        NbtCompound tag = new NbtCompound();
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isEmpty()) {
                continue;
            }
            NbtCompound encoded = encodeValue(entry.getValue());
            if (encoded != null) {
                tag.put(entry.getKey(), encoded);
            }
        }
        return tag;
    }

    /**
     * 使用显式 type 字段保留包装类型，避免 NBT 的 byte 无法区分 Byte 与 Boolean。
     */
    private static NbtCompound encodeValue(Object value) {
        NbtCompound tag = new NbtCompound();
        switch (value) {
            case null -> tag.putString("type", "null");
            case String text -> {
                tag.putString("type", "string");
                tag.putString("value", text);
            }
            case Boolean bool -> {
                tag.putString("type", "boolean");
                tag.putByte("value", (byte) (bool ? 1 : 0));
            }
            case Byte number -> {
                tag.putString("type", "byte");
                tag.putByte("value", number);
            }
            case Short number -> {
                tag.putString("type", "short");
                tag.putShort("value", number);
            }
            case Integer number -> {
                tag.putString("type", "int");
                tag.putInt("value", number);
            }
            case Long number -> {
                tag.putString("type", "long");
                tag.putLong("value", number);
            }
            case Float number -> {
                tag.putString("type", "float");
                tag.putFloat("value", number);
            }
            case Double number -> {
                tag.putString("type", "double");
                tag.putDouble("value", number);
            }
            case UUID uuid -> {
                tag.putString("type", "uuid");
                tag.putIntArray("value", Uuids.toIntArray(uuid));
            }
            default -> {
                LOGGER.warn("[ContainerPersistence] 跳过不支持类型的 metadata/preset 参数: {}", value.getClass().getName());
                return null;
            }
        }
        return tag;
    }

    private static Map<String, Object> decodeValues(NbtCompound tag) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String key : tag.getKeys()) {
            NbtCompound entry = tag.getCompound(key).orElse(null);
            if (entry == null) {
                continue;
            }
            Object value = decodeValue(entry);
            if (value != null || "null".equals(entry.getString("type", ""))) {
                values.put(key, value);
            }
        }
        return values;
    }

    private static Object decodeValue(NbtCompound tag) {
        String type = tag.getString("type", "");
        return switch (type) {
            case "null" -> null;
            case "string" -> tag.getString("value", "");
            case "boolean" -> tag.getByte("value", (byte) 0) != 0;
            case "byte" -> tag.getByte("value", (byte) 0);
            case "short" -> tag.getShort("value", (short) 0);
            case "int" -> tag.getInt("value", 0);
            case "long" -> tag.getLong("value", 0L);
            case "float" -> tag.getFloat("value", 0.0f);
            case "double" -> tag.getDouble("value", 0.0);
            case "uuid" -> tag.getIntArray("value").map(Uuids::toUuid).orElse(null);
            default -> {
                LOGGER.warn("[ContainerPersistence] 跳过未知类型的 metadata/preset 参数: {}", type);
                yield null;
            }
        };
    }

    static Container decodeContainer(NbtCompound tag) {
        UUID id = tag.getIntArray("id").map(Uuids::toUuid).orElseGet(UUID::randomUUID);
        String name = tag.getString("name", "Container");
        String typeStr = tag.getString("type", ContainerType.GENERAL.name());
        ContainerType type;
        try {
            type = ContainerType.valueOf(typeStr);
        } catch (Exception e) {
            type = ContainerType.GENERAL;
        }
        Container c = new Container(id, name, type);
        c.setColor(tag.getInt("color", c.getColor()));
        c.setOpacity(tag.getFloat("opacity", c.getOpacity()));
        String stateStr = tag.getString("state", c.getState().name());
        ContainerState decodedState = c.getState();
        try {
            decodedState = ContainerState.valueOf(stateStr);
        } catch (IllegalArgumentException e) {
            LOGGER.warn("[ContainerPersistence] 无效的容器状态 '{}'，使用默认值", stateStr);
        }
        String levelStr = tag.getString("level", "");
        if (!levelStr.isEmpty()) {
            try {
                Identifier levelId = Identifier.of(levelStr);
                c.setLevelKey(net.minecraft.registry.RegistryKey.of(net.minecraft.registry.RegistryKeys.WORLD, levelId));
            } catch (Exception e) {
                LOGGER.warn("[ContainerPersistence] 无效的容器维度 '{}'，忽略该字段", levelStr, e);
            }
        }

        // blocks
        if (!c.isGroup()) {
            NbtList blocks = tag.getList("blocks").orElseGet(NbtList::new);
            List<BlockPos> positions = new ArrayList<>(blocks.size());
            for (NbtElement block : blocks) {
                if (block instanceof NbtLong nl) {
                    positions.add(BlockPos.fromLong(nl.longValue()));
                }
            }
            c.addBlocks(positions);
        }

        // blockStore snapshots — use addAll so revision / section invalidation stay consistent (DIR-048-05).
        if (!c.isGroup()) {
            NbtList snaps = tag.getList("snapshots").orElseGet(NbtList::new);
            Map<BlockPos, BlockStore.Entry> loaded = new java.util.HashMap<>();
            for (int i = 0; i < snaps.size(); i++) {
                NbtCompound snap = snaps.getCompound(i).orElse(null);
                if (snap == null) continue;
                BlockPos pos = BlockPos.fromLong(snap.getLong("pos", 0L));
                BlockState state = decodeBlockState(snap.getCompound("state").orElseGet(NbtCompound::new));
                NbtCompound be = snap.getCompound("be").orElse(null);
                loaded.put(pos, new BlockStore.Entry(state, be));
            }
            if (!loaded.isEmpty()) {
                c.getBlockStore().addAll(loaded);
            }
        }
        if (decodedState != c.getState()) {
            c.setState(decodedState, false);
        }
        c.setLocked(tag.getBoolean("locked", c.isLocked()));
        c.setIntakeEnabled(tag.getBoolean("intake", c.isIntakeEnabled()));
        decodeValues(tag.getCompound("metadata").orElseGet(NbtCompound::new)).forEach(c::setMetadata);
        c.setDefaultAnimationPreset(decodeAnimationPreset(
            tag.getCompound("defaultAnimationPreset").orElseGet(NbtCompound::new)));
        // 所有业务 setter 都会刷新 modifiedTime，因此最后按存档值恢复审计时间。
        c.restoreTimestampsForRecovery(
            tag.getLong("created", c.getCreatedTime()),
            tag.getLong("modified", c.getModifiedTime()));
        return c;
    }

    private static NbtCompound encodeBlockState(BlockState state) {
        NbtCompound tag = new NbtCompound();
        Identifier id = Registries.BLOCK.getId(state.getBlock());
        tag.putString("name", id.toString());
        NbtCompound props = new NbtCompound();
        for (Property<?> prop : state.getProperties()) {
            props.putString(prop.getName(), state.get(prop).toString());
        }
        tag.put("properties", props);
        return tag;
    }

    private static BlockState decodeBlockState(NbtCompound tag) {
        Identifier id = Identifier.tryParse(tag.getString("name", "minecraft:air"));
        Block block = id != null ? Registries.BLOCK.get(id) : net.minecraft.block.Blocks.AIR;
        BlockState state = block.getDefaultState();
        NbtCompound props = tag.getCompound("properties").orElseGet(NbtCompound::new);
        for (String key : props.getKeys()) {
            Property<?> property = block.getStateManager().getProperty(key);
            if (property != null) {
                state = applyProperty(state, property, props.getString(key, ""));
            }
        }
        return state;
    }

    private static <T extends Comparable<T>> BlockState applyProperty(BlockState state, Property<T> property, String value) {
        Optional<T> parsed = property.parse(value);
        return parsed.map(v -> state.with(property, v)).orElse(state);
    }
}
