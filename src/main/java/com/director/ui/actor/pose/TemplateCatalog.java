package com.director.ui.actor.pose;

import com.director.actor.animation.pack.*;
import java.util.*;
import java.util.function.Function;

/** Entries retain their source for discovery. Preferences follow the recipe across packs and renames. */
final class TemplateCatalog {
    record Entry(PerformanceTemplate template,PerformanceTemplate publication,String source,String keywords,String metadata,String packId,PersonalTemplates.Item personal,String key,int count,
                 float duration,StoryLibrary.Theme theme,String summary) {}
    private record Identity(String pack,String version,PerformanceTemplate template) {}
    private final Function<String,String> tr;
    private final GlobalAnimationPackStore store;
    private final List<Entry> rows=new ArrayList<>();
    private final Map<String,StoryLibrary.Story> stories=new HashMap<>();
    private final Set<Identity> seen=new HashSet<>();

    TemplateCatalog(Function<String,String> tr,List<GlobalAnimationPackStore.Slot> slots,
                    List<AnimationPackManifest> session) {
        this(tr,slots,session,List.of());
    }

    TemplateCatalog(Function<String,String> tr,List<GlobalAnimationPackStore.Slot> slots,
                    List<AnimationPackManifest> session,List<PersonalTemplates.Item> personal) {
        this(tr,slots,session,personal,GlobalAnimationPackStore.getInstance());
    }

    TemplateCatalog(Function<String,String> tr,List<GlobalAnimationPackStore.Slot> slots,
                    List<AnimationPackManifest> session,List<PersonalTemplates.Item> personal,
                    GlobalAnimationPackStore store) {
        this.store=store;
        this.tr=tr;
        var featured=new StoryLibrary(tr).stories();
        for (var story:featured) stories.put(story.code(),story);
        for (var item:personal) add(item.template(),tr.apply("personal_scope")+
                (item.category().isEmpty()?"":" · "+item.category()),"","",item);
        for (var pack:session) add(pack);
        for (var slot:slots)
            if (slot.active() && slot.warnings().isEmpty()) add(slot.manifest());
        for (var story:featured) builtin("story_"+story.key(),story.code());
        var solo=com.director.actor.animation.ActorPerformance.GREETING;
        builtin("performance_greeting",new SoloTemplate(
                new com.director.actor.animation.ActorPerformance.Recipe(solo,1,1,false,0,.2f,.2f),1).encode());
        builtin("ensemble_example",EnsemblePanel.example(tr).encode());
        for (var scene:ActorDuet.Scene.values())
            builtin(duet(scene),new ActorDuet.Recipe(scene,1,.3f,false,true).encode());
        for (var theme:CrowdScene.Theme.values()) {
            var scene=new CrowdScene(theme,CrowdScene.Focus.CENTER,42,1,.6f,2,
                    new CrowdScene.Travel(3,3,.25f,true,4));
            var stage=new CrowdStage.Layout(theme.shape,8,2,4,42,30);
            var look=new CrowdWardrobe(CrowdWardrobe.Cast.PLAYERS,false,.1f,theme.gear,42);
            builtin(theme(theme),new CrowdScene.Template(scene,stage,look).encode());
        }
        for (var scene:ActorCrowd.Scene.values())
            builtin(cast(scene),new CrowdCastTemplate(new ActorCrowd.Settings(scene,42,.8f,.2f,1,1,true),
                    CrowdCastTemplate.Focus.NONE,.75f,null).encode());
        for (var gear:List.of(CrowdWardrobe.Gear.WORK,CrowdWardrobe.Gear.GUARD))
            builtin("stage_"+lower(gear.name()),new CrowdWardrobe(CrowdWardrobe.Cast.MIXED,false,.1f,gear,42).encode());
    }

