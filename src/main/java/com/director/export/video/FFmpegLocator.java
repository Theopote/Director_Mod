package com.director.export.video;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * 解析 FFmpeg 可执行文件路径。
 *
 * <p>查找顺序：
 * <ol>
 *   <li>JVM 属性 {@code -Ddirector.ffmpeg=完整路径}</li>
 *   <li>游戏根目录（通常为 {@code .minecraft}）及指定的工具目录</li>
 *   <li>系统 PATH 中的 {@code ffmpeg.exe} / {@code ffmpeg}</li>
 * </ol>
 */
public final class FFmpegLocator {

    private static final Logger LOGGER = LoggerFactory.getLogger(FFmpegLocator.class);

    public static final String JVM_PROPERTY = "director.ffmpeg";

    /** 优先检查的相对子路径（常见解压/安装位置） */
    private static final String[] PREFERRED_RELATIVE_PATHS = {
            "ffmpeg.exe",
            "ffmpeg/ffmpeg.exe",
            "ffmpeg/bin/ffmpeg.exe",
            "bin/ffmpeg.exe",
            "tools/ffmpeg.exe",
            "director/ffmpeg.exe",
            "native/ffmpeg.exe",
            // 非 Windows
            "ffmpeg",
            "ffmpeg/ffmpeg",
            "ffmpeg/bin/ffmpeg",
            "bin/ffmpeg",
            "tools/ffmpeg",
            "director/ffmpeg",
            "native/ffmpeg",
    };

    public enum Source {
        JVM_PROPERTY,
        GAME_DIR,
        PATH_FALLBACK
    }

    public record Result(String path, Source source) {
        public boolean isPathFallback() {
            return source == Source.PATH_FALLBACK;
        }
    }

    private FFmpegLocator() {
    }

    /**
     * @return 用于 {@link ProcessBuilder} 的可执行路径或命令名
     */
    public static String resolveBinary() {
        return resolve().path();
    }

    public static Result resolve() {
        String override = System.getProperty(JVM_PROPERTY);
        if (override != null && !override.isBlank()) {
            return new Result(override.trim(), Source.JVM_PROPERTY);
        }

        String binaryName = executableFileName();
        try {
            Path gameDir = FabricLoader.getInstance().getGameDir();
            String fromGameDir = findUnderGameDir(gameDir, binaryName);
            if (fromGameDir != null) {
                return new Result(fromGameDir, Source.GAME_DIR);
            }
        } catch (Exception e) {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[FFmpegLocator] 游戏目录搜索失败: {}", e.toString());
            }
        }

        return new Result(binaryName, Source.PATH_FALLBACK);
    }

    /**
     * 运行 {@code ffmpeg -version} 验证可执行性。
     */
    public static boolean verifyExecutable(String ffmpegPath) {
        return verifyExecutable(ffmpegPath, 2, TimeUnit.SECONDS);
    }

    public static boolean verifyExecutable(String ffmpegPath, long timeout, TimeUnit unit) {
        if (ffmpegPath == null || ffmpegPath.isBlank()) {
            return false;
        }
        try {
            Process p = new ProcessBuilder(ffmpegPath, "-version")
                    .redirectErrorStream(true)
                    .start();
            boolean exited = p.waitFor(timeout, unit);
            if (!exited) {
                p.destroy();
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0;
        } catch (Exception e) {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[FFmpegLocator] 验证失败 ({}): {}", ffmpegPath, e.toString());
            }
            return false;
        }
    }

    public static String executableFileName() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return os.contains("win") ? "ffmpeg.exe" : "ffmpeg";
    }

    static String findUnderGameDir(Path gameDir, String binaryName) {
        if (gameDir == null || !Files.isDirectory(gameDir)) {
            return null;
        }

        for (String relative : PREFERRED_RELATIVE_PATHS) {
            if (!relative.endsWith(binaryName)) {
                continue;
            }
            Path candidate = gameDir.resolve(relative);
            if (isExecutableFile(candidate)) {
                return candidate.toAbsolutePath().toString();
            }
        }

        return null;
    }

    private static boolean isExecutableFile(Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            return false;
        }
        if (!Files.isExecutable(path)) {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            // Windows 上 isExecutable 对 .exe 可能为 false，存在即可
            return os.contains("win") && path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".exe");
        }
        return true;
    }
}
