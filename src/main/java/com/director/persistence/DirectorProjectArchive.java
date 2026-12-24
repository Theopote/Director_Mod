package com.director.persistence;

import com.director.core.container.ContainerManager;
import com.director.core.container.persistence.ContainerPersistence;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioTimelineClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.util.WorldIdentifier;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Director 世界关联工程快照（{@code .director} ZIP 归档，Format v2）的原子导出与安全校验。
 *
 * <p>产品定位：<b>World Workspace + Project Snapshot</b>。
 * 工程包保存时间线、关键帧、体素、灯光、相机、容器方块快照及世界/维度绑定信息，
 * 但不包含 Minecraft 世界地形、完整演员资产库及模组/资源包环境，不保证跨世界直接移植。</p>
 *
 * <p>归档内容（固定条目集，严格拒绝未知条目与重复条目）：
 * <ul>
 *   <li>{@code manifest.json}：格式版本、世界持久化身份、维度键、Schema 版本、统计与依赖声明</li>
 *   <li>{@code timeline_model.json}：紧凑 JSON 时间线数据</li>
 *   <li>{@code containers.dat}：可选容器与方块快照压缩 NBT（仅当 {@code hasContainers == true} 时存在）</li>
 * </ul>
 */
public final class DirectorProjectArchive {

    private static final Logger LOGGER = LoggerFactory.getLogger(DirectorProjectArchive.class);
    private static final Gson GSON = new GsonBuilder().create();
    private static final Gson PRETTY_MANIFEST_GSON = new GsonBuilder().setPrettyPrinting().create();

    public static final String EXTENSION = ".director";
    /** Format v2：要求包含持久化 worldIdentity 与 dimensionKey，防止跨世界/跨维度误加载。 */
    public static final int FORMAT_VERSION = 2;
    public static final int LEGACY_FORMAT_VERSION_V1 = 1;
    public static final int CONTAINER_SCHEMA_VERSION = 1;

    public static final String ENTRY_MANIFEST = "manifest.json";
    public static final String ENTRY_TIMELINE = "timeline_model.json";
    public static final String ENTRY_CONTAINERS = "containers.dat";
    /** 可选条目：当前工程的演员路径库快照（向后兼容不含该条目的旧 Format v2 工程包）。 */
    public static final String ENTRY_ACTOR_PATHS = "actor_paths.json";
    /** C.2.2：工程级演员实例/演员组快照（向后兼容不含该条目的旧 Format v2 工程包）。 */
    public static final String ENTRY_ACTOR_REGISTRY = "actor_registry.json";
    /** C.2.3：工程演员素材依赖闭包清单（向后兼容不含该条目的旧 Format v2 工程包）。 */
    public static final String ENTRY_ACTOR_ASSETS = "actor_assets.json";
    /** C.2.3：工程演员二进制素材前缀（皮肤 / 模型贴图等）。 */
    public static final String ENTRY_ACTOR_FILES_PREFIX = "actor_files/";

    public static final String SNAPSHOT_DEPENDENCY_NOTICE =
            "World-bound Director project snapshot. Excludes Minecraft world terrain, full actor asset libraries, mods, and resource packs.";

    public static final int DEFAULT_MAX_MANIFEST_BYTES = 1024 * 1024;            // 1 MiB
    public static final int DEFAULT_MAX_TIMELINE_BYTES = 64 * 1024 * 1024;       // 64 MiB
    public static final int DEFAULT_MAX_CONTAINERS_BYTES = 256 * 1024 * 1024;    // 256 MiB
    /**
     * 累计上限：原三域 321 MiB + actor_assets 清单 + actor_files 二进制
     * （见 {@link com.director.actor.asset.project.ProjectAssetLimits}）。
     */
    public static final long DEFAULT_MAX_TOTAL_UNCOMPRESSED_BYTES =
            com.director.actor.asset.project.ProjectAssetLimits.ARCHIVE_MAX_TOTAL_UNCOMPRESSED_BYTES;
    public static final int DEFAULT_MAX_ENTRY_COUNT =
            com.director.actor.asset.project.ProjectAssetLimits.ARCHIVE_MAX_ENTRY_COUNT;
    public static final long DEFAULT_MAX_TRACKED_NBT_BYTES = 512L * 1024 * 1024; // 512 MiB

    private DirectorProjectArchive() {}

    /** 可注入的归档容量与条目预算（便于测试以小预算验证边界而无需分配数百 MiB 内存）。 */
    public record ArchiveLimits(
            int maxManifestBytes,
            int maxTimelineBytes,
            int maxContainersBytes,
            long maxTotalUncompressedBytes,
            int maxEntryCount,
            long maxTrackedNbtBytes
    ) {
        public static final ArchiveLimits DEFAULT = new ArchiveLimits(
                DEFAULT_MAX_MANIFEST_BYTES,
                DEFAULT_MAX_TIMELINE_BYTES,
                DEFAULT_MAX_CONTAINERS_BYTES,
                DEFAULT_MAX_TOTAL_UNCOMPRESSED_BYTES,
                DEFAULT_MAX_ENTRY_COUNT,
                DEFAULT_MAX_TRACKED_NBT_BYTES
        );
    }

