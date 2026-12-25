package com.director.actor.asset.project;

import com.director.actor.ActorRegistry;
import com.director.actor.animation.asset.AnimationAssetPersistence;
import com.director.actor.model.CustomModelPersistence;
import com.director.actor.model.texture.CustomModelTexturePaths;
import com.director.actor.rig.skeleton.RigDefinitionPersistence;
import com.director.timeline.model.TimelineModel;
import com.director.util.WorldIdentifier;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Captures dependency closure into a portable project snapshot (live memory authority). */
public final class ProjectAssetSnapshotBuilder {
    /** Shared Gson with codec — disableHtmlEscaping for stable SHA-256 across save/load. */
    private static final Gson GSON = ProjectAssetSnapshotCodec.GSON;

    private ProjectAssetSnapshotBuilder() {}

    public record BuildResult(
            ProjectAssetSnapshot snapshot,
            ProjectAssetDependencyCollector.Closure closure,
            List<ProjectAssetDiagnosis> packDiagnoses,
            long buildNanos) {}

    public static BuildResult build(TimelineModel timeline, ActorRegistry registry) throws IOException {
        long start = System.nanoTime();
        ProjectAssetDependencyCollector.Closure closure =
                ProjectAssetDependencyCollector.collect(timeline, registry);
        List<ProjectAssetSnapshot.AssetEntry> entries = new ArrayList<>();
        Map<String, byte[]> files = new LinkedHashMap<>();
        List<ProjectAssetDiagnosis> packDiagnoses = new ArrayList<>(closure.diagnoses());
        long binaryTotal = 0L;

        for (ProjectAssetRef ref : closure.refs()) {
            switch (ref.kind()) {
                case ANIMATION_ASSET -> {
                    var asset = ProjectAssetAuthority.findAnimation(ref.id())
                            .orElseThrow(() -> new IllegalArgumentException("无法快照缺失动画: " + ref.id()));
                    JsonObject payload = AnimationAssetPersistence.toJsonObject(asset);
                    entries.add(jsonEntry(ref, payload));
                }
                case CUSTOM_RIG -> {
                    var rig = ProjectAssetAuthority.findRig(ref.id())
                            .orElseThrow(() -> new IllegalArgumentException("无法快照缺失骨架: " + ref.id()));
                    JsonObject payload = RigDefinitionPersistence.write(rig);
                    entries.add(jsonEntry(ref, payload));
                }
                case CUSTOM_MODEL -> {
                    var model = ProjectAssetAuthority.findModel(ref.id())
                            .orElseThrow(() -> new IllegalArgumentException("无法快照缺失模型: " + ref.id()));
                    JsonObject payload = CustomModelPersistence.toJsonObject(model);
                    entries.add(jsonEntry(ref, payload));
                }
                case SKIN -> {
                    try {
                        binaryTotal += packSkin(ref, entries, files, binaryTotal);
                    } catch (ProjectAssetPackException pack) {
                        packDiagnoses.add(pack.diagnosis());
                        if (pack.fatal()) throw pack;
                    } catch (IOException missingSkin) {
                        packDiagnoses.add(ProjectAssetDiagnosis.missing(ref, missingSkin.getMessage()));
                    }
                }
                case MODEL_TEXTURE -> {
                    try {
                        binaryTotal += packModelTexture(ref, entries, files, binaryTotal);
                    } catch (ProjectAssetPackException pack) {
                        packDiagnoses.add(pack.diagnosis());
                        if (pack.fatal()) throw pack;
                    } catch (IOException missingTex) {
                        packDiagnoses.add(ProjectAssetDiagnosis.missing(ref, missingTex.getMessage()));
                    }
                }
            }
        }
        return new BuildResult(
                new ProjectAssetSnapshot(entries, files),
                closure,
                List.copyOf(packDiagnoses),
                System.nanoTime() - start);
    }

