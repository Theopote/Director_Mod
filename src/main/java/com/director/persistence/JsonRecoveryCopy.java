package com.director.persistence;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Preserve the original source once per content hash without replacing an existing recovery copy. */
public final class JsonRecoveryCopy {
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(JsonRecoveryCopy.class);

    private JsonRecoveryCopy() {}

    public static void preserve(Path file, String json) throws IOException {
        final String hash;
        try {
            hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(json.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        Path recovery = file.resolveSibling(file.getFileName() + ".recovered-" + hash + ".json");
        if (preserveExactCopy(recovery, json)) return;
        // Keep an anomalous copy intact. A fixed second slot prevents UUID growth on every reload.
        Path alternate = recovery.resolveSibling(recovery.getFileName() + ".source.json");
        if (!preserveExactCopy(alternate, json))
            throw new IOException("Both recovery copies differ from the source: " + recovery);
        LOGGER.warn("Recovery copy could not be reused: {}; preserved source at {}", recovery, alternate);
    }

    private static boolean preserveExactCopy(Path file, String json) throws IOException {
        if (!Files.exists(file)) { WorldJsonFile.write(file, json); return true; }
        try { return WorldJsonFile.read(file).equals(json); }
        catch (IOException | RuntimeException unreadable) { return false; }
    }
}
