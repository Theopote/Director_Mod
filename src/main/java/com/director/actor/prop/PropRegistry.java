package com.director.actor.prop;

import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * PropRegistry — built-in props plus on-demand vanilla item/block resolution.
 *
 * <p>Authors may use short ids ({@code stone}) or full ids ({@code minecraft:iron_pickaxe}).
 * Unregistered vanilla ids resolve to ephemeral descriptors and do not require pre-registration.
 */
public final class PropRegistry {

    private static final Logger LOGGER = LoggerFactory.getLogger(PropRegistry.class);
    private static final java.util.concurrent.atomic.AtomicLong ENTRY_SEQUENCE = new java.util.concurrent.atomic.AtomicLong();
    private static final PropRegistry INSTANCE = new PropRegistry();

    public static PropRegistry getInstance() {
        return INSTANCE;
    }

    private final Map<String, PropDescriptor> descriptors = new LinkedHashMap<>();
    private final Map<String, Long> entryRevisions = new LinkedHashMap<>();
    private long revision;

    public long revision() {
        return revision;
    }

    /**
     * Monotonic per-prop revision (Phase 2.8-G.2.2 / G.2.3).
     * Zero-allocation hot path: {@code register()} pre-populates canonical aliases only for the
     * {@code minecraft} namespace so custom namespaces (e.g. {@code mod:stone}) never collide with
     * {@code stone} / {@code minecraft:stone}.
     */
    public long revisionOf(String propId) {
        if (propId == null || propId.isBlank()) return 0L;
        String key = propId.trim();
        Long direct = entryRevisions.get(key);
        if (direct != null) return direct;
        if (key.startsWith("minecraft:")) {
            Long shortRev = entryRevisions.get(key.substring("minecraft:".length()));
            if (shortRev != null) return shortRev;
        }
        return 0L;
    }

    private PropRegistry() {
        registerDefaults();
    }

    public void register(PropDescriptor descriptor) {
        if (descriptor == null || descriptor.getId() == null) {
            LOGGER.warn("[PropRegistry] 尝试注册无效的道具描述符");
            return;
        }
        String key = descriptor.getId().trim();
        descriptors.put(key, descriptor);
        revision++;
        long seq = ENTRY_SEQUENCE.incrementAndGet();
        entryRevisions.put(key, seq);
        Identifier parsed = parseId(key);
        if (parsed != null && "minecraft".equals(parsed.getNamespace())) {
            entryRevisions.put(parsed.getPath(), seq);
            entryRevisions.put(parsed.toString(), seq);
        }
        LOGGER.debug("[PropRegistry] 注册道具: {}", descriptor.getId());
    }

    /**
     * Lookup by short id, full {@code namespace:path}, or path-only vanilla id.
     * Vanilla items/blocks that are not pre-registered still resolve.
     */
    public Optional<PropDescriptor> get(String propId) {
        if (propId == null || propId.isBlank()) return Optional.empty();
        String key = propId.trim();
        PropDescriptor local = descriptors.get(key);
        if (local != null) return Optional.of(local);

        Identifier id = parseId(key);
        if (id == null) return Optional.empty();

        // Short builtins stay preferred when the path matches (stone vs minecraft:stone).
        PropDescriptor byPath = descriptors.get(id.getPath());
        if (byPath != null) return Optional.of(byPath);

        String full = id.toString();
        PropDescriptor byFull = descriptors.get(full);
        if (byFull != null) return Optional.of(byFull);

        return Optional.ofNullable(resolveVanilla(id));
    }

    public boolean has(String propId) {
        return get(propId).isPresent();
    }

    public Collection<PropDescriptor> getAll() {
        return Collections.unmodifiableCollection(descriptors.values());
    }

    /**
     * Search builtins first, then vanilla item ids (and blocks without items) matching {@code query}.
     */
    public List<PropDescriptor> suggest(String query, int limit) {
        int cap = Math.max(1, Math.min(limit, 80));
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<PropDescriptor> out = new ArrayList<>(cap);

        for (PropDescriptor descriptor : descriptors.values()) {
            if (matches(descriptor, q)) {
                out.add(descriptor);
                if (out.size() >= cap) return List.copyOf(out);
            }
        }

        if (!registriesAvailable()) return List.copyOf(out);
        try {
            for (Identifier id : Registries.ITEM.getIds()) {
                if (out.size() >= cap) break;
                if (!q.isEmpty() && !id.getPath().contains(q) && !id.toString().contains(q)) continue;
                if (descriptors.containsKey(id.getPath()) || descriptors.containsKey(id.toString())) continue;
                PropDescriptor resolved = resolveVanilla(id);
                if (resolved != null) out.add(resolved);
            }
            if (out.size() < cap) {
                for (Identifier id : Registries.BLOCK.getIds()) {
                    if (out.size() >= cap) break;
                    if (!q.isEmpty() && !id.getPath().contains(q) && !id.toString().contains(q)) continue;
                    if (Registries.ITEM.containsId(id)) continue; // already covered as item
                    if (descriptors.containsKey(id.getPath()) || descriptors.containsKey(id.toString())) continue;
                    PropDescriptor resolved = resolveVanilla(id);
                    if (resolved != null) out.add(resolved);
                }
            }
        } catch (Throwable ignored) {
            // Registries may be unavailable in some headless unit contexts.
        }
        return List.copyOf(out);
    }