    public static final class Manifest {
        public int formatVersion = FORMAT_VERSION;
        public String createdAt;
        public String worldId;
        /** 持久化世界身份（不随世界重命名失效，区别于存档目录名）。 */
        public String worldIdentity;
        /** 来源维度注册键（例如 minecraft:overworld）。 */
        public String dimensionKey;
        public String worldDisplayName;
        public int timelineSchemaVersion = TimelineModelPersistence.CURRENT_SCHEMA_VERSION;
        public int containerSchemaVersion = CONTAINER_SCHEMA_VERSION;
        public boolean hasContainers;
        public int containerCount;
        public int trackCount;
        public String snapshotNotice = SNAPSHOT_DEPENDENCY_NOTICE;
    }

    /**
     * How {@code actor_paths.json} appears in a Format v2 archive (C.2.1).
     * {@link #ABSENT} is legacy (pre-path-snapshot); {@link #PRESENT} includes valid empty snapshots.
     */
    public enum ActorPathSnapshotKind {
        ABSENT,
        PRESENT,
        NOT_APPLICABLE
    }

    /** How {@code actor_registry.json} appears in a Format v2 archive (C.2.2). */
    public enum ActorRegistrySnapshotKind {
        ABSENT,
        PRESENT,
        NOT_APPLICABLE
    }

    /** How {@code actor_assets.json} appears in a Format v2 archive (C.2.3). */
    public enum ActorAssetSnapshotKind {
        ABSENT,
        PRESENT,
        NOT_APPLICABLE
    }

    /** 预校验通过后的不可变加载准备包（零实时状态副作用）。 */
    public record PreparedArchive(
            Path sourcePath,
            boolean standaloneJson,
            boolean replaceContainers,
            TimelineModel stagingModel,
            byte[] containerBytes,
            int expectedContainerCount,
            String sourceWorldId,
            String sourceWorldIdentity,
            String sourceDimensionKey,
            java.util.List<com.director.actor.path.ActorPathDefinition> actorPaths,
            ActorPathSnapshotKind actorPathSnapshotKind,
            com.director.actor.ActorRegistry actorRegistry,
            ActorRegistrySnapshotKind actorRegistrySnapshotKind,
            com.director.actor.asset.project.ProjectAssetSnapshot actorAssets,
            ActorAssetSnapshotKind actorAssetSnapshotKind
    ) {
        public PreparedArchive(
                Path sourcePath,
                boolean standaloneJson,
                boolean replaceContainers,
                TimelineModel stagingModel,
                byte[] containerBytes,
                int expectedContainerCount,
                String sourceWorldId,
                String sourceWorldIdentity,
                String sourceDimensionKey) {
            this(sourcePath, standaloneJson, replaceContainers, stagingModel, containerBytes,
                    expectedContainerCount, sourceWorldId, sourceWorldIdentity, sourceDimensionKey,
                    java.util.List.of(),
                    standaloneJson ? ActorPathSnapshotKind.NOT_APPLICABLE : ActorPathSnapshotKind.ABSENT,
                    new com.director.actor.ActorRegistry(),
                    standaloneJson ? ActorRegistrySnapshotKind.NOT_APPLICABLE : ActorRegistrySnapshotKind.ABSENT,
                    null,
                    standaloneJson ? ActorAssetSnapshotKind.NOT_APPLICABLE : ActorAssetSnapshotKind.ABSENT);
        }

        public PreparedArchive(
                Path sourcePath,
                boolean standaloneJson,
                boolean replaceContainers,
                TimelineModel stagingModel,
                byte[] containerBytes,
                int expectedContainerCount,
                String sourceWorldId,
                String sourceWorldIdentity,
                String sourceDimensionKey,
                java.util.List<com.director.actor.path.ActorPathDefinition> actorPaths,
                ActorPathSnapshotKind actorPathSnapshotKind) {
            this(sourcePath, standaloneJson, replaceContainers, stagingModel, containerBytes,
                    expectedContainerCount, sourceWorldId, sourceWorldIdentity, sourceDimensionKey,
                    actorPaths == null ? java.util.List.of() : actorPaths,
                    actorPathSnapshotKind,
                    new com.director.actor.ActorRegistry(),
                    standaloneJson ? ActorRegistrySnapshotKind.NOT_APPLICABLE : ActorRegistrySnapshotKind.ABSENT,
                    null,
                    standaloneJson ? ActorAssetSnapshotKind.NOT_APPLICABLE : ActorAssetSnapshotKind.ABSENT);
        }

        public PreparedArchive(
                Path sourcePath,
                boolean standaloneJson,
                boolean replaceContainers,
                TimelineModel stagingModel,
                byte[] containerBytes,
                int expectedContainerCount,
                String sourceWorldId,
                String sourceWorldIdentity,
                String sourceDimensionKey,
                java.util.List<com.director.actor.path.ActorPathDefinition> actorPaths) {
            this(sourcePath, standaloneJson, replaceContainers, stagingModel, containerBytes,
                    expectedContainerCount, sourceWorldId, sourceWorldIdentity, sourceDimensionKey,
                    actorPaths == null ? java.util.List.of() : actorPaths,
                    standaloneJson ? ActorPathSnapshotKind.NOT_APPLICABLE : ActorPathSnapshotKind.PRESENT);
        }

        public PreparedArchive(
                Path sourcePath,
                boolean standaloneJson,
                boolean replaceContainers,
                TimelineModel stagingModel,
                byte[] containerBytes,
                int expectedContainerCount,
                String sourceWorldId,
                String sourceWorldIdentity,
                String sourceDimensionKey,
                java.util.List<com.director.actor.path.ActorPathDefinition> actorPaths,
                ActorPathSnapshotKind actorPathSnapshotKind,
                com.director.actor.ActorRegistry actorRegistry,
                ActorRegistrySnapshotKind actorRegistrySnapshotKind) {
            this(sourcePath, standaloneJson, replaceContainers, stagingModel, containerBytes,
                    expectedContainerCount, sourceWorldId, sourceWorldIdentity, sourceDimensionKey,
                    actorPaths, actorPathSnapshotKind, actorRegistry, actorRegistrySnapshotKind,
                    null,
                    standaloneJson ? ActorAssetSnapshotKind.NOT_APPLICABLE : ActorAssetSnapshotKind.ABSENT);
        }
    }

