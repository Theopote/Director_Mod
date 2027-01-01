package com.director.actor.animation.pack;

import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationAssetPersistence;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Atomic export, safe inspection, and conflict-aware import for Director {@code .dirpack} animation packs.
 */
public final class AnimationPackIO {
    public static final String FILE_EXTENSION = ".dirpack";
    private static final String MANIFEST_ENTRY = "manifest.json";
    private static final long MAX_PACK_BYTES = 32L * 1024L * 1024L;
    private static final int MAX_ENTRIES = 512;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public enum ConflictPolicy {
        SKIP,
        OVERWRITE,
        RENAME
    }

    public record InspectedPack(AnimationPackManifest manifest, List<AnimationAsset> assets, List<String> warnings,PackCover cover) {
        public InspectedPack(AnimationPackManifest manifest,List<AnimationAsset> assets,List<String> warnings) {
            this(manifest,assets,warnings,null);
        }
        public InspectedPack {
            assets = List.copyOf(assets);
            warnings = List.copyOf(warnings);
        }
    }

    public record ImportReport(
            AnimationPackManifest manifest,
            List<String> importedIds,
            List<String> skippedIds,
            List<String> renamedIds,
            List<String> warnings
    ) {
        public ImportReport {
            importedIds = List.copyOf(importedIds);
            skippedIds = List.copyOf(skippedIds);
            renamedIds = List.copyOf(renamedIds);
            warnings = List.copyOf(warnings);
        }
    }

    private AnimationPackIO() {}

    /** Export a collection of animation assets as a portable {@code .dirpack} ZIP archive. */
    public static AnimationPackManifest exportPack(
            Path outputFile,
            String packId,
            String name,
            String author,
            String version,
            String category,
            String description,
            List<String> tags,
            List<AnimationAsset> assets) throws IOException {
        return exportPack(outputFile,packId,name,author,version,category,description,tags,assets,List.of());
    }

    public static AnimationPackManifest exportPack(Path outputFile,String packId,String name,String author,
            String version,String category,String description,List<String> tags,List<AnimationAsset> assets,
            List<PerformanceTemplate> templates) throws IOException {
        return exportPack(outputFile,packId,name,author,version,category,description,tags,assets,templates,null);
    }

    public static AnimationPackManifest exportPack(Path outputFile,String packId,String name,String author,
            String version,String category,String description,List<String> tags,List<AnimationAsset> assets,
            List<PerformanceTemplate> templates,PackCover cover) throws IOException {
        return exportPack(outputFile,packId,name,author,version,category,description,tags,assets,templates,cover,AnimationPackManifest.Terms.EMPTY);
    }

