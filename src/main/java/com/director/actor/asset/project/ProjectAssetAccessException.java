package com.director.actor.asset.project;

import java.io.IOException;

/**
 * Classified failure reading shared project binaries for save.
 * Missing files stay as empty {@link java.util.Optional} — never this type.
 */
public final class ProjectAssetAccessException extends IOException {
    public enum Kind {
        /** Illegal path, traversal, symlink escape, or root escape. */
        SECURITY,
        /** Single-file or other size budget exceeded while reading. */
        BUDGET,
        /** Other I/O failure that must not look like soft missing. */
        IO
    }

    private final Kind kind;

    public ProjectAssetAccessException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind == null ? Kind.IO : kind;
    }

    public Kind kind() {
        return kind;
    }

    public static boolean isBudgetMessage(String message) {
        return message != null && message.contains("超过上限");
    }

    public static boolean isSecurityMessage(String message) {
        if (message == null) return false;
        return message.contains("路径逃逸")
                || message.contains("符号链接")
                || message.contains("禁止")
                || message.contains("路径穿越")
                || message.contains("相对路径为空")
                || message.contains("非法空字符");
    }
}
