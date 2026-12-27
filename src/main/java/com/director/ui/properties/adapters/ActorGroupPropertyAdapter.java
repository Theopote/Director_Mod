package com.director.ui.properties.adapters;

import com.director.actor.Actor;
import com.director.actor.ActorGroup;
import com.director.actor.ActorRegistryManager;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.Card;

import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.type.ImInt;
import imgui.type.ImString;

import java.util.UUID;

public final class ActorGroupPropertyAdapter implements IPropertyAdapter<ActorGroup> {
    private final ImString seedDraft = new ImString(32);
    private ActorGroup seedOwner;
    private long seedSource;
    private ActorGroup draftOwner;
    private final ImString memberSearch = new ImString(128);
    private static String memberText(String key) { return ActorPropertyAdapterI18n.tr("gui.director.actor.group_members." + key); }
    private final ImString nameDraft = new ImString(128);
    private final float[] spacingDraft = {1};
    private final float[] stepDraft = {0};
    private boolean editingDraft;
    private boolean confirmDeleteGroup;
    private String error = "";
    private com.director.actor.ActorType batchCreateType = com.director.actor.ActorType.PLAYER;
    private final int[] batchCreateCount = {3};
    private UUID cloneTemplateActorId;
    private final int[] cloneCount = {3};
    private final imgui.type.ImBoolean cloneIncludeTemplate = new imgui.type.ImBoolean(true);
    private void commit(ActorGroup group, com.director.ui.actor.ActorProjectEditing.GroupState next) {
        try {
            com.director.ui.actor.ActorProjectEditing.updateGroup(
                    com.director.core.DirectorServices.get().containerTimeline().getTimelineModel(),
                    ActorRegistryManager.getInstance(), group,
                    com.director.ui.actor.ActorProjectEditing.GroupState.capture(group), next);
            error = "";
        } catch (IllegalArgumentException ex) { error = ex.getMessage(); }
    }

    @Override
    public Class<ActorGroup> getTargetType() {
        return ActorGroup.class;
    }

