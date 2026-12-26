package com.director.actor.prop;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.sound.SoundManager;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Cached sound resource search index supporting vanilla sounds and loaded resource-pack sounds
 * (Phase 2.8-F.2 / F2-02).
 *
 * <p>Avoids per-frame full registry traversal by caching the sorted catalog and the most recent
 * query result. Refreshes automatically when {@link #invalidate()} is called (e.g. on client
 * resource reload) or when the underlying {@link SoundManager} / registry size changes.</p>
 */
public final class SoundResourceSearchIndex {

    private static final SoundResourceSearchIndex INSTANCE = new SoundResourceSearchIndex(null);

    public static SoundResourceSearchIndex getInstance() {
        return INSTANCE;
    }

    /** Creates an isolated search index backed by a custom supplier (for unit tests). */
    public static SoundResourceSearchIndex forCatalog(Supplier<Collection<String>> catalogSupplier) {
        return new SoundResourceSearchIndex(Objects.requireNonNull(catalogSupplier, "catalogSupplier"));
    }

    private final Supplier<Collection<String>> customSupplier;
    private volatile long reloadGeneration = 1L;
    private long cachedGeneration = 0L;
    private SoundManager cachedSoundManager;
    private int cachedRegistrySize = -1;
    private List<String> cachedCatalog = List.of();
    private int rebuildCount = 0;

    private String lastQuery;
    private int lastLimit = -1;
    private long lastQueryGeneration = -1L;
    private List<String> lastResults = List.of();

    private SoundResourceSearchIndex(Supplier<Collection<String>> customSupplier) {
        this.customSupplier = customSupplier;
    }

    /** Marks the cached catalog dirty so the next search reloads from the current resource state. */
    public synchronized void invalidate() {
        reloadGeneration++;
        lastQuery = null;
        lastLimit = -1;
        lastResults = List.of();
    }

    /** Number of times the full catalog was rebuilt (exposed for cache-efficiency tests). */
    public synchronized int rebuildCount() {
        return rebuildCount;
    }

    /** Total number of indexed sound IDs in the current cache. */
    public synchronized int catalogSize() {
        ensureFreshCatalog();
        return cachedCatalog.size();
    }

    /**
     * Searches indexed sound IDs by full ID, namespace, or space-separated keywords.
     * Repeated calls with identical parameters reuse the cached result in O(1).
     */
    public synchronized List<String> search(String rawQuery, int limit) {
        ensureFreshCatalog();
        int effectiveLimit = Math.max(1, Math.min(200, limit));
        String normalized = rawQuery == null ? "" : rawQuery.trim().toLowerCase(Locale.ROOT);
        if (cachedGeneration == lastQueryGeneration
                && effectiveLimit == lastLimit
                && Objects.equals(normalized, lastQuery)) {
            return lastResults;
        }

        List<String> result;
        if (normalized.isEmpty()) {
            result = cachedCatalog.size() <= effectiveLimit
                    ? cachedCatalog
                    : List.copyOf(cachedCatalog.subList(0, effectiveLimit));
        } else {
            String[] tokens = normalized.split("\\s+");
            List<String> exactOrPrefix = new ArrayList<>();
            List<String> substring = new ArrayList<>();
            for (String id : cachedCatalog) {
                String lower = id.toLowerCase(Locale.ROOT);
                boolean matched = true;
                for (String token : tokens) {
                    if (!lower.contains(token)) {
                        matched = false;
                        break;
                    }
                }
                if (!matched) continue;
                int colon = lower.indexOf(':');
                String path = colon >= 0 ? lower.substring(colon + 1) : lower;
                if (lower.startsWith(normalized) || path.startsWith(normalized)) {
                    exactOrPrefix.add(id);
                } else {
                    substring.add(id);
                }
            }
            List<String> merged = new ArrayList<>(Math.min(effectiveLimit, exactOrPrefix.size() + substring.size()));
            for (String id : exactOrPrefix) {
                if (merged.size() >= effectiveLimit) break;
                merged.add(id);
            }
            for (String id : substring) {
                if (merged.size() >= effectiveLimit) break;
                merged.add(id);
            }
            result = List.copyOf(merged);
        }

        lastQuery = normalized;
        lastLimit = effectiveLimit;
        lastQueryGeneration = cachedGeneration;
        lastResults = result;
        return result;
    }

    private void ensureFreshCatalog() {
        if (customSupplier != null) {
            if (cachedGeneration != reloadGeneration) {
                rebuildFrom(customSupplier.get());
                cachedGeneration = reloadGeneration;
            }
            return;
        }
        SoundManager liveManager = null;
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null) liveManager = client.getSoundManager();
        } catch (Throwable ignored) {
        }
        int liveRegistrySize = -1;
        try {
            if (Registries.SOUND_EVENT != null) {
                liveRegistrySize = Registries.SOUND_EVENT.size();
            }
        } catch (Throwable ignored) {
        }

        if (cachedGeneration == reloadGeneration
                && liveManager == cachedSoundManager
                && liveRegistrySize == cachedRegistrySize) {
            return;
        }

        Set<String> ids = new LinkedHashSet<>();
        try {
            if (Registries.SOUND_EVENT != null) {
                for (Identifier id : Registries.SOUND_EVENT.getIds()) {
                    if (id != null) ids.add(id.toString());
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (liveManager != null) {
                for (Identifier id : liveManager.getKeys()) {
                    if (id != null) ids.add(id.toString());
                }
            }
        } catch (Throwable ignored) {
        }
        rebuildFrom(ids);
        cachedSoundManager = liveManager;
        cachedRegistrySize = liveRegistrySize;
        cachedGeneration = reloadGeneration;
    }

    private void rebuildFrom(Collection<String> rawIds) {
        Set<String> dedup = new LinkedHashSet<>();
        if (rawIds != null) {
            for (String id : rawIds) {
                if (id != null && !id.isBlank()) {
                    dedup.add(id.trim());
                }
            }
        }
        List<String> sorted = new ArrayList<>(dedup);
        sorted.sort(Comparator.naturalOrder());
        cachedCatalog = List.copyOf(sorted);
        rebuildCount++;
        lastQuery = null;
        lastLimit = -1;
        lastResults = List.of();
    }
}
