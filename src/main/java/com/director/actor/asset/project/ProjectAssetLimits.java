package com.director.actor.asset.project;

/**
 * Independent size budgets for project asset snapshots (C.2.3-B).
 * Rationale: skins/textures are small PNGs; JSON defs are modest; keep well under
 * existing archive total (321 MiB) while rejecting decompress bombs.
 */
public final class ProjectAssetLimits {
    private ProjectAssetLimits() {}

    /** actor_assets.json manifest. */
    public static final int MAX_MANIFEST_BYTES = 8 * 1024 * 1024; // 8 MiB

    /** Single binary file (skin / model texture PNG). */
    public static final int MAX_BINARY_FILE_BYTES = 16 * 1024 * 1024; // 16 MiB

    /** Sum of all actor_files/* uncompressed bytes. */
    public static final long MAX_BINARY_TOTAL_BYTES = 128L * 1024 * 1024; // 128 MiB

    /** Max PNG width or height (pixels). */
    public static final int MAX_PNG_DIMENSION = 4096;

    /** Max actor_files ZIP entries (textures scale with cuboids). */
    public static final int MAX_FILE_ENTRIES = 256;

    /** Raised archive entry budget: base domains + actor_assets + files. */
    public static final int ARCHIVE_MAX_ENTRY_COUNT = 280;

    /** Archive total uncompressed including actor assets. */
    public static final long ARCHIVE_MAX_TOTAL_UNCOMPRESSED_BYTES =
            321L * 1024 * 1024 + MAX_MANIFEST_BYTES + MAX_BINARY_TOTAL_BYTES;
}
