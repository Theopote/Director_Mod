package com.director.ui.properties.actor;

import com.director.actor.ActorRegistryManager;
import com.director.ui.properties.Card;
import com.director.actor.animation.AnimationLibrary;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.rig.skeleton.*;
import com.director.timeline.model.entity.*;
import imgui.ImGui;
import imgui.type.ImInt;
import java.util.*;

/** Edits the Spawn inspector draft; the existing gesture commits one undoable change. */
public final class ActorSpawnPresetPropertyUI {
    private ActorSpawnPresetPropertyUI() {}
    private static final ActorPresetFocusRequest<EntitySpawnClip> focusRequest=new ActorPresetFocusRequest<>();
    public static void requestFocus(EntitySpawnClip source) {focusRequest.request(source);}
    private static final com.director.ui.actor.pose.ActorAnimationCatalog.Cache catalogCache=new com.director.ui.actor.pose.ActorAnimationCatalog.Cache();
    private static final com.director.ui.actor.pose.ActorInspectorPlayback playbackQuery=new com.director.ui.actor.pose.ActorInspectorPlayback();
    private static final imgui.type.ImString pickerSearch = new imgui.type.ImString(128);
    private static final java.util.Deque<String> recentPresets = new java.util.ArrayDeque<>();
    private static final int MAX_RECENT_PRESETS = 5;
    /** null = all categories. Creator-facing filter for the primary preset combo. */
    private static com.director.actor.animation.ActorPresetCategory pickerCategory;

    private static void rememberRecent(String animationId) {
        if (animationId == null || animationId.isBlank()) return;
        recentPresets.remove(animationId);
        recentPresets.addFirst(animationId);
        while (recentPresets.size() > MAX_RECENT_PRESETS) recentPresets.removeLast();
    }

    private static com.director.ui.actor.pose.ActorAnimationCatalog.Entry findEntry(
            List<com.director.ui.actor.pose.ActorAnimationCatalog.Entry> catalog, String id) {
        if (id == null) return null;
        for (var entry : catalog) {
            if (id.equals(entry.id())) return entry;
        }
        return null;
    }

    private static void renderLayerBar(EntitySpawnClip draft, ActorPresetBinding primary, ActorPresetBinding secondary) {
        if (primary == null && secondary == null && draft.getBoneAnimationId() == null) return;
        if (ImGui.treeNode(presetText("layer_bar") + "##actorPoseLayerBar")) {
            float barH = com.director.ui.theme.UITheme.scaled(16f);
            if (primary != null) {
                var b = primary.blend();
                ImGui.progressBar(Math.clamp(b.weight(), 0f, 1f), -1f, barH,
                        presetText("layer_primary", primary.animationId(), b.mode().name(), Math.round(b.weight() * 100f)));
            }
            if (secondary != null) {
                var b = secondary.blend();
                ImGui.progressBar(Math.clamp(b.weight(), 0f, 1f), -1f, barH,
                        presetText("layer_secondary", secondary.animationId(), b.mode().name(), Math.round(b.weight() * 100f)));
            }
            if (draft.getBoneAnimationId() != null) {
                var b = draft.getBlendSettings();
                float w = draft.isBoneAnimationMuted() ? 0f : b.weight();
                String modeLabel = draft.isBoneAnimationMuted() ? presetText("muted") : b.mode().name();
                ImGui.progressBar(Math.clamp(w, 0f, 1f), -1f, barH,
                        presetText("layer_manual", modeLabel, Math.round(w * 100f)));
            }
            ImGui.treePop();
        }
    }

    /**
     * When user edits cause primary OVERRIDE to fight secondary OVERRIDE, downgrade secondary
     * to ADDITIVE with weight capped at 0.5. Never mutates draft when {@code fromUserInteraction} is false
     * so simply opening the inspector on a legacy conflicting clip neither mutates data nor creates an undo entry.
     */
    public static boolean reconcileSecondaryAgainstPrimary(EntitySpawnClip draft, ActorPresetBinding primary,
            boolean fromUserInteraction) {
        if (!fromUserInteraction || draft == null) return false;
        var secondary = draft.getSecondaryPreset();
        if (primary == null || secondary == null || !secondary.conflictsWith(primary)) return false;
        draft.setSecondaryPreset(additive(secondary, Math.min(.5f, secondary.blend().weight())));
        return true;
    }