    public static AnimationPackManifest exportPack(Path outputFile,String packId,String name,String author,
            String version,String category,String description,List<String> tags,List<AnimationAsset> assets,
            List<PerformanceTemplate> templates,PackCover cover,AnimationPackManifest.Terms terms) throws IOException {
        Objects.requireNonNull(outputFile, "outputFile");
        var payload=prepare(packId,name,author,version,category,description,tags,assets,templates,cover,terms);
        var filePayloads=payload.files();
        var manifestJson=payload.json();
        var manifest=payload.manifest();
        var png=payload.png();
        Path parent = outputFile.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        Path tmp = Files.createTempFile(parent != null ? parent : Path.of("."), "director-pack-", ".tmp");
        try {
            try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(tmp), StandardCharsets.UTF_8)) {
                writeZipEntry(zos, MANIFEST_ENTRY, manifestJson);
                if (png!=null) {
                    zos.putNextEntry(new ZipEntry("cover.png"));
                    zos.write(png);
                    zos.closeEntry();
                }
                for (var entry : filePayloads.entrySet()) {
                    writeZipEntry(zos,entry.getKey(),entry.getValue());
                }
            }
            var verified=inspectPack(tmp);
            if (!manifest.equals(verified.manifest()) || !verified.warnings().isEmpty()
                    || verified.assets().size()!=assets.size() || (verified.cover()==null)!=(cover==null))
                throw new IOException("资源包回读检查失败");
            try {
                Files.move(tmp, outputFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(tmp, outputFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
        return manifest;
    }

    private record Payload(AnimationPackManifest manifest,String json,Map<String,String> files,byte[] png,long bytes) {}

    public static long checkExport(String packId,String name,String author,String version,String category,
            String description,List<String> tags,List<AnimationAsset> assets,List<PerformanceTemplate> templates,
            PackCover cover) throws IOException {
        return checkExport(packId,name,author,version,category,description,tags,assets,templates,cover,AnimationPackManifest.Terms.EMPTY);
    }

    public static long checkExport(String packId,String name,String author,String version,String category,
            String description,List<String> tags,List<AnimationAsset> assets,List<PerformanceTemplate> templates,
            PackCover cover,AnimationPackManifest.Terms terms) throws IOException {
        return prepare(packId,name,author,version,category,description,tags,assets,templates,cover,terms).bytes();
    }

    private static Payload prepare(String packId,String name,String author,String version,String category,
            String description,List<String> tags,List<AnimationAsset> assets,List<PerformanceTemplate> templates,
            PackCover cover,AnimationPackManifest.Terms terms) throws IOException {
        if (assets == null || assets.isEmpty() && templates.isEmpty()) {
            throw new IllegalArgumentException("动作包至少需要包含 1 个动画资产");
        }
        List<AnimationPackManifest.Entry> entries = new ArrayList<>();
        Map<String, String> filePayloads = new LinkedHashMap<>();
        int index = 0;
        var ids=new java.util.HashSet<String>();
        for (AnimationAsset asset : assets) {
            if (asset==null || !ids.add(asset.id())) throw new IOException("动作缺失或 ID 重复");
            JsonObject assetJson = AnimationAssetPersistence.toJsonObject(asset);
            // Validate round-trip before writing.
            AnimationAssetPersistence.fromJsonObject(assetJson);
            String safeBase = sanitizeEntryName(asset.id());
            String entryPath = "animations/" + safeBase + ".json";
            while (filePayloads.containsKey(entryPath)) {
                entryPath = "animations/" + safeBase + "_" + (++index) + ".json";
            }
            filePayloads.put(entryPath, GSON.toJson(assetJson));
            entries.add(new AnimationPackManifest.Entry(
                    asset.id(), entryPath, asset.name(), asset.rigId(), asset.duration(),
                    asset.category(), asset.tags()));
        }
        if (entries.isEmpty() && templates.isEmpty()) {
            throw new IllegalArgumentException("动作包至少需要包含 1 个有效动画资产");
        }
        int schema=templates.isEmpty()?1:2;
        var dependencies=new ArrayList<>(terms.dependencies());
        for (var t:templates) if (t.linked()) {
            schema=AnimationPackManifest.CURRENT_SCHEMA_VERSION;
            for (var source:t.sources()) dependencies.add(source.packId());
        }
        terms=new AnimationPackManifest.Terms(terms.license(),dependencies,terms.minimumVersions());
        AnimationPackManifest manifest = new AnimationPackManifest(AnimationPackManifest.FORMAT_ID,
                schema,
                packId,name,author,version,category,description,tags,entries,templates,terms);

        String manifestJson=GSON.toJson(writeManifest(manifest));
        long bytes=manifestJson.getBytes(StandardCharsets.UTF_8).length;
        for (var payload:filePayloads.values()) bytes+=payload.getBytes(StandardCharsets.UTF_8).length;
        byte[] png=cover==null?null:cover.bytes();
        if (png!=null) bytes+=png.length;
        if (bytes>MAX_PACK_BYTES || filePayloads.size()+1+(png==null?0:1)>MAX_ENTRIES)
            throw new IOException("动作包超过 32 MiB 或 512 个条目，请拆分导出");
        return new Payload(manifest,manifestJson,filePayloads,png,bytes);
    }

    /** Safely inspect and decode a {@code .dirpack} archive without modifying any library. */
    public static InspectedPack inspectPack(Path packFile) throws IOException {
        Objects.requireNonNull(packFile, "packFile");
        if (!Files.isRegularFile(packFile)) {
            throw new IOException("动作包文件不存在: " + packFile);
        }
        var entries=readZipEntries(packFile);
        byte[] coverBytes=entries.remove("cover.png");
        var cover=coverBytes==null?null:PackCover.decode(coverBytes);
        String manifestJson = text(entries.get(MANIFEST_ENTRY));
        if (manifestJson == null) {
            throw new IOException("动作包缺少 manifest.json");
        }
        AnimationPackManifest manifest = readManifest(JsonParser.parseString(manifestJson).getAsJsonObject());
        List<AnimationAsset> decoded = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        for (AnimationPackManifest.Entry entry : manifest.entries()) {
            String assetText = text(entries.get(normalizeEntryPath(entry.file())));
            if (assetText == null) {
                warnings.add("缺少动画文件: " + entry.file());
                continue;
            }
            try {
                AnimationAsset asset = AnimationAssetPersistence.fromJsonObject(
                        JsonParser.parseString(assetText).getAsJsonObject());
                if (asset.category().isEmpty() && !manifest.category().isEmpty()) {
                    asset.setCategory(manifest.category());
                }
                if (asset.author().isEmpty() && !manifest.author().isEmpty()) {
                    asset.setAuthor(manifest.author());
                }
                decoded.add(asset);
            } catch (RuntimeException invalid) {
                warnings.add("跳过无效动画 \"" + entry.assetId() + "\": " + invalid.getMessage());
            }
        }
        return new InspectedPack(manifest,decoded,warnings,cover);
    }

    /** Import all valid animations from a {@code .dirpack} into {@code targetLibrary}. */
    public static ImportReport importPack(
            Path packFile,
            AnimationAssetLibrary targetLibrary,
            ConflictPolicy policy) throws IOException {
        Objects.requireNonNull(targetLibrary, "targetLibrary");
        ConflictPolicy effectivePolicy = policy == null ? ConflictPolicy.RENAME : policy;
        return importInspected(inspectPack(packFile),targetLibrary,effectivePolicy);
    }

    public record Decision(String source,String destination,boolean conflict) {
        public boolean skipped() { return destination==null; }
        public boolean renamed() { return !skipped() && !source.equals(destination); }
    }

    /** Keep the archive order but never take a later entry's original ID for a renamed copy. */
    public static List<Decision> plan(InspectedPack inspected,AnimationAssetLibrary library,ConflictPolicy policy) {
        Objects.requireNonNull(policy);
        var reserved=new java.util.HashSet<String>();
        for (var asset:inspected.assets()) reserved.add(asset.id());
        var assigned=new java.util.HashSet<String>();
        var suffixes=new java.util.HashMap<String,Integer>();
        var result=new ArrayList<Decision>();
        for (var asset:inspected.assets()) {
            String id=asset.id(),dest=id;
            boolean conflict=library.contains(id) || assigned.contains(id);
            if (conflict && policy==ConflictPolicy.SKIP) dest=null;
            if (conflict && policy==ConflictPolicy.RENAME) {
                int suffix=suffixes.getOrDefault(id,2);
                do { dest=id+"_"+suffix++; }
                while (reserved.contains(dest) || assigned.contains(dest) || library.contains(dest));
                suffixes.put(id,suffix);
            }
            if (dest!=null) assigned.add(dest);
            result.add(new Decision(id,dest,conflict));
        }
        return List.copyOf(result);
    }

    public static ImportReport importInspected(InspectedPack inspected,AnimationAssetLibrary targetLibrary,
                                               ConflictPolicy effectivePolicy) {
        List<String> imported=new ArrayList<>(), skipped=new ArrayList<>(), renamed=new ArrayList<>();
        var decisions=plan(inspected,targetLibrary,effectivePolicy);
        for (int i=0;i<decisions.size();i++) {
            var d=decisions.get(i);
            if (d.skipped()) {
                skipped.add(d.source());
                continue;
            }
            var asset=inspected.assets().get(i);
            if (d.renamed()) {
                JsonObject json=AnimationAssetPersistence.toJsonObject(asset);
                json.addProperty("id",d.destination());
                asset=AnimationAssetPersistence.fromJsonObject(json);
                renamed.add(d.source()+" -> "+d.destination());
            }
            targetLibrary.register(asset);
            imported.add(d.destination());
        }
        return new ImportReport(inspected.manifest(),imported,skipped,renamed,inspected.warnings());
    }

    private static String text(byte[] bytes) {
        return bytes==null?null:new String(bytes,StandardCharsets.UTF_8);
    }

    private static Map<String,byte[]> readZipEntries(Path packFile) throws IOException {
        Map<String,byte[]> entries = new LinkedHashMap<>();
        long totalBytes = 0L;
        int entryCount = 0;
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(packFile), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                if (++entryCount > MAX_ENTRIES) {
                    throw new IOException("动作包条目数超过上限 (" + MAX_ENTRIES + ")");
                }
                String normalized = normalizeEntryPath(entry.getName());
                if (entries.containsKey(normalized)) throw new IOException("重复的资源包条目 "+normalized);
                long budget=MAX_PACK_BYTES-totalBytes;
                byte[] bytes=readBounded(zis,normalized.equals("cover.png")?Math.min(budget,PackCover.LIMIT):budget);
                totalBytes += bytes.length;
                entries.put(normalized,bytes);
            }
        }
        return entries;
    }

