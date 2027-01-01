package com.director.actor.animation.pack;

import java.util.List;
import java.util.Objects;

/**
 * Portable manifest for a Director Animation Pack ({@code .dirpack} ZIP archive).
 *
 * <p>A pack bundles one or more {@link com.director.actor.animation.asset.AnimationAsset} JSON files
 * together with their built-in prop/sound/particle/camera-shake markers and creator metadata so
 * users can share fighting, carrying, juggling, and performance packs across worlds.</p>
 */
public record AnimationPackManifest(
        String format,
        int schemaVersion,
        String packId,
        String name,
        String author,
        String version,
        String category,
        String description,
        List<String> tags,
        List<Entry> entries,
        List<PerformanceTemplate> templates,
        Terms terms
) {
    public record Terms(String license,List<String> dependencies,java.util.Map<String,String> minimumVersions) {
        public Terms(String license,List<String> dependencies) {
            this(license,dependencies,java.util.Map.of());
        }

        public static Terms parse(String license,String lines) {
            var ids=new java.util.ArrayList<String>();
            var versions=new java.util.LinkedHashMap<String,String>();
            for (String line:lines.lines().toList()) {
                if (line.isBlank()) continue;
                int split=line.indexOf(">=");
                String id=(split<0?line:line.substring(0,split)).strip();
                ids.add(id);
                if (split>=0) {
                    String version=line.substring(split+2).strip();
                    String previous=versions.put(id,version);
                    if (previous!=null && !previous.equals(version))
                        throw new IllegalArgumentException("Conflicting minimum versions: "+id);
                }
            }
            return new Terms(license,ids,versions);
        }

        public String lines() { return lines(dependencies,minimumVersions); }
        private static String lines(List<String> ids,java.util.Map<String,String> versions) {
            return String.join("\n",ids.stream().map(id->versions.containsKey(id)?id+" >= "+versions.get(id):id).toList());
        }
        public static final Terms EMPTY=new Terms("",List.of());
        public Terms {
            license=license==null?"":license.strip();
            if (license.indexOf(0)>=0 || license.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>=4096)
                throw new IllegalArgumentException("Invalid license text (max 4095 UTF-8 bytes)");
            var ids=new java.util.LinkedHashSet<String>();
            if (dependencies!=null) for (String raw:dependencies) {
                String id=Objects.requireNonNull(raw).strip();
                if (id.isEmpty() || id.length()>256 || id.chars().anyMatch(Character::isISOControl))
                    throw new IllegalArgumentException("Invalid dependency ID");
                ids.add(id);
            }
            dependencies=List.copyOf(ids);
            minimumVersions=minimumVersions==null?java.util.Map.of():java.util.Map.copyOf(minimumVersions);
            for (var entry:minimumVersions.entrySet()) {
                if (!ids.contains(entry.getKey()) || !numericVersion(entry.getValue()))
                    throw new IllegalArgumentException("Invalid minimum version: "+entry.getKey()+" >= "+entry.getValue());
            }
            if (ids.size()>64 || lines(dependencies,minimumVersions).getBytes(java.nio.charset.StandardCharsets.UTF_8).length>=4096)
                throw new IllegalArgumentException("Too many dependencies (max 64 IDs, 4095 UTF-8 bytes)");
        }
    }

    public AnimationPackManifest(String format,int schemaVersion,String packId,String name,String author,
            String version,String category,String description,List<String> tags,List<Entry> entries,
            List<PerformanceTemplate> templates) {
        this(format,schemaVersion,packId,name,author,version,category,description,tags,entries,templates,Terms.EMPTY);
    }
    public static boolean numericVersion(String value) {
        return value!=null && value.matches("[0-9]{1,9}(?:[.][0-9]{1,9}){0,3}");
    }

    public static final String FORMAT_ID = "director:animation_pack";
    public static final int CURRENT_SCHEMA_VERSION = 3;

    public AnimationPackManifest {
        if (!FORMAT_ID.equals(format)) {
            throw new IllegalArgumentException("Unsupported animation pack format: " + format);
        }
        if (schemaVersion < 1 || schemaVersion > CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported animation pack schemaVersion: " + schemaVersion);
        }
        if (packId == null || packId.isBlank()) {
            throw new IllegalArgumentException("packId must not be blank");
        }
        packId = packId.trim();
        terms=Objects.requireNonNullElse(terms,Terms.EMPTY);
        if (terms.dependencies().contains(packId)) throw new IllegalArgumentException("Pack cannot depend on itself: "+packId);
        name = (name == null || name.isBlank()) ? packId : name.trim();
        author = author == null ? "" : author.trim();
        version = (version == null || version.isBlank()) ? "1.0.0" : version.trim();
        category = category == null ? "" : category.trim();
        description = description == null ? "" : description.trim();
        tags = tags == null ? List.of() : List.copyOf(tags);
        entries = entries == null ? List.of() : List.copyOf(entries);
        templates = templates == null ? List.of() : List.copyOf(templates);
        for (var t:templates) if (t.linked()) {
            if (schemaVersion<3 || !terms.dependencies().containsAll(t.sources().stream().map(MotionLink::packId).toList()))
                throw new IllegalArgumentException("Motion link requires schema v3 and a declared dependency");
        }
        if (schemaVersion==1 && !templates.isEmpty()) throw new IllegalArgumentException("Templates require schema v2");
        if (templates.size()>256 || templates.stream().map(PerformanceTemplate::name).distinct().count()!=templates.size())
            throw new IllegalArgumentException("Duplicate template name or too many templates");
    }

    public static AnimationPackManifest create(
            String packId,
            String name,
            String author,
            String version,
            String category,
            String description,
            List<String> tags,
            List<Entry> entries) {
        return new AnimationPackManifest(
                FORMAT_ID, 1, packId, name, author, version, category, description, tags, entries, List.of());
    }

    public record Entry(
            String assetId,
            String file,
            String name,
            String rigId,
            float duration,
            String category,
            List<String> tags
    ) {
        public Entry {
            if (assetId == null || assetId.isBlank()) throw new IllegalArgumentException("Entry assetId must not be blank");
            if (file == null || file.isBlank()) throw new IllegalArgumentException("Entry file must not be blank");
            Objects.requireNonNull(rigId, "rigId");
            if (!Float.isFinite(duration) || duration < 0f) throw new IllegalArgumentException("Invalid entry duration");
            assetId = assetId.trim();
            file = file.trim();
            name = (name == null || name.isBlank()) ? assetId : name.trim();
            category = category == null ? "" : category.trim();
            tags = tags == null ? List.of() : List.copyOf(tags);
        }
    }
}
