package com.director.persistence;

import com.director.util.WorldIdentifier;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 工程安全世界绑定身份（与 {@link WorldIdentifier} 的存档目录规则解耦）。
 *
 * <ul>
 *   <li>{@code worldIdentity}：持久化世界身份（存于 {@code saves/<world>/director/world_identity.id}），
 *       不随世界显示名或目录重命名而失效，且绝不使用 {@code default} 或 {@code minecraft_overworld} 冒充。</li>
 *   <li>{@code dimensionKey}：当前维度注册键（如 {@code minecraft:overworld}）。</li>
 *   <li>{@code displayName}：仅用于 UI 提示的世界显示名称。</li>
 *   <li>{@code sessionToken}：当前连接/加载会话令牌，切档、断连重连、重启会话时轮换，用于拦截过期异步回调。</li>
 *   <li>{@code reliable}：当前环境是否具备可信的世界身份校验能力（多人无可靠存档身份时为 {@code false}）。</li>
 * </ul>
 */
public final class ProjectWorldBinding {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectWorldBinding.class);
    private static final String IDENTITY_FILE_NAME = "world_identity.id";
    private static final String IDENTITY_PREFIX = "world-uuid:";

    private static final AtomicReference<String> CURRENT_SESSION_TOKEN =
            new AtomicReference<>(UUID.randomUUID().toString());
    private static volatile String lastObservedWorldIdentity = null;
    private static volatile Binding testOverride = null;

    private ProjectWorldBinding() {}

    public record Binding(
            String worldIdentity,
            String dimensionKey,
            String displayName,
            String sessionToken,
            boolean reliable,
            String unreliableReason
    ) {
        public static Binding reliable(String worldIdentity, String dimensionKey, String displayName, String sessionToken) {
            return new Binding(worldIdentity, dimensionKey, displayName, sessionToken, true, null);
        }

        public static Binding unreliable(String displayName, String sessionToken, String reason) {
            return new Binding(null, null, displayName, sessionToken, false, reason);
        }

        public boolean matchesWorldAndDimension(String otherWorldIdentity, String otherDimensionKey) {
            if (!reliable || isInvalidIdentity(worldIdentity) || isInvalidIdentity(otherWorldIdentity)) {
                return false;
            }
            if (!worldIdentity.equals(otherWorldIdentity)) {
                return false;
            }
            if (dimensionKey == null || dimensionKey.isBlank() || otherDimensionKey == null || otherDimensionKey.isBlank()) {
                return false;
            }
            return dimensionKey.equals(otherDimensionKey);
        }
    }

    /** 轮换运行时会话令牌（在切档、断连或测试清理时调用）。 */
    public static String rotateSessionToken() {
        String next = UUID.randomUUID().toString();
        CURRENT_SESSION_TOKEN.set(next);
        lastObservedWorldIdentity = null;
        return next;
    }

    public static String currentSessionToken() {
        Binding override = testOverride;
        if (override != null && override.sessionToken() != null) {
            return override.sessionToken();
        }
        return CURRENT_SESSION_TOKEN.get();
    }

    /** 仅供单元测试注入确定性的世界/维度/会话绑定；传 {@code null} 恢复默认解析。 */
    public static void overrideForTesting(Binding binding) {
        testOverride = binding;
    }

    /** 检查字符串是否为不可信的占位身份（如 default 或 minecraft_overworld）。 */
    public static boolean isInvalidIdentity(String identity) {
        if (identity == null || identity.isBlank()) {
            return true;
        }
        String lower = identity.trim().toLowerCase();
        return "default".equals(lower)
                || "minecraft_overworld".equals(lower)
                || "minecraft_the_nether".equals(lower)
                || "minecraft_the_end".equals(lower);
    }

    /**
     * 解析当前运行环境的工程世界绑定信息。
     * 不修改 {@link WorldIdentifier} 的既有目录规则。
     */
    public static Binding captureCurrent() {
        Binding override = testOverride;
        if (override != null) {
            return override;
        }

        MinecraftClient client = null;
        try {
            client = MinecraftClient.getInstance();
        } catch (Throwable ignored) {
        }

        Path savePath = WorldIdentifier.getWorldSavePath();
        String displayName = resolveDisplayName(client, savePath);
        String dimensionKey = resolveDimensionKey(client);

        // 单人世界（有真实本地存档目录）具备可信的持久化世界身份
        if (savePath != null && Files.isDirectory(savePath)) {
            if (dimensionKey == null || dimensionKey.isBlank()) {
                return Binding.unreliable(displayName, CURRENT_SESSION_TOKEN.get(),
                        "无法获取当前维度标识，请进入有效世界后重试");
            }
            try {
                String worldIdentity = loadOrCreatePersistentIdentity(savePath);
                if (lastObservedWorldIdentity != null && !lastObservedWorldIdentity.equals(worldIdentity)) {
                    CURRENT_SESSION_TOKEN.set(UUID.randomUUID().toString());
                }
                lastObservedWorldIdentity = worldIdentity;
                return Binding.reliable(worldIdentity, dimensionKey, displayName, CURRENT_SESSION_TOKEN.get());
            } catch (IOException e) {
                LOGGER.warn("[ProjectWorldBinding] 无法读写世界持久化身份文件: {}", e.getMessage());
                return Binding.unreliable(displayName, CURRENT_SESSION_TOKEN.get(),
                        "无法读取当前世界安全身份：" + e.getMessage());
            }
        }

        // 多人服务器或未进入世界：无可靠持久化世界身份，明确拒绝工程包绑定
        String reason = (client != null && client.world != null)
                ? "当前环境（如多人服务器）无法验证可信的世界身份，本版本暂不支持在此环境打开或导出世界关联工程包"
                : "当前未进入有效的 Minecraft 世界，无法验证工程世界身份";
        return Binding.unreliable(displayName, CURRENT_SESSION_TOKEN.get(), reason);
    }

    /** 读取或首次生成指定存档目录的持久化世界 UUID（不随目录重命名失效）。 */
    public static String loadOrCreatePersistentIdentity(Path worldSavePath) throws IOException {
        Objects.requireNonNull(worldSavePath, "worldSavePath");
        Path directorDir = worldSavePath.toAbsolutePath().normalize().resolve("director");
        Path idFile = directorDir.resolve(IDENTITY_FILE_NAME);
        if (Files.isRegularFile(idFile)) {
            String raw = Files.readString(idFile, StandardCharsets.UTF_8).trim();
            if (raw.startsWith(IDENTITY_PREFIX)) {
                String uuidPart = raw.substring(IDENTITY_PREFIX.length()).trim();
                try {
                    UUID.fromString(uuidPart);
                    return IDENTITY_PREFIX + uuidPart;
                } catch (IllegalArgumentException ignored) {
                    LOGGER.warn("[ProjectWorldBinding] 世界身份文件格式无效，将重新生成: {}", idFile);
                }
            }
        }
        String generated = IDENTITY_PREFIX + UUID.randomUUID();
        AtomicFileWriter.writeString(idFile, generated + "\n");
        return generated;
    }

    private static String resolveDimensionKey(MinecraftClient client) {
        if (client == null) {
            return null;
        }
        ClientWorld world = client.world;
        if (world == null || world.getRegistryKey() == null || world.getRegistryKey().getValue() == null) {
            return null;
        }
        return world.getRegistryKey().getValue().toString();
    }

    private static String resolveDisplayName(MinecraftClient client, Path savePath) {
        if (client != null && client.getServer() != null && client.getServer().getSaveProperties() != null) {
            String levelName = client.getServer().getSaveProperties().getLevelName();
            if (levelName != null && !levelName.isBlank()) {
                return levelName;
            }
        }
        if (savePath != null && savePath.getFileName() != null) {
            return savePath.getFileName().toString();
        }
        return "Unknown World";
    }
}
