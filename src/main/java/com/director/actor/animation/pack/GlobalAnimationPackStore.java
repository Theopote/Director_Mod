package com.director.actor.animation.pack;

import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import net.minecraft.client.MinecraftClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * User-global animation pack library stored under {@code .minecraft/director/animation_packs/}.
 *
 * <p>Packs installed or saved here automatically sync into any open project's
 * {@link AnimationAssetLibrary} without overwriting project-local edits, enabling creators to
 * build a reusable cross-world library of humanoid/custom animation packs.</p>
 */
public final class GlobalAnimationPackStore {

    private static final Logger LOGGER = LoggerFactory.getLogger(GlobalAnimationPackStore.class);
    private static final GlobalAnimationPackStore INSTANCE = new GlobalAnimationPackStore(null);

    public static GlobalAnimationPackStore getInstance() {
        return INSTANCE;
    }

    /** Creates an isolated store pointing at {@code customDir} (for unit tests). */
    public static GlobalAnimationPackStore forDirectory(Path customDir) {
        return new GlobalAnimationPackStore(Objects.requireNonNull(customDir, "customDir"));
    }

    private final Path overrideDir;
    public record Slot(Path file,AnimationPackManifest manifest,boolean active,long bytes,
                       java.nio.file.attribute.FileTime modified,List<String> warnings) {}
    private static final String DISABLED=".disabled";
    private List<Slot> slots=List.of();
    private final java.util.Map<Path,PackCover.Thumbnail> covers=new java.util.HashMap<>();
    public synchronized PackCover.Thumbnail cover(Slot slot) { return covers.get(slot.file()); }
    private String lastFingerprint;
    public synchronized List<Slot> slots() { return slots; }
    public enum DependencyStatus { ACTIVE, DISABLED, MISSING, INVALID, OUTDATED, UNKNOWN_VERSION, CYCLE }

    private java.util.Map<String,DependencyStatus> dependencyStates=java.util.Map.of();

    public synchronized DependencyStatus dependencyStatus(String id) {
        return dependencyStates.getOrDefault(id,DependencyStatus.MISSING);
    }

    private PackDependencies graph=new PackDependencies(List.of(),java.util.Map.of());

    public synchronized PackDependencies.Report dependencies(AnimationPackManifest pack) {
        return graph.inspect(pack);
    }

    public synchronized List<String> affectedByDisabling(String id) {
        return graph.dependents(id);
    }

    public synchronized boolean hasUnavailableDependencies(AnimationPackManifest pack) {
        if (dependencies(pack).warning()) return true;
        for (var template:pack.templates())
            if (template.linked() && resolveTemplate(template).isEmpty()) return true;
        return false;
    }

    public synchronized Slot active(String id) {
        return slots.stream().filter(p->p.active() && p.manifest().packId().equals(id)).findFirst().orElse(null);
    }

    private record Key(String pack,String asset) {}
    private final java.util.Map<Key,AnimationAsset> sources=new java.util.HashMap<>();
    private final java.util.Map<Key,MotionLink.Bound> bindings=new java.util.HashMap<>();
    private final java.util.Map<PerformanceTemplate,java.util.Optional<PerformanceTemplate>> resolved=new java.util.IdentityHashMap<>();

    private void resetLinks() {
        sources.clear();
        bindings.clear();
        resolved.clear();
    }

    private MotionLink.Bound binding(String pack,String id) {
        var key=new Key(pack,id);
        var asset=sources.get(key);
        if (asset==null) throw new IllegalArgumentException("动作来源不可用或重复 "+pack+" / "+id);
        return bindings.computeIfAbsent(key,k->MotionLink.bind(pack,asset));
    }

    public synchronized PerformanceTemplate link(String title,String pack,String id) {
        return new PerformanceTemplate(title,binding(pack,id).link().encode());
    }

    public synchronized PerformanceTemplate linkStep(PerformanceTemplate template,int role,int step,String pack,String id) {
        var next=StepLinks.replace(template,role,step,binding(pack,id));
        // Allow repairing several missing references one at a time.
        if (next.sources().stream().allMatch(this::available) && resolveTemplate(next).isEmpty())
            throw new IllegalArgumentException("引用动作超出序列限制或无法同步");
        return next;
    }

    public synchronized boolean available(MotionLink ref) {
        try { return binding(ref.packId(),ref.assetId()).link().equals(ref); }
        catch (IllegalArgumentException unavailable) { return false; }
    }

