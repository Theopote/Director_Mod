package com.director.actor.animation.pack;

import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import net.minecraft.client.MinecraftClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * User-global animation pack library stored under {@code .minecraft/director/animation_packs/}.
 *
 * <p>Packs installed or saved here automatically sync into any open project's
 * {@link AnimationAssetLibrary} without overwriting project-local edits, enabling creators to
 * build a reusable cross-world library of humanoid/custom animation packs.</p>
 */
public final class GlobalAnimationPackStore {

    private static final Logger LOGGER = LoggerFactory.getLogger(GlobalAnimationPackStore.class);
    private static final GlobalAnimationPackStore INSTANCE = new GlobalAnimationPackStore(null);

    public static GlobalAnimationPackStore getInstance() {
        return INSTANCE;
    }

    /** Creates an isolated store pointing at {@code customDir} (for unit tests). */
    public static GlobalAnimationPackStore forDirectory(Path customDir) {
        return new GlobalAnimationPackStore(Objects.requireNonNull(customDir, "customDir"));
    }

    private final Path overrideDir;
    private String lastFingerprint = "";
    private List<AnimationAsset> cachedAssets = List.of();
    private int cachedPackCount = 0;
    private List<AnimationPackManifest> manifests=List.of();
    public synchronized List<AnimationPackManifest> manifests() { return manifests; }

    private GlobalAnimationPackStore(Path overrideDir) {
        this.overrideDir = overrideDir;
    }

