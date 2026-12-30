package com.director.ui.actor.pose;

import com.director.actor.Actor;
import com.director.actor.animation.*;
import com.director.actor.animation.asset.*;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.rig.skeleton.*;
import java.util.*;

/** Read-only metadata browsing. Does not sample poses or mutate assets/selection. */
public final class ActorAnimationCatalog {
    public enum Source { PROJECT, BUILTIN }
    public record Entry(String id, String name, String rigName, AnimationData.Purpose purpose,
                        Source source, boolean compatible,
                        ActorRigCompatibility.CompatibilityLevel compatibilityLevel,String keywords) {
        public Entry(String id,String name,String rigName,AnimationData.Purpose purpose,Source source,
                     boolean compatible,ActorRigCompatibility.CompatibilityLevel level) {
            this(id,name,rigName,purpose,source,compatible,level,"");
        }
        public Entry(String id, String name, String rigName, AnimationData.Purpose purpose,
                     Source source, boolean compatible) {
            this(id, name, rigName, purpose, source, compatible,
                    compatible ? ActorRigCompatibility.CompatibilityLevel.PLAYBACK_MAPPED
                            : ActorRigCompatibility.CompatibilityLevel.INCOMPATIBLE);
        }
        public boolean editable() { return compatibilityLevel.canEdit(); }
        public boolean isPose() { return purpose == AnimationData.Purpose.STATIC_POSE; }
        public ActorPresetCategory category() {
            return ActorPresetCategory.of(id, purpose, source == Source.PROJECT);
        }
        public boolean matches(String query) {
            String text=query==null?"":query.strip().toLowerCase(Locale.ROOT);
            return text.isEmpty() || (name+" "+id+" "+rigName+" "+purpose.label()+" "+category().name()+" "+keywords)
                    .toLowerCase(Locale.ROOT).contains(text);
        }
    }
    private ActorAnimationCatalog() {}
    /** One current context per browser, not a global map retaining old worlds/actors. */
    public static final class Cache {
        private AnimationAssetLibrary project;
        private AnimationLibrary builtin;
        private net.minecraft.util.Language language;
        private long projectRevision=-1, builtinRevision=-1;
        private RigDefinition rig;
        private com.director.actor.ActorType type;
        private List<Entry> rows;
        private List<Entry> filteredInput, filtered;
        private String query, excluded;
        private Source source;
        private AnimationData.Purpose purpose;
        private ActorPresetCategory category;
        private boolean compatible;

        public List<Entry> entries(AnimationAssetLibrary library,AnimationLibrary builtins,Actor actor) {
            var nextRig=ActorRigCompatibility.resolveRig(actor).orElse(null);
            var nextType=actor==null?null:actor.getType();
            long nextBuiltinRevision=builtins==null?0:builtins.revision();
            var currentLanguage=net.minecraft.util.Language.getInstance();
            if(rows==null || language!=currentLanguage || project!=library || builtin!=builtins || projectRevision!=library.revision()
                    || builtinRevision!=nextBuiltinRevision || rig!=nextRig || type!=nextType) {
                rows=ActorAnimationCatalog.entries(library,builtins==null?List.of():builtins.getAllAnimations(),actor);
                language=currentLanguage; project=library; builtin=builtins; projectRevision=library.revision();
                builtinRevision=nextBuiltinRevision; rig=nextRig; type=nextType;
            }
            return rows;
        }
        public List<Entry> filter(List<Entry> entries,String query,Source source,AnimationData.Purpose purpose,
                                  boolean compatibleOnly,String excludedId) {
            return filter(entries, query, source, purpose, null, compatibleOnly, excludedId);
        }
        public List<Entry> filter(List<Entry> entries,String query,Source source,AnimationData.Purpose purpose,
                                  ActorPresetCategory category, boolean compatibleOnly,String excludedId) {
            if(filtered==null || filteredInput!=entries || !Objects.equals(this.query,query)
                    || this.source!=source || this.purpose!=purpose || this.category!=category
                    || compatible!=compatibleOnly
                    || !Objects.equals(excluded,excludedId)) {
                filtered=ActorAnimationCatalog.filter(entries,query,source,purpose,category,compatibleOnly,excludedId);
                filteredInput=entries; this.query=query; this.source=source; this.purpose=purpose;
                this.category=category; compatible=compatibleOnly; excluded=excludedId;
            }
            return filtered;
        }
    }
    public static List<Entry> entries(AnimationAssetLibrary library,Collection<AnimationData> builtins,Actor actor) {
        var entries=new LinkedHashMap<String,Entry>();
        for(var asset:library.all()) {
            var level = ActorRigCompatibility.evaluateAsset(actor, asset);
            entries.put(asset.id(),new Entry(asset.id(),asset.name(),asset.rig().displayName(),asset.purpose(),
                    Source.PROJECT, level.canPlay(), level,
                    asset.author()+" "+asset.category()+" "+String.join(" ",asset.tags())));
        }
        for(var animation:builtins) {
            var level = ActorRigCompatibility.evaluateBuiltin(actor, animation);
            String name=animation.getName();
            if (animation.getSource()==AnimationData.AnimationSource.BUILT_IN)
                name=net.minecraft.util.Language.getInstance().get("gui.director.actor.motion."+animation.getId(),name);
            entries.putIfAbsent(animation.getId(),new Entry(animation.getId(),name,
                    "内置动作",animation.purpose(),Source.BUILTIN, level.canPlay(), level));
        }
        return List.copyOf(entries.values());
    }
    public static List<Entry> filter(List<Entry> entries,String query,Source source,AnimationData.Purpose purpose,
                                     boolean compatibleOnly,String excludedId) {
        return filter(entries, query, source, purpose, null, compatibleOnly, excludedId);
    }

    public static List<Entry> filter(List<Entry> entries,String query,Source source,AnimationData.Purpose purpose,
                                     ActorPresetCategory category, boolean compatibleOnly,String excludedId) {
        return entries.stream().filter(e->e.matches(query) && (source==null || e.source()==source)
                && (purpose==null || e.purpose()==purpose)
                && (category==null || e.category()==category)
                && (!compatibleOnly || e.compatible())
                && !Objects.equals(e.id(),excludedId)).toList();
    }
}