    private static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
    private static String duet(ActorDuet.Scene scene) {
        return "duet_"+(scene==ActorDuet.Scene.GOODBYE?"bye":lower(scene.name()));
    }
    private static String cast(ActorCrowd.Scene scene) {
        return "crowd_"+(scene==ActorCrowd.Scene.AUDIENCE?"watch":lower(scene.name()));
    }
    private static String theme(CrowdScene.Theme theme) {
        return "stage_"+(theme==CrowdScene.Theme.WORK?"worksite":lower(theme.name()));
    }
    private void builtin(String key,String code) {
        add(new PerformanceTemplate(tr.apply(key),code),tr.apply("browser_builtin"),"","");
    }
    private void add(AnimationPackManifest pack) {
        String source=pack.name()+" · "+pack.version();
        String metadata=lower(String.join(" ",pack.packId(),pack.author(),pack.category(),String.join(" ",pack.tags())));
        for (var t:pack.templates()) {
            if (seen.add(new Identity(pack.packId(),pack.version(),t))) add(t,source,metadata,pack.packId());
        }
    }
    private String wardrobe(CrowdWardrobe w) {
        return tr.apply("stage_"+lower(w.cast().name()))+" "+
                tr.apply("stage_"+(w.gear()==CrowdWardrobe.Gear.NONE?"empty":lower(w.gear().name())));
    }
    private void add(PerformanceTemplate t,String source,String metadata,String packId) {
        add(t,source,metadata,packId,null);
    }
    private void add(PerformanceTemplate t,String source,String metadata,String packId,PersonalTemplates.Item personal) {
        // Loading and personal copies use snapshots. Re-publishing must preserve the original links.
        var publication=t;
        if (t.linked()) {
            t=store.resolveTemplate(t).orElse(null);
            if (t==null) return;
        }
        var story=stories.get(t.code());
        String summary=story==null?"":tr.apply("story_"+story.key()+"_hint");
        String theme=story==null?"":tr.apply("story_theme_"+lower(story.theme().name()));
        int count=0;
        float duration=0;
        String details=switch(t.kind()) {
            case SOLO -> {
                var solo=SoloTemplate.decode(t);
                var recipe=solo.recipe();
                count=1;
                duration=recipe.duration()/solo.speed();
                var preset=recipe.preset();
                if (recipe.customSteps()!=null) yield tr.apply("sequence_title")+" "+recipe.sequence().stream()
                        .map(s->s.embedded()!=null?s.embedded().name():s.destination()!=null?tr.apply("sequence_move"):
                                s.waiting()?tr.apply("sequence_wait"):s.motion())
                        .collect(java.util.stream.Collectors.joining(" "));
                yield tr.apply("performance_"+lower(preset.name()))+" "+String.join(" ",preset.motionIds());
            }
            case ENSEMBLE -> {
                var ensemble=EnsembleTemplate.decode(t.code());
                count=ensemble.roles().size();
                var terms=new StringJoiner(" ");
                for (var role:ensemble.roles()) {
                    duration=Math.max(duration,role.end());
                    terms.add(role.name()).add(tr.apply("performance_"+lower(role.recipe().preset().name())));
                    for (var step:role.recipe().sequence())
                        terms.add(step.embedded()!=null?step.embedded().name():step.destination()!=null?
                                tr.apply("sequence_move"):step.waiting()?tr.apply("sequence_wait"):step.motion());
                }
                if (ensemble.formation()!=null) terms.add(tr.apply("ensemble_"+lower(ensemble.formation().shape().name())));
                yield terms.toString();
            }
            case DUET -> {
                var duet=ActorDuet.Recipe.decode(t.code());
                var scene=duet.scene();
                count=2;
                duration=ActorDuet.plan(scene,0,duet.speed(),duet.pause(),duet.secondFirst(),duet.gaze()).end();
                yield tr.apply(duet(scene))+" "+String.join(" ",scene.actions);
            }
            case CAST -> {
                var c=CrowdCastTemplate.decode(t.code());
                yield tr.apply(cast(c.settings().scene()))+" "+(c.layout()==null?"":tr.apply("stage_"+lower(c.layout().shape())));
            }
            case CROWD -> {
                var c=CrowdScene.Template.decode(t.code());
                count=c.layout().count();
                yield tr.apply(theme(c.scene().theme()))+" "+tr.apply("stage_"+lower(c.layout().shape().name()))
                        +" "+wardrobe(c.wardrobe());
            }
            case WARDROBE -> wardrobe(CrowdWardrobe.decode(t.code()));
        };
        String kind=tr.apply("template_"+lower(t.kind().name()));
        String key=t.preferenceKey();
        rows.add(new Entry(t,publication,source,lower(String.join(" ",t.name(),kind,details,source,theme,summary,key)),
                metadata,packId,personal,key,count,duration,story==null?null:story.theme(),summary));
    }