    public Path getPacksDirectory() {
        if (overrideDir != null) return overrideDir;
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.runDirectory != null) {
                return client.runDirectory.toPath().resolve("director").resolve("animation_packs");
            }
        } catch (Throwable ignored) {
        }
        return Path.of("director", "animation_packs");
    }

    public int getCachedPackCount() {
        return cachedPackCount;
    }

    public synchronized void invalidateCache() {
        lastFingerprint = "";
    }

    /**
     * Scans the global packs folder (if changed since last check) and registers any missing
     * global assets into {@code library} without overwriting project-local assets.
     *
     * <p>C.2 snapshot safety: if {@code library} is an active {@code ProjectAssetViews} or
     * {@code ExportResourceViews} overlay, redirects to {@link AnimationAssetLibrary#getEditorInstance()}
     * so archived project snapshots are never mutated and always retain priority over global packs.</p>
     *
     * @return number of newly synced assets added to {@code library}
     */
    public synchronized int syncInto(AnimationAssetLibrary library) {
        if (library == null) return 0;
        AnimationAssetLibrary target = library.acceptsGlobalPackSync()
                ? library
                : AnimationAssetLibrary.getEditorInstance();
        refreshIfNeeded();
        int added = 0;
        for (AnimationAsset asset : cachedAssets) {
            if (target.find(asset.id()).isEmpty()) {
                // Deep-copy so project edits never mutate the global store's cached asset instance.
                var json = com.director.actor.animation.asset.AnimationAssetPersistence.toJsonObject(asset);
                var copy = com.director.actor.animation.asset.AnimationAssetPersistence.fromJsonObject(json);
                target.register(copy);
                added++;
            }
        }
        return added;
    }

    /**
     * Validates and copies an external {@code .dirpack} into the global packs folder, then
     * imports its animations into {@code activeLibrary}.
     */
    public synchronized AnimationPackIO.ImportReport installPack(
            Path sourcePackFile,
            AnimationAssetLibrary activeLibrary,
            AnimationPackIO.ConflictPolicy policy) throws IOException {
        Objects.requireNonNull(sourcePackFile, "sourcePackFile");
        // Validate before copying into global directory
        AnimationPackIO.inspectPack(sourcePackFile);

        Path dir = getPacksDirectory().toAbsolutePath().normalize();
        Files.createDirectories(dir);
        Path fileNamePath = sourcePackFile.getFileName();
        String rawName = fileNamePath == null ? "pack" : fileNamePath.toString();
        String baseName = sanitizeFileBase(rawName.replaceAll("(?i)\\.dirpack$", ""));
        Path dest = dir.resolve(baseName + AnimationPackIO.FILE_EXTENSION).normalize();
        if (!dest.startsWith(dir)) {
            throw new IOException("非法动作包文件名: " + rawName);
        }
        if (!sourcePackFile.toAbsolutePath().normalize().equals(dest.toAbsolutePath().normalize())) {
            Files.copy(sourcePackFile, dest, StandardCopyOption.REPLACE_EXISTING);
        }
        invalidateCache();
        refreshIfNeeded();
        if (activeLibrary != null) {
            return AnimationPackIO.importPack(dest, activeLibrary, policy);
        }
        var inspected = AnimationPackIO.inspectPack(dest);
        return new AnimationPackIO.ImportReport(inspected.manifest(),
                inspected.assets().stream().map(AnimationAsset::id).toList(),
                List.of(), List.of(), inspected.warnings());
    }

    /**
     * Exports {@code asset} as a portable {@code .dirpack} directly inside the global packs folder
     * so it is immediately available across all worlds and projects.
     */
    public synchronized Path saveAssetAsGlobalPack(
            String packName,
            String category,
            String author,
            String description,
            List<String> tags,
            AnimationAsset asset,
            AnimationAssetLibrary activeLibrary) throws IOException {
        Objects.requireNonNull(asset, "asset");
        Path dir = getPacksDirectory();
        Files.createDirectories(dir);

        String safeName = sanitizeFileBase(packName == null || packName.isBlank() ? asset.name() : packName);
        Path target = dir.resolve(safeName + AnimationPackIO.FILE_EXTENSION);
        int suffix = 2;
        while (Files.exists(target)) {
            target = dir.resolve(safeName + "_" + (suffix++) + AnimationPackIO.FILE_EXTENSION);
        }
        String packId = "pack:" + safeName.toLowerCase(Locale.ROOT);
        AnimationPackIO.exportPack(
                target, packId,
                packName == null || packName.isBlank() ? asset.name() : packName.trim(),
                author == null ? "" : author.trim(),
                "1.0.0",
                category == null ? "" : category.trim(),
                description == null ? "" : description.trim(),
                tags == null ? List.of() : tags,
                List.of(asset));
        invalidateCache();
        if (activeLibrary != null) {
            syncInto(activeLibrary);
        } else {
            refreshIfNeeded();
        }
        return target;
    }

    private void refreshIfNeeded() {
        Path dir = getPacksDirectory();
        if (!Files.isDirectory(dir)) {
            cachedAssets = List.of();
            cachedPackCount = 0;
            manifests=List.of();
            lastFingerprint = "";
            return;
        }
        List<Path> packFiles = new ArrayList<>();
        StringBuilder fp = new StringBuilder();
        try (var stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(AnimationPackIO.FILE_EXTENSION))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .forEach(p -> {
                        packFiles.add(p);
                        try {
                            fp.append(p.getFileName()).append(':')
                                    .append(Files.size(p)).append(':')
                                    .append(Files.getLastModifiedTime(p).toMillis()).append(';');
                        } catch (IOException ignored) {
                        }
                    });
        } catch (IOException e) {
            LOGGER.warn("[GlobalAnimationPackStore] Failed listing {}: {}", dir, e.getMessage());
            return;
        }

        String currentFp = fp.toString();
        if (currentFp.equals(lastFingerprint)) {
            return;
        }

        List<AnimationAsset> loaded = new ArrayList<>();
        int validPacks = 0;
        var summaries=new ArrayList<AnimationPackManifest>();
        for (Path packFile : packFiles) {
            try {
                var inspected = AnimationPackIO.inspectPack(packFile);
                loaded.addAll(inspected.assets());
                summaries.add(inspected.manifest());
                validPacks++;
            } catch (Exception e) {
                LOGGER.warn("[GlobalAnimationPackStore] Skipping invalid pack {}: {}", packFile.getFileName(), e.getMessage());
            }
        }
        cachedAssets = List.copyOf(loaded);
        cachedPackCount = validPacks;
        manifests=List.copyOf(summaries);
        lastFingerprint = currentFp;
    }

    private static String sanitizeFileBase(String raw) {
        String cleaned = raw == null ? "action" : raw.trim().replaceAll("[^a-zA-Z0-9\\u4e00-\\u9fa5_.-]+", "_");
        cleaned = cleaned.replaceAll("^_+|_+$", "");
        return cleaned.isEmpty() ? "action" : cleaned;
    }
}