    /** Explicit empty snapshot (new project / no dependencies). */
    public static ProjectAssetSnapshot empty() {
        return new ProjectAssetSnapshot(List.of(), Map.of());
    }

    private static ProjectAssetSnapshot.AssetEntry jsonEntry(ProjectAssetRef ref, JsonObject payload) {
        byte[] bytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        return new ProjectAssetSnapshot.AssetEntry(
                ref.kind(), ref.id(), "", bytes.length, ProjectAssetIntegrity.sha256Hex(bytes), payload);
    }

    private static long packSkin(
            ProjectAssetRef ref,
            List<ProjectAssetSnapshot.AssetEntry> entries,
            Map<String, byte[]> files,
            long binaryTotal) throws IOException {
        String relative = ProjectAssetPathSafety.requireSafeRelativePath(ref.id());
        byte[] bytes = ProjectAssetViews.findSkinBytes(relative).orElse(null);
        if (bytes == null) {
            Path world = WorldIdentifier.getWorldSavePath();
            if (world == null) {
                throw new IOException("无活动世界且工程快照无皮肤: " + relative);
            }
            Path directorRoot = world.resolve("director");
            Path file = directorRoot.resolve(relative.replace('/', java.io.File.separatorChar)).normalize();
            try {
                ProjectAssetPathSafety.requireInsideRoot(directorRoot, file);
                ProjectAssetPathSafety.rejectSymlinkEscape(file);
            } catch (IllegalArgumentException | IOException security) {
                throw new ProjectAssetPackException(
                        ProjectAssetDiagnosis.security(ref, security.getMessage()), true, security);
            }
            if (!Files.isRegularFile(file)) {
                throw new IOException("皮肤文件缺失: " + relative);
            }
            try {
                bytes = ProjectAssetIntegrity.readBounded(file, ProjectAssetLimits.MAX_BINARY_FILE_BYTES);
            } catch (IOException budget) {
                if (budget.getMessage() != null && budget.getMessage().contains("上限")) {
                    throw new ProjectAssetPackException(
                            ProjectAssetDiagnosis.budget(ref, budget.getMessage()), true, budget);
                }
                throw budget;
            }
        }
        if (bytes.length > ProjectAssetLimits.MAX_BINARY_FILE_BYTES) {
            throw new ProjectAssetPackException(
                    ProjectAssetDiagnosis.budget(ref, "皮肤超过单文件上限: " + relative), true, null);
        }
        try {
            ProjectAssetIntegrity.validatePngOrThrow(bytes, relative);
        } catch (IllegalArgumentException corrupt) {
            throw new ProjectAssetPackException(
                    ProjectAssetDiagnosis.corrupt(ref, corrupt.getMessage()), true, corrupt);
        }
        String fileName = relative.contains("/")
                ? relative.substring(relative.lastIndexOf('/') + 1)
                : relative;
        String archivePath = ProjectAssetPathSafety.archiveFileEntry(
                ProjectAssetKind.SKIN, relative, fileName);
        return putBinary(ref, archivePath, bytes, entries, files, binaryTotal);
    }

