package com.director.ui.actor.pose;

import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetPersistence;
import com.director.actor.animation.pack.AnimationPackIO;
import com.director.actor.animation.pack.PackCover;
import com.director.actor.animation.pack.AnimationPackManifest.Terms;
import com.director.actor.animation.pack.PerformanceTemplate;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** A self-contained editing snapshot. Never resolves stored IDs against the current project. */
record PublicationDraft(String packId,String title,String author,String category,String description,
                        String tags,String version,PackCover cover,List<AnimationAsset> motions,
                        List<PerformanceTemplate> templates,Set<String> excluded,Set<String> unchecked,List<String> originalTags,Terms terms) {
    private static final int LIMIT=48*1024*1024;
    private static final Gson JSON=new Gson();
    private record FileData(String format,String packId,String title,String author,String category,String description,
                            String tags,String version,String png,List<JsonObject> motions,List<PerformanceTemplate> templates,
                            Set<String> excluded,Set<String> unchecked,List<String> originalTags,Terms terms) {}

    PublicationDraft {
        if (terms==null) terms=Terms.EMPTY;
        if (originalTags!=null) originalTags=List.copyOf(originalTags);
        motions=List.copyOf(motions);
        templates=List.copyOf(templates);
        excluded=Set.copyOf(excluded);
        unchecked=Set.copyOf(unchecked);
        var ids=new HashSet<String>();
        var names=new HashSet<String>();
        if (motions.size()>511 || templates.size()>256 || motions.stream().anyMatch(m->!ids.add(m.id()))
                || templates.stream().anyMatch(t->!names.add(t.name()))
                || !ids.containsAll(excluded) || !names.containsAll(unchecked))
            throw new IllegalArgumentException("Invalid draft selection");
        check(title,512); check(author,256); check(category,160); check(description,4096);
        check(tags,512); check(version,48);
        if (packId!=null && (packId.isBlank() || packId.chars().anyMatch(Character::isISOControl)))
            throw new IllegalArgumentException("Invalid pack ID");
    }

    private static void check(String text,int capacity) {
        if (text==null || text.indexOf(0)>=0 || text.getBytes(StandardCharsets.UTF_8).length>=capacity)
            throw new IllegalArgumentException("Draft field exceeds editor capacity");
    }

    static PublicationDraft from(AnimationPackIO.InspectedPack pack) {
        var m=pack.manifest();
        if (!pack.warnings().isEmpty() || pack.assets().size()!=m.entries().size())
            throw new IllegalArgumentException("Incomplete pack");
        for (int i=0;i<pack.assets().size();i++) {
            var asset=pack.assets().get(i);
            var entry=m.entries().get(i);
            if (!asset.id().equals(entry.assetId()) || !asset.rigId().equals(entry.rigId()))
                throw new IllegalArgumentException("Manifest mismatch");
        }
        return new PublicationDraft(m.packId(),m.name(),m.author(),m.category(),m.description(),
                String.join(", ",m.tags()),m.version(),pack.cover(),pack.assets(),m.templates(),Set.of(),Set.of(),m.tags(),m.terms());
    }

    static String increment(String version) {
        if (!version.matches("[0-9]{1,9}(?:[.][0-9]{1,9}){0,3}")) return null;
        var segments=version.split("[.]");
        for (int i=segments.length-1;i>=0;i--) {
            int n=Integer.parseInt(segments[i]);
            if (n<999999999) {
                segments[i]=Integer.toString(n+1);
                return String.join(".",segments);
            }
            segments[i]="0";
        }
        return null;
    }

    void save(Path file) throws IOException {
        var data=new FileData("director:draft:1",packId,title,author,category,description,tags,version,
                cover==null?null:Base64.getEncoder().encodeToString(cover.bytes()),
                motions.stream().map(AnimationAssetPersistence::toJsonObject).toList(),templates,excluded,unchecked,originalTags,terms);
        byte[] bytes=JSON.toJson(data).getBytes(StandardCharsets.UTF_8);
        if (bytes.length>LIMIT) throw new IOException("Draft exceeds 48 MiB");
        var tmp=Files.createTempFile(file.toAbsolutePath().getParent(),"director-draft-",".tmp");
        try {
            Files.write(tmp,bytes);
            read(tmp);
            try { Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { Files.deleteIfExists(tmp); }
    }

    static PublicationDraft read(Path file) throws IOException {
        try (var input=Files.newInputStream(file)) {
            byte[] bytes=input.readNBytes(LIMIT+1);
            if (bytes.length>LIMIT) throw new IOException("Draft exceeds 48 MiB");
            var data=JSON.fromJson(new String(bytes,StandardCharsets.UTF_8),FileData.class);
            if (!"director:draft:1".equals(data.format) || data.motions.size()>511 || data.templates.size()>256)
                throw new IOException("Invalid publication draft");
            return new PublicationDraft(data.packId,data.title,data.author,data.category,data.description,data.tags,
                    data.version,data.png==null?null:PackCover.decode(Base64.getDecoder().decode(data.png)),
                    data.motions.stream().map(AnimationAssetPersistence::fromJsonObject).toList(),
                    data.templates,data.excluded,data.unchecked,data.originalTags,data.terms);
        } catch (RuntimeException malformed) { throw new IOException("Invalid publication draft",malformed); }
    }
}
