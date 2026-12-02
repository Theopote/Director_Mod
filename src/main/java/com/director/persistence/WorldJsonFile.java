package com.director.persistence;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Bounded UTF-8 reads and atomic writes for world JSON data. */
public final class WorldJsonFile {
    private static final int MAX_BYTES = 64 * 1024 * 1024;

    private WorldJsonFile() {}

    public static void write(Path file, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) {
            throw new IOException("World JSON exceeds the 64 MiB limit: " + file);
        }
        AtomicFileWriter.write(file, temporary -> Files.write(temporary, bytes));
    }

    public static String read(Path file) throws IOException {
        if (Files.size(file) > MAX_BYTES) {
            throw new IOException("World JSON exceeds the 64 MiB limit: " + file);
        }
        try (var input = Files.newInputStream(file)) {
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) {
                throw new IOException("World JSON exceeds the 64 MiB limit: " + file);
            }
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        }
    }
}