    @Override
    public String getAdapterName() {
        return Icons.GROUP + " " + ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Group.ADAPTER_NAME);
    }

    @Override
    public boolean renderProperties(ActorGroup group) {
        if (group == null) {
            ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Group.NO_GROUP));
            return false;
        }

        var model = com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
        boolean readOnly = model == null || model.isPlaying() || model.isScrubbing();
        if (draftOwner != group) { memberSearch.set(""); error = ""; confirmDeleteGroup = false; }
        if (draftOwner != group || !editingDraft || readOnly) {
            draftOwner = group;
            nameDraft.set(group.getName()); spacingDraft[0] = group.getFormationSpacing(); stepDraft[0] = group.getDelayStepSeconds();
        }
        editingDraft = false;
        boolean changed = false;
        UITheme.title(getAdapterName());
        if (readOnly) {
            String reasonKey = model == null
                    ? "gui.director.properties.adapter.actor.group.readonly_no_project"
                    : model.isPlaying()
                            ? "gui.director.properties.adapter.actor.group.readonly_playing"
                            : "gui.director.properties.adapter.actor.group.readonly_scrubbing";
            com.director.ui.feedback.InlineNotice.drawReason(ActorPropertyAdapterI18n.tr(reasonKey));
        }
        ImGui.beginDisabled(readOnly);

        if (Card.begin("actor_group.section_basic", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.SECTION_BASIC))) {
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.NAME));
            ImGui.inputText("##actorGroupName", nameDraft);
            editingDraft |= ImGui.isItemActive();
            if (ImGui.isItemDeactivatedAfterEdit()) {
                if (nameDraft.get().isBlank()) error = com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.track.empty_group");
                else { commit(group, com.director.ui.actor.ActorProjectEditing.GroupState.capture(group).withName(nameDraft.get())); changed = true; }
            }
            ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.MEMBER_COUNT_FMT, group.size()));
            var reg = ActorRegistryManager.getInstance();
            var groupActors = group.getActorIds().stream()
                    .map(id -> reg.getActor(id).orElse(null))
                    .filter(java.util.Objects::nonNull)
                    .toList();
            if (!groupActors.isEmpty()) {
                boolean allShow = groupActors.stream().allMatch(Actor::isShowNameTag);
                var grpNameTagBox = new imgui.type.ImBoolean(allShow);
                if (ImGui.checkbox(ActorPropertyAdapterI18n.tr("gui.director.actor.group.show_name_tag") + "##groupShowNameTag", grpNameTagBox)) {
                    boolean nextShow = grpNameTagBox.get();
                    java.util.Map<Actor, Boolean> beforeStates = new java.util.LinkedHashMap<>();
                    for (Actor member : groupActors) beforeStates.put(member, member.isShowNameTag());
                    com.director.ui.timeline.commands.TimelineCommandBridge.execute(
                            new com.director.ui.timeline.commands.StateChangeCommand(
                                    model, "Toggle group name tags",
                                    () -> {
                                        beforeStates.forEach((a, prev) -> {
                                            a.setShowNameTag(prev);
                                            com.director.actor.preview.ActorPreviewManager.getInstance().syncNameTag(a);
                                        });
                                        ActorRegistryManager.scheduleSave();
                                    },
                                    () -> {
                                        for (Actor a : beforeStates.keySet()) {
                                            a.setShowNameTag(nextShow);
                                            com.director.actor.preview.ActorPreviewManager.getInstance().syncNameTag(a);
                                        }
                                        ActorRegistryManager.scheduleSave();
                                    }));
                    changed = true;
                }
            }
        }
        Card.end();

        if (Card.begin("actor_group.section_formation", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Group.SECTION_FORMATION))) {
            ActorGroup.FormationType[] formationTypes = ActorGroup.FormationType.values();
            ImInt formation = new ImInt(group.getFormationType().ordinal());
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Group.FORMATION_TYPE));
            if (ImGui.combo("##groupFormation",
                    formation, ActorPropertyAdapterI18n.formationTypeLabels())) {
                commit(group, com.director.ui.actor.ActorProjectEditing.GroupState.capture(group).withFormation(formationTypes[Math.max(0, Math.min(formation.get(), formationTypes.length - 1))]));
                changed = true;
            }

            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Group.SPACING));
            ImGui.sliderFloat("##groupFormationSpacing", spacingDraft, 0.1f, 12.0f, "%.1f");
            boolean spacingReset = com.director.ui.properties.NumericFieldReset.apply(spacingDraft, 1.5f);
            com.director.ui.properties.NumericFieldReset.tip("1.5");
            editingDraft |= ImGui.isItemActive();
            if (ImGui.isItemDeactivatedAfterEdit() || spacingReset) {
                commit(group, com.director.ui.actor.ActorProjectEditing.GroupState.capture(group).withSpacing(spacingDraft[0]));
                changed = true;
            }

        }
        Card.end();

        if (Card.begin("actor_group.section_delay", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Group.SECTION_DELAY))) {
            ActorGroup.DelayPolicy[] delayPolicies = ActorGroup.DelayPolicy.values();
            ImInt delay = new ImInt(group.getDelayPolicy().ordinal());
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Group.DELAY_POLICY));
            if (ImGui.combo("##groupDelayPolicy",
                    delay, ActorPropertyAdapterI18n.delayPolicyLabels())) {
                commit(group, com.director.ui.actor.ActorProjectEditing.GroupState.capture(group).withDelay(delayPolicies[Math.max(0, Math.min(delay.get(), delayPolicies.length - 1))]));
                changed = true;
            }

            if (group.getDelayPolicy() == ActorGroup.DelayPolicy.RANDOM) {
                if (seedOwner != group || seedSource != group.getRandomSeed()) {
                    seedOwner = group; seedSource = group.getRandomSeed(); seedDraft.set(Long.toString(seedSource));
                }
                PropertyRow.field(memberText("seed"));
                ImGui.inputText("##groupSeed", seedDraft);
                if (ImGui.button(memberText("apply_seed"))) {
                    try {
                        long value = Long.parseLong(seedDraft.get().strip());
                        commit(group, com.director.ui.actor.ActorProjectEditing.GroupState.capture(group).withSeed(value));
                        changed = true;
                    } catch (NumberFormatException invalid) { error = memberText("invalid_seed"); }
                }
                if (ImGui.button(memberText("reroll"))) {
                    commit(group, com.director.ui.actor.ActorProjectEditing.GroupState.capture(group)
                            .withSeed(group.getRandomSeed() + 1)); changed = true;
                }
                ImGui.textWrapped(memberText("seed_hint"));
            }
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Group.DELAY_STEP));
            ImGui.sliderFloat("##groupDelayStep", stepDraft, 0.0f, 5.0f, "%.2fs");
            boolean stepReset = com.director.ui.properties.NumericFieldReset.apply(stepDraft, 0.0f);
            com.director.ui.properties.NumericFieldReset.tip("0.00s");
            editingDraft |= ImGui.isItemActive();
            if (ImGui.isItemDeactivatedAfterEdit() || stepReset) {
                commit(group, com.director.ui.actor.ActorProjectEditing.GroupState.capture(group).withStep(stepDraft[0]));
                changed = true;
            }

        }
        Card.end();

        try {
            if (Card.begin("actor_group.section_members", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Group.SECTION_MEMBERS))) {
                var registry = ActorRegistryManager.getInstance();
                ImGui.textWrapped(memberText("order_hint"));

                // ① Batch create new actors directly inside the group
                ImGui.separator();
                ImGui.textDisabled(memberText("batch_create_section"));
                PropertyRow.field(memberText("batch_type"));
                if (ImGui.beginCombo("##groupBatchType", ActorPropertyAdapterI18n.actorTypeLabel(batchCreateType))) {
                    for (var type : com.director.actor.ActorType.values()) {
                        if (ImGui.selectable(ActorPropertyAdapterI18n.actorTypeLabel(type) + "##batchType_" + type.name(),
                                type == batchCreateType)) {
                            batchCreateType = type;
                        }
                    }
                    ImGui.endCombo();
                }
                PropertyRow.field(memberText("batch_count"));
                ImGui.sliderInt("##groupBatchCount", batchCreateCount, 1, 32);
                if (ImGui.button(memberText("batch_create_btn"), -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                    try {
                        com.director.ui.actor.ActorProjectEditing.createAndAddMembers(
                                model, registry, group, batchCreateType, batchCreateCount[0]);
                        error = ""; changed = true;
                    } catch (IllegalArgumentException failure) { error = failure.getMessage(); }
                }

                // ② Deep-clone a template actor N times into the group
                var allActors = registry.getAllActors();
                if (!allActors.isEmpty()) {
                    ImGui.separator();
                    ImGui.textDisabled(memberText("clone_section"));
                    Actor resolvedTemplate = cloneTemplateActorId == null ? null
                            : registry.getActor(cloneTemplateActorId).orElse(null);
                    if (resolvedTemplate == null) {
                        UUID leaderId = group.getActorIds().isEmpty() ? null : group.getActorIds().getFirst();
                        resolvedTemplate = leaderId != null
                                ? registry.getActor(leaderId).orElse(allActors.getFirst())
                                : allActors.getFirst();
                        cloneTemplateActorId = resolvedTemplate.getActorId();
                    }
                    PropertyRow.field(memberText("clone_template"));
                    String tplLabel = resolvedTemplate.getName() + " (" + ActorPropertyAdapterI18n.actorTypeLabel(resolvedTemplate.getType()) + ")";
                    if (ImGui.beginCombo("##groupCloneTemplate", tplLabel)) {
                        for (Actor candidate : allActors) {
                            String itemLabel = candidate.getName() + " (" + ActorPropertyAdapterI18n.actorTypeLabel(candidate.getType()) + ")";
                            if (ImGui.selectable(itemLabel + "##cloneTpl_" + candidate.getActorId(),
                                    candidate.getActorId().equals(cloneTemplateActorId))) {
                                cloneTemplateActorId = candidate.getActorId();
                                resolvedTemplate = candidate;
                            }
                        }
                        ImGui.endCombo();
                    }
                    PropertyRow.field(memberText("clone_count"));
                    ImGui.sliderInt("##groupCloneCount", cloneCount, 1, 32);
                    if (!group.containsActor(resolvedTemplate.getActorId())) {
                        ImGui.checkbox(memberText("clone_include_template") + "##cloneIncTpl", cloneIncludeTemplate);
                    }
                    final Actor templateToClone = resolvedTemplate;
                    if (ImGui.button(memberText("clone_btn"), -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                        try {
                            com.director.ui.actor.ActorProjectEditing.cloneAndAddMembers(
                                    model, registry, group, templateToClone, cloneCount[0], cloneIncludeTemplate.get());
                            error = ""; changed = true;
                        } catch (IllegalArgumentException failure) { error = failure.getMessage(); }
                    }
                }

                // ③ Secondary collapsible entry: add existing actors from project
                if (ImGui.treeNode(memberText("add_existing_section"))) {
                    PropertyRow.field(memberText("search"));
                    ImGui.inputText("##memberSearch", memberSearch);
                    String query = memberSearch.get().strip().toLowerCase(java.util.Locale.ROOT);
                    var matches = allActors.stream()
                            .filter(a -> !group.containsActor(a.getActorId()) && a.getName().toLowerCase(java.util.Locale.ROOT).contains(query))
                            .map(Actor::getActorId).toList();
                    ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.group_members.match_count", matches.size()));
                    ImGui.beginDisabled(matches.isEmpty());
                    if (ImGui.button(memberText("add_matches"), 0f, UITheme.Spacing.BUTTON_HEIGHT)) {
                        try {
                            com.director.ui.actor.ActorProjectEditing.addMembers(model, registry, group, matches);
                            error = ""; changed = true;
                        } catch (IllegalArgumentException failure) { error = failure.getMessage(); }
                    }
                    ImGui.endDisabled();
                    PropertyRow.field(memberText("add"));
                    if (ImGui.beginCombo("##groupAddMember", memberText("choose"))) {
                        int count = 0;
                        for (Actor candidate : allActors) {
                            if (group.containsActor(candidate.getActorId()) || !candidate.getName().toLowerCase(java.util.Locale.ROOT).contains(query)) continue;
                            count++;
                            if (ImGui.selectable(candidate.getName() + "##addMember" + candidate.getActorId())) {
                                try {
                                    com.director.ui.actor.ActorProjectEditing.setMembership(model, registry, group, candidate.getActorId(), true);
                                    error = ""; changed = true;
                                } catch (IllegalArgumentException failure) { error = failure.getMessage(); }
                            }
                        }
                        if (count == 0) ImGui.textDisabled(memberText("empty"));
                        ImGui.endCombo();
                    }
                    ImGui.treePop();
                }
                if (ImGui.treeNode(memberText("preview"))) {
                    ImGui.textWrapped(memberText("preview_hint"));
                    var triggers = com.director.actor.group.ActorGroupController.getInstance().applyDelayPolicy(
                            group, com.director.actor.action.ActorActionType.IDLE, 0);
                    for (int i = 0; i < triggers.size(); i++) {
                        var trigger = triggers.get(i);
                        String name = registry.getActor(trigger.actorId()).map(Actor::getName)
                                .orElse(ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.actor.group.unknown_actor_fmt",
                                        trigger.actorId().toString().substring(0, 8)));
                        String trackName;
                        try {
                            trackName = model == null ? memberText("no_track") :
                                    com.director.ui.actor.pose.ActorAnimationAssetEditing.resolveActorTrack(model, trigger.actorId()).getName();
                        } catch (IllegalArgumentException unavailable) { trackName = unavailable.getMessage(); }
                        ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.group_members.preview_row",
                                i + 1, name, trigger.triggerTime(), trackName));
                    }
                    ImGui.treePop();
                }
                var members = group.getActorIds();
                boolean scrollableMembers = members.size() > 5;
                boolean openMembers = !scrollableMembers || ImGui.beginChild("##group_members_list", 0f, UITheme.scaled(180f), true);
                if (openMembers) {
                    for (int index = 0; index < members.size(); index++) {
                        UUID actorId = members.get(index);
                        String label = registry.getActor(actorId)
                                .map(Actor::getName)
                                .orElse(ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.actor.group.unknown_actor_fmt",
                                        actorId.toString().substring(0, 8)));
                        ImGui.textWrapped((index + 1) + ". " + label);
                        ImGui.beginDisabled(index == 0);
                        boolean up = ImGui.smallButton(memberText("up") + "##memberUp" + actorId);
                        ImGui.endDisabled(); ImGui.sameLine();
                        ImGui.beginDisabled(index == members.size() - 1);
                        boolean down = ImGui.smallButton(memberText("down") + "##memberDown" + actorId);
                        ImGui.endDisabled();
                        if (up || down) {
                            try {
                                com.director.ui.actor.ActorProjectEditing.moveMember(model, registry, group, actorId, up ? -1 : 1);
                                error = ""; changed = true;
                            } catch (IllegalArgumentException failure) { error = failure.getMessage(); }
                            break;
                        }
                        ImGui.sameLine();
                        if (ImGui.smallButton(Icons.DELETE + "##removeGroupActor" + actorId)) {
                            try {
                                com.director.ui.actor.ActorProjectEditing.setMembership(model, registry, group, actorId, false);
                                error = ""; changed = true;
                            } catch (IllegalArgumentException failure) { error = failure.getMessage(); }
                            break;
                        }
                    }
                }
                if (scrollableMembers) {
                    ImGui.endChild();
                }
            }
        } finally {
            Card.end();
        }

        var projectAdapter=com.director.ui.properties.PropertyAdapterRegistry.getAdapterFor((Object)"ACTOR_PROJECT");
        if(projectAdapter instanceof ActorProjectPropertyAdapter project) project.renderGroupCommands(group);
        if (!confirmDeleteGroup) {
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.DELETE_GROUP),
                    0f, UITheme.Spacing.BUTTON_HEIGHT)) {
                confirmDeleteGroup = true;
            }
        } else {
            if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.actor.group.confirm_delete_only") + "##confirmDeleteGroupOnly",
                    0f, UITheme.Spacing.BUTTON_HEIGHT)) {
                confirmDeleteGroup = false;
                try {
                    com.director.ui.actor.ActorProjectEditing.deleteGroup(model, ActorRegistryManager.getInstance(), group, () -> {
                        com.director.core.DirectorServices.get().uiSelection().clearSelection();
                        com.director.ui.properties.PropertyContextService.get().clear();
                    });
                    error = ""; changed = true;
                } catch (IllegalArgumentException failure) { error = failure.getMessage(); }
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.actor.group.confirm_delete_only_tip"));
            }
            ImGui.sameLine();
            boolean hasLockedMember = com.director.ui.actor.ActorProjectEditing.hasLockedMemberTrack(
                    model, ActorRegistryManager.getInstance(), group);
            ImGui.beginDisabled(hasLockedMember);
            float[] danger = UITheme.toFloatArrayPublic(UITheme.Semantic.DANGER);
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, danger[0], danger[1], danger[2], danger[3]);
            try {
                if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.actor.group.confirm_delete_with_members") + "##confirmDeleteGroupAll",
                        0f, UITheme.Spacing.BUTTON_HEIGHT)) {
                    confirmDeleteGroup = false;
                    try {
                        com.director.ui.actor.ActorProjectEditing.deleteGroupWithMembers(model, ActorRegistryManager.getInstance(), group, () -> {
                            com.director.core.DirectorServices.get().uiSelection().clearSelection();
                            com.director.ui.properties.PropertyContextService.get().clear();
                        });
                        error = ""; changed = true;
                    } catch (IllegalArgumentException failure) { error = failure.getMessage(); }
                }
            } finally {
                ImGui.popStyleColor();
            }
            ImGui.endDisabled();
            if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(ActorPropertyAdapterI18n.tr(hasLockedMember
                        ? "gui.director.timeline.actor_group.delete_locked_warning"
                        : "gui.director.properties.adapter.actor.group.confirm_delete_with_members_tip"));
            }
            ImGui.sameLine();
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.CANCEL) + "##cancelDeleteGroup",
                    0f, UITheme.Spacing.BUTTON_HEIGHT)) {
                confirmDeleteGroup = false;
            }
        }
        ImGui.endDisabled();
        if (!error.isEmpty()) com.director.ui.feedback.InlineNotice.draw(com.director.ui.feedback.InlineNotice.Level.ERROR, error);
        return changed;
    }
}
