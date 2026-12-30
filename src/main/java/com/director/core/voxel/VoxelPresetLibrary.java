package com.director.core.voxel;

import com.director.persistence.AtomicFileWriter;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Client-local animation settings, independent of project and clip lifetimes. */
public final class VoxelPresetLibrary {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int MAX_ENTRIES = 256;
    private record FileData(int version, List<Entry> entries) {}
    public record Entry(String name, VoxelEffects effects) {}

    private final Path path;
    private String original;
    private List<Entry> entries = List.of();

    public VoxelPresetLibrary(Path path) throws IOException {
        this.path = path;
        original = read();
        if (original==null) return;
        try {
            var tree = JsonParser.parseString(original);
            // Normalize only omitted optional defaults. Explicit nulls and unknown keys still fail validation.
            for (var item : tree.getAsJsonObject().getAsJsonArray("entries")) {
                var effects = item.getAsJsonObject().getAsJsonObject("effects");
                if (effects.has("paint")) addDefaultTiming(effects.getAsJsonObject("paint"));
                if (!effects.has("layerPaints")) effects.add("layerPaints",new com.google.gson.JsonObject());
                for (var entry : effects.getAsJsonObject("layerPaints").entrySet())
                    addDefaultTiming(entry.getValue().getAsJsonObject());
            }
            var data = JSON.fromJson(tree,FileData.class);
            if (data==null || data.version()!=1 || data.entries()==null || data.entries().size()>MAX_ENTRIES
                    // Compare parsed numbers on both sides. A raw Float widens 1.2f to 1.200000047...
                    || !tree.equals(JsonParser.parseString(JSON.toJson(data)))) throw new IOException("Invalid preset library");
            var names = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            for (var entry : data.entries()) {
                if (entry==null || entry.effects()==null || !name(entry.name()).equals(entry.name())
                        || !names.add(entry.name())) throw new IOException("Invalid preset entry");
            }
            entries = List.copyOf(data.entries());
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid preset library",invalid);
        }
    }

    private static void addDefaultTiming(com.google.gson.JsonObject paint) {
        if (paint.has("timing")) return;
        var mode = VoxelPaint.Mode.valueOf(paint.get("mode").getAsString());
        paint.add("timing",JSON.toJsonTree(VoxelPaint.Timing.defaults(mode)));
    }

    private String read() throws IOException {
        if (Files.notExists(path)) return null;
        if (Files.size(path)>1024*1024) throw new IOException("Oversized preset library");
        return Files.readString(path);
    }

    public List<Entry> entries() { return entries; }

    private static String name(String raw) {
        String value = raw.strip();
        if (value.isEmpty() || value.codePointCount(0,value.length())>48 || value.contains("##")
                || value.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("presetNameInvalid");
        return value;
    }

    private String available(String raw, Entry except) {
        String value = name(raw);
        for (var entry : entries)
            if (entry!=except && entry.name().equalsIgnoreCase(value))
                throw new IllegalArgumentException("presetDuplicate");
        return value;
    }

    public Entry save(String raw, VoxelEffects effects) throws IOException {
        if (entries.size()>=MAX_ENTRIES) throw new IllegalArgumentException("presetFull");
        var entry = new Entry(available(raw,null),Objects.requireNonNull(effects));
        var next = new ArrayList<>(entries);
        next.add(entry);
        commit(next);
        return entry;
    }

    public Entry rename(Entry selected, String raw) throws IOException {
        var next = new ArrayList<>(entries);
        int index = indexOf(selected);
        var entry = new Entry(available(raw,selected),selected.effects());
        if (entry.equals(selected)) return selected;
        next.set(index,entry);
        commit(next);
        return entry;
    }

    public void delete(Entry selected) throws IOException {
        var next = new ArrayList<>(entries);
        next.remove(indexOf(selected));
        commit(next);
    }

    private int indexOf(Entry selected) {
        for (int i=0;i<entries.size();i++) if (entries.get(i)==selected) return i;
        throw new IllegalArgumentException("presetReload");
    }

    private void commit(List<Entry> next) throws IOException {
        if (!Objects.equals(original,read())) throw new IOException("Preset library changed externally");
        String content = JSON.toJson(new FileData(1,next));
        if (content.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>1024*1024)
            throw new IOException("Oversized preset library");
        AtomicFileWriter.writeString(path,content);
        original = content;
        entries = List.copyOf(next);
    }
}