    List<Entry> filter(String query,PerformanceTemplate.Kind kind,int scope,ActorAssetShelf shelf) {
        return filter(query,kind,scope,shelf,null);
    }

    List<Entry> filter(String query,PerformanceTemplate.Kind kind,int scope,ActorAssetShelf shelf,String packId) {
        return filter(query,kind,scope,shelf,packId,null);
    }
    List<Entry> filter(String query,PerformanceTemplate.Kind kind,int scope,ActorAssetShelf shelf,String packId,String category) {
        return filter(query,kind,scope,shelf,packId,category,0,0);
    }

    List<Entry> filter(String query,PerformanceTemplate.Kind kind,int scope,ActorAssetShelf shelf,
                       String packId,String category,int theme,int count) {
        String[] terms=lower(query.strip()).split("\\s+");
        var result=new ArrayList<Entry>();
        Set<String> listed=new HashSet<>();
        outer: for (var entry:rows) {
            if (theme>0 && (entry.theme==null || theme>1 && entry.theme.ordinal()!=theme-2)) continue;
            if (count>0 && Math.min(5,entry.count)!=count) continue;
            if (packId!=null && !packId.equals(entry.packId)) continue;
            if (scope==3 && (entry.personal==null || category!=null && !category.equals(entry.personal.category()))) continue;
            var t=entry.template;
            if (kind!=null && kind!=t.kind()) continue;
            if (scope==1 && !shelf.favorite(entry.key()) || scope==2 && shelf.recentIndex(entry.key())<0) continue;
            for (String term:terms) if (!entry.keywords.contains(term) && !entry.metadata.contains(term)) continue outer;
            if ((scope==1 || scope==2) && !listed.add(entry.key())) continue;
            result.add(entry);
        }
        if (scope==2) result.sort(Comparator.comparingInt(e->shelf.recentIndex(e.key())));
        return List.copyOf(result);
    }

    static PerformanceCards.Demo preview(PerformanceTemplate t) {
        return switch(t.kind()) {
            case SOLO -> {
                var solo=SoloTemplate.decode(t);
                yield PerformanceCards.solo(solo.recipe(),solo.speed());
            }
            case ENSEMBLE -> EnsemblePanel.preview(EnsembleTemplate.decode(t.code()));
            case DUET -> {
                var d=ActorDuet.Recipe.decode(t.code());
                yield PerformanceCards.duet(d.scene(),d.speed(),d.pause(),d.secondFirst());
            }
            case CROWD -> {
                var c=CrowdScene.Template.decode(t.code());
                var scene=c.scene();
                // Skip the walk-in so even long entrances show a useful action immediately.
                yield PerformanceCards.scene(new CrowdScene(scene.theme(),scene.focus(),scene.seed(),scene.speed(),
                        scene.delay(),scene.repeats()),c.layout().count(),c.wardrobe().gear()==CrowdWardrobe.Gear.NONE);
            }
            case CAST -> PerformanceCards.crowd(CrowdCastTemplate.decode(t.code()).settings(),List.of());
            case WARDROBE -> null;
        };
    }
}
