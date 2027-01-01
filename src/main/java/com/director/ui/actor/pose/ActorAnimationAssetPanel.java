package com.director.ui.actor.pose;

import com.director.actor.animation.AnimationData;
import com.director.actor.animation.ActorPerformance;
import com.director.actor.animation.pack.GlobalAnimationPackStore;
import com.director.actor.animation.pack.AnimationPackIO;
import com.director.actor.animation.pack.AnimationPackManifest;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationMarker;
import com.director.actor.rig.skeleton.BoneDefinition;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.EntityAnimationClip;
import net.minecraft.client.resource.language.I18n;
import imgui.ImGui;
import imgui.type.ImString;
import imgui.type.ImFloat;

import java.util.List;
import java.util.UUID;

/** Project animation browser embedded in the Actor Pose tool. */
public final class ActorAnimationAssetPanel {
    private static final imgui.type.ImInt shelfView=new imgui.type.ImInt(), categoryView=new imgui.type.ImInt();
    private static final float[] rate={1};
    private static String rateOwner;
    private static boolean cards=true;
    private static final PerformanceCards soloCards=new PerformanceCards();
    private static final PerformanceCards duetCards=new PerformanceCards();
    private static final PerformanceCards crowdCards=new PerformanceCards();
    private static final ActorAssetNavigation navigation=new ActorAssetNavigation();
    static void showTemplate(com.director.actor.animation.pack.PerformanceTemplate.Kind kind) {
        navigation.request(kind);
    }
    public static void showLibrary() { navigation.request(ActorAssetNavigation.View.LIBRARY); }

    private static final ActorMotionThumbnail thumbnails=new ActorMotionThumbnail();
    private static final imgui.type.ImBoolean detached=new imgui.type.ImBoolean(false);
    private static TimelineModel browserOwner;
    private static boolean sequenceWindow;
    // The ImGui binding only holds a weak reference, including on the delivery frame.
    private static ActorMotionDrop dragging;
    private record PendingPack(java.nio.file.Path file,long size,java.nio.file.attribute.FileTime modified,
                               AnimationPackIO.InspectedPack inspection,ActorPackPreview demo,PackReview review) {}

    /** Recompute when the installed packs or the project change, not on every preview frame. */
    private static final class PackReview {
        private AnimationAssetLibrary library;
        private long revision;
        private AnimationPackIO.ConflictPolicy policy;
        private List<AnimationPackIO.Decision> decisions;
        private List<GlobalAnimationPackStore.Slot> slots;
        private String problem;

        List<AnimationPackIO.Decision> plan(AnimationPackIO.InspectedPack pack,AnimationAssetLibrary target,
                                            AnimationPackIO.ConflictPolicy choice) {
            if (library!=target || revision!=target.revision() || policy!=choice) {
                decisions=AnimationPackIO.plan(pack,target,choice);
                library=target;
                revision=target.revision();
                policy=choice;
            }
            return decisions;
        }

        String problem(AnimationPackIO.InspectedPack pack,GlobalAnimationPackStore store,GlobalAnimationPackStore.Slot prior) {
            if (slots!=store.slots()) {
                slots=store.slots();
                problem=null;
                try { store.validateInstall(pack,prior); }
                catch (java.io.IOException invalid) { problem=invalid.getMessage(); }
            }
            return problem;
        }
    }
    private static final imgui.type.ImInt conflictChoice=new imgui.type.ImInt(),packScope=new imgui.type.ImInt();
    private static final ImString packQuery=new ImString(192),pendingQuery=new ImString(192);
    private static PendingPack pendingPack;
    private static PublicationDraft pendingDraft;
    private static java.nio.file.Path draftOrigin,sourcePack;
    private static PackPublishing publishing=new PackPublishing(),actionPublishing=new PackPublishing();
    private static GlobalAnimationPackStore.Slot pendingToggle;
    private static final ImString packVersion=new ImString("1.0.0",48);
    private static ActorAssetShelf shelf;

    static EnsemblePanel ensemble=new EnsemblePanel();
    private static final SoloStagingPanel staging=new SoloStagingPanel();
    private static final SoloSequenceEditor sequence=new SoloSequenceEditor();
    private static int soloSection;
    private static ActorPerformance.Recipe loadedTiming;
    private static ActorPerformance performanceChoice=ActorPerformance.GREETING;
    private static final ImString performanceSearch=new ImString(128);
    private static final float[] magnitude={1}, tempo={1};
    private static final int[] cycles={1};
    private static ActorPackPreview performancePreview;
    private static AnimationAsset rehearsalAsset;
    private record PreviewKey(String rig,ActorPerformance.Recipe recipe,float speed) {}
    private static PreviewKey performanceKey;
    private static final int[] seed={0};
    private static final float[] fadeIn={.2f},fadeOut={.2f};
    private static final imgui.type.ImBoolean mirror=new imgui.type.ImBoolean(false);

    private static EntityAnimationClip selectedPerformance(TimelineModel model,UUID actorId,AnimationAssetLibrary library) {
        if (actorId==null || model.getSelectedItems().size()!=1) return null;
        var item=model.getSelectedItems().iterator().next();
        if (!(item instanceof com.director.timeline.model.entity.EntityTimelineClip wrapper)
                || !(wrapper.getEntityClip() instanceof EntityAnimationClip clip)
                || wrapper.getParentTrack()==null || wrapper.getParentTrack().getActorTrackPayload()==null
                || !actorId.equals(wrapper.getParentTrack().getActorTrackPayload().getActorId())) return null;
        return library.find(clip.getAnimationId()).map(AnimationAsset::recipe).isPresent() ? clip : null;
    }

    private static void loadRecipe(AnimationAsset motion,float speed) {
        loadRecipe(motion.recipe(),speed,motion.name());
    }

    private static SoloTemplate cachedSolo;
    private static String cachedCode;

    private static void soloTemplateButtons(String name,SoloTemplate solo) {
        if (name.length()>128 || name.chars().anyMatch(Character::isISOControl)) {
            ImGui.textWrapped(label("sequence_template_name"));
            return;
        }
        if (!solo.equals(cachedSolo)) {
            cachedSolo=solo;
            cachedCode=null;
            try { cachedCode=solo.encode(); }
            catch (IllegalArgumentException ignored) { /* explain portability limits below */ }
        }
        if (cachedCode==null) {
            boolean absolute=solo.recipe().sequence().stream().anyMatch(s->s.destination()!=null && !s.destination().relative());
            ImGui.textWrapped(label(absolute?"sequence_template_absolute":"sequence_template_limit"));
            return;
        }
        if (solo.recipe().customSteps()!=null) ImGui.textWrapped(label("sequence_template_hint"));
        PerformancePackPanel.addButton(name,cachedCode);
    }

    static void loadRecipe(ActorPerformance.Recipe recipe,float speed,String title) {
        performanceSearch.set("");
        soloSection=0;
        loadedTiming=recipe.clock()==null?null:recipe;
        performanceChoice=recipe.preset();
        if (recipe.customSteps()!=null) staging.clear();
        if (recipe.customSteps()!=null) sequence.load(recipe.preset(),recipe.customSteps(),title);
        else sequence.clear();
        soloCards.clear();
        tempo[0]=Math.clamp(speed,.25f,4);
        magnitude[0]=recipe.amplitude();
        cycles[0]=recipe.repeats();
        seed[0]=recipe.seed();
        fadeIn[0]=recipe.fadeIn();
        fadeOut[0]=recipe.fadeOut();
        mirror.set(recipe.mirror());
    }

    private static void switchSoloSection(int next) {
        if (next==soloSection) return;
        sequence.cancelPick();
        staging.cancelRouting();
        SoloRehearsal.stop();
        soloSection=next;
        ImGui.setScrollY(0);
    }

