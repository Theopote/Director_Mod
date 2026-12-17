package com.director.ui.blocklibrary;

import com.director.core.voxel.VoxelStructure.State;
import com.director.persistence.AtomicFileWriter;
import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

final class BlockLibraryStore {
    record Choice(State block,int weight) {
        Choice {
            if (block==null || weight<1 || weight>100) throw new IllegalArgumentException();
        }
    }
    record Data(int version,Set<String> favorites,List<String> recent,Map<String,List<Choice>> groups) {
        Data {
            if (version!=1 || recent.size()>64 || groups.size()>128) throw new IllegalArgumentException();
            favorites = Set.copyOf(favorites);
            recent = List.copyOf(recent);
            var sorted = new TreeMap<String,List<Choice>>(String.CASE_INSENSITIVE_ORDER);
            groups.forEach((key,values)->{
                if (!valid(key) || values.isEmpty() || values.size()>64
                        || values.stream().map(c->c.block.id()).distinct().count()!=values.size()
                        || sorted.put(key,List.copyOf(values))!=null) throw new IllegalArgumentException();
            });
            groups = Collections.unmodifiableMap(sorted);
        }
    }

    static boolean valid(String key) {
        return !key.isBlank() && key.length()<=48 && !key.contains("##")
                && key.codePoints().noneMatch(Character::isISOControl);
    }

    private final Path path;
    private final Gson gson = new Gson();
    private String saved;
    private Data data = new Data(1,Set.of(),List.of(),Map.of());
    Data data() { return data; }

    BlockLibraryStore(Path path) throws IOException {
        this.path = path;
        saved = read();
        if (saved!=null) {
            try { data = Objects.requireNonNull(gson.fromJson(saved,Data.class)); }
            catch (RuntimeException ex) { throw new IOException("Invalid block library",ex); }
        }
    }

    private String read() throws IOException {
        if (Files.notExists(path)) return null;
        if (Files.size(path)>4_194_304) throw new IOException("Oversized block library");
        return Files.readString(path);
    }

    private void write(Data next) throws IOException {
        if (data.equals(next)) return;
        if (!Objects.equals(saved,read())) throw new IOException("Library changed");
        String content = gson.toJson(next);
        if (content.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>4_194_304)
            throw new IOException("Oversized block library");
        AtomicFileWriter.writeString(path,content);
        data = next;
        saved = content;
    }

    void favorite(String id) throws IOException {
        var set = new HashSet<>(data.favorites);
        if (!set.add(id)) set.remove(id);
        write(new Data(1,set,data.recent,data.groups));
    }

    void remember(Collection<String> ids) throws IOException {
        var history = new LinkedHashSet<>(ids);
        history.addAll(data.recent);
        write(new Data(1,data.favorites,history.stream().limit(64).toList(),data.groups));
    }

    void save(String name,List<Choice> entries) throws IOException {
        if (!valid(name) || data.groups.containsKey(name)) throw new IllegalArgumentException();
        var groups = new TreeMap<>(data.groups);
        groups.put(name,entries);
        write(new Data(1,data.favorites,data.recent,groups));
    }

    void delete(String name) throws IOException {
        var groups = new TreeMap<>(data.groups);
        groups.remove(name);
        write(new Data(1,data.favorites,data.recent,groups));
    }
}