    private static byte[] readBounded(InputStream in, long remainingBudget) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int read;
        long total = 0;
        while ((read = in.read(buf)) >= 0) {
            total += read;
            if (total > remainingBudget) {
                throw new IOException("动作包解压后体积超过 32 MiB 限制");
            }
            out.write(buf, 0, read);
        }
        return out.toByteArray();
    }

    private static String normalizeEntryPath(String raw) throws IOException {
        if (raw == null || raw.isBlank()) throw new IOException("动作包包含空条目路径");
        String norm = raw.replace('\\', '/').trim();
        while (norm.startsWith("./")) norm = norm.substring(2);
        if (norm.startsWith("/") || norm.contains("..") || norm.contains(":")) {
            throw new IOException("动作包包含非法路径: " + raw);
        }
        return norm;
    }

    private static void writeZipEntry(ZipOutputStream zos, String path, String content) throws IOException {
        zos.putNextEntry(new ZipEntry(path));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private static String sanitizeEntryName(String id) {
        String s = id.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_\\-]", "_");
        return s.isBlank() ? "animation" : s;
    }

    private static JsonObject writeManifest(AnimationPackManifest manifest) {
        JsonObject root = new JsonObject();
        root.addProperty("format", manifest.format());
        root.addProperty("schemaVersion", manifest.schemaVersion());
        root.addProperty("packId", manifest.packId());
        root.addProperty("name", manifest.name());
        root.addProperty("author", manifest.author());
        root.addProperty("version", manifest.version());
        root.addProperty("category", manifest.category());
        root.addProperty("description", manifest.description());
        if (!manifest.terms().license().isEmpty()) root.addProperty("license",manifest.terms().license());
        if (!manifest.terms().dependencies().isEmpty())
            root.add("dependencies",GSON.toJsonTree(manifest.terms().dependencies()));
        if (!manifest.terms().minimumVersions().isEmpty())
            root.add("minimumVersions",GSON.toJsonTree(manifest.terms().minimumVersions()));
        JsonArray tags = new JsonArray();
        manifest.tags().forEach(tags::add);
        root.add("tags", tags);
        JsonArray entries = new JsonArray();
        for (var entry : manifest.entries()) {
            JsonObject obj = new JsonObject();
            obj.addProperty("assetId", entry.assetId());
            obj.addProperty("file", entry.file());
            obj.addProperty("name", entry.name());
            obj.addProperty("rigId", entry.rigId());
            obj.addProperty("duration", entry.duration());
            obj.addProperty("category", entry.category());
            JsonArray eTags = new JsonArray();
            entry.tags().forEach(eTags::add);
            obj.add("tags", eTags);
            entries.add(obj);
        }
        root.add("entries", entries);
        if (!manifest.templates().isEmpty()) root.add("templates",GSON.toJsonTree(manifest.templates()));
        return root;
    }

    private static AnimationPackManifest readManifest(JsonObject root) {
        String format = reqString(root, "format");
        int schemaVersion = reqInt(root, "schemaVersion");
        String packId = reqString(root, "packId");
        String name = optString(root, "name");
        String author = optString(root, "author");
        String version = optString(root, "version");
        String category = optString(root, "category");
        String description = optString(root, "description");
        List<String> tags = readStringList(root.get("tags"));
        List<AnimationPackManifest.Entry> entries = new ArrayList<>();
        if (root.has("entries") && root.get("entries").isJsonArray()) {
            for (JsonElement el : root.getAsJsonArray("entries")) {
                JsonObject obj = el.getAsJsonObject();
                entries.add(new AnimationPackManifest.Entry(
                        reqString(obj, "assetId"),
                        reqString(obj, "file"),
                        optString(obj, "name"),
                        reqString(obj, "rigId"),
                        obj.has("duration") ? obj.get("duration").getAsFloat() : 0f,
                        optString(obj, "category"),
                        readStringList(obj.get("tags"))));
            }
        }
        var templates=new ArrayList<PerformanceTemplate>();
        if (root.has("templates")) {
            var list=root.getAsJsonArray("templates");
            if (list.size()>256) throw new IllegalArgumentException("Too many templates");
            for (var element:list) {
                var obj=element.getAsJsonObject();
                templates.add(new PerformanceTemplate(reqString(obj,"name"),reqString(obj,"code")));
            }
        }
        var dependencies=new ArrayList<String>();
        if (root.has("dependencies")) {
            var list=root.getAsJsonArray("dependencies");
            if (list.size()>64) throw new IllegalArgumentException("Too many dependencies");
            for (var item:list) {
                if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString())
                    throw new IllegalArgumentException("Invalid dependency ID");
                dependencies.add(item.getAsString());
            }
        }
        if (root.has("license") && (!root.get("license").isJsonPrimitive() || !root.getAsJsonPrimitive("license").isString()))
            throw new IllegalArgumentException("Invalid license text");
        var minimums=new java.util.LinkedHashMap<String,String>();
        if (root.has("minimumVersions")) {
            var versions=root.getAsJsonObject("minimumVersions");
            if (versions.size()>64) throw new IllegalArgumentException("Too many minimum versions");
            for (var pair:versions.entrySet()) {
                var value=pair.getValue();
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
                    throw new IllegalArgumentException("Invalid minimum version");
                minimums.put(pair.getKey(),value.getAsString());
            }
        }
        var terms=new AnimationPackManifest.Terms(optString(root,"license"),dependencies,minimums);
        return new AnimationPackManifest(
                format,schemaVersion,packId,name,author,version,category,description,tags,entries,templates,terms);
    }

    private static List<String> readStringList(JsonElement element) {
        if (element == null || !element.isJsonArray()) return List.of();
        List<String> out = new ArrayList<>();
        for (JsonElement item : element.getAsJsonArray()) {
            if (item != null && item.isJsonPrimitive()) out.add(item.getAsString());
        }
        return out;
    }

    private static String reqString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            throw new IllegalArgumentException("Missing manifest field: " + key);
        }
        return obj.get(key).getAsString();
    }

    private static int reqInt(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            throw new IllegalArgumentException("Missing manifest field: " + key);
        }
        return obj.get(key).getAsInt();
    }

    private static String optString(JsonObject obj, String key) {
        return (obj != null && obj.has(key) && !obj.get(key).isJsonNull()) ? obj.get(key).getAsString() : "";
    }
}