    public record SaveResult(boolean success, Path savedPath, int trackCount, int containerCount, String errorMessage) {
        public static SaveResult ok(Path path, int tracks, int containers) {
            return new SaveResult(true, path, tracks, containers, null);
        }

        public static SaveResult fail(String error) {
            return new SaveResult(false, null, 0, 0, error);
        }
    }

    public record LoadResult(
            boolean success,
            Path loadedPath,
            int trackCount,
            int containerCount,
            boolean standaloneJson,
            String sourceWorldId,
            String errorMessage,
            boolean worldRestoreDegraded,
            String warningMessage
    ) {
        public LoadResult(
                boolean success,
                Path loadedPath,
                int trackCount,
                int containerCount,
                boolean standaloneJson,
                String sourceWorldId,
                String errorMessage) {
            this(success, loadedPath, trackCount, containerCount, standaloneJson, sourceWorldId, errorMessage, false, null);
        }

        public static LoadResult ok(Path path, int tracks, int containers, boolean standaloneJson, String sourceWorldId) {
            return new LoadResult(true, path, tracks, containers, standaloneJson, sourceWorldId, null, false, null);
        }

        /** 文件事务已 COMMITTED，但旧工程真实世界方块恢复失败，进入受保护的 WORLD_RESTORE_DEGRADED 状态。 */
        public static LoadResult okDegraded(Path path, int tracks, int containers, boolean standaloneJson,
                                            String sourceWorldId, String warningMessage) {
            return new LoadResult(true, path, tracks, containers, standaloneJson, sourceWorldId, null, true, warningMessage);
        }

        public static LoadResult fail(String error) {
            return new LoadResult(false, null, 0, 0, false, null, error, false, null);
        }
    }

    /** 确保另存为路径带有 {@code .director} 扩展名。 */
    public static Path normalizeSavePath(Path rawPath) {
        Objects.requireNonNull(rawPath, "rawPath");
        Path abs = rawPath.toAbsolutePath().normalize();
        String name = abs.getFileName() != null ? abs.getFileName().toString() : "project";
        if (!name.toLowerCase(Locale.ROOT).endsWith(EXTENSION)) {
            return abs.resolveSibling(name + EXTENSION);
        }
        return abs;
    }

    /**
     * 原子打包导出当前工程（时间线 + 容器）到指定 {@code .director} 文件（不改变当前世界主存档）。
     */
    public static SaveResult saveArchive(Path targetFile,
                                         TimelineModel model,
                                         TimelineViewportState viewportState,
                                         ContainerManager containerManager) {
        return saveArchive(targetFile, model, viewportState, containerManager,
                ProjectWorldBinding.captureCurrent(), ArchiveLimits.DEFAULT);
    }