    private static void performanceControls(TimelineModel model,AnimationAssetLibrary library,UUID actorId,
                                            com.director.actor.rig.skeleton.RigDefinition rig,boolean readOnly) {
        var target=selectedPerformance(model,actorId,library);
        int next=ActorAssetNavigation.row("soloSection",soloSection,new String[]{
                label("solo_actions"),label("solo_settings"),label("solo_trial")});
        switchSoloSection(next);
        if (soloSection==0) {
            if (target!=null && ImGui.button(label("load_clip"),-1,0))
                loadRecipe(library.find(target.getAnimationId()).orElseThrow(),target.getSpeed());
            if (selected!=null && selected.recipe()!=null && ImGui.button(label("load_asset"),-1,0))
                loadRecipe(selected,1);
            if (!sequenceWindow && ImGui.button(label("sequence_window"),-1,0)) {
                browserOwner=model;
                detached.set(true);
                sequenceWindow=true;
            }
            if (!sequence.active()) {
                ImGui.setNextItemWidth(-1);
                if (ImGui.inputTextWithHint("##performanceSearch",label("performance_search"),performanceSearch))
                    soloCards.clear();
                if (!performanceSearch.get().isEmpty() && ImGui.smallButton(label("performance_clear"))) {
                    performanceSearch.set("");
                    soloCards.clear();
                }
                var presets=PerformanceCards.findSolo(performanceSearch.get(),ActorAnimationAssetPanel::performanceName);
                if (presets.isEmpty()) {
                    ImGui.textWrapped(label("performance_empty"));
                } else {
                    var names=presets.stream().map(ActorAnimationAssetPanel::performanceName).toArray(String[]::new);
                    var choice=new imgui.type.ImInt(presets.indexOf(performanceChoice));
                    soloCards.draw("soloCards",choice,names,index->PerformanceCards.solo(
                            new ActorPerformance.Recipe(presets.get(index),magnitude[0],cycles[0],
                                    mirror.get(),seed[0],fadeIn[0],fadeOut[0]),tempo[0]));
                    int i=choice.get();
                    if (i>=0) performanceChoice=presets.get(i);
                }
                if (!presets.contains(performanceChoice))
                    ImGui.textWrapped(label("solo_current")+" · "+performanceName(performanceChoice));
            }
        }
        var preset=soloSection==0?sequence.controls(performanceChoice,library):sequence.preset(performanceChoice);
        String title=sequence.active()?sequence.name():performanceName(preset);
        if (title.isBlank()) title=label("sequence_title");
        final String assetName=title;
        if (soloSection==1) {
            ImGui.sliderFloat(label("rate")+"##performance",tempo,.25f,4,"%.2fx",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
            ImGui.sliderFloat(label("magnitude"),magnitude,.1f,1.5f,"%.2fx",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
            ImGui.sliderInt(label("cycles"),cycles,1,8);
            cycles[0]=Math.clamp(cycles[0],1,8);
            ImGui.checkbox(label("mirror"),mirror);
            ImGui.sliderInt(label("variant_seed"),seed,0,9999);
            seed[0]=Math.clamp(seed[0],0,9999);
            ImGui.sliderFloat(label("fade_in"),fadeIn,0,2,"%.2f s",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
            ImGui.sliderFloat(label("fade_out"),fadeOut,0,2,"%.2f s",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
            if (!Float.isFinite(magnitude[0])) magnitude[0]=1;
            if (!Float.isFinite(tempo[0])) tempo[0]=1;
            if (!Float.isFinite(fadeIn[0])) fadeIn[0]=.2f;
            if (!Float.isFinite(fadeOut[0])) fadeOut[0]=.2f;
        }
        var draft=new com.director.actor.animation.ActorPerformance.Recipe(preset,magnitude[0],cycles[0],
                mirror.get(),seed[0],fadeIn[0],fadeOut[0],sequence.active()?sequence.snapshot():null);
        var recipe=SoloSequenceEditor.restoreTiming(draft,loadedTiming);
        if (loadedTiming!=null && recipe.clock()==null && recipe.preset()==loadedTiming.preset()
                && (recipe.customSteps()!=null)==(loadedTiming.customSteps()!=null))
            ImGui.textWrapped(label("solo_clock_changed"));
        if (soloSection!=0) ImGui.textWrapped(assetName+" · "+recipe.sequence().size()+" "+label("solo_steps"));
        if (soloSection==1) soloTemplateButtons(assetName,new SoloTemplate(recipe,tempo[0]));
        if (rig!=com.director.actor.rig.skeleton.ArticulatedPlayerRig.DEFINITION &&
                rig!=com.director.actor.rig.skeleton.HumanoidRig.DEFINITION) {
            ImGui.textWrapped(label("performance_rig"));
            return;
        }
        boolean trial=soloSection==2;
        float previewSpeed=trial?staging.draw(model,actorId,recipe,tempo[0]):tempo[0];
        if (trial && staging.routeControls(model,actorId,recipe,sequence,readOnly)) {
            SoloRehearsal.stop();
            return;
        }
        var range=trial?null:sequence.previewRange(recipe);
        float duration=range==null?recipe.duration():range.end()-range.start();
        ImGui.textDisabled(String.format(java.util.Locale.ROOT,"%s · %.2f s · %.3fx",
                label(trial?"solo_full":"solo_local"),duration/previewSpeed,previewSpeed));
        var key=new PreviewKey(rig.id(),recipe,previewSpeed);
        if (!key.equals(performanceKey)) {
            AnimationAsset demo;
            try { demo=recipe.bake("preview:performance",assetName,rig); }
            catch (IllegalArgumentException invalid) {
                SoloRehearsal.stop();
                ImGui.textWrapped(invalid.getMessage());
                return;
            }
            rehearsalAsset=demo;
            performancePreview=new ActorPackPreview(List.of(demo));
            performanceKey=key;
        }
        try {
            if (!trial || !SoloRehearsal.draw(model,actorId,rehearsalAsset,previewSpeed,staging,readOnly))
                performancePreview.draw(previewSpeed,false,true,range);
        } catch (IllegalArgumentException ex) {
            SoloRehearsal.stop();
            ImGui.textWrapped(ex.getMessage());
        }
        ImGui.beginDisabled(readOnly || library.isReadOnlySnapshot());
        boolean save=soloSection==1 && sequence.active() && ImGui.button(label("sequence_save"),-1,0);
        ImGui.beginDisabled(!staging.valid());
        boolean add=trial && ImGui.button(label(staging.timing()==SoloStaging.Timing.PLAYHEAD?"performance_add":"solo_insert"),-1,0);
        ImGui.endDisabled();
        if (trial && target!=null) ImGui.textWrapped(label("update_hint")+" · "+target.getName());
        boolean update=trial && target!=null && ImGui.button(label("update_clip"),-1,0);
        ImGui.endDisabled();
        if (soloSection==0 && sequence.active()) {
            int shortcut=ActorAssetNavigation.row("sequenceNext",-1,new String[]{label("solo_settings"),label("solo_trial")});
            if (shortcut>=0) switchSoloSection(shortcut+1);
        }
        if (save || add || update) run(()->{
            SoloRehearsal.stop();
            String id=ActorAnimationAssetEditing.uniqueId(library,"project:"+preset.name().toLowerCase(java.util.Locale.ROOT));
            var motion=recipe.bake(id,assetName,rig);
            if (save) ActorAnimationAssetEditing.savePerformanceAsset(model,library,motion);
            else {
                var track=ActorAnimationAssetEditing.resolveActorTrack(model,actorId);
                if (update) ActorMotionDrop.savePerformance(model,track,target.getStartTime(),library,motion,tempo[0],target);
                else ActorMotionDrop.stage(model,track,model.getCurrentTime(),library,motion,tempo[0],null,
                        staging.timing(),staging.gaze(),staging.atStops());
            }
            selectAsset(motion,library);
            remember(id);
        });
    }

    private static final imgui.type.ImInt duetScene=new imgui.type.ImInt();
    private static final imgui.type.ImBoolean duetSwap=new imgui.type.ImBoolean(false),duetGaze=new imgui.type.ImBoolean(true);
    private static final float[] duetSpeed={1},duetPause={.2f};
    private static UUID partnerTrack,editingDuet,editingLead;
    private static int duetSection,crowdSection;

    private static int performanceSection(String id,int current,boolean formation) {
        var tabs=new java.util.ArrayList<>(List.of(label("cast_bindings"),label("act_rhythm")));
        if (formation) tabs.add(label("cast_layout"));
        tabs.add(label("solo_trial"));
        int next=ActorAssetNavigation.row(id,current,tabs.toArray(String[]::new));
        if (next!=current) {
            SoloRehearsal.stop();
            ImGui.setScrollY(0);
        }
        return next;
    }

    static void loadDuet(ActorDuet.Recipe recipe) {
        editingDuet=null;
        duetSection=0;
        SoloRehearsal.stop();
        duetScene.set(recipe.scene().ordinal());
        duetSpeed[0]=recipe.speed();
        duetPause[0]=recipe.pause();
        duetSwap.set(recipe.secondFirst());
        duetGaze.set(recipe.gaze());
    }

    private static void duetControls(TimelineModel model,UUID actorId,boolean readOnly) {
        duetSection=performanceSection("duetSections",duetSection,false);
        boolean casting=duetSection==0, rhythm=duetSection==1;
        if (casting) duetCards.draw("duetCards",duetScene,new String[]{label("duet_hello"),label("duet_talk"),label("duet_bye")},
                index->PerformanceCards.duet(ActorDuet.Scene.values()[index],duetSpeed[0],duetPause[0],duetSwap.get()));
        TimelineTrack first;
        try { first=ActorAnimationAssetEditing.resolveActorTrack(model,actorId); }
        catch (IllegalArgumentException e) { ImGui.textWrapped(e.getMessage()); return; }
        var partners=model.getAllTracks().stream().filter(t->t.getType()==com.director.timeline.model.TrackType.ACTOR &&
                t.getActorTrackPayload()!=null && t.getActorTrackPayload().getActorId()!=null &&
                !actorId.equals(t.getActorTrackPayload().getActorId())).toList();
        if (partners.isEmpty()) { ImGui.textWrapped(label("duet_missing")); return; }
        var batch=ActorDuetBatch.selected(model,first);
        if (editingDuet!=null && (batch==null || !batch.id().equals(editingDuet) || !first.getId().equals(editingLead))) {
            editingDuet=null;
            duetSection=0;
            SoloRehearsal.stop();
            ImGui.textWrapped(label("act_selection_changed"));
            return;
        }
        if (casting && batch!=null) {
            ImGui.textWrapped(label("duet_selected")+" · "+batch.second().getName());
            ImGui.beginDisabled(readOnly);
            if (ImGui.button(label("duet_select"),-1,0)) batch.select(model);
            if (ImGui.button(label("duet_move"),-1,0)) run(()->batch.move(model,model.getCurrentTime()));
            if (ImGui.button(label("duet_load"),-1,0)) {
                editingDuet=batch.id();
                editingLead=first.getId();
                partnerTrack=batch.second().getId();
                duetScene.set(batch.scene().ordinal());
                duetSwap.set(batch.swapped());
                duetSpeed[0]=Math.clamp(batch.motions().getFirst().getSpeed(),.25f,4);
                duetPause[0]=Math.clamp(batch.motions().get(1).getStartTime()-batch.motions().getFirst().getEndTime(),0,2);
            }
            ImGui.endDisabled();
        }
        boolean editing=editingDuet!=null;
        if (editing) {
            duetGaze.set(!batch.looks().isEmpty());
            ImGui.textWrapped(label("duet_retime_hint"));
        }
        String[] options=new String[partners.size()+1];
        options[0]=label("duet_partner");
        var choice=new imgui.type.ImInt();
        for (int i=0;i<partners.size();i++) {
            var t=partners.get(i);
            var actor=com.director.actor.ActorRegistryManager.getInstance().getActor(t.getActorTrackPayload().getActorId());
            options[i+1]=(i+1)+" · "+actor.map(com.director.actor.Actor::getName).orElse("?")+" / "+t.getName();
            if (t.getId().equals(partnerTrack)) choice.set(i+1);
        }
        ImGui.textWrapped("A · "+first.getName());
        if (casting) {
            ImGui.setNextItemWidth(-1);
            ImGui.combo("##partner",choice,options);
        } else ImGui.textWrapped(choice.get()==0?options[0]:"B · "+options[choice.get()]);
        var second=choice.get()==0 ? null : partners.get(choice.get()-1);
        partnerTrack=second==null ? null : second.getId();
        if (rhythm) {
            ImGui.sliderFloat(label("rate")+"##duet",duetSpeed,.25f,4,"%.2fx",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
            ImGui.sliderFloat(label("duet_pause"),duetPause,0,2,"%.2f s",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
            ImGui.checkbox(label("duet_swap"),duetSwap);
            ImGui.beginDisabled(editing);
            ImGui.checkbox(label("duet_gaze"),duetGaze);
            ImGui.endDisabled();
            PerformancePackPanel.addButton(label(switch(ActorDuet.Scene.values()[duetScene.get()]) {
                case HELLO -> "duet_hello";
                case TALK -> "duet_talk";
                case GOODBYE -> "duet_bye";
            }),new ActorDuet.Recipe(ActorDuet.Scene.values()[duetScene.get()],duetSpeed[0],duetPause[0],
                    duetSwap.get(),duetGaze.get()).encode());
            if (ImGui.button(label("duet_copy"),-1,0)) {
                var recipe=new ActorDuet.Recipe(ActorDuet.Scene.values()[duetScene.get()],duetSpeed[0],duetPause[0],
                        duetSwap.get(),duetGaze.get());
                ImGui.setClipboardText(recipe.encode());
                setStatus(com.director.ui.feedback.InlineNotice.Level.INFO,label("duet_copied"));
            }
        }
        if (casting && !editing && ImGui.button(label("duet_paste"),-1,0)) {
            try {
                var recipe=ActorDuet.Recipe.decode(ImGui.getClipboardText());
                loadDuet(recipe);
                setStatus(com.director.ui.feedback.InlineNotice.Level.INFO,label("duet_loaded"));
            } catch (IllegalArgumentException invalid) {
                setStatus(com.director.ui.feedback.InlineNotice.Level.ERROR,label("duet_invalid"));
            }
        }
        if (casting) return;
        ImGui.textWrapped(label(switch (ActorDuet.Scene.values()[duetScene.get()]) {
            case HELLO -> "duet_hello";
            case TALK -> "duet_talk";
            case GOODBYE -> "duet_bye";
        }));
        ActorDuet.Plan plan;
        try {
            plan=ActorDuet.plan(ActorDuet.Scene.values()[duetScene.get()],editing ? batch.start() : model.getCurrentTime(),
                    duetSpeed[0],duetPause[0],duetSwap.get(),duetGaze.get());
        } catch (IllegalArgumentException e) { ImGui.textWrapped(e.getMessage()); return; }
        ImGui.textDisabled(String.format(java.util.Locale.ROOT,"%.2f – %.2f s · %.2fx",plan.start(),plan.end(),plan.speed()));
        if (rhythm) for (var cue:plan.cues()) ImGui.textWrapped(String.format(java.util.Locale.ROOT,
                "%.2f – %.2f s   %s · %s",cue.start(),cue.end(),cue.second()?"B":"A",label("cue_"+cue.motion().getId())));
        if (rhythm) return;
        if (second==null) ImGui.textWrapped(label("act_choose_partner"));
        if (second!=null)
            SoloRehearsal.ensemble(model,new EnsembleRehearsal.Duet(first,second,plan,editing?batch:null),readOnly);
        ImGui.beginDisabled(readOnly || second==null);
        boolean add=ImGui.button(label(editing?"duet_apply":"duet_add"),-1,0);
        ImGui.endDisabled();
        if (editing && ImGui.button(label("duet_cancel"),-1,0)) {
            SoloRehearsal.stop();
            editingDuet=null;
        }
        if (add) run(()->{
            SoloRehearsal.stop();
            if (editing) {
                batch.rearrange(model,second,plan);
                editingDuet=null;
            } else ActorDuet.insert(model,first,second,plan);
            ActorAnimationTryOnSession.getInstance().stop();
        });
    }

    private static UUID crowdGroup,crowdTarget,editingCrowd;
    private static boolean crowdCamera,needsCastTarget;

    private static void setCastControls(ActorCrowd.Settings settings) {
        crowdScene.set(settings.scene().ordinal());
        crowdSeed[0]=settings.seed();
        crowdDelay[0]=settings.delay();
        crowdSpread[0]=settings.variation();
        crowdSpeed[0]=settings.speed();
        crowdCycles[0]=settings.repeats();
        crowdMix.set(settings.mix());
    }

    static void loadCast(CrowdCastTemplate template) {
        SoloRehearsal.stop();
        editingCrowd=null;
        crowdSection=0;
        crowdTarget=crowdGroup=null;
        setCastControls(template.settings());
        crowdCamera=template.focus()==CrowdCastTemplate.Focus.CAMERA;
        needsCastTarget=template.focus()==CrowdCastTemplate.Focus.ACTOR;
        crowdStrength[0]=template.strength();
        CrowdFormationPanel.loadPortable(template.layout());
    }
    private static final float[] crowdStrength={.75f};

    private static ActorCrowd.Gaze crowdGaze(boolean editing,boolean visible) {
        var actors=com.director.actor.ActorRegistryManager.getInstance().getAllActors();
        String[] options=new String[actors.size()+2];
        options[0]=label("crowd_existing");
        options[1]=label("crowd_camera");
        var choice=new imgui.type.ImInt(crowdCamera ? 1 : 0);
        for (int i=0;i<actors.size();i++) {
            var actor=actors.get(i);
            options[i+2]=label("crowd_focus")+" · "+actor.getName()+" ("+(i+1)+")";
            if (actor.getActorId().equals(crowdTarget)) choice.set(i+2);
        }
        if (crowdTarget!=null && choice.get()==0) needsCastTarget=true;
        if (visible) {
            ImGui.setNextItemWidth(-1);
            if (ImGui.combo("##crowdFocus",choice,options)) needsCastTarget=false;
        }
        crowdCamera=choice.get()==1;
        crowdTarget=choice.get()<2 ? null : actors.get(choice.get()-2).getActorId();
        if (choice.get()==0) return null;
        if (visible) ImGui.sliderFloat(label("crowd_strength"),crowdStrength,.05f,1,"%.2f",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
        if (visible && !editing && crowdTarget!=null) ImGui.textWrapped(label("crowd_exclude"));
        return new ActorCrowd.Gaze(crowdTarget,crowdStrength[0]);
    }
    private static final imgui.type.ImInt crowdScene=new imgui.type.ImInt();
    private static final imgui.type.ImBoolean crowdMix=new imgui.type.ImBoolean(true);
    private static final int[] crowdSeed={42},crowdCycles={1};
    private static final float[] crowdDelay={.8f},crowdSpread={.2f},crowdSpeed={1};

    private static String performanceName(com.director.actor.animation.ActorPerformance preset) {
        return label("performance_"+preset.name().toLowerCase(java.util.Locale.ROOT));
    }

    private static void crowdControls(TimelineModel model,AnimationAssetLibrary library,boolean readOnly) {
        crowdSection=performanceSection("crowdSections",crowdSection,true);
        boolean casting=crowdSection==0, rhythm=crowdSection==1, layout=crowdSection==2;
        if (casting && ImGui.button(label("cast_paste"),-1,0)) {
            try {
                loadCast(CrowdCastTemplate.decode(ImGui.getClipboardText()));
                setStatus(com.director.ui.feedback.InlineNotice.Level.INFO,label("cast_loaded"));
            } catch (IllegalArgumentException invalid) {
                setStatus(com.director.ui.feedback.InlineNotice.Level.ERROR,label("cast_invalid"));
            }
        }
        var selected=ActorCrowdBatch.selected(model);
        if (editingCrowd!=null && (selected==null || !selected.id().equals(editingCrowd))) {
            editingCrowd=null;
            CrowdFormationPanel.reset();
            crowdSection=0;
            SoloRehearsal.stop();
            ImGui.textWrapped(label("act_selection_changed"));
            return;
        }
        if (casting && selected!=null && editingCrowd==null) {
            ImGui.beginDisabled(readOnly || library.isReadOnlySnapshot());
            boolean load=ImGui.button(label("crowd_load"),-1,0);
            ImGui.endDisabled();
            if (load) run(()->{
                var settings=selected.settings();
                setCastControls(settings);
                needsCastTarget=false;
                crowdTarget=selected.gaze()==null?null:selected.gaze().target();
                crowdCamera=selected.gaze()!=null && crowdTarget==null;
                if (selected.gaze()!=null) crowdStrength[0]=selected.gaze().strength();
                CrowdFormationPanel.load(selected.setup().formation());
                editingCrowd=selected.id();
                SoloRehearsal.stop();
            });
        }
        var batch=editingCrowd==null?null:selected;
        com.director.actor.ActorGroup group=null;
        if (batch!=null) {
            ImGui.textWrapped(label("crowd_edit_hint")+" · "+batch.members().size());
            if (ImGui.button(label("duet_cancel")+"##crowd",-1,0)) {
                editingCrowd=null;
                CrowdFormationPanel.reset();
                SoloRehearsal.stop();
                return;
            }
        } else {
            var groups=com.director.actor.ActorRegistryManager.getInstance().getAllGroups();
            String[] names=new String[groups.size()+1];
            names[0]=label("crowd_tracks");
            var choice=new imgui.type.ImInt();
            for (int i=0;i<groups.size();i++) {
                var candidate=groups.get(i);
                names[i+1]=(i+1)+" · "+candidate.getName()+" ("+candidate.size()+")";
                if (candidate.getGroupId().equals(crowdGroup)) choice.set(i+1);
            }
            if (crowdGroup!=null && choice.get()==0) {
                choice.set(names.length);
                names=java.util.Arrays.copyOf(names,names.length+1);
                names[names.length-1]=label("act_missing_group");
            }
            if (casting) {
                ImGui.setNextItemWidth(-1);
                ImGui.combo("##crowdGroup",choice,names);
            } else ImGui.textWrapped(names[choice.get()]);
            if (choice.get()>groups.size()) {
                ImGui.textWrapped(label("act_missing_group"));
                return;
            }
            group=choice.get()==0 ? null : groups.get(choice.get()-1);
            crowdGroup=group==null ? null : group.getGroupId();
        }
        if (casting) {
            List<UUID> previewIds=new java.util.ArrayList<>();
            try {
                for (var track:batch==null?ActorCrowd.tracks(model,group):batch.tracks()) {
                    var payload=track.getActorTrackPayload();
                    if (payload==null || payload.getActorId()==null || payload.getActorId().equals(crowdTarget)) continue;
                    previewIds.add(payload.getActorId());
                    if (previewIds.size()==3) break;
                }
            } catch (IllegalArgumentException incompleteGroup) {
                // The normal cast validation below explains the missing or ambiguous track.
            }
            crowdCards.draw("crowdCards",crowdScene,new String[]{label("crowd_cheer"),label("crowd_watch"),label("crowd_party")},
                    index->PerformanceCards.crowd(new ActorCrowd.Settings(ActorCrowd.Scene.values()[index],crowdSeed[0],
                            crowdDelay[0],crowdSpread[0],crowdSpeed[0],crowdCycles[0],crowdMix.get()),previewIds));
        }
        if (rhythm) {
            ImGui.checkbox(label("crowd_mix"),crowdMix);
            ImGui.sliderInt(label("crowd_seed"),crowdSeed,0,9999);
            crowdSeed[0]=Math.clamp(crowdSeed[0],0,9999);
            int change=ActorAssetNavigation.row("assignmentSeed",-1,new String[]{label("act_previous"),label("act_next")});
            if (change>=0) crowdSeed[0]=ActorCrowd.shiftSeed(crowdSeed[0],change==0?-1:1);
            ImGui.sliderFloat(label("crowd_delay"),crowdDelay,0,5,"%.2f s",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
            ImGui.sliderFloat(label("crowd_spread"),crowdSpread,0,.5f,"±%.2fx",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
            ImGui.sliderFloat(label("rate")+"##crowd",crowdSpeed,.25f,4,"%.2fx",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
            ImGui.sliderInt(label("cycles")+"##crowd",crowdCycles,1,8);
            crowdCycles[0]=Math.clamp(crowdCycles[0],1,8);
        }
        var gaze=crowdGaze(batch!=null,casting);
        if (needsCastTarget) {
            ImGui.textWrapped(label("cast_target"));
            if (casting && ImGui.button(label("crowd_existing")+"##skipTarget")) needsCastTarget=false;
            return;
        }
        List<ActorCrowd.Part> parts;
        try {
            var tracks=batch==null?ActorCrowd.tracks(model,group):batch.tracks();
            if (gaze!=null && batch==null) tracks=gaze.excludeTarget(tracks);
            if (tracks.size()<2) { ImGui.textWrapped(label("crowd_need")); return; }
            var settings=new ActorCrowd.Settings(ActorCrowd.Scene.values()[crowdScene.get()],crowdSeed[0],
                    crowdDelay[0],crowdSpread[0],crowdSpeed[0],crowdCycles[0],crowdMix.get());
            parts=ActorCrowd.plan(tracks,batch==null?model.getCurrentTime():batch.setup().origin(),settings);
            if (batch==null) ActorCrowd.check(model,parts,gaze);
            else batch.check(model,parts,gaze);
        } catch (IllegalArgumentException e) { ImGui.textWrapped(e.getMessage()); return; }
        String sceneName=label(switch(parts.getFirst().settings().scene()) {
            case PARTY -> "crowd_party";
            case AUDIENCE -> "crowd_watch";
            case CHEER -> "crowd_cheer";
        });
        ImGui.textWrapped(sceneName+" · "+label("crowd_plan")+" · "+parts.size());
        ImGui.textDisabled(String.format(java.util.Locale.ROOT,"%.2f – %.2f s · %.2fx",
                parts.getFirst().start(),ActorCrowd.lastEnd(parts),parts.getFirst().speed()));
        if (casting) return;
        if (rhythm) {
            ImGui.beginChild("##crowdList",0,Math.min(172,parts.size()*ImGui.getTextLineHeightWithSpacing()*3+12),true);
            try {
                for (var part:parts) {
                    ImGui.textWrapped(part.name()+" · "+performanceName(part.recipe().preset())+
                            (part.recipe().mirror()?" · "+label("mirror"):""));
                    ImGui.textWrapped(String.format(java.util.Locale.ROOT,"%.2f – %.2f s · %s %.2fx · %s %.2fx",
                            part.start(),part.end(),label("magnitude"),part.recipe().amplitude(),label("rate"),part.speed()));
                }
            } finally { ImGui.endChild(); }
            return;
        }
        CrowdFormation formation;
        try { formation=CrowdFormationPanel.draw(batch,parts,layout); }
        catch (IllegalArgumentException invalid) { ImGui.textWrapped(invalid.getMessage()); return; }
        if (layout) return;
        SoloRehearsal.ensemble(model,new EnsembleRehearsal.Crowd(parts,gaze,batch,library,formation),readOnly || library.isReadOnlySnapshot());
        var template=new CrowdCastTemplate(parts.getFirst().settings(),
                gaze==null?CrowdCastTemplate.Focus.NONE:gaze.target()==null?CrowdCastTemplate.Focus.CAMERA:CrowdCastTemplate.Focus.ACTOR,
                gaze==null?.75f:gaze.strength(),formation==null?null:formation.settings());
        String code=template.encode();
        PerformancePackPanel.addButton(label("template_cast")+" · "+sceneName,code);
        if (ImGui.button(label("cast_copy"),-1,0)) ImGui.setClipboardText(code);
        ImGui.beginDisabled(readOnly || library.isReadOnlySnapshot());
        boolean insert=ImGui.button(label(batch==null?"crowd_add":"crowd_apply"),-1,0);
        ImGui.endDisabled();
        if (insert) run(()->{
            SoloRehearsal.stop();
            CrowdFormationPanel.confirm(batch,parts,formation);
            if (batch==null) {
                ActorCrowd.insert(model,library,parts,ActorAnimationAssetPanel::performanceName,gaze,formation);
                CrowdFormationPanel.reset();
            } else {
                batch.apply(model,library,parts,gaze,ActorAnimationAssetPanel::performanceName,formation);
                CrowdFormationPanel.reset();
                editingCrowd=null;
            }
            ActorAnimationTryOnSession.getInstance().stop();
        });
    }

    private static String label(String key) { return I18n.translate("gui.director.actor.assets."+key); }
    private static ActorAssetShelf shelf() {
        if (shelf==null) shelf=new ActorAssetShelf(net.minecraft.client.MinecraftClient.getInstance().runDirectory
                .toPath().resolve("config/director/actor-asset-shelf.json"));
        return shelf;
    }
    static void remember(String id) {
        if (!shelf().used(id)) setStatus(com.director.ui.feedback.InlineNotice.Level.WARNING,label("prefs_error"));
    }
    private static void beginTry(TimelineModel model,UUID actorId,String id) {
        var session=ActorAnimationTryOnSession.getInstance();
        if (session.start(model,actorId,id)) session.transport(id.equals(rateOwner)?rate[0]:1,false);
        else setStatus(com.director.ui.feedback.InlineNotice.Level.WARNING,label("compat_incompat_tip"));
    }

    private static final ImString targetId = new ImString(256);
    private static final ImString name = new ImString(256);
    private static final ImString search = new ImString(256);
    private static final imgui.type.ImBoolean compatibleOnly = new imgui.type.ImBoolean(true);
    private static final imgui.type.ImInt purposeFilter = new imgui.type.ImInt(0);
    private static final imgui.type.ImInt sourceFilter = new imgui.type.ImInt(0);
    private static final ImString importId = new ImString(256);
    private static final ImString soundId = new ImString(256);
    private static final ImFloat soundTime = new ImFloat(0f);
    private static final ImFloat soundVolume = new ImFloat(.8f);
    private static final ImFloat soundPitch = new ImFloat(1f);
    private static AnimationAsset selected;
    private static ActorAnimationCatalog.Entry selectedBuiltin;
    private static ActorAssetNavigation.Page messagePage;
    private static String message = "";
    private static com.director.ui.feedback.InlineNotice.Level messageLevel = com.director.ui.feedback.InlineNotice.Level.INFO;
    private static TimelineModel ownerModel;
    private static long ownerProjectRevision = Long.MIN_VALUE;
    private static UUID ownerActor;
    private static final java.util.Map<UUID, FilterState> actorFilterStates = new java.util.HashMap<>();
    private static ActorAnimationCatalog.Cache catalogCache=new ActorAnimationCatalog.Cache();
    private static String pendingConfirmTitle;
    private static int pendingConfirmRefs;
    private static Runnable pendingConfirmAction;
    private static boolean openConfirmModal;
    private static boolean openSavePackModal;
    private static String savePackError = "";
    private static final ImString packNameDraft = new ImString(128);
    private static final imgui.type.ImInt packCategoryIdx = new imgui.type.ImInt(0);
    private static final ImString packAuthorDraft = new ImString(64);
    private static final ImString packDescDraft = new ImString(256);
    private static final ImString packTagsDraft = new ImString(128);
    private static final imgui.type.ImBoolean installImportedPackGlobally = new imgui.type.ImBoolean(true);
    private static final String[] PACK_CATEGORIES = {"combat", "dance", "daily", "juggling", "locomotion", "custom"};

    private record FilterState(String search, int purpose, int source, boolean compatibleOnly) {}

    private ActorAnimationAssetPanel() {}

    /**
     * Clears pending modal confirmation callbacks and pack previews on project/actor switch or editor close
     * so stale lambdas never execute against a previous project.
     */
    public static void clearPendingModals() {
        pendingConfirmTitle = null;
        pendingConfirmRefs = 0;
        pendingConfirmAction = null;
        openConfirmModal = false;
        openSavePackModal = false;
        savePackError = "";
        pendingPack = null;
        pendingToggle=null;
        pendingDraft=null;
        draftOrigin=null;
        actionPublishing=new PackPublishing();
        staging.cancelRouting();
        ensemble.cancelRouting();
        SoloRehearsal.stop();
    }

    private static void resetProjectControls() {
        performanceChoice=ActorPerformance.GREETING;
        magnitude[0]=tempo[0]=1;
        seed[0]=0;
        cycles[0]=1;
        mirror.set(false);
        fadeIn[0]=fadeOut[0]=.2f;
        duetScene.set(0);
        duetSwap.set(false);
        duetGaze.set(true);
        duetSpeed[0]=1;
        duetPause[0]=.2f;
        crowdScene.set(0);
        crowdSeed[0]=42;
        crowdCycles[0]=1;
        crowdMix.set(true);
        crowdDelay[0]=.8f;
        crowdSpread[0]=.2f;
        crowdSpeed[0]=1;
        crowdStrength[0]=.75f;
        packNameDraft.set("");
        packAuthorDraft.set("");
        packDescDraft.set("");
        packTagsDraft.set("");
        packCategoryIdx.set(0);
        packQuery.set("");
        pendingQuery.set("");
        packScope.set(0);
        conflictChoice.set(0);
        soundId.set("");
        soundTime.set(0f);
        soundPitch.set(1f);
        soundVolume.set(.8f);
        catalogCache=new ActorAnimationCatalog.Cache();
        CrowdStagePanel.resetProject();
        CrowdFormationPanel.load(null);
    }

    private static String confirmModalTitle() {
        return I18n.translate("gui.director.actor.assets.confirm_edit_title") + "##actorAssetsConfirm";
    }

    private static String savePackModalTitle() {
        return I18n.translate("gui.director.actor.assets.save_pack_title") + "##actorAssetsSavePack";
    }

    private static void setStatus(com.director.ui.feedback.InlineNotice.Level level, String text) {
        messagePage=navigation.current().page;
        messageLevel = level;
        message = text == null ? "" : text;
    }

    static void personalNotice(String text) {
        setStatus(com.director.ui.feedback.InlineNotice.Level.INFO,text);
    }

    private static void clearStatus() {
        message = "";
        messageLevel = com.director.ui.feedback.InlineNotice.Level.INFO;
    }

    public static void render(TimelineModel model, UUID actorId) {
        render(model, actorId, false);
    }

    /** 在演员面板独立“动画”标签页中直接展开渲染，避免二次折叠。 */
    public static void renderInTab(TimelineModel model, UUID actorId) {
        if (detached.get() && browserOwner==model) {
            if (ImGui.button(label("dock_browser"),-1,0)) {
                detached.set(false);
                sequenceWindow=false;
            }
            return;
        }
        if (ImGui.button(label("open_browser"),-1,0)) {
            browserOwner=model;
            detached.set(true);
            return;
        }
        render(model, actorId, true);
    }

    public static void renderDetached() {
        if (dragging!=null && !ImGui.isMouseDown(0)) dragging=null;
        if (!detached.get()) { browserOwner=null; sequenceWindow=false; return; }
        var model=com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
        if (model==null || model!=browserOwner) {
            ActorAnimationTryOnSession.getInstance().stop();
            thumbnails.clear();
            detached.set(false);
            sequenceWindow=false;
            browserOwner=null;
            return;
        }
        ImGui.setNextWindowSize(com.director.ui.theme.UITheme.scaled(720),
                com.director.ui.theme.UITheme.scaled(610),imgui.flag.ImGuiCond.FirstUseEver);
        String window=sequenceWindow?label("sequence_window_title")+"###directorSequenceEditor":
                label("browser_title")+"###directorMotionBrowser";
        boolean show=ImGui.begin(window,detached);
        try {
            if (show) render(model,com.director.ui.panels.ActorsPanel.animationActorId(),true);
        } finally { ImGui.end(); }
        if (!detached.get()) {
            sequenceWindow=false;
            browserOwner=null;
            ActorAnimationTryOnSession.getInstance().stop();
        }
    }

    private static void render(TimelineModel model, UUID actorId, boolean standaloneTab) {
        ImGui.pushTextWrapPos(0f);
        try {
            renderStatic(model, actorId, standaloneTab);
        } finally {
            ImGui.popTextWrapPos();
        }
    }

    private static float halfButtonWidth() {
        float spx = ImGui.getStyle().getItemSpacing().x;
        return Math.max(com.director.ui.theme.UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
    }

    /** Non-destructive try-on preview vs explicit formal apply controls (Phase 2.8-F.2 / F2-01). */
    private static void renderTryOnControls(TimelineModel model, UUID actorId, String animationId, boolean isStaticPose) {
        if (actorId == null || animationId == null || animationId.isBlank()) return;
        var actor = com.director.actor.ActorRegistryManager.getInstance().getActor(actorId).orElse(null);
        boolean playable = actor != null
                && com.director.actor.rig.ActorRigCompatibility.acceptsAnimationForPlayback(actor, animationId);
        if (!animationId.equals(rateOwner)) {
            rateOwner=animationId;
            rate[0]=1;
        }
        var tryOn = ActorAnimationTryOnSession.getInstance();
        boolean trying = tryOn.isTrying(actorId, animationId);
        boolean exporting = com.director.export.video.VideoExportManager.getInstance().isExporting();
        boolean busy = exporting || model.isPlaying() || model.isScrubbing()
                || ActorBoneGizmoController.getInstance().isDragging()
                || ActorBonePropertiesPanel.hasNumericDraft();
        float btnH = com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT;
        boolean hasApplyButton = !isStaticPose || (selected != null && selected.id().equals(animationId));
        float btnW = hasApplyButton ? halfButtonWidth() : -1f;
        ImGui.beginDisabled(busy || (!trying && !playable));
        try {
            if (trying) {
                if (ImGui.button(I18n.translate("gui.director.actor.assets.try_on_stop") + "##stopTryOn", btnW, btnH)) {
                    tryOn.stop();
                }
            } else {
                if (ImGui.button(I18n.translate("gui.director.actor.assets.try_on_start") + "##startTryOn", btnW, btnH)) {
                    beginTry(model,actorId,animationId);
                }
            }
            if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(playable
                        ? I18n.translate("gui.director.actor.assets.try_on_tip")
                        : I18n.translate("gui.director.actor.assets.compat_incompat_tip"));
            }
            if (!isStaticPose) {
                try {
                    var owner = ActorAnimationAssetEditing.resolveActorTrack(model, actorId);
                    var spawn = ActorEmbeddedAnimation.target(model, owner);
                    ImGui.sameLine();
                    ImGui.beginDisabled(spawn == null || !playable);
                    try {
                        if (ImGui.button(I18n.translate("gui.director.actor.assets.apply_to_spawn") + "##applyAnimToSpawn", btnW, btnH)) {
                            tryOn.stop();
                            run(() -> {
                                if (!ActorPoseGalleryEditing.bind(model,actorId,spawn,animationId,rate[0]))
                                    throw new IllegalArgumentException(label("bind_unchanged"));
                                remember(animationId);
                            });
                        }
                        if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                            ImGui.setTooltip(playable
                                    ? I18n.translate("gui.director.actor.assets.apply_to_spawn_tip")
                                    : I18n.translate("gui.director.actor.assets.compat_incompat_tip"));
                        }
                    } finally {
                        ImGui.endDisabled();
                    }
                } catch (IllegalArgumentException ignored) {
                }
            } else if (selected != null && selected.id().equals(animationId)) {
                var rig = actor == null ? null : com.director.actor.rig.ActorRigCompatibility.resolveRig(actor).orElse(null);
                TimelineTrack owner = null;
                try {
                    owner = ActorAnimationAssetEditing.resolveActorTrack(model, actorId);
                } catch (IllegalArgumentException ignored) {
                }
                ImGui.sameLine();
                ImGui.beginDisabled(owner == null || rig == null);
                try {
                    if (ImGui.button(I18n.translate("gui.director.actor.assets.apply_pose") + "##assetApplyPose", btnW, btnH)) {
                        tryOn.stop();
                        var finalRig = rig;
                        run(() -> {
                            List<String> bones = finalRig.bones().stream().map(BoneDefinition::id).toList();
                            if (!ActorPoseGalleryEditing.applyAssetPose(model, actorId, bones, animationId))
                                throw new IllegalArgumentException("姿态没有可应用的旋转，或目标当前不可编辑。");
                            remember(animationId);
                            com.director.actor.runtime.ActorRuntimeController.getInstance().refreshPosePreview(actorId);
                        });
                    }
                } finally {
                    ImGui.endDisabled();
                }
            }
        } finally {
            ImGui.endDisabled();
        }
        if (!isStaticPose) {
            ImGui.beginDisabled(busy || !playable);
            try {
                ImGui.setNextItemWidth(-1);
                ImGui.dragFloat("##motionRate",rate,.01f,.1f,4,label("rate")+" %.2fx",imgui.flag.ImGuiSliderFlags.AlwaysClamp);
                com.director.ui.properties.NumericFieldReset.apply(rate,1f);
                var motion=ActorMotionDrop.capture(model,animationId,rate[0]);
                float duration=motion.duration();
                if (tryOn.isTrying(actorId,animationId) && duration>0) {
                    tryOn.transport(rate[0],tryOn.paused());
                    if (ImGui.button(label(tryOn.paused()?"resume":"pause")))
                        tryOn.transport(rate[0],!tryOn.paused());
                    ImGui.sameLine();
                    ImGui.setNextItemWidth(-1);
                    float[] cursor={tryOn.cursor(duration)};
                    if (ImGui.sliderFloat("##auditionTime",cursor,0,duration,"%.2f s",imgui.flag.ImGuiSliderFlags.AlwaysClamp)) tryOn.seek(cursor[0]);
                }
                String insert=label("insert_motion")+String.format(java.util.Locale.ROOT,"  %.2f s",Math.max(.05f,duration/rate[0]));
                if (ImGui.button(insert+"##insertMotion",-1,btnH))
                    run(()->motion.insert(model,ActorAnimationAssetEditing.resolveActorTrack(model,actorId),model.getCurrentTime()));
            } finally { ImGui.endDisabled(); }
        }
        if (tryOn.isTrying(actorId,animationId)) {
            com.director.ui.feedback.InlineNotice.draw(
                    com.director.ui.feedback.InlineNotice.Level.INFO,
                    I18n.translate("gui.director.actor.assets.try_on_active_hint"));
        }
    }

    /** Compact held-prop & grip status strip inside the animation browser (Phase 2.8-F.2 / F2-04). */
    private static void renderActorPropGripSummary(TimelineModel model, UUID actorId, String activeAnimId) {
        if (model == null || actorId == null) return;
        TimelineTrack ownerTrack;
        try {
            ownerTrack = ActorAnimationAssetEditing.resolveActorTrack(model, actorId);
        } catch (IllegalArgumentException ignored) {
            return;
        }
        if (ownerTrack == null || ownerTrack.getActorTrackPayload() == null) return;
        var report = ActorActionPropLinkage.inspect(ownerTrack.getActorTrackPayload(),
                model.getCurrentTime(),
                activeAnimId != null && !activeAnimId.isBlank(),
                ActorActionPropLinkage.isTwoHandOrientedAnimation(activeAnimId));
        if (!report.hasHeldProps()) return;
        String summary = report.heldProps().stream()
                .map(p -> p.displayName() + " (" + I18n.translate("gui.director.actor.prop_event.slot_" + p.slot().name()) + ")")
                .collect(java.util.stream.Collectors.joining(", "));
        ImGui.textDisabled(I18n.translate("gui.director.actor.linkage.held_summary", summary));
        if (report.primaryPropClip() != null && report.primaryPropClip().getTimelineClip() != null) {
            if (ImGui.button(I18n.translate("gui.director.actor.linkage.edit_prop") + "##assetEditProp",
                    -1f, com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT)) {
                com.director.ui.actor.track.ActorTrackClipAuthoringService.getInstance()
                        .focusCreatedPropEvent(model, report.primaryPropClip().getTimelineClip());
            }
        }
    }

    private static void renderStatic(TimelineModel model, UUID actorId, boolean standaloneTab) {
        if (model == null) return;
        if (!standaloneTab && !ImGui.treeNode("动画资产库##actorAssets")) return;
        var library = AnimationAssetLibrary.getInstance();
        com.director.actor.animation.pack.GlobalAnimationPackStore.getInstance().syncInto(library);
        if (ownerModel != model || ownerProjectRevision != model.getProjectRevision()) {
            ownerModel = model;
            ownerProjectRevision = model.getProjectRevision();
            clearPendingModals();
            navigation.reset();
            ensemble=new EnsemblePanel();
            sequence.clear();
            soloSection=0;
            loadedTiming=null;
            cachedSolo=null;
            cachedCode=null;
            staging.clear();
            SoloRehearsal.stop();
            rehearsalAsset=null;
            performancePreview=null;
            performanceKey=null;
            performanceSearch.set("");
            soloCards.clear();
            duetCards.clear();
            crowdCards.clear();
            resetProjectControls();
            PerformancePackPanel.clear();
            TemplateBrowser.clear();
            needsCastTarget=crowdCamera=false;
            sourcePack=null;
            publishing=new PackPublishing();
            duetSection=crowdSection=0;
            editingCrowd=crowdTarget=crowdGroup=partnerTrack=editingDuet=editingLead=null;
            thumbnails.clear();
            dragging=null;
            shelfView.set(0);
            categoryView.set(0);
            rateOwner=null;
            ownerActor = actorId;
            ActorAnimationTryOnSession.getInstance().onContextChanged(model, actorId);
            actorFilterStates.clear();
            selected = null;
            selectedBuiltin = null;
            search.set("");
            purposeFilter.set(0);
            sourceFilter.set(0);
            compatibleOnly.set(true);
            name.set("");
            importId.set("");
            clearStatus();
            targetId.set(ActorAnimationAssetEditing.uniqueId(library, "project:animation"));
        }
        if (!java.util.Objects.equals(ownerActor, actorId)) {
            if (ownerActor != null) {
                actorFilterStates.put(ownerActor, new FilterState(search.get(), purposeFilter.get(), sourceFilter.get(), compatibleOnly.get()));
            }
            clearPendingModals();
            rateOwner=null;
            pendingToggle=null;
            ownerActor = actorId;
            sequence.cancelPick();
            cachedSolo=null;
            cachedCode=null;
            staging.clear();
            ActorAnimationTryOnSession.getInstance().onContextChanged(model, actorId);
            selected = null;
            selectedBuiltin = null;
            name.set("");
            importId.set("");
            clearStatus();
            targetId.set(ActorAnimationAssetEditing.uniqueId(library, "project:animation"));
            FilterState restored = actorId == null ? null : actorFilterStates.get(actorId);
            if (restored != null) {
                search.set(restored.search());
                purposeFilter.set(restored.purpose());
                sourceFilter.set(restored.source());
                compatibleOnly.set(restored.compatibleOnly());
            } else {
                search.set("");
                purposeFilter.set(0);
                sourceFilter.set(0);
                compatibleOnly.set(true);
            }
        }
        if (selected != null && library.find(selected.id()).orElse(null) != selected) {
            selected = null;
            clearStatus();
        }

        boolean exporting = com.director.export.video.VideoExportManager.getInstance().isExporting();
        var before=navigation.current();
        if (sequenceWindow && before!=ActorAssetNavigation.View.SOLO) sequenceWindow=false;
        if (sequenceWindow) {
            if (ImGui.smallButton(label("sequence_workspace"))) sequenceWindow=false;
        } else navigation.draw(ActorAnimationAssetPanel::label,PerformancePackPanel.draftSize(),pendingPack!=null);
        var view=navigation.current();
        if (before!=view) {
            staging.cancelRouting();
            ensemble.cancelRouting();
            if (before==ActorAssetNavigation.View.LIBRARY) {
                ActorAnimationTryOnSession.getInstance().stop();
                dragging=null;
            }
            pendingToggle=null;
        }
        if (exporting) {
            com.director.ui.feedback.InlineNotice.draw(
                    com.director.ui.feedback.InlineNotice.Level.WARNING,
                    I18n.translate("gui.director.actor.assets.export_locked"));
        }
        if (!message.isEmpty() && messagePage==view.page) {
            com.director.ui.feedback.InlineNotice.draw(messageLevel, message);
        }

        var actor = actorId == null ? null : com.director.actor.ActorRegistryManager.getInstance().getActor(actorId).orElse(null);
        var rig = actor == null ? null : com.director.actor.rig.ActorRigCompatibility.resolveRig(actor).orElse(null);
        boolean readOnly = exporting || model.isPlaying() || model.isScrubbing() || ActorBoneGizmoController.getInstance().isDragging()
                || ActorBonePropertiesPanel.hasNumericDraft();
        boolean visible=ImGui.beginChild("##assetPage"+view.name(),0,standaloneTab?0:
                com.director.ui.theme.UITheme.scaled(460),false);
        try {
            if (visible) {
                if (navigation.consumeReset()) ImGui.setScrollY(0);
                if (view.page==ActorAssetNavigation.Page.PERFORMANCE && !sequenceWindow) {
                    int browse=ActorAssetNavigation.row("templateShortcuts",-1,
                            new String[]{label("story_featured"),label("page_templates")});
                    if (browse==0) TemplateBrowser.featured();
                    if (browse>=0) navigation.request(ActorAssetNavigation.View.TEMPLATES);
                }
                switch (view) {
                    case LIBRARY -> libraryPage(model,actorId,library,actor,rig,readOnly,exporting);
                    case SOLO -> performanceControls(model,library,actorId,rig,readOnly);
                    case ENSEMBLE -> ensemble.draw(model,library,readOnly);
                    case DUET -> duetControls(model,actorId,readOnly);
                    case STAGE -> {
                        var groupId=CrowdStagePanel.draw(model,actorId,readOnly);
                        if (groupId!=null) {
                            crowdGroup=groupId;
                            crowdSection=0;
                            boolean scene=CrowdStagePanel.includesActions();
                            if (!scene) navigation.request(ActorAssetNavigation.View.CAST);
                            setStatus(com.director.ui.feedback.InlineNotice.Level.INFO,
                                    label(scene?"stage_scene_ready":"stage_ready"));
                        }
                    }
                    case CAST -> crowdControls(model,library,readOnly);
                    case TRANSFER -> transferPage(model,actorId,library,actor,readOnly,exporting);
                    case INSTALLED -> managePacks(model,library,readOnly);
                    case TEMPLATES -> TemplateBrowser.draw(readOnly,()->navigation.request(ActorAssetNavigation.View.TRANSFER));
                }
            }
        } finally { ImGui.endChild(); }

        // 模态弹窗置于所有卡片与禁用域之外
        PersonalTemplatePanel.modal();
        renderConfirmModal(model, library);
        renderSavePackModal(model, library, actorId);
        if (!standaloneTab) ImGui.treePop();
    }

    private static void libraryPage(TimelineModel model,UUID actorId,AnimationAssetLibrary library,
                                    com.director.actor.Actor actor,com.director.actor.rig.skeleton.RigDefinition rig,
                                    boolean readOnly,boolean exporting) {
        var settings=ActorAnimationAuthoringSettings.getInstance();
        float btnH=com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT;
        var catalog = catalogCache.entries(library, com.director.actor.animation.AnimationLibrary.getInstance(), actor);
        var filterPurposes = com.director.actor.animation.AnimationData.Purpose.values();
        var source = sourceFilter.get() == 1 ? ActorAnimationCatalog.Source.PROJECT
                : sourceFilter.get() == 2 ? ActorAnimationCatalog.Source.BUILTIN : null;
        var categories=com.director.actor.animation.ActorPresetCategory.values();
        var category=categoryView.get()==0 ? null : categories[categoryView.get()-1];
        var visible = shelf().filter(catalogCache.filter(catalog, search.get(), source,
                purposeFilter.get() == 0 ? null : filterPurposes[purposeFilter.get() - 1],
                category,actorId != null && compatibleOnly.get(), null),shelfView.get());

        // Card 1: 动画库浏览（默认展开）
        if (com.director.ui.properties.Card.begin("actor.assets.browser",
                I18n.translate("gui.director.actor.assets.card_browser"), true)) {
            boolean hasQuery = !search.get().isEmpty();
            float searchW = hasQuery
                    ? Math.max(40f, ImGui.getContentRegionAvailX() - btnH - ImGui.getStyle().getItemSpacing().x)
                    : -1f;
            ImGui.setNextItemWidth(searchW);
            ImGui.inputTextWithHint("##assetSearch", I18n.translate("gui.director.actor.assets.search"), search);
            if (hasQuery) {
                ImGui.sameLine();
                if (ImGui.button(com.director.ui.theme.Icons.CLOSE + "##clearAssetSearch", btnH, btnH)) {
                    search.set("");
                }
                if (ImGui.isItemHovered()) ImGui.setTooltip("清空搜索");
            }

            // 用途 / 来源 并排双列筛选
            float halfW = halfButtonWidth();
            ImGui.setNextItemWidth(halfW);
            ImGui.combo("##assetPurposeFilter", purposeFilter, new String[]{
                    I18n.translate("gui.director.actor.assets.purpose_all"),
                    I18n.translate("gui.director.actor.assets.purpose_performance"),
                    I18n.translate("gui.director.actor.assets.purpose_locomotion"),
                    I18n.translate("gui.director.actor.assets.purpose_static_pose")});
            if (ImGui.isItemHovered()) ImGui.setTooltip(I18n.translate("gui.director.actor.assets.purpose_filter"));
            ImGui.sameLine();
            ImGui.setNextItemWidth(halfW);
            ImGui.combo("##assetSourceFilter", sourceFilter, new String[]{
                    I18n.translate("gui.director.actor.assets.source_all"),
                    I18n.translate("gui.director.actor.assets.source_project"),
                    I18n.translate("gui.director.actor.assets.source_builtin")});
            if (ImGui.isItemHovered()) ImGui.setTooltip(I18n.translate("gui.director.actor.assets.source"));

            if (actorId != null) {
                ImGui.checkbox(I18n.translate("gui.director.actor.assets.compatible_only") + "##assetCompatible", compatibleOnly);
            }

            String[] categoryNames=new String[categories.length+1];
            categoryNames[0]=label("all_categories");
            for (int i=0;i<categories.length;i++)
                categoryNames[i+1]=com.director.i18n.ActorPropertyAdapterI18n.tr(categories[i].i18nKey());
            ImGui.setNextItemWidth(halfW);
            ImGui.combo("##assetCategory",categoryView,categoryNames);
            ImGui.sameLine();
            ImGui.setNextItemWidth(-1);
            ImGui.combo("##assetShelf",shelfView,new String[]{label("all_assets"),label("favorites"),label("recent")});
            if (ImGui.smallButton(label(cards?"compact_list":"detail_cards"))) cards=!cards;
            ImGui.textWrapped(label("browse_help"));
            if (visible.isEmpty()) {
                ImGui.textDisabled("没有匹配的动画；可清空搜索或调整用途、兼容筛选。");
            } else {
                float gap=ImGui.getStyle().getItemSpacing().x;
                float cardHeight=com.director.ui.theme.UITheme.scaled(126);
                float rowHeight=cards ? cardHeight+ImGui.getStyle().getItemSpacing().y : ImGui.getTextLineHeightWithSpacing();
                float listHeight=detached.get() ? Math.max(cardHeight,ImGui.getContentRegionAvailY()*.54f)
                        : com.director.ui.theme.UITheme.scaled(cards?278:180);
                boolean showRows=ImGui.beginChild("assetResults",0,Math.min(listHeight,
                        rowHeight*visible.size()+com.director.ui.theme.UITheme.scaled(12)),true);
                try {
                    if (showRows) {
                        float width=ImGui.getContentRegionAvailX();
                        int columns=cards ? Math.max(1,(int)((width+gap)/(com.director.ui.theme.UITheme.scaled(138)+gap))) : 1;
                        float cell=Math.max(1,(width-gap*(columns-1))/columns);
                        int index=0;
                        for (var entry : visible) {
                            if (index++%columns!=0) ImGui.sameLine(0,gap);
                            if (cards && !ImGui.isRectVisible(cell,cardHeight)) {
                                ImGui.dummy(cell,cardHeight);
                                continue;
                            }
                            var asset = library.find(entry.id()).orElse(null);
                            boolean isSelected = asset != null ? selected == asset
                                    : selectedBuiltin != null && entry.id().equals(selectedBuiltin.id());
                            String compatTag = actorId == null ? "" : switch (entry.compatibilityLevel()) {
                                case DIRECT_EDITABLE -> " · " + I18n.translate("gui.director.actor.assets.compat_edit_short");
                                case PLAYBACK_MAPPED -> " · " + I18n.translate("gui.director.actor.assets.compat_mapped_short");
                                case INCOMPATIBLE -> " · " + I18n.translate("gui.director.actor.assets.compat_incompat_short");
                            };
                            boolean clicked;
                            boolean favorite=shelf().favorite(entry.id());
                            boolean onStar=false;
                            if (cards) {
                                float x=ImGui.getCursorScreenPosX(),y=ImGui.getCursorScreenPosY();
                                clicked=ImGui.invisibleButton("##asset:"+entry.id(),cell,cardHeight);
                                boolean hover=ImGui.isItemHovered();
                                float star=com.director.ui.theme.UITheme.scaled(25);
                                onStar=hover && ImGui.getMousePosX()>=x+cell-star && ImGui.getMousePosY()<=y+star;
                                if (onStar && clicked) {
                                    toggleFavorite(entry.id());
                                    clicked=false;
                                }
                                drawMotionCard(entry,asset,x,y,cell,cardHeight,isSelected,hover,onStar,favorite);
                            } else {
                                if (ImGui.smallButton((favorite ? "[*]" : "[ ]")+"##favorite"+entry.id())) toggleFavorite(entry.id());
                                if (ImGui.isItemHovered()) ImGui.setTooltip(label("favorites"));
                                ImGui.sameLine();
                                clicked=ImGui.selectable(entry.name()+" · "+entry.purpose().label()+compatTag+"##asset:"+entry.id(),isSelected);
                            }
                            boolean twice=!onStar && ImGui.isItemHovered() && ImGui.isMouseDoubleClicked(0);
                            if (clicked || twice) {
                                if (!isSelected) ActorAnimationTryOnSession.getInstance().stop();
                                if (asset != null) {
                                    selectedBuiltin = null;
                                    selectAsset(asset, library);
                                } else {
                                    selected = null;
                                    selectedBuiltin = entry;
                                }
                                clearStatus();
                                if (twice && !readOnly && actorId!=null) beginTry(model,actorId,entry.id());
                            }
                            if (!onStar && !readOnly && !entry.isPose() && ImGui.beginDragDropSource()) {
                                try {
                                    if (dragging==null || dragging.owner()!=model || !entry.id().equals(dragging.id()))
                                        dragging=ActorMotionDrop.capture(model,entry.id(),entry.id().equals(rateOwner)?rate[0]:1);
                                    ImGui.setDragDropPayload(ActorMotionDrop.TYPE,dragging);
                                    ImGui.textUnformatted(entry.name());
                                } finally { ImGui.endDragDropSource(); }
                            }
                            if (ImGui.isItemHovered()) {
                                String compatTip = actorId == null ? "" : " · " + switch (entry.compatibilityLevel()) {
                                    case DIRECT_EDITABLE -> I18n.translate("gui.director.actor.assets.compat_edit_tip");
                                    case PLAYBACK_MAPPED -> I18n.translate("gui.director.actor.assets.compat_mapped_tip");
                                    case INCOMPATIBLE -> I18n.translate("gui.director.actor.assets.compat_incompat_tip");
                                };
                                ImGui.setTooltip(onStar ? label("favorites") : entry.name()+" · "+entry.id()+" · "+entry.rigName()+compatTip);
                            }
                        }
                    }
                } finally { ImGui.endChild(); }
            }
        }
        com.director.ui.properties.Card.end();

        // Card 2: 当前选中与快捷应用（仅选中时显示，默认展开）
        if (com.director.ui.properties.Card.beginIf(selected != null || selectedBuiltin != null,
                "actor.assets.selected", I18n.translate("gui.director.actor.assets.card_selected"), true)) {
            if (selected != null) {
                com.director.ui.theme.UITheme.title(selected.name());
                if (selected.recipe()!=null && ImGui.button(label("page_edit_recipe"),-1,btnH)) {
                    loadRecipe(selected,1);
                    navigation.request(ActorAssetNavigation.View.SOLO);
                }
                if (ImGui.button(label("page_export_selected"),-1,btnH)) {
                    PerformancePackPanel.assetScope.set(1);
                    navigation.request(ActorAssetNavigation.View.TRANSFER);
                }
                if (visible.stream().noneMatch(e -> e.id().equals(selected.id()))) {
                    ImGui.textDisabled("此资产不在当前筛选结果中；筛选不会更改现有引用。");
                }
                com.director.ui.properties.PropertyRow.value(I18n.translate("gui.director.actor.assets.meta_id"), selected.id());
                com.director.ui.properties.PropertyRow.value(I18n.translate("gui.director.actor.assets.meta_duration"),
                        String.format(java.util.Locale.ROOT, "%.2fs", selected.duration()));
                com.director.ui.properties.PropertyRow.value(I18n.translate("gui.director.actor.assets.meta_rig"), selected.rig().displayName());
                if (!selected.category().isEmpty() || !selected.author().isEmpty()) {
                    String meta = selected.category().isEmpty() ? selected.author()
                            : (selected.author().isEmpty() ? selected.category() : selected.category() + " · " + selected.author());
                    com.director.ui.properties.PropertyRow.value(I18n.translate("gui.director.actor.assets.meta_author"), meta);
                }
                com.director.ui.properties.PropertyRow.value(I18n.translate("gui.director.actor.assets.meta_refs"),
                        String.valueOf(ActorAnimationAssetEditing.referenceCount(model, selected.id())));
                if (actor != null) {
                    var level = com.director.actor.rig.ActorRigCompatibility.evaluateAsset(actor, selected);
                    switch (level) {
                        case DIRECT_EDITABLE -> ImGui.textDisabled(I18n.translate("gui.director.actor.assets.compat_edit_tip"));
                        case PLAYBACK_MAPPED -> com.director.ui.feedback.InlineNotice.draw(
                                com.director.ui.feedback.InlineNotice.Level.INFO,
                                I18n.translate("gui.director.actor.assets.compat_mapped_tip"));
                        case INCOMPATIBLE -> com.director.ui.feedback.InlineNotice.draw(
                                com.director.ui.feedback.InlineNotice.Level.WARNING,
                                I18n.translate("gui.director.actor.assets.compat_incompat_tip"));
                    }
                }
                com.director.ui.theme.UITheme.spacingSmall();
                renderTryOnControls(model, actorId, selected.id(), selected.purpose() == AnimationData.Purpose.STATIC_POSE);
                ImGui.textDisabled("编辑此资产会影响所有引用它的片段。需要独立修改时，请先复制。");
            } else if (selectedBuiltin != null) {
                com.director.ui.theme.UITheme.title(selectedBuiltin.name());
                com.director.ui.properties.PropertyRow.value(I18n.translate("gui.director.actor.assets.meta_type"),
                        I18n.translate("gui.director.actor.assets.meta_builtin_ro"));
                com.director.ui.properties.PropertyRow.value(I18n.translate("gui.director.actor.assets.meta_id"), selectedBuiltin.id());
                com.director.ui.properties.PropertyRow.value(I18n.translate("gui.director.actor.assets.meta_rig"), selectedBuiltin.rigName());
                com.director.ui.theme.UITheme.spacingSmall();
                renderTryOnControls(model, actorId, selectedBuiltin.id(), selectedBuiltin.isPose());
                if (selectedBuiltin.isPose()) {
                    ImGui.textDisabled("静态内置姿态请从姿态库应用到当前帧。");
                }
            }
            renderActorPropGripSummary(model, actorId, selected != null ? selected.id()
                    : (selectedBuiltin != null ? selectedBuiltin.id() : null));
        }
        com.director.ui.properties.Card.end();

        // Card 3: 资产管理与编辑（默认折叠）
        if (com.director.ui.properties.Card.begin("actor.assets.manage",
                I18n.translate("gui.director.actor.assets.card_manage"), false)) {
            if (readOnly && !exporting) {
                com.director.ui.feedback.InlineNotice.draw(
                        com.director.ui.feedback.InlineNotice.Level.INFO,
                        I18n.translate("gui.director.actor.assets.read_only"));
            }
            if (actorId != null && rig == null) {
                ImGui.textWrapped(actor == null
                        ? I18n.translate("gui.director.actor.authoring.unavailable")
                        : com.director.actor.rig.ActorRigCompatibility.explanation(actor));
            }
            if (actorId == null || rig != null) {
                ImGui.textDisabled(I18n.translate("gui.director.actor.assets.new_rig",
                        rig == null ? com.director.actor.rig.skeleton.HumanoidRig.DEFINITION.displayName() : rig.displayName()));
            }
            ImGui.beginDisabled(readOnly);
            try {
                if (selected != null) {
                    int refCount = ActorAnimationAssetEditing.referenceCount(model, selected.id());
                    var purposes = com.director.actor.animation.AnimationData.Purpose.values();
                    var purpose = new imgui.type.ImInt(selected.purpose().ordinal());
                    com.director.ui.properties.PropertyRow.field(I18n.translate("gui.director.actor.assets.purpose"));
                    if (ImGui.combo("##assetPurpose", purpose,
                            java.util.Arrays.stream(purposes)
                                    .map(item -> I18n.translate("gui.director.actor.assets.purpose_" + item.name().toLowerCase(java.util.Locale.ROOT)))
                                    .toArray(String[]::new))) {
                        var nextPurpose = purposes[purpose.get()];
                        if (nextPurpose != selected.purpose()) {
                            String assetId = selected.id();
                            if (refCount > 0) {
                                pendingConfirmTitle = I18n.translate("gui.director.actor.assets.confirm_action_purpose");
                                pendingConfirmRefs = refCount;
                                pendingConfirmAction = () -> run(() -> ActorAnimationAssetEditing.setPurpose(model, library, assetId, nextPurpose));
                                openConfirmModal = true;
                            } else {
                                run(() -> ActorAnimationAssetEditing.setPurpose(model, library, assetId, nextPurpose));
                            }
                        }
                    }
                }
                com.director.ui.properties.PropertyRow.field("名称");
                ImGui.inputText("##assetName", name);

                float halfW = selected != null ? halfButtonWidth() : -1f;
                ImGui.beginDisabled(actorId != null && rig == null);
                try {
                    if (ImGui.button("新建##assetCreate", halfW, btnH)) {
                        run(() -> selectAsset(ActorAnimationAssetEditing.createForActor(model, library, targetId.get().trim(),
                                name.get(), settings.getNewAssetDuration(), actorId), library));
                    }
                } finally {
                    ImGui.endDisabled();
                }
                if (selected != null) {
                    ImGui.sameLine();
                    if (ImGui.button("复制##assetDuplicate", halfW, btnH)) {
                        run(() -> selectAsset(ActorAnimationAssetEditing.duplicate(model, library, selected.id(), targetId.get().trim(), name.get()), library));
                    }

                    var alternateRig = ActorAnimationAssetEditing.alternatePlayerRig(selected);
                    if (alternateRig != null) {
                        boolean missingTracks = ActorAnimationAssetEditing.hasMissingTracks(selected, alternateRig);
                        ImGui.beginDisabled(missingTracks);
                        try {
                            if (ImGui.button(I18n.translate("gui.director.actor.assets.copy_to_rig", alternateRig.displayName()) + "##assetCopyToRig", -1f, btnH)) {
                                run(() -> selectAsset(ActorAnimationAssetEditing.copyToPlayerRig(model, library,
                                        selected.id(), targetId.get().trim(), name.get()), library));
                            }
                        } finally {
                            ImGui.endDisabled();
                        }
                        if (missingTracks) ImGui.textDisabled(I18n.translate("gui.director.actor.assets.copy_to_rig_joint_keys"));
                    }

                    if (ImGui.button("重命名##assetRename", halfW, btnH)) {
                        int refCount = ActorAnimationAssetEditing.referenceCount(model, selected.id());
                        String assetId = selected.id();
                        String nextName = name.get();
                        if (refCount > 0) {
                            pendingConfirmTitle = I18n.translate("gui.director.actor.assets.confirm_action_rename");
                            pendingConfirmRefs = refCount;
                            pendingConfirmAction = () -> run(() -> ActorAnimationAssetEditing.rename(model, library, assetId, nextName));
                            openConfirmModal = true;
                        } else {
                            run(() -> ActorAnimationAssetEditing.rename(model, library, assetId, nextName));
                        }
                    }
                    ImGui.sameLine();
                    ImGui.beginDisabled(ActorAnimationAssetEditing.referenceCount(model, selected.id()) > 0);
                    try {
                        if (ImGui.button("删除未引用资产##assetDelete", halfW, btnH)) {
                            run(() -> {
                                ActorAnimationAssetEditing.delete(model, library, selected.id());
                                selected = null;
                            });
                        }
                    } finally {
                        ImGui.endDisabled();
                    }

                    if (selected != null) {
                        TimelineTrack target = null;
                        com.director.timeline.model.entity.EntitySpawnClip preview = null;
                        String reason = "";
                        boolean staticPose = selected.purpose() == AnimationData.Purpose.STATIC_POSE;
                        try {
                            target = ActorAnimationAssetEditing.resolveActorTrack(model, actorId);
                            if (!staticPose) preview = ActorAnimationAssetEditing.previewPresetAttachment(model, library, selected.id(), target);
                        } catch (IllegalArgumentException e) {
                            reason = e.getMessage();
                        }
                        if (preview != null) {
                            ImGui.textDisabled("应用目标：" + preview.getName() + "（保留手动骨骼关键帧）。");
                        }
                        if (!reason.isEmpty()) ImGui.textDisabled(reason);
                        EntityAnimationClip active = activeClip(model, target);
                        if (active != null) {
                            ImGui.textDisabled(I18n.translate("gui.director.actor.assets.current_clip", active.getName(), active.getAnimationId()));
                            TimelineTrack owner = target;
                            ImGui.beginDisabled(owner.isLocked() || owner.isMuted() || active.isMuted() || rig == null
                                    || library.find(active.getAnimationId()).filter(asset -> asset.rigId().equals(rig.id())).isEmpty());
                            try {
                                if (ImGui.button(I18n.translate("gui.director.actor.assets.make_independent") + "##assetIndependent", -1f, btnH)) {
                                    run(() -> selectAsset(ActorAnimationAssetEditing.makeIndependent(model, library, owner, active,
                                            targetId.get().trim(), name.get()), library));
                                }
                            } finally {
                                ImGui.endDisabled();
                            }
                        }
                        renderSounds(model, library, selected);
                        ImGui.textDisabled("静态姿态取资产起点旋转；表演按片段时间播放，循环步态沿路径按距离推进。");
                    }
                }
                if (ImGui.treeNode("高级：资产标识##assetIdentity")) {
                    try {
                        com.director.ui.properties.PropertyRow.field("新建/副本 ID");
                        ImGui.inputText("##assetTargetId", targetId);
                        ImGui.textDisabled("通常无需修改。名称用于显示，ID 用于稳定引用。");
                    } finally {
                        ImGui.treePop();
                    }
                }
            } finally {
                ImGui.endDisabled();
            }
        }
        com.director.ui.properties.Card.end();

    }

    private static void transferPage(TimelineModel model,UUID actorId,AnimationAssetLibrary library,
                                     com.director.actor.Actor actor,boolean readOnly,boolean exporting) {
        float btnH=com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT;
        ImGui.checkbox(I18n.translate("gui.director.actor.assets.install_global") + "##installGlobalPack", installImportedPackGlobally);
        float halfW = halfButtonWidth();
        ImGui.beginDisabled(readOnly);
        try {
            if (ImGui.button(I18n.translate("gui.director.actor.assets.import_pack") + "##assetImportPack", -1f, btnH)) {
                try {
                    float time = model.getCurrentTime();
                    String file = choosePackFile(false);
                    if (file != null) {
                        if (com.director.core.DirectorServices.get().containerTimeline().getTimelineModel() != model
                                || !java.util.Objects.equals(actorId, com.director.ui.panels.ActorsPanel.animationActorId())
                                || Float.compare(time, model.getCurrentTime()) != 0)
                            throw new IllegalArgumentException(I18n.translate("gui.director.actor.assets.import_context_changed"));
                        pendingPack=null;
                        var path=java.nio.file.Path.of(file);
                        var inspected=com.director.actor.animation.pack.AnimationPackIO.inspectPack(path);
                        pendingPack=new PendingPack(path,java.nio.file.Files.size(path),
                                java.nio.file.Files.getLastModifiedTime(path),inspected,
                                new ActorPackPreview(inspected.assets()),new PackReview());
                        conflictChoice.set(0);
                        pendingQuery.set("");
                        navigation.request(ActorAssetNavigation.View.TRANSFER);
                        clearStatus();
                    }
                } catch (java.io.IOException | RuntimeException e) {
                    setStatus(com.director.ui.feedback.InlineNotice.Level.ERROR, I18n.translate("gui.director.actor.assets.import_pack_failed", e.getMessage()));
                    org.slf4j.LoggerFactory.getLogger(ActorAnimationAssetPanel.class).warn("Animation pack import failed", e);
                }
            }
        } finally {
            ImGui.endDisabled();
        }
        if (pendingPack!=null) {
            ImGui.beginDisabled(readOnly);
            try { reviewPack(model,library); }
            finally { ImGui.endDisabled(); }
        }

        ImGui.separator();
        if (selected!=null) ImGui.textWrapped(label("page_selected")+" · "+selected.name());
        if (actorId != null) {
            ImGui.beginDisabled(readOnly);
            try {
                if (ImGui.button(I18n.translate("gui.director.actor.assets.save_current_as_pack") + "##assetSaveActorPack", -1f, btnH)) {
                    String defaultName = actor != null ? actor.getName() + "_Action" : "ActorAction";
                    if (selected != null && !selected.name().isBlank()) defaultName = selected.name();
                    packNameDraft.set(defaultName);
                    packVersion.set("1.0.0");
                    savePackError = "";
                    actionPublishing=new PackPublishing();
                    openSavePackModal = true;
                }
            } finally {
                ImGui.endDisabled();
            }
        }
        draftControls(exporting);
        PerformancePackPanel.draw();
        publishing.draw();
        int scope=PerformancePackPanel.assetScope.get();
        List<AnimationAsset> projectAssets=switch(scope) {
            case 1 -> selected==null ? List.of() : List.of(selected);
            case 2 -> List.of();
            case 3 -> publishing.choose(library.all());
            default -> library.all();
        };
        var templates=PerformancePackPanel.selection();
        ImGui.textWrapped(label("pack_summary_export")+" "+projectAssets.size()
                +" · "+label("template_count")+" "+templates.size());
        ImGui.beginDisabled(exporting);
        if (ImGui.button(label("draft_save"),-1,btnH)) {
            try {
                var file=chooseDraft(true);
                if (file!=null) {
                    publishing.snapshot(projectAssets,scope==3).save(file);
                    setStatus(com.director.ui.feedback.InlineNotice.Level.INFO,label("draft_saved")+" · "+file);
                }
            } catch (java.io.IOException | RuntimeException ex) {
                setStatus(com.director.ui.feedback.InlineNotice.Level.ERROR,ex.getMessage());
            }
        }
        ImGui.endDisabled();
        var missingLink=templates.stream().filter(t->t.linked()
                && GlobalAnimationPackStore.getInstance().resolveTemplate(t).isEmpty()).findFirst();
        if (missingLink.isPresent()) ImGui.textWrapped(label("motion_link_missing")+" · "+missingLink.get().name());
        ImGui.beginDisabled(exporting || missingLink.isPresent()
                || projectAssets.isEmpty() && (templates.isEmpty() || scope==1));
        try {
            if (ImGui.button(label("publish_check"),-1,btnH)) {
                try {
                    String title=publishing.title("animations");
                    long bytes=AnimationPackIO.checkExport(publishing.packId(title),title,
                            publishing.author(),version(PerformancePackPanel.version.get()),publishing.category(),
                            publishing.description(),publishing.tags(),projectAssets,templates,publishing.cover(),publishing.terms());
                    setStatus(com.director.ui.feedback.InlineNotice.Level.INFO,
                            I18n.translate("gui.director.actor.assets.publish_ready",projectAssets.size(),templates.size(),(bytes+1023)/1024));
                } catch (java.io.IOException | RuntimeException failure) {
                    setStatus(com.director.ui.feedback.InlineNotice.Level.ERROR,failure.getMessage());
                }
            }
            if (ImGui.button(I18n.translate("gui.director.actor.assets.export_pack") + "##assetExportPack", -1f, btnH)) {
                try {
                    String bundleVersion=version(PerformancePackPanel.version.get());
                    String file = choosePackFile(true);
                    if (file != null) {
                        java.nio.file.Path path = java.nio.file.Path.of(file);
                        String fileName = path.getFileName().toString();
                        if (!fileName.toLowerCase(java.util.Locale.ROOT).endsWith(com.director.actor.animation.pack.AnimationPackIO.FILE_EXTENSION)) {
                            path = path.resolveSibling(fileName + com.director.actor.animation.pack.AnimationPackIO.FILE_EXTENSION);
                        }
                        String packName = path.getFileName().toString().replaceAll("(?i)\\.dirpack$", "");
                        packName=publishing.title(packName);
                        if (sourcePack!=null && java.nio.file.Files.exists(sourcePack) && java.nio.file.Files.exists(path)
                                && java.nio.file.Files.isSameFile(sourcePack,path))
                            throw new java.io.IOException(label("draft_save_as"));
                        String packId=publishing.packId(packName);
                        var manifest = com.director.actor.animation.pack.AnimationPackIO.exportPack(
                                path,packId,packName,publishing.author(),bundleVersion,publishing.category(),
                                publishing.description(),publishing.tags(),projectAssets,templates,publishing.cover(),publishing.terms());
                        setStatus(com.director.ui.feedback.InlineNotice.Level.INFO, I18n.translate("gui.director.actor.assets.export_pack_done",
                                manifest.entries().size(), path.toString())+" · "+label("template_count")+" "+templates.size());
                    }
                } catch (java.io.IOException | RuntimeException e) {
                    setStatus(com.director.ui.feedback.InlineNotice.Level.ERROR, I18n.translate("gui.director.actor.assets.export_pack_failed", e.getMessage()));
                    org.slf4j.LoggerFactory.getLogger(ActorAnimationAssetPanel.class).warn("Animation pack export failed", e);
                }
            }
        } finally {
            ImGui.endDisabled();
        }

        ImGui.separator();
        com.director.ui.properties.PropertyRow.field("导入 ID");
        ImGui.inputTextWithHint("##assetImportId", "留空保留原 ID", importId);
        float fileBtnW = selected != null ? halfW : -1f;
        ImGui.beginDisabled(readOnly);
        try {
            if (ImGui.button("导入动画文件##assetImport", fileBtnW, btnH)) {
                try {
                    float time = model.getCurrentTime();
                    String file = chooseFile(false);
                    if (file != null) {
                        if (com.director.core.DirectorServices.get().containerTimeline().getTimelineModel() != model
                                || !java.util.Objects.equals(actorId, com.director.ui.panels.ActorsPanel.animationActorId())
                                || Float.compare(time, model.getCurrentTime()) != 0)
                            throw new IllegalArgumentException(I18n.translate("gui.director.actor.assets.import_context_changed"));
                        selectAsset(ActorAnimationAssetEditing.importFile(model, library,
                                java.nio.file.Path.of(file), importId.get()), library);
                        setStatus(com.director.ui.feedback.InlineNotice.Level.INFO, "导入完成，可撤销。可将此动作应用到当前演员片段。");
                    }
                } catch (java.io.IOException | RuntimeException e) {
                    setStatus(com.director.ui.feedback.InlineNotice.Level.ERROR, "导入失败：" + e.getMessage());
                    org.slf4j.LoggerFactory.getLogger(ActorAnimationAssetPanel.class).warn("Animation import failed", e);
                }
            }
        } finally {
            ImGui.endDisabled();
        }
        if (selected != null) {
            ImGui.sameLine();
            ImGui.beginDisabled(exporting);
            try {
                if (ImGui.button("导出所选动画##assetExport", fileBtnW, btnH)) {
                    try {
                        String file = chooseFile(true);
                        if (file != null) {
                            com.director.actor.animation.asset.AnimationAssetPersistence.exportAsset(java.nio.file.Path.of(file), selected);
                            setStatus(com.director.ui.feedback.InlineNotice.Level.INFO, "已导出至 " + file + "。导出文件不参与时间线撤销。");
                        }
                    } catch (java.io.IOException | RuntimeException e) {
                        setStatus(com.director.ui.feedback.InlineNotice.Level.ERROR, "导出失败：" + e.getMessage());
                        org.slf4j.LoggerFactory.getLogger(ActorAnimationAssetPanel.class).warn("Animation export failed", e);
                    }
                }
            } finally {
                ImGui.endDisabled();
            }
            ImGui.textDisabled(I18n.translate("gui.director.actor.assets.export_scope"));
        }
    }

    private static void toggleFavorite(String id) {
        if (!shelf().toggle(id)) setStatus(com.director.ui.feedback.InlineNotice.Level.WARNING,label("prefs_error"));
    }

    private static void drawMotionCard(ActorAnimationCatalog.Entry entry,AnimationAsset asset,
            float x,float y,float w,float h,boolean selected,boolean hover,boolean onStar,boolean favorite) {
        var draw=ImGui.getWindowDrawList();
        float pad=com.director.ui.theme.UITheme.scaled(6);
        float line=ImGui.getTextLineHeightWithSpacing();
        float size=Math.max(1,Math.min(w-2*pad,h-2*line-2*pad));
        int accent=ImGui.getColorU32(.26f,.82f,.76f,1);
        int text=ImGui.getColorU32(imgui.flag.ImGuiCol.Text);
        int muted=ImGui.getColorU32(imgui.flag.ImGuiCol.TextDisabled);
        draw.addRectFilled(x,y,x+w,y+h,ImGui.getColorU32(hover ? imgui.flag.ImGuiCol.FrameBgHovered : imgui.flag.ImGuiCol.FrameBg),5);
        if (selected) draw.addRect(x,y,x+w,y+h,accent,5);
        draw.pushClipRect(x+pad,y,x+w-pad,y+h,true);
        try {
            thumbnails.draw(entry,asset,x+(w-size)/2,y+pad,size,hover && !onStar);
            float title=y+h-2*line-pad;
            draw.addText(x+pad,title,text,entry.name());
            String detail=entry.purpose().label();
            if (!entry.isPose()) {
                float duration=asset!=null ? asset.duration() : com.director.actor.animation.AnimationLibrary.getInstance()
                        .get(entry.id()).map(AnimationData::getDuration).orElse(0f);
                detail+=" · "+Math.round(duration*100)/100f+" s";
            }
            draw.addText(x+pad,title+line,muted,detail);
            if (ownerActor!=null && !entry.compatible()) draw.addText(x+pad,y+pad,ImGui.getColorU32(1,.55f,.3f,1),"!");
            float cx=x+w-2*pad,cy=y+2*pad;
            int color=favorite ? ImGui.getColorU32(1,.77f,.28f,1) : onStar ? text : muted;
            for (int i=0;i<5;i++) {
                double angle=i*Math.PI*.4-Math.PI*.5;
                float ax=cx+pad*(float)Math.cos(angle),ay=cy+pad*(float)Math.sin(angle);
                float bx=cx+pad*.45f*(float)Math.cos(angle+.2*Math.PI),by=cy+pad*.45f*(float)Math.sin(angle+.2*Math.PI);
                float dx=cx+pad*(float)Math.cos(angle+.4*Math.PI),dy=cy+pad*(float)Math.sin(angle+.4*Math.PI);
                draw.addTriangleFilled(cx,cy,ax,ay,bx,by,color);
                draw.addTriangleFilled(cx,cy,bx,by,dx,dy,color);
            }
        } finally { draw.popClipRect(); }
    }

    private static String version() {
        return version(packVersion.get());
    }

    private static String version(String input) {
        String value=input.strip();
        if (!AnimationPackManifest.numericVersion(value)) throw new IllegalArgumentException(label("invalid_version"));
        return value;
    }

    private static int references(TimelineModel model,GlobalAnimationPackStore.Slot slot) {
        return slot.manifest().entries().stream().mapToInt(e->ActorAnimationAssetEditing.referenceCount(model,e.assetId())).sum();
    }

    static boolean matchesPack(AnimationPackManifest pack,String query) {
        if (query.isBlank()) return true;
        var fields=new java.util.ArrayList<>(List.of(pack.packId(),pack.name(),pack.author(),pack.version(),
                pack.category(),pack.description()));
        fields.addAll(pack.tags());
        fields.add(pack.terms().license());
        fields.addAll(pack.terms().dependencies());
        for (var item:pack.entries()) {
            fields.add(item.assetId());
            fields.add(item.name());
            fields.add(item.rigId());
        }
        for (var item:pack.templates()) fields.add(item.name());
        String text=String.join(" ",fields).toLowerCase(java.util.Locale.ROOT);
        for (String term:query.strip().toLowerCase(java.util.Locale.ROOT).split("\\s+"))
            if (!text.contains(term)) return false;
        return true;
    }

    private static void packDetails(AnimationPackManifest pack) {
        ImGui.textWrapped(pack.packId()+" · "+pack.author());
        if (!pack.category().isBlank()) ImGui.textWrapped(pack.category());
        if (!pack.tags().isEmpty()) ImGui.textWrapped(String.join(" · ",pack.tags()));
        if (!pack.description().isBlank()) ImGui.textWrapped(pack.description());
        var terms=pack.terms();
        ImGui.textWrapped(terms.license().isBlank()?label("pack_unspecified"):label("pack_license")+" · "+terms.license());
        var store=GlobalAnimationPackStore.getInstance();
        for (var template:pack.templates()) {
            if (template.linked() && store.resolveTemplate(template).isEmpty()) {
                ImGui.textWrapped(label("motion_link_missing")+" · "+template.name());
                for (var ref:template.sources()) if (!store.available(ref))
                    ImGui.textWrapped(ref.packId()+" / "+ref.assetId());
            }
        }
        var report=store.dependencies(pack);
        for (var item:report.findings()) {
            String status=switch (item.status()) {
                case ACTIVE -> "dependency_active";
                case DISABLED -> "dependency_disabled";
                case MISSING -> "dependency_missing";
                case INVALID -> "dependency_invalid";
                case CYCLE -> "dependency_cycle";
                case OUTDATED -> "dependency_outdated";
                case UNKNOWN_VERSION -> "dependency_unknown";
            };
            String minimum=item.minimum()==null?"":" >= "+item.minimum();
            String installed=item.installed()==null?"":" ("+item.installed()+")";
            ImGui.textWrapped(label(status)+" · "+item.path()+minimum+installed);
        }
        if (report.omitted()>0) ImGui.textWrapped(label("dependency_more")+" "+report.omitted());
        ImGui.textDisabled(label("template_count")+" "+pack.templates().size());
    }

    private static void managePacks(TimelineModel model,AnimationAssetLibrary library,boolean readOnly) {
        var store=GlobalAnimationPackStore.getInstance();
        ImGui.textUnformatted(label("pack_manager")+" · "+store.getCachedPackCount());
        if (store.slots().isEmpty()) ImGui.textWrapped(label("page_no_packs"));
        if (ImGui.smallButton(label("refresh_packs"))) store.invalidateCache();
        ImGui.textWrapped(label("pack_keep"));
        if (pendingToggle!=null && !store.slots().contains(pendingToggle)) pendingToggle=null;
        ImGui.setNextItemWidth(-1);
        boolean changed=ImGui.inputTextWithHint("##packSearch",label("pack_search_hint"),packQuery);
        ImGui.setNextItemWidth(-1);
        changed|=ImGui.combo("##packScope",packScope,new String[]{label("browser_all"),label("pack_active"),
                label("removed_pack"),label("pack_warnings")});
        if (changed) pendingToggle=null;
        int matches=0;
        for (var slot:store.slots()) {
            var pack=slot.manifest();
            if (packScope.get()==1 && !slot.active() || packScope.get()==2 && slot.active()
                    || packScope.get()==3 && slot.warnings().isEmpty() && !store.hasUnavailableDependencies(pack) || !matchesPack(pack,packQuery.get())) continue;
            matches++;
            ImGui.pushID(slot.file().toString());
            try {
                String title=(slot.active()?"":label("removed_pack")+" · ")+pack.name()+" · "+pack.version();
                if (!ImGui.treeNode(title+"###installed")) continue;
                try {
                    PackPublishing.preview(store.cover(slot));
                    packDetails(pack);
                    ImGui.textWrapped(slot.file().getFileName().toString());
                    for (var warning:slot.warnings()) ImGui.textWrapped(warning);
                    int refs=references(model,slot);
                    ImGui.textWrapped(I18n.translate("gui.director.actor.assets.pack_refs",pack.entries().size(),refs));
                    if (!pack.entries().isEmpty() && ImGui.treeNode(label("pack_contents"))) {
                        for (var item:pack.entries()) {
                            ImGui.textWrapped(item.name()+" · "+item.rigId()+" · "+item.duration()+" s");
                            if (ImGui.isItemHovered()) ImGui.setTooltip(item.assetId());
                        }
                        ImGui.treePop();
                    }
                    if (slot.active() && slot.warnings().isEmpty() && !pack.templates().isEmpty()) {
                        if (ImGui.button(label("browse_pack"),-1,0)) {
                            TemplateBrowser.focus(pack);
                            navigation.request(ActorAssetNavigation.View.TEMPLATES);
                        }
                        if (ImGui.treeNode(label("page_templates"))) {
                            PerformancePackPanel.list(pack.templates(),false);
                            ImGui.treePop();
                        }
                    }
                    boolean blocked=!slot.active() && store.active(pack.packId())!=null;
                    if (blocked) ImGui.textWrapped(label("restore_blocked"));
                    ImGui.beginDisabled(readOnly || blocked);
                    try {
                        if (!slot.equals(pendingToggle)) {
                            if (ImGui.button(label(slot.active()?"remove_pack":"restore_pack"))) pendingToggle=slot;
                        } else {
                            ImGui.textWrapped(label(slot.active()?"remove_question":"restore_question"));
                            if (slot.active()) {
                                var affected=store.affectedByDisabling(pack.packId());
                                if (!affected.isEmpty()) {
                                    ImGui.textWrapped(label("dependency_impact")+" "+affected.size());
                                    for (String id:affected) ImGui.textWrapped("• "+id);
                                }
                            }
                            if (ImGui.button(label("confirm_pack_change"))) {
                                try {
                                    store.setActive(slot,!slot.active());
                                    store.syncInto(library);
                                    setStatus(com.director.ui.feedback.InlineNotice.Level.INFO,label("pack_done"));
                                } catch (java.io.IOException | RuntimeException e) {
                                    setStatus(com.director.ui.feedback.InlineNotice.Level.ERROR,e.getMessage());
                                }
                                pendingToggle=null;
                            }
                            ImGui.sameLine();
                            if (ImGui.button(I18n.translate("gui.director.properties.adapter.actor.common.cancel"))) pendingToggle=null;
                        }
                    } finally { ImGui.endDisabled(); }
                } finally { ImGui.treePop(); }
            } finally { ImGui.popID(); }
        }
        if (matches==0 && !store.slots().isEmpty()) ImGui.textWrapped(label("pack_no_match"));
    }

    private static void reviewPack(TimelineModel model,AnimationAssetLibrary library) {
        var inspection=pendingPack.inspection();
        var pack=inspection.manifest();
        ImGui.textWrapped(pack.name()+" · "+pack.version());
        if (inspection.cover()!=null) PackPublishing.preview(inspection.cover().thumbnail());
        packDetails(pack);
        boolean global=installImportedPackGlobally.get();
        var store=GlobalAnimationPackStore.getInstance();
        var prior=global?store.active(pack.packId()):null;
        var policy=conflictChoice.get()==0?AnimationPackIO.ConflictPolicy.RENAME:AnimationPackIO.ConflictPolicy.SKIP;
        var plan=pendingPack.review().plan(inspection,library,policy);
        long duplicates=plan.stream().filter(AnimationPackIO.Decision::conflict).count();
        ImGui.textWrapped(I18n.translate("gui.director.actor.assets.pack_summary",plan.size(),duplicates));
        if (duplicates>0) {
            ImGui.setNextItemWidth(-1);
            if (ImGui.combo("##conflictPolicy",conflictChoice,new String[]{label("pack_rename"),label("pack_skip")})) {
                policy=conflictChoice.get()==0?AnimationPackIO.ConflictPolicy.RENAME:AnimationPackIO.ConflictPolicy.SKIP;
                plan=pendingPack.review().plan(inspection,library,policy);
            }
            if (global) ImGui.textWrapped(label("pack_policy_hint"));
            ImGui.beginChild("##packConflicts",0,Math.min(6,duplicates+1)*ImGui.getTextLineHeightWithSpacing()+8,true);
            try {
                for (var d:plan) if (d.conflict())
                    ImGui.textWrapped(d.source()+" → "+(d.skipped()?label("pack_skipped"):d.destination()));
            } finally { ImGui.endChild(); }
        }
        long added=plan.stream().filter(d->!d.skipped()).count();
        ImGui.textWrapped(I18n.translate("gui.director.actor.assets.pack_plan",added,plan.size()-added));
        if (!plan.isEmpty() && ImGui.treeNode(label("pack_contents")+"##previewPack")) {
            for (var item:inspection.assets()) ImGui.textWrapped(item.name()+" · "+item.rigId()+" · "+item.duration()+" s");
            ImGui.treePop();
        }
        pendingPack.demo().draw(1,true,true);
        if (!pack.templates().isEmpty() && ImGui.treeNode(label("page_templates")+"##reviewTemplates")) {
            ImGui.setNextItemWidth(-1);
            ImGui.inputTextWithHint("##pendingQuery",label("pack_template_search"),pendingQuery);
            String term=pendingQuery.get().strip().toLowerCase(java.util.Locale.ROOT);
            var items=pack.templates().stream().filter(t->t.name().toLowerCase(java.util.Locale.ROOT).contains(term)).toList();
            if (items.isEmpty()) ImGui.textWrapped(label("pack_no_match"));
            else PerformancePackPanel.list(items,false);
            ImGui.textWrapped(label("template_hint"));
            ImGui.treePop();
        }
        for (var warning:inspection.warnings()) ImGui.textWrapped(warning);
        boolean blocked=library.isReadOnlySnapshot() || !global && added==0 && pack.templates().isEmpty();
        if (global) {
            String problem=pendingPack.review().problem(inspection,store,prior);
            if (problem!=null) {
                ImGui.textWrapped(problem);
                blocked=true;
            }
        }
        if (prior!=null) {
            ImGui.textWrapped(prior.manifest().version()+" → "+pack.version());
            if (!GlobalAnimationPackStore.newer(pack.version(),prior.manifest().version())) {
                ImGui.textWrapped(label("version_blocked"));
                blocked=true;
            } else {
                ImGui.textWrapped(label("pack_keep"));
                ImGui.textWrapped(I18n.translate("gui.director.actor.assets.pack_refs",prior.manifest().entries().size(),references(model,prior)));
            }
        }
        ImGui.beginDisabled(blocked);
        boolean confirm=ImGui.button(label(prior!=null?"confirm_upgrade":global?"confirm_install":pack.entries().isEmpty()?"template_session":"confirm_import"));
        ImGui.endDisabled();
        if (confirm) {
            try {
                var file=pendingPack.file();
                if (java.nio.file.Files.size(file)!=pendingPack.size() ||
                        !java.nio.file.Files.getLastModifiedTime(file).equals(pendingPack.modified()))
                    throw new IllegalArgumentException(label("pack_changed"));
                com.director.actor.animation.pack.AnimationPackIO.ImportReport result;
                if (installImportedPackGlobally.get()) {
                    result = com.director.actor.animation.pack.GlobalAnimationPackStore.getInstance()
                            .install(pendingPack.file(),pack,prior,library,
                                    policy);
                } else {
                    result = ActorAnimationAssetEditing.importReviewed(model,library,inspection,policy);
                }
                if (!global && !result.manifest().templates().isEmpty())
                    PerformancePackPanel.open(result.manifest());
                if (result.importedIds().isEmpty() && !result.manifest().templates().isEmpty()) {
                    TemplateBrowser.focus(result.manifest());
                    navigation.request(ActorAssetNavigation.View.TEMPLATES);
                }
                if (!result.importedIds().isEmpty()) {
                    library.find(result.importedIds().getFirst()).ifPresent(a -> selectAsset(a, library));
                }
                setStatus(com.director.ui.feedback.InlineNotice.Level.INFO, I18n.translate("gui.director.actor.assets.import_pack_done",
                        result.manifest().name(), result.importedIds().size(), result.skippedIds().size())+" · "+label("template_count")+" "+result.manifest().templates().size());
            } catch (java.io.IOException | RuntimeException failure) {
                setStatus(com.director.ui.feedback.InlineNotice.Level.ERROR,
                        I18n.translate("gui.director.actor.assets.import_pack_failed",failure.getMessage()));
            } finally { pendingPack=null; }
        }
        ImGui.sameLine();
        if (ImGui.button(I18n.translate("gui.director.properties.adapter.actor.common.cancel")+"##cancelPack")) pendingPack=null;
        ImGui.separator();
    }

    private static void renderConfirmModal(TimelineModel model, AnimationAssetLibrary library) {
        String modalId = confirmModalTitle();
        if (openConfirmModal) {
            ImGui.openPopup(modalId);
            openConfirmModal = false;
        }
        ImGui.setNextWindowSizeConstraints(com.director.ui.theme.UITheme.scaled(360f), 0f,
                com.director.ui.theme.UITheme.scaled(560f), Float.MAX_VALUE);
        if (!ImGui.beginPopupModal(modalId, imgui.flag.ImGuiWindowFlags.AlwaysAutoResize)) {
            return;
        }
        try {
            String actionTitle = pendingConfirmTitle != null ? pendingConfirmTitle : I18n.translate("gui.director.actor.assets.confirm_edit_title");
            ImGui.textWrapped(I18n.translate("gui.director.actor.assets.confirm_edit_body", actionTitle, pendingConfirmRefs));
            ImGui.separator();
            float btnH = com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT;
            if (ImGui.button(I18n.translate("gui.director.actor.assets.confirm_ok") + "##assetConfirmOk", 0f, btnH)) {
                if (pendingConfirmAction != null) pendingConfirmAction.run();
                pendingConfirmAction = null;
                ImGui.closeCurrentPopup();
            }
            if (selected != null) {
                ImGui.sameLine();
                if (ImGui.button(I18n.translate("gui.director.actor.assets.confirm_dup_first") + "##assetConfirmDup", 0f, btnH)) {
                    String copySuffix = I18n.translate("gui.director.actor.assets.copy_suffix");
                    run(() -> selectAsset(ActorAnimationAssetEditing.duplicate(model, library, selected.id(),
                            ActorAnimationAssetEditing.uniqueId(library, "project:animation"), selected.name() + copySuffix), library));
                    pendingConfirmAction = null;
                    ImGui.closeCurrentPopup();
                }
            }
            ImGui.sameLine();
            if (ImGui.button(I18n.translate("gui.director.properties.adapter.actor.common.cancel") + "##assetConfirmCancel", 0f, btnH)) {
                pendingConfirmAction = null;
                ImGui.closeCurrentPopup();
            }
        } finally {
            ImGui.endPopup();
        }
    }

    private static void renderSavePackModal(TimelineModel model, AnimationAssetLibrary library, UUID actorId) {
        String modalId = savePackModalTitle();
        if (openSavePackModal) {
            ImGui.openPopup(modalId);
            openSavePackModal = false;
        }
        ImGui.setNextWindowSizeConstraints(com.director.ui.theme.UITheme.scaled(420f), 0f,
                com.director.ui.theme.UITheme.scaled(600f), Float.MAX_VALUE);
        if (!ImGui.beginPopupModal(modalId, imgui.flag.ImGuiWindowFlags.AlwaysAutoResize)) {
            return;
        }
        try {
            ImGui.textWrapped(I18n.translate("gui.director.actor.assets.save_pack_hint"));
            if (!savePackError.isEmpty()) {
                com.director.ui.feedback.InlineNotice.draw(com.director.ui.feedback.InlineNotice.Level.ERROR, savePackError);
            }
            ImGui.separator();
            com.director.ui.properties.PropertyRow.field(I18n.translate("gui.director.actor.assets.pack_name"));
            ImGui.inputText("##savePackName", packNameDraft);
            com.director.ui.properties.PropertyRow.field(label("pack_version"));
            ImGui.inputText("##savePackVersion",packVersion);
            String[] catLabels = new String[PACK_CATEGORIES.length];
            for (int i = 0; i < PACK_CATEGORIES.length; i++) {
                catLabels[i] = I18n.translate("gui.director.actor.assets.pack_cat_" + PACK_CATEGORIES[i]);
            }
            com.director.ui.properties.PropertyRow.field(I18n.translate("gui.director.actor.assets.pack_category"));
            ImGui.combo("##savePackCat", packCategoryIdx, catLabels);
            com.director.ui.properties.PropertyRow.field(I18n.translate("gui.director.actor.assets.pack_author"));
            ImGui.inputText("##savePackAuthor", packAuthorDraft);
            com.director.ui.properties.PropertyRow.field(I18n.translate("gui.director.actor.assets.pack_desc"));
            ImGui.inputText("##savePackDesc", packDescDraft);
            com.director.ui.properties.PropertyRow.field(I18n.translate("gui.director.actor.assets.pack_tags"));
            ImGui.inputText("##savePackTags", packTagsDraft);
            actionPublishing.termsControls();
            actionPublishing.coverControls();
            ImGui.separator();

            String category = PACK_CATEGORIES[Math.clamp(packCategoryIdx.get(), 0, PACK_CATEGORIES.length - 1)];
            List<String> tags = ActorActionPackExporter.parseTags(packTagsDraft.get());
            float btnH = com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT;

            if (ImGui.button(I18n.translate("gui.director.actor.assets.save_to_global") + "##savePackGlobal", 0f, btnH)) {
                try {
                    var extracted = ActorActionPackExporter.extractCurrentActorAction(
                            model, library, actorId, packNameDraft.get(), category, packAuthorDraft.get(), tags);
                    var savedPath = com.director.actor.animation.pack.GlobalAnimationPackStore.getInstance()
                            .saveAssetAsGlobalPack(packNameDraft.get(), category, packAuthorDraft.get(),
                                    packDescDraft.get(), tags, extracted.asset(), library,version(),actionPublishing.cover(),actionPublishing.terms());
                    selectAsset(extracted.asset(), library);
                    savePackError = "";
                    setStatus(com.director.ui.feedback.InlineNotice.Level.INFO, I18n.translate("gui.director.actor.assets.save_global_done",
                            extracted.asset().name(), extracted.propEventCount(), savedPath.getFileName().toString()));
                    ImGui.closeCurrentPopup();
                } catch (java.io.IOException | RuntimeException ex) {
                    savePackError = I18n.translate("gui.director.actor.assets.export_pack_failed", ex.getMessage());
                }
            }
            ImGui.sameLine();
            if (ImGui.button(I18n.translate("gui.director.actor.assets.export_dirpack_file") + "##savePackFile", 0f, btnH)) {
                try {
                    var extracted = ActorActionPackExporter.extractCurrentActorAction(
                            model, library, actorId, packNameDraft.get(), category, packAuthorDraft.get(), tags);
                    String file = choosePackFile(true);
                    if (file != null) {
                        java.nio.file.Path path = java.nio.file.Path.of(file);
                        String fileName = path.getFileName().toString();
                        if (!fileName.toLowerCase(java.util.Locale.ROOT).endsWith(com.director.actor.animation.pack.AnimationPackIO.FILE_EXTENSION)) {
                            path = path.resolveSibling(fileName + com.director.actor.animation.pack.AnimationPackIO.FILE_EXTENSION);
                        }
                        String packTitle = packNameDraft.get().isBlank() ? extracted.asset().name() : packNameDraft.get().trim();
                        String packId = GlobalAnimationPackStore.packIdForName(packTitle);
                        com.director.actor.animation.pack.AnimationPackIO.exportPack(
                                path, packId, packTitle, packAuthorDraft.get().trim(), version(),
                                category, packDescDraft.get().trim(), tags, List.of(extracted.asset()),List.of(),actionPublishing.cover(),actionPublishing.terms());
                        savePackError = "";
                        setStatus(com.director.ui.feedback.InlineNotice.Level.INFO, I18n.translate("gui.director.actor.assets.export_pack_done", 1, path.toString()));
                        ImGui.closeCurrentPopup();
                    }
                } catch (java.io.IOException | RuntimeException ex) {
                    savePackError = I18n.translate("gui.director.actor.assets.export_pack_failed", ex.getMessage());
                }
            }
            ImGui.sameLine();
            if (ImGui.button(I18n.translate("gui.director.properties.adapter.actor.common.cancel") + "##savePackCancel", 0f, btnH)) {
                savePackError = "";
                ImGui.closeCurrentPopup();
            }
        } finally {
            ImGui.endPopup();
        }
    }

    private static void renderSounds(TimelineModel model, AnimationAssetLibrary library, AnimationAsset asset) {
        if (!ImGui.treeNode("预设音效##assetSounds")) return;
        try {
            float btnH = com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT;
            var markers = asset.markers();
            for (int i = 0; i < markers.size(); i++) {
                var marker = markers.get(i);
                if (marker.sound() == null) continue;
                ImGui.text(String.format(java.util.Locale.ROOT, "%.2fs · %s · 音量 %.2f · 音调 %.2f",
                        marker.time(), marker.sound().soundId(), marker.sound().volume(), marker.sound().pitch()));
                ImGui.sameLine();
                if (ImGui.smallButton("删除##assetSound" + i)) {
                    int index = i;
                    run(() -> ActorAnimationAssetEditing.changeSoundMarker(model, library, asset, index, null));
                    break;
                }
            }
            com.director.ui.properties.PropertyRow.field("声音 ID");
            ImGui.inputText("##assetSoundId", soundId);
            com.director.ui.properties.PropertyRow.field("资产时间（秒）");
            ImGui.dragFloat("##assetSoundTime", soundTime.getData(), 0.05f, 0f, 3600f, "%.2fs", imgui.flag.ImGuiSliderFlags.AlwaysClamp);
            com.director.ui.properties.PropertyRow.field("音量");
            ImGui.dragFloat("##assetSoundVolume", soundVolume.getData(), 0.02f, 0f, 2f, "%.2f", imgui.flag.ImGuiSliderFlags.AlwaysClamp);
            com.director.ui.properties.PropertyRow.field("音调");
            ImGui.dragFloat("##assetSoundPitch", soundPitch.getData(), 0.02f, 0.5f, 2f, "%.2f", imgui.flag.ImGuiSliderFlags.AlwaysClamp);
            if (ImGui.button("添加音效##assetAddSound", -1f, btnH)) run(() -> {
                String id = soundId.get().trim();
                var sound = new AnimationMarker.Sound(id, soundVolume.get(), soundPitch.get());
                var marker = new AnimationMarker(soundTime.get(), id, sound);
                ActorAnimationAssetEditing.changeSoundMarker(model, library, asset, -1, marker);
            });
        } finally {
            ImGui.treePop();
        }
    }

    static void run(Runnable operation) {
        try {
            operation.run();
            setStatus(com.director.ui.feedback.InlineNotice.Level.INFO, "操作完成，可使用时间线撤销/重做。");
        } catch (RuntimeException e) {
            setStatus(com.director.ui.feedback.InlineNotice.Level.ERROR, e.getMessage());
            org.slf4j.LoggerFactory.getLogger(ActorAnimationAssetPanel.class).warn("Animation asset edit failed", e);
        }
    }

    private static void selectAsset(AnimationAsset asset, AnimationAssetLibrary library) {
        if (selected!=asset) ActorAnimationTryOnSession.getInstance().stop();
        selectedBuiltin=null;
        selected = asset;
        name.set(asset.name());
        targetId.set(ActorAnimationAssetEditing.uniqueId(library, asset.id() + "_copy"));
        ActorAnimationAuthoringSettings.getInstance().setAssetId(asset.id());
    }

    static EntityAnimationClip activeClip(TimelineModel model, TimelineTrack track) {
        return ActorAnimationTarget.resolve(model,track);
    }

    private static String chooseFile(boolean save) {
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var filters = stack.mallocPointer(1);
            filters.put(stack.UTF8("*.json")).flip();
            return save
                    ? org.lwjgl.util.tinyfd.TinyFileDialogs.tinyfd_saveFileDialog(
                            "导出动画（请选择新文件名）", "animation.json", filters, "Director animation JSON")
                    : org.lwjgl.util.tinyfd.TinyFileDialogs.tinyfd_openFileDialog(
                            "导入 Director 动画", "", filters, "Director animation JSON", false);
        }
    }

    private static java.nio.file.Path chooseDraft(boolean save) {
        try (var stack=org.lwjgl.system.MemoryStack.stackPush()) {
            var filters=stack.mallocPointer(save?1:2);
            filters.put(stack.UTF8("*.dirdraft"));
            if (!save) filters.put(stack.UTF8("*.dirpack"));
            filters.flip();
            String file=save?org.lwjgl.util.tinyfd.TinyFileDialogs.tinyfd_saveFileDialog(
                    label("draft_save"),"animations.dirdraft",filters,"Director (*.dirdraft)"):
                    org.lwjgl.util.tinyfd.TinyFileDialogs.tinyfd_openFileDialog(
                            label("draft_open"),"",filters,"Director (*.dirdraft, *.dirpack)",false);
            if (file==null) return null;
            if (save && !file.toLowerCase(java.util.Locale.ROOT).endsWith(".dirdraft")) file+=".dirdraft";
            return java.nio.file.Path.of(file);
        }
    }

    private static void draftControls(boolean exporting) {
        ImGui.beginDisabled(exporting);
        try {
            if (ImGui.button(label("draft_open"),-1,0)) {
                var file=chooseDraft(false);
                if (file!=null) {
                    boolean pack=file.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".dirpack");
                    pendingDraft=pack?PublicationDraft.from(AnimationPackIO.inspectPack(file)):PublicationDraft.read(file);
                    draftOrigin=file;
                }
            }
            if (pendingDraft!=null) {
                ImGui.textWrapped(draftOrigin.getFileName()+" · "+pendingDraft.title()+" · "+pendingDraft.version());
                ImGui.textWrapped(label("draft_replace_hint"));
                if (ImGui.button(label("draft_replace"),-1,0)) {
                    var next=new PackPublishing();
                    next.restore(pendingDraft);
                    publishing=next;
                    sourcePack=draftOrigin.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".dirpack")?draftOrigin:null;
                    pendingDraft=null;
                    pendingPack=null;
                }
                if (ImGui.smallButton(I18n.translate("gui.director.properties.adapter.actor.common.cancel")+"##draft"))
                    pendingDraft=null;
            }
        } catch (java.io.IOException | RuntimeException ex) {
            pendingDraft=null;
            setStatus(com.director.ui.feedback.InlineNotice.Level.ERROR,ex.getMessage());
        } finally { ImGui.endDisabled(); }
    }

    private static String choosePackFile(boolean save) {
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var filters = stack.mallocPointer(1);
            filters.put(stack.UTF8("*.dirpack")).flip();
            return save
                    ? org.lwjgl.util.tinyfd.TinyFileDialogs.tinyfd_saveFileDialog(
                            I18n.translate("gui.director.actor.assets.export_pack_dialog"),
                            "animations.dirpack", filters, "Director Animation Pack (*.dirpack)")
                    : org.lwjgl.util.tinyfd.TinyFileDialogs.tinyfd_openFileDialog(
                            I18n.translate("gui.director.actor.assets.import_pack_dialog"),
                            "", filters, "Director Animation Pack (*.dirpack)", false);
        }
    }
}
