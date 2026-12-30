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
    record Data(int version,Set<String> favorites,List<String> recent,Map<String,List<Choice>> groups,
                Map<String,Set<String>> categories) {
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
            var folders = new TreeMap<String,Set<String>>(String.CASE_INSENSITIVE_ORDER);
            if (categories!=null) categories.forEach((key,ids)->{
                if (!valid(key) || ids.stream().anyMatch(id->id.isBlank() || id.length()>256)
                        || folders.put(key,Set.copyOf(ids))!=null) throw new IllegalArgumentException();
            });
            categories = Collections.unmodifiableMap(folders);
        }
    }

    static boolean valid(String key) {
        return !key.isBlank() && key.length()<=48 && !key.contains("##")
                && key.codePoints().noneMatch(Character::isISOControl);
    }

    private final Path path;
    private final Gson gson = new Gson();
    private String saved;
    private Data data = new Data(1,Set.of(),List.of(),Map.of(),Map.of());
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
        if (data.equals(next) && List.copyOf(data.categories.keySet()).equals(List.copyOf(next.categories.keySet()))) return;
        if (!Objects.equals(saved,read())) throw new IOException("Library changed");
        String content = gson.toJson(next);
        if (content.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>4_194_304)
            throw new IOException("Oversized block library");
        AtomicFileWriter.writeString(path,content);
        data = next;
        saved = content;
    }

    private void folders(Map<String,Set<String>> folders) throws IOException {
        write(new Data(1,data.favorites,data.recent,data.groups,folders));
    }

    void createCategory(String name,Collection<String> ids) throws IOException {
        var next = new TreeMap<String,Set<String>>(String.CASE_INSENSITIVE_ORDER);
        next.putAll(data.categories);
        if (next.putIfAbsent(name,Set.copyOf(ids))!=null) throw new IllegalArgumentException();
        folders(next);
    }

    void changeCategory(String name,Collection<String> ids,boolean add) throws IOException {
        var next = new TreeMap<String,Set<String>>(String.CASE_INSENSITIVE_ORDER);
        next.putAll(data.categories);
        if (!next.containsKey(name)) throw new IllegalArgumentException();
        var members = new HashSet<>(next.get(name));
        if (add) members.addAll(ids);
        else members.removeAll(ids);
        next.put(name,members);
        folders(next);
    }

    void renameCategory(String name,String replacement) throws IOException {
        var next = new TreeMap<String,Set<String>>(String.CASE_INSENSITIVE_ORDER);
        next.putAll(data.categories);
        var members = next.remove(name);
        if (members==null || next.putIfAbsent(replacement,members)!=null) throw new IllegalArgumentException();
        folders(next);
    }

    void deleteCategory(String name) throws IOException {
        var next = new TreeMap<String,Set<String>>(String.CASE_INSENSITIVE_ORDER);
        next.putAll(data.categories);
        if (next.remove(name)==null) throw new IllegalArgumentException();
        folders(next);
    }

    void favorite(String id) throws IOException {
        var set = new HashSet<>(data.favorites);
        if (!set.add(id)) set.remove(id);
        write(new Data(1,set,data.recent,data.groups,data.categories));
    }

    void remember(Collection<String> ids) throws IOException {
        var history = new LinkedHashSet<>(ids);
        history.addAll(data.recent);
        write(new Data(1,data.favorites,history.stream().limit(64).toList(),data.groups,data.categories));
    }

    void save(String name,List<Choice> entries) throws IOException {
        if (!valid(name) || data.groups.containsKey(name)) throw new IllegalArgumentException();
        var groups = new TreeMap<>(data.groups);
        groups.put(name,entries);
        write(new Data(1,data.favorites,data.recent,groups,data.categories));
    }

    String copy(String source,String suffix) throws IOException {
        var entries = data.groups.get(source);
        if (entries==null || data.groups.size()>=128) throw new IllegalArgumentException();
        for (int n=1;n<=128;n++) {
            String tail = " " + suffix + (n==1 ? "" : " "+n);
            int end = Math.min(source.length(),48-tail.length());
            if (end<=0) throw new IllegalArgumentException();
            if (Character.isHighSurrogate(source.charAt(end-1))) end--;
            String key = source.substring(0,end).stripTrailing()+tail;
            if (data.groups.containsKey(key)) continue;
            save(key,entries);
            return key;
        }
        throw new IllegalArgumentException();
    }

    void delete(String name) throws IOException {
        var groups = new TreeMap<>(data.groups);
        groups.remove(name);
        write(new Data(1,data.favorites,data.recent,groups,data.categories));
    }
}
