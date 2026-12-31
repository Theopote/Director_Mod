package com.director.ui.actor.pose;

import com.director.persistence.AtomicFileWriter;
import com.google.gson.Gson;
import java.nio.file.*;
import java.io.IOException;
import java.util.*;

/** Local browser preferences, never written to the timeline or the shared pack. */
final class ActorAssetShelf {
    private record Data(List<String> favorites,List<String> recent) {}
    private static final Gson JSON=new Gson();
    private final Set<String> favorites=new LinkedHashSet<>();
    private final List<String> recent=new ArrayList<>();
    private final Path file;
    private boolean unreadable;

    ActorAssetShelf(Path file) {
        this.file=file;
        if (!Files.exists(file)) return;
        try {
            if (Files.size(file)>1048576) throw new IOException();
            Data data=JSON.fromJson(Files.readString(file),Data.class);
            favorites.addAll(List.copyOf(data.favorites()));
            recent.addAll(List.copyOf(data.recent()).stream().distinct().limit(24).toList());
        } catch (IOException | RuntimeException invalid) {
            unreadable=true;
        }
    }

    int recentIndex(String id) { return recent.indexOf(id); }

    boolean favorite(String id) { return favorites.contains(id); }

    boolean toggle(String id) {
        if (!favorites.remove(id)) favorites.add(id);
        return save();
    }

    boolean used(String id) {
        recent.remove(id);
        recent.addFirst(id);
        if (recent.size()>24) recent.removeLast();
        return save();
    }

    private boolean save() {
        if (unreadable) return false;
        try {
            Files.createDirectories(file.getParent());
            AtomicFileWriter.writeString(file,JSON.toJson(new Data(List.copyOf(favorites),recent)));
            return true;
        } catch (IOException | RuntimeException ignored) { return false; }
    }

    List<ActorAnimationCatalog.Entry> filter(List<ActorAnimationCatalog.Entry> input,int tab) {
        return switch(tab) {
            case 1 -> input.stream().filter(row->favorite(row.id())).toList();
            case 2 -> input.stream().filter(row->recent.contains(row.id()))
                    .sorted(Comparator.comparingInt(row->recent.indexOf(row.id()))).toList();
            default -> input;
        };
    }
}
