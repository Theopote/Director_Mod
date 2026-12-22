package com.director.persistence;

import com.director.core.container.ContainerManager;
import com.director.core.container.persistence.ContainerPersistence;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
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
import java.util.Locale;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Director 完整工程包（{@code .director} ZIP 归档）的原子导出与安全加载（方案 A2）。
 *
 * <p>归档内容：
 * <ul>
 *   <li>{@code manifest.json}：工程包版本、时间戳、来源世界标识及统计信息</li>
 *   <li>{@code timeline_model.json}：时间线完整紧凑 JSON（轨道、片段、关键帧、灯光、体素、音频、标记）</li>
 *   <li>{@code containers.dat}：可选容器与方块快照压缩 NBT（由 {@link ContainerPersistence} 编码）</li>
 * </ul>
 *
 * <p>同时兼容打开独立的 {@code .json} 时间线文件。加载前完整校验，失败时不破坏当前工程。
 */
public final class DirectorProjectArchive {

    private static final Logger LOGGER = LoggerFactory.getLogger(DirectorProjectArchive.class);
    private static final Gson GSON = new GsonBuilder().create();
    private static final Gson PRETTY_MANIFEST_GSON = new GsonBuilder().setPrettyPrinting().create();

    public static final String EXTENSION = ".director";
    public static final int FORMAT_VERSION = 1;
    public static final String ENTRY_MANIFEST = "manifest.json";
    public static final String ENTRY_TIMELINE = "timeline_model.json";
    public static final String ENTRY_CONTAINERS = "containers.dat";

    private static final int MAX_MANIFEST_BYTES = 1024 * 1024;          // 1 MiB
    private static final int MAX_TIMELINE_BYTES = 64 * 1024 * 1024;     // 64 MiB
    private static final int MAX_CONTAINERS_BYTES = 256 * 1024 * 1024;  // 256 MiB

    private DirectorProjectArchive() {}

    public static final class Manifest {
        public int formatVersion = FORMAT_VERSION;
        public String createdAt;
        public String worldId;
        public int timelineSchemaVersion = TimelineModelPersistence.CURRENT_SCHEMA_VERSION;
        public boolean hasContainers;
        public int containerCount;
        public int trackCount;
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
            boolean crossWorldWarning,
            String sourceWorldId,
            String errorMessage
    ) {
        public static LoadResult ok(Path path, int tracks, int containers, boolean crossWorld, String sourceWorldId) {
            return new LoadResult(true, path, tracks, containers, crossWorld, sourceWorldId, null);
        }

        public static LoadResult fail(String error) {
            return new LoadResult(false, null, 0, 0, false, null, error);
        }
    }

