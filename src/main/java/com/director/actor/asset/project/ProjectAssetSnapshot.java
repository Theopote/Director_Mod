package com.director.actor.asset.project;

import com.google.gson.JsonObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** In-memory representation of a project asset dependency snapshot (archive + runtime). */
public final class ProjectAssetSnapshot {
    public static final int SCHEMA_VERSION = 1;

    private final List<AssetEntry> assets;
    private final Map<String, byte[]> filesByArchivePath;
    /** Project-local suppressions (tombstones) so shared same-id assets stay hidden after reopen. */
    private final List<ProjectAssetRef> suppressed;
    private final long contentRevision;

    public ProjectAssetSnapshot(List<AssetEntry> assets, Map<String, byte[]> filesByArchivePath) {
        this(assets, filesByArchivePath, List.of());
    }

    public ProjectAssetSnapshot(
            List<AssetEntry> assets,
            Map<String, byte[]> filesByArchivePath,
            List<ProjectAssetRef> suppressed) {
        this.assets = List.copyOf(assets == null ? List.of() : assets);
        this.filesByArchivePath = Map.copyOf(filesByArchivePath == null ? Map.of() : filesByArchivePath);
        this.suppressed = List.copyOf(suppressed == null ? List.of() : suppressed);
        long rev = 17L;
        for (AssetEntry entry : this.assets) {
            rev = rev * 31 + Objects.hash(entry.kind(), entry.id(), entry.sha256(), entry.byteLength());
        }
        for (ProjectAssetRef ref : this.suppressed) {
            rev = rev * 31 + ref.stableKey().hashCode();
        }
        this.contentRevision = rev;
    }

    public List<AssetEntry> assets() { return assets; }
    public Map<String, byte[]> filesByArchivePath() { return filesByArchivePath; }
    public List<ProjectAssetRef> suppressed() { return suppressed; }
    public long contentRevision() { return contentRevision; }
    public boolean isEmpty() {
        return assets.isEmpty() && filesByArchivePath.isEmpty() && suppressed.isEmpty();
    }

    public record AssetEntry(
            ProjectAssetKind kind,
            String id,
            String archivePath,
            long byteLength,
            String sha256,
            JsonObject payload
    ) {
        public AssetEntry {
            Objects.requireNonNull(kind, "kind");
            if (id == null || id.isBlank()) throw new IllegalArgumentException("id");
            archivePath = archivePath == null ? "" : archivePath;
            sha256 = sha256 == null ? "" : sha256;
        }

        public ProjectAssetRef ref() {
            return new ProjectAssetRef(kind, id);
        }
    }

    public Map<ProjectAssetRef, AssetEntry> index() {
        Map<ProjectAssetRef, AssetEntry> map = new LinkedHashMap<>();
        for (AssetEntry entry : assets) {
            map.put(entry.ref(), entry);
        }
        return map;
    }
}
