package com.director.ui.actor.pose;

import com.director.actor.animation.pack.PerformanceTemplate;
import com.director.persistence.AtomicFileWriter;
import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** User-owned recipes. A failed save leaves both the visible list and the previous file intact. */
final class PersonalTemplates {
    record Item(UUID id,PerformanceTemplate template,String category) {
        Item {
            Objects.requireNonNull(id);
            Objects.requireNonNull(template);
            category=category.strip();
            if (category.length()>48 || category.chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("personal_invalid");
        }
    }
    private record Data(int version,List<Item> items) {}
    private static final Gson JSON=new Gson();
    private static final int LIMIT=4*1024*1024;
    private final Path file;
    private List<Item> items=List.of();
    private boolean unreadable;
    private String original;

    PersonalTemplates(Path file) {
        this.file=file;
        try {
            original=read();
            if (original==null) return;
            var data=JSON.fromJson(original,Data.class);
            if (data.version()!=1) throw new IOException();
            validate(data.items());
            items=List.copyOf(data.items());
        } catch (IOException | RuntimeException invalid) { unreadable=true; }
    }

    private String read() throws IOException {
        if (Files.notExists(file)) return null;
        if (Files.size(file)>LIMIT) throw new IOException();
        return Files.readString(file);
    }

    private static void validate(List<Item> values) {
        Set<String> names=new HashSet<>();
        Set<UUID> ids=new HashSet<>();
        for (var item:values) {
            if (!ids.add(item.id())) throw new IllegalArgumentException("personal_invalid");
            if (!names.add(item.template().name().toLowerCase(Locale.ROOT)))
                throw new IllegalArgumentException("personal_duplicate");
        }
    }

    List<Item> items() { return items; }
    boolean unreadable() { return unreadable; }

    Item save(Item replacing,PerformanceTemplate template,String category) throws IOException {
        var item=new Item(replacing==null?UUID.randomUUID():replacing.id(),template,category);
        var next=new ArrayList<>(items);
        if (replacing!=null && !next.remove(replacing)) throw new IOException();
        next.addFirst(item);
        commit(next);
        return item;
    }

    void delete(Item item) throws IOException {
        var next=new ArrayList<>(items);
        if (!next.remove(item)) throw new IOException();
        commit(next);
    }

    private void commit(List<Item> next) throws IOException {
        if (unreadable || !Objects.equals(original,read())) throw new IOException();
        validate(next);
        var content=JSON.toJson(new Data(1,next));
        if (content.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>LIMIT) throw new IOException();
        AtomicFileWriter.writeString(file,content);
        original=content;
        items=List.copyOf(next);
    }
}