    private static long packModelTexture(
            ProjectAssetRef ref,
            List<ProjectAssetSnapshot.AssetEntry> entries,
            Map<String, byte[]> files,
            long binaryTotal) throws IOException {
        String id = ref.id();
        int slash = id.indexOf('/');
        if (slash <= 0 || slash >= id.length() - 1) {
            throw new IllegalArgumentException("非法模型贴图引用: " + id);
        }
        String modelId = id.substring(0, slash);
        String textureKey = id.substring(slash + 1);
        byte[] bytes = ProjectAssetViews.findModelTextureBytes(modelId, textureKey).orElse(null);
        if (bytes == null) {
            Map<String, Path> textures = CustomModelTexturePaths.loadFromWorld(modelId);
            Path file = textures.get(textureKey);
            if (file == null || !Files.isRegularFile(file)) {
                Path root = CustomModelTexturePaths.worldTextureRoot(modelId);
                if (root != null) {
                    file = root.resolve(textureKey + ".png");
                }
            }
            if (file == null || !Files.isRegularFile(file)) {
                throw new IOException("模型贴图缺失: " + id);
            }
            Path root = CustomModelTexturePaths.worldTextureRoot(modelId);
            try {
                if (root != null) {
                    ProjectAssetPathSafety.requireInsideRoot(root, file);
                }
                ProjectAssetPathSafety.rejectSymlinkEscape(file);
            } catch (IllegalArgumentException | IOException security) {
                throw new ProjectAssetPackException(
                        ProjectAssetDiagnosis.security(ref, security.getMessage()), true, security);
            }
            try {
                bytes = ProjectAssetIntegrity.readBounded(file, ProjectAssetLimits.MAX_BINARY_FILE_BYTES);
            } catch (IOException budget) {
                if (budget.getMessage() != null && budget.getMessage().contains("上限")) {
                    throw new ProjectAssetPackException(
                            ProjectAssetDiagnosis.budget(ref, budget.getMessage()), true, budget);
                }
                throw budget;
            }
        }
        if (bytes.length > ProjectAssetLimits.MAX_BINARY_FILE_BYTES) {
            throw new ProjectAssetPackException(
                    ProjectAssetDiagnosis.budget(ref, "模型贴图超过单文件上限: " + id), true, null);
        }
        try {
            ProjectAssetIntegrity.validatePngOrThrow(bytes, id);
        } catch (IllegalArgumentException corrupt) {
            throw new ProjectAssetPackException(
                    ProjectAssetDiagnosis.corrupt(ref, corrupt.getMessage()), true, corrupt);
        }
        String archivePath = ProjectAssetPathSafety.archiveFileEntry(
                ProjectAssetKind.MODEL_TEXTURE, modelId, textureKey + ".png");
        return putBinary(ref, archivePath, bytes, entries, files, binaryTotal);
    }

    private static long putBinary(
            ProjectAssetRef ref,
            String archivePath,
            byte[] bytes,
            List<ProjectAssetSnapshot.AssetEntry> entries,
            Map<String, byte[]> files,
            long binaryTotal) throws IOException {
        long next = binaryTotal + bytes.length;
        if (next > ProjectAssetLimits.MAX_BINARY_TOTAL_BYTES) {
            throw new ProjectAssetPackException(
                    ProjectAssetDiagnosis.budget(ref,
                            "工程素材二进制累计超过上限 " + ProjectAssetLimits.MAX_BINARY_TOTAL_BYTES),
                    true, null);
        }
        if (files.size() >= ProjectAssetLimits.MAX_FILE_ENTRIES) {
            throw new ProjectAssetPackException(
                    ProjectAssetDiagnosis.budget(ref,
                            "工程素材文件条目超过上限 " + ProjectAssetLimits.MAX_FILE_ENTRIES),
                    true, null);
        }
        if (files.putIfAbsent(archivePath, bytes) != null) {
            throw new ProjectAssetPackException(
                    ProjectAssetDiagnosis.illegal(ref, "重复归档路径: " + archivePath), true, null);
        }
        entries.add(new ProjectAssetSnapshot.AssetEntry(
                ref.kind(), ref.id(), archivePath, bytes.length,
                ProjectAssetIntegrity.sha256Hex(bytes), null));
        return bytes.length;
    }

    /** Budget / security / corrupt failures that must not be downgraded to soft missing. */
    public static final class ProjectAssetPackException extends IOException {
        private final ProjectAssetDiagnosis diagnosis;
        private final boolean fatal;

        public ProjectAssetPackException(ProjectAssetDiagnosis diagnosis, boolean fatal, Throwable cause) {
            super(diagnosis.message(), cause);
            this.diagnosis = diagnosis;
            this.fatal = fatal;
        }

        public ProjectAssetDiagnosis diagnosis() { return diagnosis; }
        public boolean fatal() { return fatal; }
    }
}
