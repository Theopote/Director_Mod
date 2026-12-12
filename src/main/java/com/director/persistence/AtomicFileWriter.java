package com.director.persistence;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.stream.IntStream;

/** Writes through a sibling temporary file and retains the previous committed version. */
public final class AtomicFileWriter {
    private static final int MAX_MOVE_ATTEMPTS = 5;
    private static final long RETRY_DELAY_MS = 50L;
    // Fixed stripes keep same-path writes serialized without retaining every project path.
    private static final Object[] FILE_LOCKS = IntStream.range(0, 128)
            .mapToObj(i -> new Object()).toArray();

    private AtomicFileWriter() {}

    @FunctionalInterface
    public interface PathWriter {
        void write(Path path) throws IOException;
    }

    public static void writeString(Path target, String content) throws IOException {
        write(target, path -> Files.writeString(path, content, StandardCharsets.UTF_8));
    }

    public static void write(Path target, PathWriter writer) throws IOException {
        Path absoluteTarget = target.toAbsolutePath().normalize();
        Path parent = absoluteTarget.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        Object lock = FILE_LOCKS[Math.floorMod(absoluteTarget.hashCode(), FILE_LOCKS.length)];
        synchronized (lock) {
            Path temp = Files.createTempFile(parent, ".director-write-", ".tmp");
            Path backup = absoluteTarget.resolveSibling(absoluteTarget.getFileName() + ".bak");
            try {
                writer.write(temp);
                preserveTargetPermissions(absoluteTarget, temp);
                backupExistingFile(absoluteTarget, backup);
                moveWithRetry(temp, absoluteTarget);
            } finally {
                Files.deleteIfExists(temp);
            }
        }
    }

    private static void preserveTargetPermissions(Path target, Path temp) throws IOException {
        PosixFileAttributeView attributes = Files.getFileAttributeView(
                target, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (attributes != null && Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            Files.setPosixFilePermissions(temp, attributes.readAttributes().permissions());
        }
    }

    private static void backupExistingFile(Path target, Path backup) {
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            Path temp = Files.createTempFile(backup.getParent(), ".director-backup-", ".tmp");
            try {
                Files.copy(target, temp, LinkOption.NOFOLLOW_LINKS,
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                moveWithRetry(temp, backup);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException ignored) {
            // Backup is best-effort; a locked .bak must not block the primary write.
        }
    }

    private static void moveWithRetry(Path source, Path target) throws IOException {
        IOException lastFailure = null;
        for (int attempt = 0; attempt < MAX_MOVE_ATTEMPTS; attempt++) {
            try {
                try {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (IOException e) {
                lastFailure = e;
                if (attempt + 1 < MAX_MOVE_ATTEMPTS) {
                    sleepQuietly(RETRY_DELAY_MS);
                }
            }
        }
        throw lastFailure;
    }

    private static void sleepQuietly(long delayMs) throws IOException {
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting to retry atomic file write", e);
        }
    }
}
