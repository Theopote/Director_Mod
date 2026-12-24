package com.director.actor.skin;

import com.director.actor.ActorRegistryManager;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.client.texture.TextureManager;
import net.minecraft.util.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * ActorSkinTextureManager
 *
 * <p>负责从磁盘加载演员皮肤 PNG，并将其注册为 Minecraft 纹理。
 */
public final class ActorSkinTextureManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(ActorSkinTextureManager.class);
    private static final String NAMESPACE = "director";
    private static final String PATH_PREFIX = "actor_skins/";

    /** Cache keyed by path + content fingerprint so A/B same path different bytes never collide. */
    record CachedSkin(String fileName, String contentKey, Identifier id) {}

    private static final Map<UUID, CachedSkin> CACHE = new HashMap<>();
    /** Failed (actorId, skinFileName) pairs — skip disk I/O until invalidate/clear. */
    private static final Set<String> FAILED = new HashSet<>();

    private ActorSkinTextureManager() {
    }

    /**
     * 获取或加载指定演员的皮肤纹理 Identifier。
     *
     * @return Identifier，如果没有皮肤或加载失败则返回 null
     */
    public static Identifier getOrLoad(UUID actorId) {
        Objects.requireNonNull(actorId, "actorId");

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.getTextureManager() == null) {
            return null;
        }

        var actor = ActorRegistryManager.getInstance().getActor(actorId).orElse(null);
        String skinFileName = actor == null ? null : actor.getSkinFileName();
        String contentKey = skinContentKey(skinFileName);
        CachedSkin cached = CACHE.get(actorId);
        if (cached != null) {
            if (cached.fileName().equals(skinFileName) && cached.contentKey().equals(contentKey)) {
                return cached.id();
            }
            invalidate(actorId);
        }
        if (skinFileName == null || skinFileName.isBlank()) {
            return null;
        }
        String failKey = failKey(actorId, skinFileName);
        if (FAILED.contains(failKey)) {
            return null;
        }

        byte[] projectBytes = com.director.actor.asset.project.ProjectAssetViews
                .findSkinBytes(skinFileName.trim()).orElse(null);

        TextureManager textureManager = client.getTextureManager();
        // Include content key in identifier path so GPU textures for A/B never alias.
        String safeKey = Integer.toHexString(contentKey.hashCode());
        Identifier id = Identifier.of(NAMESPACE, PATH_PREFIX + actorId + "/" + safeKey);

        NativeImage image = null;
        NativeImageBackedTexture texture = null;
        Path skinPath = null;
        try {
            if (projectBytes != null) {
                try (var in = new java.io.ByteArrayInputStream(projectBytes)) {
                    image = NativeImage.read(in);
                }
            } else {
                skinPath = resolveSkinPath(actorId, skinFileName);
                if (skinPath == null || !Files.exists(skinPath)) {
                    markFailed(failKey, skinPath == null ? "path rejected or missing" : "file missing: " + skinPath);
                    return null;
                }
                try (var in = Files.newInputStream(skinPath)) {
                    image = NativeImage.read(in);
                }
            }

            Supplier<String> nameSupplier = () -> id.toString();
            texture = new NativeImageBackedTexture(nameSupplier, image);
            textureManager.registerTexture(id, texture);
            CACHE.put(actorId, new CachedSkin(skinFileName, contentKey, id));
            FAILED.remove(failKey);
            LOGGER.debug("[ActorSkinTextureManager] 注册皮肤纹理: {} -> {}",
                    projectBytes != null ? "project-snapshot" : skinPath, id);
            return id;
        } catch (IOException e) {
            markFailed(failKey, "read failed: " + (projectBytes != null ? "project-snapshot" : skinPath));
            LOGGER.error("[ActorSkinTextureManager] 读取皮肤纹理失败", e);
            return null;
        } catch (RuntimeException e) {
            markFailed(failKey, "register failed");
            LOGGER.error("[ActorSkinTextureManager] 注册皮肤纹理失败", e);
            return null;
        } finally {
            if (!CACHE.containsKey(actorId)) {
                if (texture != null) {
                    try {
                        texture.close();
                    } catch (Exception ignored) {
                        // best-effort cleanup
                    }
                } else if (image != null) {
                    try {
                        image.close();
                    } catch (Exception ignored) {
                        // best-effort cleanup
                    }
                }
            }
        }
    }

    private static String skinContentKey(String skinFileName) {
        if (skinFileName == null || skinFileName.isBlank()) return "";
        return com.director.actor.asset.project.ProjectAssetViews
                .contentFingerprint(
                        com.director.actor.asset.project.ProjectAssetKind.SKIN, skinFileName.trim())
                .orElse("shared:" + skinFileName.trim());
    }

    /**
     * 失效指定演员的纹理缓存，下次调用 {@link #getOrLoad(UUID)} 时会重新加载。
     */
    public static void invalidate(UUID actorId) {
        if (actorId == null) {
            return;
        }
        FAILED.removeIf(key -> key.startsWith(actorId + "\0"));
        CachedSkin cached = CACHE.remove(actorId);
        if (cached != null) destroyTexture(cached.id());
    }

    /** Destroy every dynamic skin texture and clear positive/negative caches (world switch). */
    public static void clearAll() {
        for (CachedSkin cached : new HashMap<>(CACHE).values()) {
            destroyTexture(cached.id());
        }
        CACHE.clear();
        FAILED.clear();
    }

    private static void destroyTexture(Identifier id) {
        if (id == null) return;
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.getTextureManager() != null) {
                client.getTextureManager().destroyTexture(id);
            }
        } catch (Exception e) {
            LOGGER.debug("[ActorSkinTextureManager] 销毁纹理失败: {}", id, e);
        }
    }

    private static void markFailed(String failKey, String detail) {
        if (FAILED.add(failKey)) {
            LOGGER.warn("[ActorSkinTextureManager] 皮肤加载失败，已负缓存: {}", detail);
        }
    }

    private static String failKey(UUID actorId, String skinFileName) {
        return actorId + "\0" + skinFileName;
    }

    /** Resolves a skin path under the world {@code director/} root; returns null on traversal. */
    public static Path resolveSkinPath(UUID actorId, String skinFileName) {
        if (skinFileName != null && !skinFileName.isBlank()) {
            Path root = com.director.util.WorldIdentifier.getWorldSavePath();
            if (root != null) {
                Path dir = root.resolve("director").normalize();
                Path resolved = dir.resolve(skinFileName).normalize();
                if (!resolved.startsWith(dir)) {
                    LOGGER.warn("[ActorSkinTextureManager] 拒绝越界皮肤路径: {}", skinFileName);
                    return null;
                }
                return resolved;
            }
        }
        return ActorSkinStorage.getSkinFile(actorId);
    }
}