    public synchronized java.util.Optional<PerformanceTemplate> resolveTemplate(PerformanceTemplate template) {
        if (!template.linked()) return java.util.Optional.of(template);
        if (resolved.size()>1024) resolved.clear();
        return resolved.computeIfAbsent(template,t->{
            try {
                if (!t.code().startsWith(MotionLink.PREFIX)) {
                    return java.util.Optional.of(StepLinks.resolve(t,ref->{
                        var source=binding(ref.packId(),ref.assetId());
                        if (!source.link().equals(ref)) throw new IllegalArgumentException("Changed source");
                        return source.motion();
                    }));
                }
                var ref=MotionLink.decode(t.code());
                var bound=binding(ref.packId(),ref.assetId());
                if (bound.link().equals(ref))
                    return java.util.Optional.of(new PerformanceTemplate(t.name(),bound.code()));
            } catch (IllegalArgumentException unavailable) {
                // Preserve the original reference so restoring the source can repair it.
            }
            return java.util.Optional.empty();
        });
    }

    private List<AnimationAsset> cachedAssets = List.of();
    private int cachedPackCount = 0;
    private List<AnimationPackManifest> manifests=List.of();
    public synchronized List<AnimationPackManifest> manifests() { return manifests; }

    private GlobalAnimationPackStore(Path overrideDir) {
        this.overrideDir = overrideDir;
    }

