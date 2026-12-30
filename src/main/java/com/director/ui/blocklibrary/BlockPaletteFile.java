package com.director.ui.blocklibrary;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import com.director.ui.blocklibrary.BlockLibraryStore.Choice;

/** One portable palette, independent of the local library and resource pack. */
record BlockPaletteFile(int version, String name, List<Choice> choices) {
    private static final int LIMIT = 256 * 1024;
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();

    BlockPaletteFile {
        if (version!=1 || name==null || !BlockLibraryStore.valid(name) || !name.equals(name.strip())
                || choices==null || choices.isEmpty() || choices.size()>64)
            throw new IllegalArgumentException();
        choices = List.copyOf(choices);
        if (choices.stream().map(c -> c.block().id()).distinct().count()!=choices.size())
            throw new IllegalArgumentException();
    }

    static BlockPaletteFile read(Path path) throws IOException {
        if (!Files.isRegularFile(path) || Files.size(path)>LIMIT) throw new IOException("Invalid palette size");
        byte[] bytes;
        try (var in = Files.newInputStream(path)) { bytes = in.readNBytes(LIMIT+1); }
        if (bytes.length>LIMIT) throw new IOException("Oversized palette");
        try {
            var text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes));
            var tree = JsonParser.parseString(text.toString());
            var value = JSON.fromJson(tree,BlockPaletteFile.class);
            if (value==null || !tree.equals(JSON.toJsonTree(value))) throw new IOException("Invalid palette fields");
            return value;
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid palette",invalid);
        }
    }

    void write(Path path) throws IOException {
        byte[] bytes = JSON.toJson(this).getBytes(StandardCharsets.UTF_8);
        if (bytes.length>LIMIT) throw new IOException("Oversized palette");
        Files.write(path,bytes,StandardOpenOption.CREATE_NEW);
    }
}