    /** 显式世界绑定与容量预算入口（供对称性测试与生产路径共用）。 */
    public static SaveResult saveArchive(Path targetFile,
                                         TimelineModel model,
                                         TimelineViewportState viewportState,
                                         ContainerManager containerManager,
                                         ProjectWorldBinding.Binding worldBinding,
                                         ArchiveLimits limits) {
        if (targetFile == null || model == null) {
            return SaveResult.fail("目标路径或时间线模型为空");
        }
        ArchiveLimits activeLimits = limits != null ? limits : ArchiveLimits.DEFAULT;
        if (worldBinding == null || !worldBinding.reliable()
                || ProjectWorldBinding.isInvalidIdentity(worldBinding.worldIdentity())
                || worldBinding.dimensionKey() == null || worldBinding.dimensionKey().isBlank()) {
            String reason = worldBinding != null && worldBinding.unreliableReason() != null
                    ? worldBinding.unreliableReason()
                    : "当前环境缺少可信的世界/维度身份，无法导出世界关联工程包";
            return SaveResult.fail(reason);
        }

        Path normalized = normalizeSavePath(targetFile);
        try {
            TimelineModelPersistence.TimelineDTO dto = TimelineModelPersistence.toDTO(model, viewportState);
            String timelineJson = TimelineModelPersistence.toCompactJson(dto);
            byte[] timelineBytes = timelineJson.getBytes(StandardCharsets.UTF_8);
            if (timelineBytes.length > activeLimits.maxTimelineBytes()) {
                return SaveResult.fail("时间线数据超过容量上限（" + activeLimits.maxTimelineBytes() + " 字节），无法导出");
            }

            byte[] containerBytes = null;
            int containerCount = 0;
            if (containerManager != null && containerManager.getContainerCount() > 0) {
                containerBytes = ContainerPersistence.exportToBytes(containerManager);
                if (containerBytes.length > activeLimits.maxContainersBytes()) {
                    return SaveResult.fail("容器数据超过容量上限（" + activeLimits.maxContainersBytes() + " 字节），无法导出");
                }
                containerCount = containerManager.getContainerCount();
            }

            Manifest manifest = new Manifest();
            manifest.formatVersion = FORMAT_VERSION;
            manifest.createdAt = Instant.now().toString();
            manifest.worldId = safeCurrentWorldId();
            manifest.worldIdentity = worldBinding.worldIdentity();
            manifest.dimensionKey = worldBinding.dimensionKey();
            manifest.worldDisplayName = worldBinding.displayName();
            manifest.timelineSchemaVersion = dto.schemaVersion;
            manifest.containerSchemaVersion = CONTAINER_SCHEMA_VERSION;
            manifest.hasContainers = containerBytes != null && containerBytes.length > 0;
            manifest.containerCount = containerCount;
            manifest.trackCount = dto.tracks != null ? dto.tracks.size() : 0;
            manifest.snapshotNotice = SNAPSHOT_DEPENDENCY_NOTICE;

            // C.2.1: always embed actor_paths.json (including valid empty snapshot) so missing ≠ empty.
            var actorPathLib = com.director.actor.path.ActorPathLibraryManager.getInstance();
            byte[] actorPathsBytes = com.director.actor.path.persistence.ActorPathPersistence
                    .snapshot(actorPathLib != null ? actorPathLib : new com.director.actor.path.ActorPathLibrary())
                    .getBytes(StandardCharsets.UTF_8);
            if (actorPathsBytes.length > activeLimits.maxTimelineBytes()) {
                return SaveResult.fail("演员路径库数据超过容量上限（" + activeLimits.maxTimelineBytes() + " 字节），无法导出");
            }

            // C.2.2: always embed actor_registry.json from live memory (incl. empty / pending edits).
            byte[] actorRegistryBytes = com.director.actor.ActorRegistryManager.snapshotJsonForArchive()
                    .getBytes(StandardCharsets.UTF_8);
            if (actorRegistryBytes.length > activeLimits.maxTimelineBytes()) {
                return SaveResult.fail("演员注册表数据超过容量上限（" + activeLimits.maxTimelineBytes() + " 字节），无法导出");
            }

            // C.2.3: always embed actor asset dependency closure (incl. explicit empty).
            com.director.actor.asset.project.ProjectAssetSnapshotBuilder.BuildResult assetBuild;
            try {
                assetBuild = com.director.actor.asset.project.ProjectAssetSnapshotBuilder.build(
                        model, com.director.actor.ActorRegistryManager.getInstance());
            } catch (Exception assetErr) {
                return SaveResult.fail("演员素材快照构建失败："
                        + (assetErr.getMessage() != null ? assetErr.getMessage() : assetErr.getClass().getSimpleName()));
            }
            byte[] actorAssetsBytes = com.director.actor.asset.project.ProjectAssetSnapshotCodec
                    .toJsonBytes(assetBuild.snapshot());
            var actorFileEntries = assetBuild.snapshot().filesByArchivePath();

            byte[] manifestBytes = PRETTY_MANIFEST_GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8);
            if (manifestBytes.length > activeLimits.maxManifestBytes()) {
                return SaveResult.fail("Manifest 超过容量上限（" + activeLimits.maxManifestBytes() + " 字节），无法导出");
            }
            long actorFilesTotal = 0L;
            for (byte[] fileBytes : actorFileEntries.values()) {
                actorFilesTotal += fileBytes.length;
            }
            long totalUncompressed = (long) manifestBytes.length + timelineBytes.length
                    + (containerBytes != null ? containerBytes.length : 0L)
                    + (long) actorPathsBytes.length
                    + (long) actorRegistryBytes.length
                    + (long) actorAssetsBytes.length
                    + actorFilesTotal;
            if (totalUncompressed > activeLimits.maxTotalUncompressedBytes()) {
                return SaveResult.fail("工程包累计解压体积超过上限（" + activeLimits.maxTotalUncompressedBytes() + " 字节），无法导出");
            }
            int entryBudget = 5
                    + (containerBytes != null && containerBytes.length > 0 ? 1 : 0)
                    + actorFileEntries.size();
            if (entryBudget > activeLimits.maxEntryCount()) {
                return SaveResult.fail("工程包条目数量超过上限（" + activeLimits.maxEntryCount() + "）");
            }

            final byte[] finalContainers = containerBytes;
            final byte[] finalActorPaths = actorPathsBytes;
            final byte[] finalActorRegistry = actorRegistryBytes;
            final byte[] finalActorAssets = actorAssetsBytes;
            final var finalActorFiles = actorFileEntries;
            AtomicFileWriter.write(normalized, temp -> {
                try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(temp))) {
                    writeZipEntry(zos, ENTRY_MANIFEST, manifestBytes);
                    writeZipEntry(zos, ENTRY_TIMELINE, timelineBytes);
                    if (finalContainers != null && finalContainers.length > 0) {
                        writeZipEntry(zos, ENTRY_CONTAINERS, finalContainers);
                    }
                    writeZipEntry(zos, ENTRY_ACTOR_PATHS, finalActorPaths);
                    writeZipEntry(zos, ENTRY_ACTOR_REGISTRY, finalActorRegistry);
                    writeZipEntry(zos, ENTRY_ACTOR_ASSETS, finalActorAssets);
                    for (var fileEntry : finalActorFiles.entrySet()) {
                        writeZipEntry(zos, fileEntry.getKey(), fileEntry.getValue());
                    }
                }
            });

            LOGGER.info("[ProjectArchive] 已另存为工程快照: {} (tracks={}, containers={}, world={}, dim={})",
                    normalized, manifest.trackCount, containerCount, manifest.worldIdentity, manifest.dimensionKey);
            return SaveResult.ok(normalized, manifest.trackCount, containerCount);
        } catch (Exception e) {
            LOGGER.error("[ProjectArchive] 导出工程包失败: {}", e.getMessage(), e);
            return SaveResult.fail(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
    }

    /**
     * 安全加载工程包或独立 JSON 时间线（通过 {@link ProjectLoadTransaction} 协调提交）。
     * 不落盘到世界目录的重载（用于离线单元测试）；生产路径请传入 {@code worldDirectorDir}。
     */
    public static LoadResult loadArchive(Path sourceFile,
                                         TimelineModel liveModel,
                                         TimelineViewportState viewportState,
                                         ContainerManager containerManager) {
        return loadArchive(sourceFile, liveModel, viewportState, containerManager,
                ProjectWorldBinding.captureCurrent(), null, null, ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
    }

    /** 完整工程包加载事务入口（显式绑定、世界目录、工作区清理回调、容量预算与故障注入钩子）。 */
    public static LoadResult loadArchive(Path sourceFile,
                                         TimelineModel liveModel,
                                         TimelineViewportState viewportState,
                                         ContainerManager containerManager,
                                         ProjectWorldBinding.Binding currentBinding,
                                         Path worldDirectorDir,
                                         Runnable onWorkspaceSwitched,
                                         ArchiveLimits limits,
                                         ProjectLoadTransaction.CommitHooks hooks) {
        if (sourceFile == null || liveModel == null) {
            return LoadResult.fail("源文件或时间线模型为空");
        }
        PreparedArchive prepared;
        try {
            prepared = prepareAndValidate(sourceFile, containerManager, currentBinding, limits);
        } catch (Exception e) {
            LOGGER.error("[ProjectArchive] 工程包预校验失败（未修改实时状态）: {}", e.getMessage(), e);
            return LoadResult.fail(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }

        return ProjectLoadTransaction.execute(
                prepared, liveModel, viewportState, containerManager,
                worldDirectorDir, onWorkspaceSwitched, hooks);
    }

    /**
     * STAGE 1 & 2: PREPARE + VALIDATE（纯只读预校验，绝不修改任何实时模型、容器或全局服务）。
     */
    public static PreparedArchive prepareAndValidate(
            Path sourceFile,
            ContainerManager liveContainerManager,
            ProjectWorldBinding.Binding currentBinding,
            ArchiveLimits limits) throws IOException {

        Objects.requireNonNull(sourceFile, "sourceFile");
        ArchiveLimits activeLimits = limits != null ? limits : ArchiveLimits.DEFAULT;
        Path normalized = sourceFile.toAbsolutePath().normalize();
        if (!Files.isRegularFile(normalized)) {
            throw new IOException("工程文件不存在: " + normalized);
        }

        String lowerName = normalized.getFileName().toString().toLowerCase(Locale.ROOT);
        if (lowerName.endsWith(".json")) {
            return prepareStandaloneTimelineJson(normalized, liveContainerManager, activeLimits);
        }

        // 1) 提交前先验证当前世界安全身份可靠性（ARC-01）
        if (currentBinding == null || !currentBinding.reliable()
                || ProjectWorldBinding.isInvalidIdentity(currentBinding.worldIdentity())
                || currentBinding.dimensionKey() == null || currentBinding.dimensionKey().isBlank()) {
            String reason = currentBinding != null && currentBinding.unreliableReason() != null
                    ? currentBinding.unreliableReason()
                    : "当前环境缺少可信的世界/维度身份，拒绝打开世界关联工程包";
            throw new IllegalArgumentException(reason);
        }

        // 2) 严格有界读取 ZIP：拒绝未知条目、重复条目、超条目数、超单条目/累计容量（ARC-05 / ARC-07）
        byte[] manifestBytes = null;
        byte[] timelineBytes = null;
        byte[] containerBytes = null;
        byte[] actorPathsBytes = null;
        byte[] actorRegistryBytes = null;
        byte[] actorAssetsBytes = null;
        java.util.Map<String, byte[]> actorFileBytes = new java.util.LinkedHashMap<>();
        Set<String> seenEntries = new HashSet<>();
        Set<String> seenNormalizedFiles = new HashSet<>();
        int entryCount = 0;
        long totalRead = 0L;
        long actorFilesTotal = 0L;

        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(normalized))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > activeLimits.maxEntryCount()) {
                    throw new IOException("工程包条目数量超过上限（" + activeLimits.maxEntryCount() + "）");
                }
                if (entry.isDirectory()) {
                    throw new IOException("工程包包含非法目录条目: " + entry.getName());
                }
                String name = entry.getName();
                if (!seenEntries.add(name)) {
                    throw new IOException("工程包包含重复 ZIP 条目: " + name);
                }
                if (ENTRY_MANIFEST.equals(name)) {
                    manifestBytes = readBounded(zis, activeLimits.maxManifestBytes(),
                            activeLimits.maxTotalUncompressedBytes() - totalRead, ENTRY_MANIFEST);
                    totalRead += manifestBytes.length;
                } else if (ENTRY_TIMELINE.equals(name)) {
                    timelineBytes = readBounded(zis, activeLimits.maxTimelineBytes(),
                            activeLimits.maxTotalUncompressedBytes() - totalRead, ENTRY_TIMELINE);
                    totalRead += timelineBytes.length;
                } else if (ENTRY_CONTAINERS.equals(name)) {
                    containerBytes = readBounded(zis, activeLimits.maxContainersBytes(),
                            activeLimits.maxTotalUncompressedBytes() - totalRead, ENTRY_CONTAINERS);
                    totalRead += containerBytes.length;
                } else if (ENTRY_ACTOR_PATHS.equals(name)) {
                    actorPathsBytes = readBounded(zis, activeLimits.maxTimelineBytes(),
                            activeLimits.maxTotalUncompressedBytes() - totalRead, ENTRY_ACTOR_PATHS);
                    totalRead += actorPathsBytes.length;
                } else if (ENTRY_ACTOR_REGISTRY.equals(name)) {
                    actorRegistryBytes = readBounded(zis, activeLimits.maxTimelineBytes(),
                            activeLimits.maxTotalUncompressedBytes() - totalRead, ENTRY_ACTOR_REGISTRY);
                    totalRead += actorRegistryBytes.length;
                } else if (ENTRY_ACTOR_ASSETS.equals(name)) {
                    actorAssetsBytes = readBounded(zis,
                            com.director.actor.asset.project.ProjectAssetLimits.MAX_MANIFEST_BYTES,
                            activeLimits.maxTotalUncompressedBytes() - totalRead, ENTRY_ACTOR_ASSETS);
                    totalRead += actorAssetsBytes.length;
                } else if (name.startsWith(ENTRY_ACTOR_FILES_PREFIX)) {
                    String safeName = com.director.actor.asset.project.ProjectAssetSnapshotCodec
                            .normalizeArchivePath(name);
                    String normalizedKey = safeName.toLowerCase(java.util.Locale.ROOT);
                    if (!seenNormalizedFiles.add(normalizedKey)) {
                        throw new IOException("工程包素材规范化路径冲突: " + safeName);
                    }
                    if (actorFileBytes.size() >= com.director.actor.asset.project.ProjectAssetLimits.MAX_FILE_ENTRIES) {
                        throw new IOException("工程包素材文件条目超过上限");
                    }
                    byte[] fileBytes = readBounded(zis,
                            com.director.actor.asset.project.ProjectAssetLimits.MAX_BINARY_FILE_BYTES,
                            Math.min(
                                    activeLimits.maxTotalUncompressedBytes() - totalRead,
                                    com.director.actor.asset.project.ProjectAssetLimits.MAX_BINARY_TOTAL_BYTES - actorFilesTotal),
                            safeName);
                    actorFileBytes.put(safeName, fileBytes);
                    totalRead += fileBytes.length;
                    actorFilesTotal += fileBytes.length;
                } else {
                    throw new IOException("工程包包含不支持的未知条目: " + name);
                }
            }
        }

        // 3) Manifest 存在性与版本校验（ARC-05）
        if (manifestBytes == null || manifestBytes.length == 0) {
            throw new IllegalArgumentException("工程包格式无效：缺少 " + ENTRY_MANIFEST);
        }
        if (timelineBytes == null || timelineBytes.length == 0) {
            throw new IllegalArgumentException("工程包格式无效：缺少 " + ENTRY_TIMELINE);
        }

        Manifest manifest = GSON.fromJson(new String(manifestBytes, StandardCharsets.UTF_8), Manifest.class);
        if (manifest == null) {
            throw new IllegalArgumentException("工程包 " + ENTRY_MANIFEST + " 内容为空或格式非法");
        }
        if (manifest.formatVersion < LEGACY_FORMAT_VERSION_V1 || manifest.formatVersion > FORMAT_VERSION) {
            throw new IllegalArgumentException("不支持的工程包版本: " + manifest.formatVersion);
        }
        if (manifest.formatVersion == LEGACY_FORMAT_VERSION_V1
                && (ProjectWorldBinding.isInvalidIdentity(manifest.worldIdentity)
                || manifest.dimensionKey == null || manifest.dimensionKey.isBlank())) {
            throw new IllegalArgumentException(
                    "旧版 Format v1 工程包缺少可信的世界/维度绑定信息，禁止自动绑定到当前世界；请在原世界重新另存为 Format v2 工程包");
        }
        if (ProjectWorldBinding.isInvalidIdentity(manifest.worldIdentity)
                || manifest.dimensionKey == null || manifest.dimensionKey.isBlank()) {
            throw new IllegalArgumentException("工程包缺少有效的世界或维度绑定信息，已拒绝加载");
        }

        // 4) 世界与维度前置强校验（ARC-01，提交前拦截！）
        if (!currentBinding.worldIdentity().equals(manifest.worldIdentity)) {
            throw new IllegalArgumentException(
                    "跨世界工程已被拒绝：该工程包属于世界「"
                            + (manifest.worldDisplayName != null ? manifest.worldDisplayName : manifest.worldIdentity)
                            + "」，与当前世界不匹配（为保护当前世界方块，v1/v2 禁止跨世界加载）");
        }
        if (!currentBinding.dimensionKey().equals(manifest.dimensionKey)) {
            throw new IllegalArgumentException(
                    "跨维度工程已被拒绝：该工程包属于维度「" + manifest.dimensionKey
                            + "」，当前维度为「" + currentBinding.dimensionKey() + "」");
        }

        // 5) 校验时间线原始 Schema 与轨道统计（在 migrate 前比对原始值，避免合法迁移误拒）
        String timelineJson = new String(timelineBytes, StandardCharsets.UTF_8);
        TimelineModelPersistence.TimelineDTO timelineDto =
                TimelineModelPersistence.fromJson(timelineJson);
        if (timelineDto == null) {
            throw new IllegalArgumentException("工程包中的时间线数据为空或损坏");
        }
        if (manifest.timelineSchemaVersion < 0
                || manifest.timelineSchemaVersion > TimelineModelPersistence.CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("Manifest 声明了不支持的时间线 Schema 版本: " + manifest.timelineSchemaVersion);
        }
        if (manifest.timelineSchemaVersion != timelineDto.schemaVersion) {
            throw new IllegalArgumentException("Manifest 时间线 Schema 版本（" + manifest.timelineSchemaVersion
                    + "）与实际时间线数据（" + timelineDto.schemaVersion + "）不一致");
        }
        int rawTrackCount = timelineDto.tracks != null ? timelineDto.tracks.size() : 0;
        if (manifest.trackCount != rawTrackCount) {
            throw new IllegalArgumentException("Manifest 声明轨道数（" + manifest.trackCount
                    + "）与实际轨道数（" + rawTrackCount + "）不一致");
        }

        // 6) 校验 hasContainers 与 containers.dat 存在性及内容一致性（ARC-02 / ARC-05）
        boolean hasContainerEntry = containerBytes != null && containerBytes.length > 0;
        if (manifest.hasContainers != hasContainerEntry) {
            throw new IllegalArgumentException("Manifest 的 hasContainers（" + manifest.hasContainers
                    + "）与归档内 containers.dat 实际状态不一致");
        }
        if (!manifest.hasContainers && manifest.containerCount != 0) {
            throw new IllegalArgumentException("Manifest 声明无容器，但 containerCount=" + manifest.containerCount);
        }

        ContainerPersistence.ArchiveValidation containerValidation = hasContainerEntry
                ? ContainerPersistence.validateArchiveBytesStrict(containerBytes, activeLimits.maxTrackedNbtBytes())
                : new ContainerPersistence.ArchiveValidation(0, Set.of(), Set.of());

        if (manifest.containerCount != containerValidation.containerCount()) {
            throw new IllegalArgumentException("Manifest 声明容器数（" + manifest.containerCount
                    + "）与实际解码容器数（" + containerValidation.containerCount() + "）不一致");
        }

        // 7) 校验空间对象（容器）所属维度（ARC-01 第 8 条：不得仅校验顶层字段）
        for (String containerDim : containerValidation.dimensionKeys()) {
            if (!currentBinding.dimensionKey().equals(containerDim)) {
                throw new IllegalArgumentException(
                        "容器空间维度与当前维度不匹配：容器绑定维度「" + containerDim
                                + "」，当前维度「" + currentBinding.dimensionKey() + "」");
            }
        }

        // 8) 纯暂存解码时间线（零全局副作用，ARC-03 / ARC-NEW-03）
        TimelineModel staging = TimelineModelPersistence.decodeToStagingStrict(timelineDto);

        // 9) 校验时间线容器片段引用有效性（拒绝悬空容器绑定，ARC-05）
        validateContainerBindings(staging, containerValidation.containerIds(), "工程包");

        // 10) 工程级演员路径快照：区分缺失 / 空 / 非空 / 损坏 / 零字节（C.2.1）
        ActorPathSnapshotKind pathKind;
        java.util.List<com.director.actor.path.ActorPathDefinition> stagedActorPaths = java.util.List.of();
        if (actorPathsBytes == null) {
            pathKind = ActorPathSnapshotKind.ABSENT;
            // Legacy: keep baked local geometry; do not inherit current workspace library by UUID.
            com.director.actor.path.ActorPathLegacyProjectCompat.detachUntrustedSharedRefs(staging);
        } else if (actorPathsBytes.length == 0) {
            throw new IllegalArgumentException("工程包 actor_paths.json 为零字节，不是合法空快照");
        } else {
            stagedActorPaths = java.util.List.copyOf(
                    com.director.actor.path.persistence.ActorPathPersistence.parseSnapshotStrict(
                            new String(actorPathsBytes, StandardCharsets.UTF_8)));
            pathKind = ActorPathSnapshotKind.PRESENT;
        }

        // 11) 工程级演员实例快照：区分 ABSENT / PRESENT（含空）/ 损坏 / 零字节（C.2.2）
        ActorRegistrySnapshotKind registryKind;
        com.director.actor.ActorRegistry stagedActors = new com.director.actor.ActorRegistry();
        if (actorRegistryBytes == null) {
            registryKind = ActorRegistrySnapshotKind.ABSENT;
            // Legacy: resolve only timeline-referenced actors from current world registry.
            stagedActors = com.director.actor.ActorRegistryLegacyProjectCompat.resolveReferencedFromWorld(
                    staging, com.director.actor.ActorRegistryManager.getInstance());
        } else if (actorRegistryBytes.length == 0) {
            throw new IllegalArgumentException("工程包 actor_registry.json 为零字节，不是合法空快照");
        } else {
            stagedActors = com.director.actor.persistence.ActorRegistryPersistence.parseSnapshotStrict(
                    new String(actorRegistryBytes, StandardCharsets.UTF_8));
            registryKind = ActorRegistrySnapshotKind.PRESENT;
        }

        // 12) 工程素材快照：ABSENT / PRESENT（含空）/ 损坏拒绝（C.2.3）— 无新磁盘事务域
        ActorAssetSnapshotKind assetKind;
        com.director.actor.asset.project.ProjectAssetSnapshot stagedAssets = null;
        if (actorAssetsBytes == null) {
            if (!actorFileBytes.isEmpty()) {
                throw new IllegalArgumentException("工程包存在 actor_files 但缺少 actor_assets.json");
            }
            assetKind = ActorAssetSnapshotKind.ABSENT;
        } else if (actorAssetsBytes.length == 0) {
            throw new IllegalArgumentException("工程包 actor_assets.json 为零字节，不是合法空快照");
        } else {
            stagedAssets = com.director.actor.asset.project.ProjectAssetSnapshotCodec.parseStrict(
                    actorAssetsBytes, actorFileBytes);
            assetKind = ActorAssetSnapshotKind.PRESENT;
        }

        return new PreparedArchive(
                normalized,
                false,
                true, // 完整 .director 始终采用整体替换语义（ARC-02）
                staging,
                containerBytes,
                containerValidation.containerCount(),
                manifest.worldId,
                manifest.worldIdentity,
                manifest.dimensionKey,
                stagedActorPaths,
                pathKind,
                stagedActors,
                registryKind,
                stagedAssets,
                assetKind);
    }

    private static PreparedArchive prepareStandaloneTimelineJson(
            Path jsonFile,
            ContainerManager liveContainerManager,
            ArchiveLimits limits) throws IOException {
        if (Files.size(jsonFile) > limits.maxTimelineBytes()) {
            throw new IOException("独立时间线 JSON 超过容量上限（" + limits.maxTimelineBytes() + " 字节）");
        }
        String json = WorldJsonFile.read(jsonFile);
        TimelineModelPersistence.TimelineDTO dto = TimelineModelPersistence.fromJson(json);
        if (dto == null) {
            throw new IllegalArgumentException("时间线 JSON 为空或格式非法");
        }
        TimelineModel staging = TimelineModelPersistence.decodeToStagingStrict(dto);

        // 独立 JSON 保留当前容器域，但必须校验所有容器片段引用在当前容器管理器中有效（Task B / Task E）
        Set<UUID> liveIds = new HashSet<>();
        if (liveContainerManager != null) {
            for (var c : liveContainerManager.getAllContainers()) {
                if (c != null) {
                    liveIds.add(c.getId());
                }
            }
        }
        validateContainerBindings(staging, liveIds, "当前世界容器域");

        return new PreparedArchive(
                jsonFile,
                true,
                false, // 独立 JSON 仅导入时间线，保留现有容器
                staging,
                null,
                0,
                null,
                null,
                null,
                java.util.List.of(),
                ActorPathSnapshotKind.NOT_APPLICABLE,
                new com.director.actor.ActorRegistry(),
                ActorRegistrySnapshotKind.NOT_APPLICABLE);
    }

    private static void validateContainerBindings(TimelineModel staging, Set<UUID> availableContainerIds, String scopeLabel) {
        for (TimelineTrack track : staging.getTracks()) {
            if (track == null || track.getType() != TrackType.CONTAINER) {
                continue;
            }
            for (TimelineClip clip : track.getClips()) {
                if (clip == null || clip instanceof AudioTimelineClip) {
                    continue;
                }
                UUID boundId = clip.getBoundContainerId();
                if (boundId != null && !availableContainerIds.contains(boundId)) {
                    throw new IllegalArgumentException(
                            "时间线片段「" + clip.getLabel() + "」引用了不存在的容器 ID " + boundId
                                    + "（在" + scopeLabel + "中未找到）");
                }
            }
        }
    }

    private static void writeZipEntry(ZipOutputStream zos, String name, byte[] data) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        zos.putNextEntry(entry);
        zos.write(data);
        zos.closeEntry();
    }

    private static byte[] readBounded(InputStream in, int maxEntryBytes, long remainingTotalBytes, String entryName)
            throws IOException {
        if (remainingTotalBytes < 0) {
            throw new IOException("工程包累计解压体积超过上限");
        }
        long effectiveLimit = Math.min(maxEntryBytes, remainingTotalBytes);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        int read;
        while ((read = in.read(buf)) != -1) {
            total += read;
            if (total > effectiveLimit) {
                if (total > maxEntryBytes) {
                    throw new IOException("工程包条目 " + entryName + " 超过单条目容量上限");
                }
                throw new IOException("工程包累计解压体积超过总容量上限");
            }
            out.write(buf, 0, read);
        }
        return out.toByteArray();
    }

    private static String safeCurrentWorldId() {
        try {
            return WorldIdentifier.getCurrentWorldId();
        } catch (Exception ignored) {
            return "default";
        }
    }
}