    public Path getPacksDirectory() {
        if (overrideDir != null) return overrideDir;
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.runDirectory != null) {
                return client.runDirectory.toPath().resolve("director").resolve("animation_packs");
            }
        } catch (Throwable ignored) {
        }
        return Path.of("director", "animation_packs");
    }

    public int getCachedPackCount() {
        return cachedPackCount;
    }

    public synchronized void invalidateCache() {
        lastFingerprint = null;
    }

    /**
     * Scans the global packs folder (if changed since last check) and registers any missing
     * global assets into {@code library} without overwriting project-local assets.
     *
     * <p>C.2 snapshot safety: if {@code library} is an active {@code ProjectAssetViews} or
     * {@code ExportResourceViews} overlay, redirects to {@link AnimationAssetLibrary#getEditorInstance()}
     * so archived project snapshots are never mutated and always retain priority over global packs.</p>
     *
     * @return number of newly synced assets added to {@code library}
     */
    public synchronized int syncInto(AnimationAssetLibrary library) {
        if (library == null) return 0;
        AnimationAssetLibrary target = library.acceptsGlobalPackSync()
                ? library
                : AnimationAssetLibrary.getEditorInstance();
        refreshIfNeeded();
        int added = 0;
        for (AnimationAsset asset : cachedAssets) {
            if (target.find(asset.id()).isEmpty()) {
                // Deep-copy so project edits never mutate the global store's cached asset instance.
                var json = com.director.actor.animation.asset.AnimationAssetPersistence.toJsonObject(asset);
                var copy = com.director.actor.animation.asset.AnimationAssetPersistence.fromJsonObject(json);
                target.register(copy);
                added++;
            }
        }
        return added;
    }

    /**
     * Validates and copies an external {@code .dirpack} into the global packs folder, then
     * imports its animations into {@code activeLibrary}.
     */
    public synchronized AnimationPackIO.ImportReport installPack(
            Path sourcePackFile,
            AnimationAssetLibrary activeLibrary,
            AnimationPackIO.ConflictPolicy policy) throws IOException {
        return install(sourcePackFile,null,null,activeLibrary,policy);
    }

    /** Supplying the exact reviewed slot is required to replace an installed version. */
    public synchronized AnimationPackIO.ImportReport install(Path source,AnimationPackManifest reviewed,
            Slot previous,AnimationAssetLibrary library,AnimationPackIO.ConflictPolicy policy) throws IOException {
        if (library!=null && library.isReadOnlySnapshot()) throw new IOException("不能修改只读动画库");
        if (policy==AnimationPackIO.ConflictPolicy.OVERWRITE) throw new IOException("全局安装不能覆盖工程动作");
        Path dir=getPacksDirectory().toAbsolutePath().normalize();
        Files.createDirectories(dir);
        if (Files.size(source)>40L*1024*1024) throw new IOException("资源包超过安装大小限制");
        Path temp=Files.createTempFile(dir,".install-",".tmp");
        try {
            Files.copy(source,temp,StandardCopyOption.REPLACE_EXISTING);
            var checked=AnimationPackIO.inspectPack(temp);
            var manifest=checked.manifest();
            if (reviewed!=null && !reviewed.equals(manifest)) throw new IOException("资源包已变化，请重新选择");
            rescan();
            if (previous!=null) {
                requireCurrent(previous);
                if (!previous.active() || !previous.manifest().packId().equals(manifest.packId())
                        || !newer(manifest.version(),previous.manifest().version()))
                    throw new IOException("升级需要相同包 ID 和更高的数字版本号");
            }
            validateInstall(checked,previous);
            Path dest=previous!=null ? previous.file() : available(dir,sanitizeFileBase(
                    source.getFileName().toString().replaceFirst("(?i)\\.dirpack$","")),AnimationPackIO.FILE_EXTENSION);
            var staged=new AnimationAssetLibrary();
            if (library!=null) for (var existing:library.all()) staged.addIfAbsent(existing);
            AnimationPackIO.ImportReport report;
            try {
                report=AnimationPackIO.importInspected(checked,staged,policy==null ? AnimationPackIO.ConflictPolicy.RENAME : policy);
            } finally {
                if (library!=null) for (var existing:library.all()) staged.remove(existing.id());
            }
            Path backup=previous==null ? null : archive(previous.file());
            boolean moved=false;
            try {
                Files.move(temp,dest);
                moved=true;
                if (library!=null) for (var asset:staged.all()) {
                    if (!library.addIfAbsent(asset)) throw new IOException("工程资产已变化，请重新导入");
                }
            } catch (IOException | RuntimeException failure) {
                if (library!=null) for (var asset:staged.all()) {
                    try {
                        if (library.find(asset.id()).orElse(null)==asset) library.remove(asset.id());
                    } catch (RuntimeException rollback) { failure.addSuppressed(rollback); }
                }
                if (moved) {
                    try { Files.move(dest,temp); }
                    catch (IOException rollback) { failure.addSuppressed(rollback); }
                }
                if (backup!=null) {
                    try { Files.move(backup,dest); }
                    catch (IOException restore) { failure.addSuppressed(restore); }
                }
                invalidateCache();
                throw failure;
            } finally { staged.clear(); }
            invalidateCache();
            refreshIfNeeded();
            return report;
        } finally { Files.deleteIfExists(temp); }
    }

    public static boolean newer(String candidate,String current) {
        if (!AnimationPackManifest.numericVersion(candidate) || !AnimationPackManifest.numericVersion(current)) return false;
        String[] a=candidate.split("[.]"), b=current.split("[.]");
        for (int i=0;i<Math.max(a.length,b.length);i++) {
            int x=i<a.length ? Integer.parseInt(a[i]) : 0;
            int y=i<b.length ? Integer.parseInt(b[i]) : 0;
            if (x!=y) return x>y;
        }
        return false;
    }

    /** Read-only preflight against the cached slots. Installation repeats this after rescanning. */
    public synchronized void validateInstall(AnimationPackIO.InspectedPack checked,Slot previous) throws IOException {
        var m=checked.manifest();
        if ((checked.assets().isEmpty() && m.templates().isEmpty()) || !checked.warnings().isEmpty() || checked.assets().size()!=m.entries().size())
            throw new IOException("包中存在缺失或无效的动作，未安装");
        var ids=new java.util.HashSet<String>();
        for (int i=0;i<checked.assets().size();i++) {
            var asset=checked.assets().get(i);
            var entry=m.entries().get(i);
            if (!entry.assetId().equals(asset.id()) || !entry.rigId().equals(asset.rigId()) || !ids.add(asset.id()))
                throw new IOException("清单与动作 ID、骨骼不一致或 ID 重复");
            if (com.director.actor.animation.AnimationLibrary.getInstance().get(asset.id()).isPresent())
                throw new IOException("与内置动作 ID 冲突 "+asset.id());
        }
        checkConflicts(m.packId(),ids,previous);
    }

    private void checkConflicts(String packId,java.util.Set<String> ids,Slot previous) throws IOException {
        for (var slot:slots) {
            if (!slot.active() || slot.equals(previous)) continue;
            if (slot.manifest().packId().equals(packId)) throw new IOException("已安装同 ID 资源包，请先检查版本");
            for (var entry:slot.manifest().entries())
                if (ids.contains(entry.assetId())) throw new IOException("动作 ID 已被其他全局包使用 "+entry.assetId());
        }
    }

    private void rescan() throws IOException {
        invalidateCache();
        refreshIfNeeded();
        if (lastFingerprint==null) throw new IOException("无法读取全局资源包目录");
    }
    private void requireCurrent(Slot slot) throws IOException {
        if (!slots.contains(slot) || Files.isSymbolicLink(slot.file())) throw new IOException("安装状态已变化，请刷新后重试");
    }
    private static Path available(Path dir,String stem,String suffix) {
        var target=dir.resolve(stem+suffix);
        for (int n=2;Files.exists(target,java.nio.file.LinkOption.NOFOLLOW_LINKS);n++)
            target=dir.resolve(stem+"_"+n+suffix);
        return target;
    }
    private static Path archive(Path file) throws IOException {
        String name=file.getFileName().toString();
        String ext=AnimationPackIO.FILE_EXTENSION;
        return Files.move(file,available(file.getParent(),name.substring(0,name.length()-ext.length()),ext+DISABLED));
    }

    /** Only change global availability. Never remove local copies or edit timeline bindings. */
    public synchronized void setActive(Slot slot,boolean enabled) throws IOException {
        rescan();
        requireCurrent(slot);
        if (slot.active()==enabled) throw new IOException("安装状态已变化");
        if (!enabled) archive(slot.file());
        else {
            validateInstall(AnimationPackIO.inspectPack(slot.file()),null);
            String name=slot.file().getFileName().toString();
            String ext=AnimationPackIO.FILE_EXTENSION;
            String stem=name.substring(0,name.length()-DISABLED.length()-ext.length());
            Files.move(slot.file(),available(slot.file().getParent(),stem,ext));
        }
        invalidateCache();
        refreshIfNeeded();
    }

    /**
     * Exports {@code asset} as a portable {@code .dirpack} directly inside the global packs folder
     * so it is immediately available across all worlds and projects.
     */
    public synchronized Path saveAssetAsGlobalPack(
            String packName,
            String category,
            String author,
            String description,
            List<String> tags,
            AnimationAsset asset,
            AnimationAssetLibrary activeLibrary) throws IOException {
        return saveAssetAsGlobalPack(packName,category,author,description,tags,asset,activeLibrary,"1.0.0");
    }

    public synchronized Path saveAssetAsGlobalPack(String packName,String category,String author,
            String description,List<String> tags,AnimationAsset asset,AnimationAssetLibrary activeLibrary,
            String version) throws IOException {
        return saveAssetAsGlobalPack(packName,category,author,description,tags,asset,activeLibrary,version,null);
    }

    public synchronized Path saveAssetAsGlobalPack(String packName,String category,String author,
            String description,List<String> tags,AnimationAsset asset,AnimationAssetLibrary activeLibrary,
            String version,PackCover cover) throws IOException {
        return saveAssetAsGlobalPack(packName,category,author,description,tags,asset,activeLibrary,version,cover,
                AnimationPackManifest.Terms.EMPTY);
    }

    public synchronized Path saveAssetAsGlobalPack(String packName,String category,String author,
            String description,List<String> tags,AnimationAsset asset,AnimationAssetLibrary activeLibrary,
            String version,PackCover cover,AnimationPackManifest.Terms terms) throws IOException {
        Objects.requireNonNull(asset, "asset");
        Path dir=getPacksDirectory().toAbsolutePath().normalize();
        Files.createDirectories(dir);
        rescan();
        String safeName=sanitizeFileBase(packName==null || packName.isBlank() ? asset.name() : packName);
        String stem=safeName;
        for (int n=2;active(packIdForName(stem))!=null || Files.exists(dir.resolve(stem+AnimationPackIO.FILE_EXTENSION),
                java.nio.file.LinkOption.NOFOLLOW_LINKS);n++) stem=safeName+"_"+n;
        Path target=dir.resolve(stem+AnimationPackIO.FILE_EXTENSION);
        String packId=packIdForName(stem);
        if (activeLibrary!=null && activeLibrary.isReadOnlySnapshot()) throw new IOException("不能修改只读动画库");
        if (com.director.actor.animation.AnimationLibrary.getInstance().get(asset.id()).isPresent())
            throw new IOException("与内置动作 ID 冲突 "+asset.id());
        checkConflicts(packId,java.util.Set.of(asset.id()),null);
        AnimationPackIO.exportPack(
                target, packId,
                packName == null || packName.isBlank() ? asset.name() : packName.trim(),
                author == null ? "" : author.trim(),
                version,
                category == null ? "" : category.trim(),
                description == null ? "" : description.trim(),
                tags == null ? List.of() : tags,
                List.of(asset),List.of(),cover,terms);
        invalidateCache();
        if (activeLibrary != null) {
            syncInto(activeLibrary);
        } else {
            refreshIfNeeded();
        }
        return target;
    }

    private void refreshIfNeeded() {
        Path dir = getPacksDirectory().toAbsolutePath().normalize();
        if (!Files.isDirectory(dir)) {
            resetLinks();
            cachedAssets = List.of();
            cachedPackCount = 0;
            manifests=List.of();
            slots=List.of();
            dependencyStates=java.util.Map.of();
            graph=new PackDependencies(slots,dependencyStates);
            covers.clear();
            lastFingerprint = null;
            return;
        }
        List<Path> packFiles = new ArrayList<>();
        StringBuilder fp = new StringBuilder();
        try (var stream = Files.list(dir)) {
            stream.filter(p->Files.isRegularFile(p,java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(AnimationPackIO.FILE_EXTENSION)
                            || p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(AnimationPackIO.FILE_EXTENSION+DISABLED))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .forEach(p -> {
                        packFiles.add(p);
                        try {
                            fp.append(p.getFileName()).append(':')
                                    .append(Files.size(p)).append(':')
                                    .append(Files.getLastModifiedTime(p).toMillis()).append(';');
                        } catch (IOException ignored) {
                        }
                    });
        } catch (IOException e) {
            LOGGER.warn("[GlobalAnimationPackStore] Failed listing {}: {}", dir, e.getMessage());
            return;
        }

        String currentFp = fp.toString();
        if (currentFp.equals(lastFingerprint)) {
            return;
        }

        List<AnimationAsset> loaded = new ArrayList<>();
        resetLinks();
        covers.clear();
        var scanned=new ArrayList<Slot>();
        int validPacks = 0;
        var summaries=new ArrayList<AnimationPackManifest>();
        for (Path packFile : packFiles) {
            try {
                var inspected = AnimationPackIO.inspectPack(packFile);
                if (inspected.cover()!=null) covers.put(packFile,inspected.cover().thumbnail());
                boolean enabled=!packFile.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(DISABLED);
                scanned.add(new Slot(packFile,inspected.manifest(),enabled,Files.size(packFile),
                        Files.getLastModifiedTime(packFile),inspected.warnings()));
                if (!enabled || !inspected.warnings().isEmpty()) continue;
                var source=inspected.manifest();
                for (int i=0;i<inspected.assets().size();i++) {
                    var asset=inspected.assets().get(i);
                    var entry=source.entries().get(i);
                    var key=new Key(source.packId(),entry.assetId());
                    boolean valid=entry.assetId().equals(asset.id()) && entry.rigId().equals(asset.rigId());
                    sources.put(key,valid && !sources.containsKey(key)?asset:null);
                }
                loaded.addAll(inspected.assets());
                summaries.add(inspected.manifest());
                validPacks++;
            } catch (Exception e) {
                LOGGER.warn("[GlobalAnimationPackStore] Skipping invalid pack {}: {}", packFile.getFileName(), e.getMessage());
            }
        }
        slots=List.copyOf(scanned);
        var states=new java.util.HashMap<String,DependencyStatus>();
        for (var slot:slots) {
            String id=slot.manifest().packId();
            if (!slot.active()) states.putIfAbsent(id,DependencyStatus.DISABLED);
            else if (slot.warnings().isEmpty()) states.put(id,DependencyStatus.ACTIVE);
            else if (states.get(id)!=DependencyStatus.ACTIVE) states.put(id,DependencyStatus.INVALID);
        }
        dependencyStates=java.util.Map.copyOf(states);
        graph=new PackDependencies(slots,dependencyStates);
        cachedAssets = List.copyOf(loaded);
        cachedPackCount = validPacks;
        manifests=List.copyOf(summaries);
        lastFingerprint = currentFp;
    }

    public static String packIdForName(String name) {
        return "pack:"+sanitizeFileBase(name).toLowerCase(Locale.ROOT);
    }

    private static String sanitizeFileBase(String raw) {
        String cleaned = raw == null ? "action" : raw.trim().replaceAll("[^a-zA-Z0-9\\u4e00-\\u9fa5_.-]+", "_");
        cleaned = cleaned.replaceAll("^_+|_+$", "");
        return cleaned.isEmpty() ? "action" : cleaned;
    }
}