    /**
     * 确保另存为路径带有 {@code .director} 扩展名。
     */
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
     * 原子打包导出当前工程（时间线 + 容器）到指定 {@code .director} 文件。
     * 不改变当前世界主存档。
     */
    public static SaveResult saveArchive(Path targetFile,
                                         TimelineModel model,
                                         TimelineViewportState viewportState,
                                         ContainerManager containerManager) {
        if (targetFile == null || model == null) {
            return SaveResult.fail("目标路径或时间线模型为空");
        }
        Path normalized = normalizeSavePath(targetFile);
        try {
            TimelineModelPersistence.TimelineDTO dto = TimelineModelPersistence.toDTO(model, viewportState);
            String timelineJson = GSON.toJson(dto);
            byte[] timelineBytes = timelineJson.getBytes(StandardCharsets.UTF_8);
            if (timelineBytes.length > MAX_TIMELINE_BYTES) {
                return SaveResult.fail("时间线数据超过 64 MiB 限制，无法导出");
            }

            byte[] containerBytes = null;
            int containerCount = 0;
            if (containerManager != null && containerManager.getContainerCount() > 0) {
                containerBytes = ContainerPersistence.exportToBytes(containerManager);
                containerCount = containerManager.getContainerCount();
            }

            Manifest manifest = new Manifest();
            manifest.formatVersion = FORMAT_VERSION;
            manifest.createdAt = Instant.now().toString();
            manifest.worldId = safeCurrentWorldId();
            manifest.timelineSchemaVersion = TimelineModelPersistence.CURRENT_SCHEMA_VERSION;
            manifest.hasContainers = containerBytes != null && containerBytes.length > 0;
            manifest.containerCount = containerCount;
            manifest.trackCount = model.getTrackCount();
            byte[] manifestBytes = PRETTY_MANIFEST_GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8);

            final byte[] finalContainers = containerBytes;
            AtomicFileWriter.write(normalized, temp -> {
                try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(temp))) {
                    writeZipEntry(zos, ENTRY_MANIFEST, manifestBytes);
                    writeZipEntry(zos, ENTRY_TIMELINE, timelineBytes);
                    if (finalContainers != null && finalContainers.length > 0) {
                        writeZipEntry(zos, ENTRY_CONTAINERS, finalContainers);
                    }
                }
            });

            LOGGER.info("[ProjectArchive] 已另存为工程包: {} (tracks={}, containers={})",
                    normalized, manifest.trackCount, containerCount);
            return SaveResult.ok(normalized, manifest.trackCount, containerCount);
        } catch (Exception e) {
            LOGGER.error("[ProjectArchive] 导出工程包失败: {}", e.getMessage(), e);
            return SaveResult.fail(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
    }

    /**
     * 安全加载指定 {@code .director} 工程包（或兼容独立 {@code .json} 时间线文件）到当前工作区。
     * 先完整解析校验，再原子提交；加载失败时当前工程与容器保持 100% 不变。
     */
    public static LoadResult loadArchive(Path sourceFile,
                                         TimelineModel liveModel,
                                         TimelineViewportState viewportState,
                                         ContainerManager containerManager) {
        if (sourceFile == null || liveModel == null) {
            return LoadResult.fail("源文件或时间线模型为空");
        }
        Path normalized = sourceFile.toAbsolutePath().normalize();
        if (!Files.isRegularFile(normalized)) {
            return LoadResult.fail("工程文件不存在: " + normalized);
        }

        // 兼容直接打开单个 .json 时间线文件
        String lowerName = normalized.getFileName().toString().toLowerCase(Locale.ROOT);
        if (lowerName.endsWith(".json")) {
            return loadStandaloneTimelineJson(normalized, liveModel, viewportState);
        }

        try {
            byte[] manifestBytes = null;
            byte[] timelineBytes = null;
            byte[] containerBytes = null;

            try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(normalized))) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (entry.isDirectory()) {
                        continue;
                    }
                    String name = entry.getName();
                    if (ENTRY_MANIFEST.equals(name)) {
                        manifestBytes = readBounded(zis, MAX_MANIFEST_BYTES, ENTRY_MANIFEST);
                    } else if (ENTRY_TIMELINE.equals(name)) {
                        timelineBytes = readBounded(zis, MAX_TIMELINE_BYTES, ENTRY_TIMELINE);
                    } else if (ENTRY_CONTAINERS.equals(name)) {
                        containerBytes = readBounded(zis, MAX_CONTAINERS_BYTES, ENTRY_CONTAINERS);
                    }
                }
            }

            if (timelineBytes == null) {
                return LoadResult.fail("工程包格式无效：缺少 " + ENTRY_TIMELINE);
            }

            Manifest manifest = null;
            if (manifestBytes != null) {
                manifest = GSON.fromJson(new String(manifestBytes, StandardCharsets.UTF_8), Manifest.class);
                if (manifest != null && manifest.formatVersion > FORMAT_VERSION) {
                    return LoadResult.fail("不支持的工程包版本: " + manifest.formatVersion);
                }
            }

            // 1. 预校验时间线 DTO 与容器字节（均在提交前执行，失败不改 liveModel / containerManager）
            String timelineJson = new String(timelineBytes, StandardCharsets.UTF_8);
            TimelineModelPersistence.TimelineDTO timelineDto =
                    GSON.fromJson(timelineJson, TimelineModelPersistence.TimelineDTO.class);
            if (timelineDto == null) {
                return LoadResult.fail("工程包中的时间线数据为空或损坏");
            }
            if (containerBytes != null && containerManager != null) {
                ContainerPersistence.validateArchiveBytes(containerBytes);
            }

            // 暂存试加载时间线，确保完全合法后再动容器和实时模型
            TimelineModel staging = new TimelineModel(new TimelineViewportState(), false);
            staging.setSuppressPersistenceWrites(true);
            TimelineModelPersistence.fromDTO(timelineDto, staging, staging.getViewportState());

            // 2. 提交：先提交容器（若归档含容器），再原子提交时间线
            int loadedContainers = 0;
            if (containerBytes != null && containerManager != null) {
                loadedContainers = ContainerPersistence.importFromBytes(containerBytes, containerManager);
            }
            TimelineModelPersistence.fromDTO(timelineDto, liveModel, viewportState);

            String sourceWorldId = manifest != null ? manifest.worldId : null;
            String currentWorldId = safeCurrentWorldId();
            boolean crossWorld = sourceWorldId != null && !sourceWorldId.isBlank()
                    && currentWorldId != null && !currentWorldId.isBlank()
                    && !"default".equals(sourceWorldId) && !"default".equals(currentWorldId)
                    && !sourceWorldId.equals(currentWorldId);

            LOGGER.info("[ProjectArchive] 已加载工程包: {} (tracks={}, containers={}, crossWorld={})",
                    normalized, liveModel.getTrackCount(), loadedContainers, crossWorld);
            return LoadResult.ok(normalized, liveModel.getTrackCount(), loadedContainers, crossWorld, sourceWorldId);
        } catch (Exception e) {
            LOGGER.error("[ProjectArchive] 加载工程包失败: {}", e.getMessage(), e);
            return LoadResult.fail(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
    }

    private static LoadResult loadStandaloneTimelineJson(Path jsonFile,
                                                         TimelineModel liveModel,
                                                         TimelineViewportState viewportState) {
        try {
            String json = WorldJsonFile.read(jsonFile);
            TimelineModelPersistence.TimelineDTO dto = GSON.fromJson(json, TimelineModelPersistence.TimelineDTO.class);
            if (dto == null) {
                return LoadResult.fail("时间线 JSON 为空或格式非法");
            }
            TimelineModelPersistence.fromDTO(dto, liveModel, viewportState);
            LOGGER.info("[ProjectArchive] 已加载独立时间线 JSON: {} (tracks={})", jsonFile, liveModel.getTrackCount());
            return LoadResult.ok(jsonFile, liveModel.getTrackCount(), 0, false, null);
        } catch (Exception e) {
            LOGGER.error("[ProjectArchive] 加载时间线 JSON 失败: {}", e.getMessage(), e);
            return LoadResult.fail(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
    }

    private static void writeZipEntry(ZipOutputStream zos, String name, byte[] data) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        zos.putNextEntry(entry);
        zos.write(data);
        zos.closeEntry();
    }

    private static byte[] readBounded(InputStream in, int maxBytes, String entryName) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int read;
        while ((read = in.read(buf)) != -1) {
            total += read;
            if (total > maxBytes) {
                throw new IOException("工程包条目 " + entryName + " 超过容量上限");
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