    private static EntitySpawnClip secondaryDowngradeNoticeOwner;
    private static boolean secondaryDowngradeNoticeVisible;
    /** Called after the inspector draft commits, so duplication never races a pending property edit. */
    private static String independentError = "";
    private static EntitySpawnClip independentErrorOwner;

    public static void renderIndependentAction(EntitySpawnClip source) {
        if (independentErrorOwner != source) {
            independentError = "";
            independentErrorOwner = source;
        }
        if(source == null || source.getPreset()==null) return;
        var library=AnimationAssetLibrary.getInstance();
        var asset=library.find(source.getPreset().animationId()).orElse(null);
        if(asset==null) { independentError = ""; return; } // Built-in fixed Pose actions are read-only references, not editable rig assets.
        var model=com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
        var wrapper=source.getTimelineClip();var track=wrapper==null?null:wrapper.getParentTrack();
        boolean blocked=model==null || track==null || track.isLocked() || track.isMuted() || source.isMuted() || model.isPlaying()
                || model.isScrubbing() || com.director.ui.actor.pose.ActorBoneGizmoController.getInstance().isDragging()
                || com.director.ui.actor.gizmo.ActorGizmoController.getInstance().isDragging();
        ImGui.beginDisabled(blocked);
        if(ImGui.button(presetText("independent") + "##spawnPresetIndependent")) {
            try {
                com.director.ui.actor.pose.ActorAnimationAssetEditing.makePresetIndependent(model,library,track,source,
                        "project:preset_"+UUID.randomUUID(),presetText("copy_name", asset.name()));
                independentError = "";
            } catch(IllegalArgumentException failure) {
                independentError = failure.getMessage() == null ? "" : failure.getMessage();
            }
        }
        ImGui.endDisabled();
        if (!independentError.isEmpty()) com.director.ui.feedback.InlineNotice.draw(com.director.ui.feedback.InlineNotice.Level.ERROR, independentError);
        else if(ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) ImGui.setTooltip(presetText("independent_hint"));
    }
    private static ActorPresetBinding renderScopeButtons(ActorPresetBinding binding,RigDefinition rig,ActorClipInspectorGesture gesture) {
        var result=binding;
        var scopes = ActorPresetScope.values();
        if (ImGui.beginTable("##presetScopeTable", scopes.length, imgui.flag.ImGuiTableFlags.SizingStretchSame)) {
            ImGui.tableNextRow();
            for (var scope : scopes) {
                ImGui.tableNextColumn();
                String scopeLabel = presetText("scope_" + scope.name().toLowerCase(Locale.ROOT));
                boolean selected = scope.matches(result, rig);
                if (selected) ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, ImGui.getColorU32(imgui.flag.ImGuiCol.ButtonActive));
                ImGui.beginDisabled(!scope.supported(rig));
                if (ImGui.button(scopeLabel + "##presetScope" + scope.name(), -1f, 0f)) {
                    result = scope.apply(result, rig);
                    gesture.requestCommit();
                }
                ImGui.endDisabled();
                if (selected) ImGui.popStyleColor();
                if (!scope.supported(rig) && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled))
                    ImGui.setTooltip(presetText("scope_unavailable"));
            }
            ImGui.endTable();
        }
        var resolved = result;
        if (Arrays.stream(scopes).noneMatch(scope -> scope.matches(resolved, rig)))
            ImGui.textDisabled(presetText("scope_custom_hint"));
        return result;
    }

    private static ActorPresetBinding withWeight(ActorPresetBinding binding, float weight) {
        var blend = binding.blend();
        return new ActorPresetBinding(binding.animationId(), binding.loop(), binding.speed(),
                new PoseBlendSettings(blend.mode(), weight, blend.channels(), blend.allBones(), blend.boneIds(),
                        blend.fadeIn(), blend.fadeOut()));
    }
    private static ActorPresetBinding additive(ActorPresetBinding binding, float weight) {
        var blend = binding.blend();
        return new ActorPresetBinding(binding.animationId(), binding.loop(), binding.speed(),
                new PoseBlendSettings(PoseLayer.BlendMode.ADDITIVE, weight, blend.channels(), blend.allBones(),
                        blend.boneIds(), blend.fadeIn(), blend.fadeOut()));
    }

    public static void render(EntitySpawnClip source,EntitySpawnClip draft,ActorClipInspectorGesture gesture) {
        if (secondaryDowngradeNoticeOwner != source) {
            secondaryDowngradeNoticeVisible = false;
            secondaryDowngradeNoticeOwner = source;
        }
        boolean focus=focusRequest.consume(source);
        if(focus) ImGui.setNextItemOpen(true,imgui.flag.ImGuiCond.Always);
        if(!Card.begin("spawnPresetCard", presetText("title"), false)) {Card.end();playbackQuery.clear();return;}
        try {
            if(focus) ImGui.setScrollHereY(0);
            ImGui.pushID("spawnPreset");
            try {
                var wrapper=source.getTimelineClip();
                var payload=wrapper==null || wrapper.getParentTrack()==null?null:wrapper.getParentTrack().getActorTrackPayload();
                var actor=payload==null || payload.getActorRef()==null?null:
                        ActorRegistryManager.getInstance().getActor(payload.getActorRef().getActorId()).orElse(null);
                var catalog=catalogCache.entries(AnimationAssetLibrary.getInstance(),AnimationLibrary.getInstance(),actor);
                var rig=ActorRigCompatibility.resolveRig(actor).orElse(null);
                var binding=draft.getPreset();
                renderLayerBar(draft, binding, draft.getSecondaryPreset());
                String current = presetText("none");
                if(binding!=null) {
                    String id=binding.animationId();
                    var matched = findEntry(catalog, id);
                    current = matched != null
                            ? matched.name() + " · " + matched.purpose().label() + (matched.compatible() ? "" : " · " + presetText("incompatible"))
                            : presetText("missing", id);
                }
                boolean primaryComboChanged = false;
                if (ImGui.beginCombo(presetText("primary") + "##primaryAsset", current)) {
                    try {
                        ImGui.setNextItemWidth(-1f);
                        ImGui.inputTextWithHint("##primaryPresetSearch", presetText("search"), pickerSearch);
                        renderCategoryFilter(catalog, draft.getBoneAnimationId());
                        String query = pickerSearch.get().trim().toLowerCase(Locale.ROOT);
                        if (ImGui.selectable(presetText("none") + "##clearPrimary", binding == null) && binding != null) {
                            binding = null;
                            primaryComboChanged = true;
                            secondaryDowngradeNoticeVisible = false;
                            gesture.requestCommit();
                        }
                        if (query.isEmpty() && pickerCategory == null && !recentPresets.isEmpty()) {
                            ImGui.separator();
                            ImGui.textDisabled(presetText("recent"));
                            for (String recentId : recentPresets) {
                                var entry = findEntry(catalog, recentId);
                                if (entry == null || entry.isPose() || !entry.compatible() || entry.id().equals(draft.getBoneAnimationId())) continue;
                                boolean selected = binding != null && entry.id().equals(binding.animationId());
                                var candidate = ActorPresetBinding.select(entry.id(), binding, rig);
                                if (ImGui.selectable(entry.name() + "##recentPrimary_" + entry.id(), selected) && !selected) {
                                    binding = candidate;
                                    primaryComboChanged = true;
                                    rememberRecent(entry.id());
                                    gesture.requestCommit();
                                }
                            }
                            ImGui.separator();
                        }
                        var filtered = catalogCache.filter(catalog, query, null, null, pickerCategory, true, draft.getBoneAnimationId());
                        for (var entry : filtered) {
                            if (entry.isPose()) continue;
                            boolean selected = binding != null && entry.id().equals(binding.animationId());
                            String label = entry.name() + " · " + categoryLabel(entry.category());
                            var candidate = ActorPresetBinding.select(entry.id(), binding, rig);
                            if (ImGui.selectable(label + "##" + entry.id(), selected) && !selected) {
                                binding = candidate;
                                primaryComboChanged = true;
                                rememberRecent(entry.id());
                                gesture.requestCommit();
                            }
                        }
                    } finally {
                        ImGui.endCombo();
                    }
                }
                if (primaryComboChanged) {
                    draft.setPreset(binding);
                    if (reconcileSecondaryAgainstPrimary(draft, binding, true)) {
                        secondaryDowngradeNoticeVisible = true;
                        gesture.requestCommit();
                    } else {
                        secondaryDowngradeNoticeVisible = false;
                    }
                }
                renderSecondary(draft, gesture, catalog, rig);
                if (secondaryDowngradeNoticeVisible && draft.getSecondaryPreset() != null) {
                    com.director.ui.feedback.InlineNotice.draw(
                            com.director.ui.feedback.InlineNotice.Level.INFO,
                            presetText("primary_blocked"));
                }
                if(binding==null) {playbackQuery.clear();return;}
                boolean changed;
                boolean primaryControlsChanged = false;
                var model=com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
                renderLiveControlTips(source, payload, model, actor);
                var playback=playbackQuery.sample(payload,model.getCurrentTime());
                boolean distanceClock= com.director.actor.runtime.ActorPresetClock.followsDistance(binding.animationId(), playback);
                if(distanceClock) ImGui.textWrapped(presetText("distance_clock"));
                else if(com.director.actor.runtime.ActorPresetClock.purpose(binding.animationId())==com.director.actor.animation.AnimationData.Purpose.LOCOMOTION)
                    ImGui.textWrapped(presetText("local_gait"));
                else ImGui.textWrapped(presetText("local_action"));
                ImGui.beginDisabled(distanceClock);
                boolean loop=binding.loop();changed=ImGui.checkbox(presetText("loop"),loop);
                if(ImGui.isItemHovered()) ImGui.setTooltip("Loop playback when clip duration exceeds animation length.");
                if(changed) loop=!loop;primaryControlsChanged|=changed;gesture.observe("presetLoop",changed);
                float[] speed={binding.speed()};changed=ImGui.sliderFloat(presetText("speed"),speed,.01f,4);primaryControlsChanged|=changed;gesture.observe("presetSpeed",changed);
                if(ImGui.isItemHovered()) ImGui.setTooltip("Playback speed multiplier (0.01x - 4.0x). Disabled when driven by path distance.");
                ImGui.endDisabled();
                var blend=binding.blend();float[] weight={blend.weight()};
                changed=ImGui.sliderFloat(presetText("primary_weight"),weight,0,1);
                if(com.director.ui.properties.NumericFieldReset.apply(weight, 1f)) changed=true;
                com.director.ui.properties.NumericFieldReset.hover("Blend weight (0 = off, 1 = full).", "1");
                primaryControlsChanged|=changed;gesture.observe("presetWeight",changed);
                var mode=new ImInt(blend.mode().ordinal());
                float[] fades={blend.fadeIn(),blend.fadeOut()};
                float fadeLimit=Math.max(0.05f, draft.getLength());
                float[] fadeIn={fades[0]};
                changed=ImGui.sliderFloat(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.blend.fade_in")+"##presetFadeIn", fadeIn, 0f, fadeLimit, "%.2f s");
                if(com.director.ui.properties.NumericFieldReset.apply(fadeIn, 0f)) changed=true;
                com.director.ui.properties.NumericFieldReset.hover("Fade-in / fade-out durations in seconds (clamped to clip duration).", "0");
                if(changed && Float.isFinite(fadeIn[0])) fades[0]=fadeIn[0];
                primaryControlsChanged|=changed;gesture.observe("presetFadeIn",changed);
                float[] fadeOut={fades[1]};
                changed=ImGui.sliderFloat(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.blend.fade_out")+"##presetFadeOut", fadeOut, 0f, fadeLimit, "%.2f s");
                if(com.director.ui.properties.NumericFieldReset.apply(fadeOut, 0f)) changed=true;
                com.director.ui.properties.NumericFieldReset.hover("Fade-in / fade-out durations in seconds (clamped to clip duration).", "0");
                if(changed && Float.isFinite(fadeOut[0])) fades[1]=fadeOut[0];
                primaryControlsChanged|=changed;gesture.observe("presetFadeOut",changed);
                int channels=blend.channels();
                if(ImGui.treeNode(presetText("advanced") + "##presetAdvancedBlend")) {
                    changed=ImGui.combo(presetText("blend"),mode,new String[]{presetText("override"),presetText("additive")});
                    if(ImGui.isItemHovered()) ImGui.setTooltip("OVERRIDE replaces lower layers; ADDITIVE adds delta on top.");
                    primaryControlsChanged|=changed;gesture.observe("presetMode",changed);
                    ImGui.textDisabled(presetText("fade_hint"));
                    int[] bits={RigPose.TRANSLATION,RigPose.ROTATION,RigPose.SCALE};
                    String[] labels={presetText("translation"),presetText("rotation"),presetText("scale")};
                    for(int i=0;i<bits.length;i++) {
                        changed=ImGui.checkbox(labels[i],(channels&bits[i])!=0);
                        if(changed) channels^=bits[i];primaryControlsChanged|=changed;gesture.observe("presetChannel"+i,changed);
                    }
                    ImGui.treePop();
                }
                ImGui.text(presetText("scope"));
                var scopeInput=new ActorPresetBinding(binding.animationId(),loop,speed[0],
                        new PoseBlendSettings(PoseLayer.BlendMode.values()[mode.get()],weight[0],channels,
                                blend.allBones(),blend.boneIds(),fades[0],fades[1]));
                var scopeOutput=renderScopeButtons(scopeInput,rig,gesture);
                primaryControlsChanged|=!scopeOutput.equals(scopeInput);
                blend=scopeOutput.blend();
                ImGui.textDisabled(presetText("scope_help"));
                if(ImGui.isItemHovered()) ImGui.setTooltip(presetText("scope_hint"));
                boolean all=blend.allBones();
                var bones=new LinkedHashSet<>(blend.boneIds());
                if(ImGui.treeNode(presetText("custom_bones") + "##presetCustomBones")) {
                    changed=ImGui.checkbox(presetText("all_bones"),all);
                    if(changed) all=!all;primaryControlsChanged|=changed;gesture.observe("presetAllBones",changed);
                    if(!all && rig!=null) for(var bone:rig.bones()) {
                        changed=ImGui.checkbox(bone.displayName()+"##presetBone"+bone.id(),bones.contains(bone.id()));
                        if(changed) {if(!bones.remove(bone.id())) bones.add(bone.id());}
                        primaryControlsChanged|=changed;gesture.observe("presetBone"+bone.id(),changed);
                    }
                    ImGui.treePop();
                }
                var next=new ActorPresetBinding(binding.animationId(),loop,speed[0],new PoseBlendSettings(
                        PoseLayer.BlendMode.values()[mode.get()],weight[0],channels,all,bones,fades[0],fades[1]));
                if (primaryControlsChanged) {
                    draft.setPreset(next);
                    if (reconcileSecondaryAgainstPrimary(draft, next, true)) {
                        secondaryDowngradeNoticeVisible = true;
                        gesture.requestCommit();
                    } else {
                        secondaryDowngradeNoticeVisible = false;
                    }
                }
                float time=com.director.core.DirectorServices.get().containerTimeline().getTimelineModel().getCurrentTime();
                var feedback=ActorPresetFeedback.resolve(next,rig,time-draft.getStartTime(),draft.getLength(),playback,actor==null?null:actor.getRigProfile());
                boolean muted=source.isMuted() || wrapper!=null && wrapper.getParentTrack()!=null && wrapper.getParentTrack().isMuted();
                ImGui.text(presetText("effective_weight", String.format(Locale.ROOT, "%.1f%%", 100 * (muted ? 0 : feedback.weight()))));
                if(!feedback.available()) ImGui.textWrapped(presetText("unavailable"));
                else if(!feedback.authoredData()) ImGui.textWrapped(presetText("empty_asset"));
                else if(feedback.bones().isEmpty()) {
                    ImGui.textWrapped(presetText("empty_scope"));
                    if(ImGui.button(presetText("restore_scope") + "##restorePresetMask")) {
                        draft.setPreset(ActorPresetScope.restoreChannelsAndBones(next));gesture.requestCommit();
                    }
                }
                else if(rig!=null) ImGui.textWrapped(presetText("affected_bones", feedback.bones().stream()
                        .map(id->rig.bone(rig.requireBoneIndex(id)).displayName()).collect(java.util.stream.Collectors.joining(", "))));
                var routeFeedback=ActorPresetRouteFeedback.resolve(feedback,playback,muted);
                if(routeFeedback==ActorPresetRouteFeedback.LOCAL_CLOCK) {
                    ImGui.textWrapped(presetText("leg_local"));
                    ImGui.beginDisabled(!ActorPresetScope.UPPER.supported(rig));
                    if(ImGui.button(presetText("use_upper") + "##fixPresetLegScope")) {
                        draft.setPreset(ActorPresetScope.UPPER.apply(next,rig));
                        gesture.requestCommit();
                    }
                    ImGui.endDisabled();
                    ImGui.textWrapped(presetText("gait_usage"));
                } else if(routeFeedback==ActorPresetRouteFeedback.DISTANCE_CLOCK) {
                    ImGui.textWrapped(presetText("leg_distance"));
                }
                renderPropGripLinkage(source, payload,
                        com.director.core.DirectorServices.get().containerTimeline().getTimelineModel(),
                        next == null ? null : next.animationId());
                if(ImGui.treeNode(presetText("composition"))) {
                    ImGui.textWrapped(presetText("composition_route"));
                    ImGui.textWrapped(presetText("composition_manual"));
                    ImGui.textWrapped(presetText("composition_blend"));
                    ImGui.textWrapped(presetText("composition_debug"));
                    ImGui.treePop();
                }


            } finally { ImGui.popID(); }
        } finally {
            Card.end();
        }
    }

    private static String presetText(String key, Object... args) {
        return com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.preset." + key, args);
    }

    /** Read-only held-prop & grip advisory strip inside Spawn preset editor (Phase 2.8-F.2 / F2-04). */
    private static void renderPropGripLinkage(EntitySpawnClip source, ActorTrack payload,
                                              com.director.timeline.model.TimelineModel model,
                                              String activePresetId) {
        if (payload == null || model == null) return;
        boolean hasAction = activePresetId != null && !activePresetId.isBlank();
        var report = com.director.ui.actor.pose.ActorActionPropLinkage.inspect(
                payload, model.getCurrentTime(), hasAction,
                com.director.ui.actor.pose.ActorActionPropLinkage.isTwoHandOrientedAnimation(activePresetId));
        if (!report.hasHeldProps()) {
            ImGui.textDisabled(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.linkage.no_prop"));
            return;
        }
        String summary = report.heldProps().stream()
                .map(p -> {
                    String slotName = com.director.i18n.ActorPropertyAdapterI18n.tr(
                            "gui.director.actor.prop_event.slot_" + p.slot().name());
                    if (p.slot() == com.director.actor.prop.ActorPropSlot.BOTH_HANDS) {
                        String gripState = p.gripEnabled()
                                ? com.director.i18n.ActorPropertyAdapterI18n.tr(
                                        "gui.director.actor.linkage.grip_on", Math.round(p.gripWeight() * 100f))
                                : com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.linkage.grip_off");
                        return p.displayName() + " (" + slotName + " · " + gripState + ")";
                    }
                    return p.displayName() + " (" + slotName + ")";
                })
                .collect(java.util.stream.Collectors.joining(", "));
        ImGui.textDisabled(com.director.i18n.ActorPropertyAdapterI18n.tr(
                "gui.director.actor.linkage.held_summary", summary));
        if (report.primaryPropClip() != null && report.primaryPropClip().getTimelineClip() != null) {
            ImGui.sameLine();
            if (ImGui.button(com.director.i18n.ActorPropertyAdapterI18n.tr(
                    "gui.director.actor.linkage.edit_prop") + "##spawnPresetEditProp")) {
                com.director.ui.actor.track.ActorTrackClipAuthoringService.getInstance()
                        .focusCreatedPropEvent(model, report.primaryPropClip().getTimelineClip());
            }
        }
        for (var advisory : report.advisories()) {
            var level = advisory == com.director.ui.actor.pose.ActorActionPropLinkage.AdvisoryKind.BOTH_HANDS_GRIP_ACTIVE_WITH_ACTION
                    ? com.director.ui.feedback.InlineNotice.Level.INFO
                    : com.director.ui.feedback.InlineNotice.Level.WARNING;
            String key = switch (advisory) {
                case SINGLE_HAND_PROP_WITH_TWO_HAND_ACTION -> "gui.director.actor.linkage.adv_single_hand_two_hand_action";
                case BOTH_HANDS_GRIP_DISABLED -> "gui.director.actor.linkage.adv_both_hands_grip_disabled";
                case BOTH_HANDS_GRIP_ACTIVE_WITH_ACTION -> "gui.director.actor.linkage.adv_both_hands_grip_active";
            };
            com.director.ui.feedback.InlineNotice.draw(level, com.director.i18n.ActorPropertyAdapterI18n.tr(key));
        }
    }

    private static String categoryLabel(com.director.actor.animation.ActorPresetCategory category) {
        if (category == null) return presetText("category_all");
        return com.director.i18n.ActorPropertyAdapterI18n.tr(category.i18nKey());
    }

    /**
     * Category chips wrap to available width and hide categories with no compatible spawn actions.
     * Static poses are excluded from the spawn picker, so empty POSE is not shown.
     */
    private static void renderCategoryFilter(
            List<com.director.ui.actor.pose.ActorAnimationCatalog.Entry> catalog, String excludedId) {
        var available = new java.util.LinkedHashSet<com.director.actor.animation.ActorPresetCategory>();
        for (var entry : catalog) {
            if (entry == null || entry.isPose() || !entry.compatible() || Objects.equals(entry.id(), excludedId))
                continue;
            available.add(entry.category());
        }
        if (pickerCategory != null && !available.contains(pickerCategory)) pickerCategory = null;
        float pad = ImGui.getStyle().getFramePaddingX() * 2f + ImGui.getStyle().getItemSpacingX();
        boolean firstInRow = true;
        firstInRow = categoryChip(presetText("category_all"), "##catAll", pickerCategory == null, firstInRow, pad,
                () -> pickerCategory = null);
        for (var cat : available) {
            boolean active = pickerCategory == cat;
            firstInRow = categoryChip(categoryLabel(cat), "##cat" + cat.name(), active, firstInRow, pad, () ->
                    pickerCategory = active ? null : cat);
        }
    }

    private static boolean categoryChip(String label, String id, boolean active, boolean firstInRow,
                                        float pad, Runnable onClick) {
        String text = (active ? "[" : "") + label + (active ? "]" : "");
        float width = ImGui.calcTextSize(text).x + ImGui.getStyle().getFramePaddingX() * 2f;
        if (!firstInRow) {
            // After a widget ImGui advances to the next line — use previous item's right edge vs content max.
            float spacing = ImGui.getStyle().getItemSpacingX();
            float contentRight = ImGui.getWindowPosX() + ImGui.getWindowContentRegionMaxX();
            if (ImGui.getItemRectMaxX() + spacing + width <= contentRight) ImGui.sameLine();
        }
        if (ImGui.smallButton(text + id)) onClick.run();
        return false;
    }

    private static void renderSecondary(EntitySpawnClip draft, ActorClipInspectorGesture gesture,
            List<com.director.ui.actor.pose.ActorAnimationCatalog.Entry> catalog, RigDefinition rig) {
        if (!ImGui.treeNode(presetText("secondary") + "##secondaryPreset")) return;
        try {
            var binding = draft.getSecondaryPreset();
            String id = binding == null ? null : binding.animationId();
            var matchedSec = findEntry(catalog, id);
            String label = id == null ? presetText("none")
                    : matchedSec != null
                            ? matchedSec.name() + (matchedSec.compatible() ? "" : " · " + presetText("incompatible"))
                            : presetText("missing", id);
            if (ImGui.treeNode(presetText("layer_help"))) {
                ImGui.textWrapped(presetText("secondary_order"));
                ImGui.textWrapped(presetText("secondary_overlap"));
                ImGui.treePop();
            }
            boolean secondaryEdited = false;
            if (ImGui.beginCombo(presetText("action") + "##secondaryAsset", label)) {
                try {
                    ImGui.setNextItemWidth(-1f);
                    ImGui.inputTextWithHint("##secondaryPresetSearch", presetText("search"), pickerSearch);
                    String query = pickerSearch.get().trim().toLowerCase(Locale.ROOT);
                    if (ImGui.selectable(presetText("none") + "##clearSecondary", binding == null) && binding != null) {
                        binding = null;
                        secondaryEdited = true;
                        secondaryDowngradeNoticeVisible = false;
                        gesture.requestCommit();
                    }
                    for (var entry : catalog) {
                        if (entry.isPose() || !entry.compatible() || entry.id().equals(draft.getBoneAnimationId())) continue;
                        if (!query.isEmpty() && !entry.name().toLowerCase(Locale.ROOT).contains(query)
                                && !entry.id().toLowerCase(Locale.ROOT).contains(query)) continue;
                        if (ImGui.selectable(entry.name() + " · " + entry.purpose().label() + "##" + entry.id(), entry.id().equals(id))
                                && !entry.id().equals(id)) {
                            boolean first = binding == null;
                            binding = ActorPresetBinding.select(entry.id(), binding, rig);
                            rememberRecent(entry.id());
                            var primary = draft.getPreset();
                            if (ActorPresetScope.UPPER.supported(rig) && first)
                                binding = ActorPresetScope.UPPER.apply(binding, rig);
                            binding = withWeight(binding, .8f);
                            secondaryEdited = true;
                            gesture.requestCommit();
                            if (primary != null && binding.conflictsWith(primary)) {
                                binding = additive(binding, .5f);
                                secondaryDowngradeNoticeVisible = true;
                            } else {
                                secondaryDowngradeNoticeVisible = false;
                            }
                        }
                    }
                } finally { ImGui.endCombo(); }
            }
            if (binding == null) {
                if (secondaryEdited) {
                    draft.setSecondaryPreset(null);
                }
                return;
            }
            boolean loop = binding.loop();
            boolean changed = ImGui.checkbox(presetText("loop") + "##secondaryLoop", loop);
            if (changed) loop = !loop;
            secondaryEdited |= changed;
            gesture.observe("secondaryLoop", changed);
            float[] speed = {binding.speed()};
            changed = ImGui.sliderFloat(presetText("speed") + "##secondarySpeed", speed, .01f, 4f);
            secondaryEdited |= changed;
            gesture.observe("secondarySpeed", changed);
            var blend = binding.blend();
            float[] weight = {blend.weight()};
            changed = ImGui.sliderFloat(presetText("weight") + "##secondaryWeight", weight, 0f, 1f);
            if (com.director.ui.properties.NumericFieldReset.apply(weight, 1f)) changed = true;
            com.director.ui.properties.NumericFieldReset.tip("1");
            secondaryEdited |= changed;
            gesture.observe("secondaryWeight", changed);
            var updated = new ActorPresetBinding(binding.animationId(), loop, speed[0],
                    new PoseBlendSettings(blend.mode(), weight[0], blend.channels(), blend.allBones(), blend.boneIds(),
                            blend.fadeIn(), blend.fadeOut()));
            var scoped = renderScopeButtons(updated, rig, gesture);
            secondaryEdited |= !scoped.equals(updated);
            if (secondaryEdited) {
                draft.setSecondaryPreset(scoped);
                if (reconcileSecondaryAgainstPrimary(draft, draft.getPreset(), true)) {
                    secondaryDowngradeNoticeVisible = true;
                    gesture.requestCommit();
                }
            }
        } finally { ImGui.treePop(); }
    }

    /**
     * Live tips only when the playhead's spawn matches the clip being edited.
     * Same actor id with multiple spawns must not leak another clip's feedback.
     */
    static void renderLiveControlTips(EntitySpawnClip source, ActorTrack payload,
                                      com.director.timeline.model.TimelineModel model,
                                      com.director.actor.Actor actor) {
        if (model == null || payload == null || actor == null) {
            ImGui.textDisabled(presetText("feedback_unavailable"));
            return;
        }
        EntitySpawnClip atPlayhead = payload.findSpawnClipAt(model.getCurrentTime());
        if (atPlayhead == null || !java.util.Objects.equals(atPlayhead.getId(), source.getId())) {
            ImGui.textDisabled(presetText("feedback_playhead_elsewhere"));
            return;
        }
        var liveFeedback = com.director.actor.runtime.ActorRuntimeController.getInstance()
                .poseFeedback(model, actor.getActorId());
        if (liveFeedback == null) {
            ImGui.textDisabled(presetText("feedback_unavailable"));
            return;
        }
        for (String tip : com.director.actor.runtime.ActorControlAttribution.tipsForSpawn(liveFeedback)) {
            ImGui.textWrapped(tip);
        }
    }
}