    private static boolean matches(PropDescriptor descriptor, String q) {
        if (q.isEmpty()) return true;
        if (descriptor.getId().toLowerCase(Locale.ROOT).contains(q)) return true;
        if (descriptor.getDisplayName().toLowerCase(Locale.ROOT).contains(q)) return true;
        String asset = descriptor.getBlockStateId();
        return asset != null && asset.toLowerCase(Locale.ROOT).contains(q);
    }

    private static Identifier parseId(String key) {
        if (key.indexOf(':') >= 0) return Identifier.tryParse(key);
        return Identifier.tryParse("minecraft:" + key);
    }

    /**
     * Prefer ITEM when present (tools, weapons, block-items in hand).
     * Otherwise BLOCK. Ephemeral — not inserted into the builtin map.
     */
    private static PropDescriptor resolveVanilla(Identifier id) {
        if (id == null || !registriesAvailable()) return null;
        try {
            if (Registries.ITEM.containsId(id)) {
                return new PropDescriptor(id.toString(), displayName(id), PropVisualType.ITEM, id.toString());
            }
            if (Registries.BLOCK.containsId(id)) {
                return new PropDescriptor(id.toString(), displayName(id), PropVisualType.BLOCK, id.toString());
            }
        } catch (Throwable ignored) {
            return null;
        }
        return null;
    }

    private static volatile boolean registryProbeFailed;

    /** Avoid touching Minecraft registries before bootstrap (unit tests / early class load). */
    private static boolean registriesAvailable() {
        if (registryProbeFailed) return false;
        try {
            return Registries.ITEM != null && Registries.BLOCK != null;
        } catch (Throwable ignored) {
            registryProbeFailed = true;
            return false;
        }
    }

    private static String displayName(Identifier id) {
        String path = id.getPath().replace('_', ' ');
        if (path.isEmpty()) return id.toString();
        StringBuilder b = new StringBuilder(path.length());
        boolean cap = true;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == ' ') {
                b.append(c);
                cap = true;
            } else if (cap) {
                b.append(Character.toUpperCase(c));
                cap = false;
            } else b.append(c);
        }
        return b.toString();
    }

    private void registerDefaults() {
        // Blocks commonly carried / placed as props
        register(new PropDescriptor("oak_planks", "Oak Planks", PropVisualType.BLOCK, "minecraft:oak_planks"));
        register(new PropDescriptor("stone", "Stone", PropVisualType.BLOCK, "minecraft:stone"));
        register(new PropDescriptor("dirt", "Dirt", PropVisualType.BLOCK, "minecraft:dirt"));
        register(new PropDescriptor("cobblestone", "Cobblestone", PropVisualType.BLOCK, "minecraft:cobblestone"));
        register(new PropDescriptor("torch", "Torch", PropVisualType.ITEM, "minecraft:torch"));

        // Tools & weapons (single-hand defaults use HAND pose)
        register(new PropDescriptor("wooden_sword", "Wooden Sword", PropVisualType.ITEM, "minecraft:wooden_sword"));
        register(new PropDescriptor("iron_sword", "Iron Sword", PropVisualType.ITEM, "minecraft:iron_sword"));
        register(new PropDescriptor("iron_pickaxe", "Iron Pickaxe", PropVisualType.ITEM, "minecraft:iron_pickaxe"));
        register(new PropDescriptor("iron_axe", "Iron Axe", PropVisualType.ITEM, "minecraft:iron_axe"));
        register(new PropDescriptor("iron_shovel", "Iron Shovel", PropVisualType.ITEM, "minecraft:iron_shovel"));
        register(new PropDescriptor("iron_hoe", "Iron Hoe", PropVisualType.ITEM, "minecraft:iron_hoe"));
        register(new PropDescriptor("diamond_pickaxe", "Diamond Pickaxe", PropVisualType.ITEM, "minecraft:diamond_pickaxe"));
        register(new PropDescriptor("bow", "Bow", PropVisualType.ITEM, "minecraft:bow"));
        register(new PropDescriptor("shield", "Shield", PropVisualType.ITEM, "minecraft:shield"));

        LOGGER.info("[PropRegistry] 已注册 {} 个默认道具（另支持按原版 id 即时解析）", descriptors.size());
    }
}
