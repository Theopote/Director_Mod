package com.director.actor.asset.project;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;

/**
 * Path validation for project asset files — not string-contains("..") alone.
 */
public final class ProjectAssetPathSafety {
    private ProjectAssetPathSafety() {}

    public static String requireSafeRelativePath(String relative) {
        if (relative == null || relative.isBlank()) {
            throw new IllegalArgumentException("相对路径为空");
        }
        String normalized = relative.replace('\\', '/').trim();
        while (normalized.startsWith("./")) normalized = normalized.substring(2);
        if (normalized.isEmpty()) throw new IllegalArgumentException("相对路径为空");
        if (normalized.startsWith("/") || normalized.startsWith("~")) {
            throw new IllegalArgumentException("禁止绝对路径: " + relative);
        }
        if (normalized.length() >= 2 && normalized.charAt(1) == ':') {
            throw new IllegalArgumentException("禁止 Windows 盘符路径: " + relative);
        }
        String lower = normalized.toLowerCase(Locale.ROOT);
        if (lower.startsWith("//") || lower.startsWith("\\\\") || lower.startsWith("unc:")
                || lower.matches("^//[^/].*") || normalized.startsWith("\\\\")) {
            throw new IllegalArgumentException("禁止 UNC 路径: " + relative);
        }
        String[] parts = normalized.split("/");
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
                throw new IllegalArgumentException("路径穿越或空段: " + relative);
            }
            if (part.contains("\0")) throw new IllegalArgumentException("非法空字符路径");
        }
        return normalized;
    }

    public static String archiveFileEntry(ProjectAssetKind kind, String assetId, String fileName) {
        String safeId = sanitizeId(assetId);
        String safeName = requireSafeRelativePath(fileName).replace('/', '_');
        return "actor_files/" + kind.name().toLowerCase(Locale.ROOT) + "/" + safeId + "/" + safeName;
    }

    public static String sanitizeId(String id) {
        Objects.requireNonNull(id, "id");
        StringBuilder out = new StringBuilder(id.length());
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.') {
                out.append(c);
            } else {
                out.append('_');
            }
        }
        String s = out.toString();
        if (s.isBlank()) throw new IllegalArgumentException("素材 ID 规范化后为空: " + id);
        return s;
    }

    /**
     * Ensure {@code candidate} resolves inside {@code root} after real-path expansion
     * (rejects symlink escape when the platform resolves links).
     */
    public static Path requireInsideRoot(Path root, Path candidate) throws IOException {
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(candidate, "candidate");
        Path realRoot = Files.exists(root) ? root.toRealPath() : root.toAbsolutePath().normalize();
        Path realCandidate;
        if (Files.exists(candidate)) {
            realCandidate = candidate.toRealPath();
        } else {
            Path parent = candidate.getParent();
            if (parent != null && Files.exists(parent)) {
                realCandidate = parent.toRealPath().resolve(candidate.getFileName()).normalize();
            } else {
                realCandidate = candidate.toAbsolutePath().normalize();
            }
        }
        if (!realCandidate.startsWith(realRoot)) {
            throw new IOException("路径逃逸根目录: " + candidate + " 不在 " + realRoot + " 内");
        }
        if (Files.isSymbolicLink(candidate)) {
            // Even if real path is inside, refuse packaging a symlink as the source of truth.
            throw new IOException("拒绝符号链接素材文件: " + candidate);
        }
        return realCandidate;
    }

    public static void rejectSymlinkEscape(Path file) throws IOException {
        if (file == null) return;
        Path current = file.toAbsolutePath().normalize();
        while (current != null) {
            if (Files.exists(current) && Files.isSymbolicLink(current)) {
                throw new IOException("拒绝符号链接路径: " + current);
            }
            current = current.getParent();
        }
    }
}
