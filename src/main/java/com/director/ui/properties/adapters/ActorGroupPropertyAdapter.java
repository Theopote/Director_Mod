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
    private boolean memberCardView = false;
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

        // Focused Group Sub-Clip Inspector when a group sub-clip is selected on the timeline
        UUID selSubGroup = com.director.ui.timeline.render.ActorGroupTimelineFolders.getSelectedSubClipGroupId();
        UUID selSubBatch = com.director.ui.timeline.render.ActorGroupTimelineFolders.getSelectedSubClipBatchId();
        if (group.getGroupId().equals(selSubGroup) && selSubBatch != null && model != null) {
            var subOpt = com.director.ui.actor.group.ActorGroupSubClipService.findSubClip(model, group, selSubBatch);
            if (subOpt.isPresent()) {
                return renderFocusedGroupSubClipInspector(model, group, subOpt.get(), readOnly);
            }
            com.director.ui.timeline.render.ActorGroupTimelineFolders.clearSelectedGroupSubClip();
        }

        boolean groupLocked = model != null && com.director.ui.actor.ActorProjectEditing.hasAnyLockedMemberTrack(model, group);
        if (readOnly) {
            String reasonKey = model == null
                    ? "gui.director.properties.adapter.actor.group.readonly_no_project"
                    : model.isPlaying()
                            ? "gui.director.properties.adapter.actor.group.readonly_playing"
                            : "gui.director.properties.adapter.actor.group.readonly_scrubbing";
            com.director.ui.feedback.InlineNotice.drawReason(ActorPropertyAdapterI18n.tr(reasonKey));
        } else if (groupLocked) {
            com.director.ui.feedback.InlineNotice.draw(
                    com.director.ui.feedback.InlineNotice.Level.WARNING,
                    ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.actor.group.readonly_locked"));
            if (ImGui.button(Icons.UNLOCK + " "
                    + ActorPropertyAdapterI18n.tr("gui.director.timeline.actor_group.menu_unlock") + "##unlockGroupTopBtn",
                    -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                com.director.ui.actor.group.ActorGroupTimelineCommandService.getInstance()
                        .setGroupTracksLocked(model, group, false);
                groupLocked = false;
                changed = true;
            }
            ImGui.spacing();
        }
        ImGui.beginDisabled(readOnly || groupLocked);
        try {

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
                String membersHeader = ActorPropertyAdapterI18n.tr(
                        "gui.director.actor.group_members.list_header", members.size());
                int treeFlags = members.size() <= 6 ? imgui.flag.ImGuiTreeNodeFlags.DefaultOpen : 0;
                if (ImGui.treeNodeEx(membersHeader + "##groupMembersTree_" + group.getGroupId(), treeFlags)) {
                    // View mode switcher: List | Cards
                    float[] accent = UITheme.toFloatArrayPublic(UITheme.Semantic.INFO);
                    boolean wasListView = !memberCardView;
                    if (wasListView) {
                        ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, accent[0], accent[1], accent[2], 0.85f);
                    }
                    if (ImGui.smallButton(memberText("view_list") + "##grpViewList")) {
                        memberCardView = false;
                    }
                    if (wasListView) ImGui.popStyleColor();
                    ImGui.sameLine();
                    boolean wasCardView = !wasListView;
                    if (wasCardView) {
                        ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, accent[0], accent[1], accent[2], 0.85f);
                    }
                    if (ImGui.smallButton(memberText("view_cards") + "##grpViewCards")) {
                        memberCardView = true;
                    }
                    if (wasCardView) ImGui.popStyleColor();

                    if (members.isEmpty()) {
                        ImGui.textDisabled(memberText("empty"));
                    } else {
                        boolean scrollableMembers = members.size() > (memberCardView ? 6 : 5);
                        float listHeight = UITheme.scaled(memberCardView ? 210f : 180f);
                        boolean openMembers = !scrollableMembers || ImGui.beginChild("##group_members_list", 0f, listHeight, true);
                        if (openMembers) {
                            if (memberCardView) {
                                changed |= renderMembersCardGrid(model, registry, group, members);
                            } else {
                                changed |= renderMembersList(model, registry, group, members);
                            }
                        }
                        if (scrollableMembers) {
                            ImGui.endChild();
                        }
                    }
                    ImGui.treePop();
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
        } finally {
            ImGui.endDisabled();
        }
        if (!error.isEmpty()) com.director.ui.feedback.InlineNotice.draw(com.director.ui.feedback.InlineNotice.Level.ERROR, error);
        return changed;
    }

    private boolean renderMembersList(
            com.director.timeline.model.TimelineModel model,
            com.director.actor.ActorRegistry registry,
            ActorGroup group,
            java.util.List<UUID> members) {
        boolean changed = false;
        for (int index = 0; index < members.size(); index++) {
            UUID actorId = members.get(index);
            Actor actor = registry.getActor(actorId).orElse(null);
            String label = actor != null ? actor.getName()
                    : ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.actor.group.unknown_actor_fmt",
                            actorId.toString().substring(0, 8));
            String prefix = (index == 0) ? ("#1 [" + memberText("leader_badge") + "] ") : ("#" + (index + 1) + " ");

            ImGui.pushID(actorId.toString());
            if (ImGui.selectable(prefix + label + "##mListSel", false, 0,
                    Math.max(UITheme.scaled(80f), ImGui.getContentRegionAvailX() - UITheme.scaled(118f)), 0f)) {
                if (actor != null) {
                    com.director.ui.properties.PropertyContextService.get().inspectActorObject(actor);
                }
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(label + "\n" + memberText("inspect_tip"));
            }

            ImGui.sameLine();
            ImGui.beginDisabled(index == 0);
            boolean up = ImGui.smallButton(memberText("up") + "##memberUp");
            ImGui.endDisabled();
            ImGui.sameLine();
            ImGui.beginDisabled(index == members.size() - 1);
            boolean down = ImGui.smallButton(memberText("down") + "##memberDown");
            ImGui.endDisabled();
            if (up || down) {
                try {
                    com.director.ui.actor.ActorProjectEditing.moveMember(model, registry, group, actorId, up ? -1 : 1);
                    error = "";
                    changed = true;
                } catch (IllegalArgumentException failure) {
                    error = failure.getMessage();
                }
                ImGui.popID();
                break;
            }
            ImGui.sameLine();
            if (ImGui.smallButton(Icons.DELETE + "##removeGroupActor")) {
                try {
                    com.director.ui.actor.ActorProjectEditing.removeMemberAndTimelineTracks(model, registry, group, actorId);
                    error = "";
                    changed = true;
                } catch (IllegalArgumentException failure) {
                    error = failure.getMessage();
                }
                ImGui.popID();
                break;
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(memberText("remove_tip"));
            }
            ImGui.popID();
        }
        return changed;
    }

    private boolean renderMembersCardGrid(
            com.director.timeline.model.TimelineModel model,
            com.director.actor.ActorRegistry registry,
            ActorGroup group,
            java.util.List<UUID> members) {
        boolean changed = false;
        float availW = Math.max(UITheme.scaled(120f), ImGui.getContentRegionAvailX());
        float gap = ImGui.getStyle().getItemSpacingX();
        float minCardW = UITheme.scaled(118f);
        int cols = Math.max(2, (int) Math.floor((availW + gap) / (minCardW + gap)));
        float cardW = Math.max(UITheme.scaled(96f), (availW - gap * (cols - 1)) / cols);
        float cardH = UITheme.scaled(68f);

        for (int index = 0; index < members.size(); index++) {
            UUID actorId = members.get(index);
            Actor actor = registry.getActor(actorId).orElse(null);
            String name = actor != null ? actor.getName()
                    : ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.actor.group.unknown_actor_fmt",
                            actorId.toString().substring(0, 8));
            String typeLabel = actor != null ? ActorPropertyAdapterI18n.actorTypeLabel(actor.getType()) : "?";

            if (index % cols != 0) {
                ImGui.sameLine();
            }
            ImGui.pushID(actorId.toString());
            int flags = imgui.flag.ImGuiWindowFlags.NoScrollbar | imgui.flag.ImGuiWindowFlags.NoScrollWithMouse;
            boolean opened = ImGui.beginChild("##mCard", cardW, cardH, true, flags);
            if (opened) {
                // Header: #index (+ Leader tag for slot 0) · Type
                if (index == 0) {
                    UITheme.colored(UITheme.Semantic.INFO, "#1 " + memberText("leader_badge"));
                } else {
                    ImGui.textDisabled("#" + (index + 1));
                }
                ImGui.sameLine();
                ImGui.textDisabled(typeLabel);

                // Clickable actor name (inspects actor)
                if (ImGui.selectable(name + "##mCardName", false)) {
                    if (actor != null) {
                        com.director.ui.properties.PropertyContextService.get().inspectActorObject(actor);
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(name + " (" + typeLabel + ")\n" + memberText("inspect_tip"));
                }

                // Compact action row: < | > | Delete
                ImGui.beginDisabled(index == 0);
                boolean up = ImGui.smallButton("<##mCardPrev");
                ImGui.endDisabled();
                if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                    ImGui.setTooltip(memberText("up"));
                }
                ImGui.sameLine();
                ImGui.beginDisabled(index == members.size() - 1);
                boolean down = ImGui.smallButton(">##mCardNext");
                ImGui.endDisabled();
                if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                    ImGui.setTooltip(memberText("down"));
                }
                ImGui.sameLine();
                boolean remove = ImGui.smallButton(Icons.DELETE + "##mCardDel");
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(memberText("remove_tip"));
                }

                if (up || down) {
                    try {
                        com.director.ui.actor.ActorProjectEditing.moveMember(model, registry, group, actorId, up ? -1 : 1);
                        error = "";
                        changed = true;
                    } catch (IllegalArgumentException failure) {
                        error = failure.getMessage();
                    }
                    ImGui.endChild();
                    ImGui.popID();
                    break;
                }
                if (remove) {
                    try {
                        com.director.ui.actor.ActorProjectEditing.removeMemberAndTimelineTracks(model, registry, group, actorId);
                        error = "";
                        changed = true;
                    } catch (IllegalArgumentException failure) {
                        error = failure.getMessage();
                    }
                    ImGui.endChild();
                    ImGui.popID();
                    break;
                }
            }
            ImGui.endChild();
            ImGui.popID();
        }
        return changed;
    }

    private UUID focusedLookAtBatchId;
    private UUID focusedTimingBatchId;
    private final float[] focusedStartDraft = {0f};
    private final float[] focusedDurDraft = {1f};
    private com.director.timeline.model.entity.EntityLookAtClip.TargetMode focusedLookAtMode =
            com.director.timeline.model.entity.EntityLookAtClip.TargetMode.CAMERA;
    private UUID focusedLookAtActorId;
    private final float[] focusedLookAtPoint = {0f, 64f, 0f};

    private UUID focusedRouteBatchId;
    private final float[] focusedRouteSpeed = {1.0f};
    private com.director.timeline.model.entity.ActorRouteClip.LoopMode focusedRouteLoop =
            com.director.timeline.model.entity.ActorRouteClip.LoopMode.ONCE;
    private final imgui.type.ImBoolean focusedRouteAlign = new imgui.type.ImBoolean(true);

    private UUID focusedAnimBatchId;
    private final imgui.type.ImBoolean focusedAnimLoop = new imgui.type.ImBoolean(true);

    private UUID focusedPropBatchId;
    private String focusedPropSlot = "RIGHT_HAND";

    private static String subClipText(String key, Object... args) {
        return ActorPropertyAdapterI18n.tr("gui.director.actor.group_subclip." + key, args);
    }

    private boolean renderFocusedGroupSubClipInspector(
            com.director.timeline.model.TimelineModel model,
            ActorGroup group,
            com.director.ui.actor.group.ActorGroupSubClipService.GroupSubClip sub,
            boolean readOnly) {
        boolean changed = false;
        String kindLabel = switch (sub.kind()) {
            case ROUTE -> subClipText("kind.route");
            case ACTION -> subClipText("kind.action");
            case LOOK_AT -> subClipText("kind.look_at");
            case PROP -> subClipText("kind.prop");
            case RELATION -> subClipText("kind.relation");
        };
        UITheme.title(Icons.GROUP + " " + kindLabel + " · " + sub.label());

        if (ImGui.button("< " + subClipText("back_to_group", group.getName()) + "##backToGroupBtn",
                -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
            com.director.ui.timeline.render.ActorGroupTimelineFolders.clearSelectedGroupSubClip();
            return false;
        }
        ImGui.spacing();

        boolean locked = sub.hasLockedTrack();
        if (locked) {
            com.director.ui.feedback.InlineNotice.draw(
                    com.director.ui.feedback.InlineNotice.Level.WARNING, subClipText("locked_hint"));
        }

        if (sub.isGroupOwned()) {
            int total = sub.memberCount();
            int overridden = com.director.ui.actor.group.ActorGroupSubClipService.countOverriddenMembers(model, group, sub);
            int following = Math.max(0, total - overridden);
            if (overridden > 0) {
                com.director.ui.feedback.InlineNotice.draw(
                        com.director.ui.feedback.InlineNotice.Level.INFO,
                        subClipText("override_summary", following, total, overridden));
            } else {
                com.director.ui.feedback.InlineNotice.draw(
                        com.director.ui.feedback.InlineNotice.Level.INFO,
                        subClipText("inherit_all_summary", total));
            }
        }

        if (!sub.batchId().equals(focusedTimingBatchId)) {
            focusedTimingBatchId = sub.batchId();
            focusedStartDraft[0] = sub.startTime();
            focusedDurDraft[0] = sub.duration();
        }
        if (Card.begin("grpSubClipTime_" + sub.batchId(),
                subClipText("selected_header", sub.label(), sub.memberCount(), sub.startTime(), sub.endTime()), true)) {
            ImGui.beginDisabled(readOnly || locked);
            PropertyRow.field(subClipText("start_time"));
            ImGui.dragFloat("##grpSubStart", focusedStartDraft, 0.05f, 0f, 3600f, "%.2fs");
            boolean startActive = ImGui.isItemActive();
            if (ImGui.isItemDeactivatedAfterEdit()) {
                float delta = focusedStartDraft[0] - sub.startTime();
                if (Math.abs(delta) >= 0.01f
                        && com.director.ui.actor.group.ActorGroupSubClipService.shiftGroupSubClip(model, sub, delta)) {
                    changed = true;
                }
                focusedTimingBatchId = null;
            } else if (!startActive) {
                focusedStartDraft[0] = sub.startTime();
            }

            PropertyRow.field(subClipText("duration"));
            ImGui.dragFloat("##grpSubDur", focusedDurDraft, 0.05f, 0.1f, 3600f, "%.2fs");
            boolean durActive = ImGui.isItemActive();
            if (ImGui.isItemDeactivatedAfterEdit()) {
                float deltaEnd = focusedDurDraft[0] - sub.duration();
                if (Math.abs(deltaEnd) >= 0.01f
                        && com.director.ui.actor.group.ActorGroupSubClipService.resizeGroupSubClip(model, sub, 0f, deltaEnd)) {
                    changed = true;
                }
                focusedTimingBatchId = null;
            } else if (!durActive) {
                focusedDurDraft[0] = sub.duration();
            }

            if (ImGui.smallButton("-0.5s##fSubL")) {
                changed |= com.director.ui.actor.group.ActorGroupSubClipService.shiftGroupSubClip(model, sub, -0.5f);
                focusedTimingBatchId = null;
            }
            ImGui.sameLine();
            if (ImGui.smallButton("+0.5s##fSubR")) {
                changed |= com.director.ui.actor.group.ActorGroupSubClipService.shiftGroupSubClip(model, sub, 0.5f);
                focusedTimingBatchId = null;
            }
            ImGui.endDisabled();
        }
        Card.end();

        if (sub.kind() == com.director.ui.actor.group.ActorGroupSubClipService.SubClipKind.LOOK_AT) {
            if (!sub.batchId().equals(focusedLookAtBatchId)) {
                focusedLookAtBatchId = sub.batchId();
                com.director.timeline.model.entity.EntityLookAtClip sourceLook = null;
                if (sub.isGroupOwned() && sub.groupClip() instanceof com.director.timeline.model.entity.EntityLookAtClip gLook) {
                    sourceLook = gLook;
                } else {
                    for (var lc : sub.clips()) {
                        if (lc.clip() instanceof com.director.timeline.model.entity.EntityLookAtClip look) {
                            sourceLook = look;
                            break;
                        }
                    }
                }
                if (sourceLook != null) {
                    focusedLookAtMode = sourceLook.getMode();
                    focusedLookAtActorId = sourceLook.getTargetEntityUuid();
                    focusedLookAtPoint[0] = sourceLook.getWorldPoint().x;
                    focusedLookAtPoint[1] = sourceLook.getWorldPoint().y;
                    focusedLookAtPoint[2] = sourceLook.getWorldPoint().z;
                }
            }
            if (Card.begin("grpSubClipLookAt_" + sub.batchId(), subClipText("lookat_mode"), true)) {
                ImGui.beginDisabled(readOnly || locked);
                String modeStr = switch (focusedLookAtMode) {
                    case CAMERA -> subClipText("lookat_mode.camera");
                    case ENTITY_UUID -> subClipText("lookat_mode.actor");
                    case WORLD_POINT -> subClipText("lookat_mode.point");
                };
                PropertyRow.field(subClipText("lookat_mode"));
                if (ImGui.beginCombo("##fSubLookMode", modeStr)) {
                    if (ImGui.selectable(subClipText("lookat_mode.camera"),
                            focusedLookAtMode == com.director.timeline.model.entity.EntityLookAtClip.TargetMode.CAMERA)) {
                        focusedLookAtMode = com.director.timeline.model.entity.EntityLookAtClip.TargetMode.CAMERA;
                    }
                    if (ImGui.selectable(subClipText("lookat_mode.actor"),
                            focusedLookAtMode == com.director.timeline.model.entity.EntityLookAtClip.TargetMode.ENTITY_UUID)) {
                        focusedLookAtMode = com.director.timeline.model.entity.EntityLookAtClip.TargetMode.ENTITY_UUID;
                    }
                    if (ImGui.selectable(subClipText("lookat_mode.point"),
                            focusedLookAtMode == com.director.timeline.model.entity.EntityLookAtClip.TargetMode.WORLD_POINT)) {
                        focusedLookAtMode = com.director.timeline.model.entity.EntityLookAtClip.TargetMode.WORLD_POINT;
                    }
                    ImGui.endCombo();
                }
                if (focusedLookAtMode == com.director.timeline.model.entity.EntityLookAtClip.TargetMode.ENTITY_UUID) {
                    var actors = ActorRegistryManager.getInstance().getAllActors();
                    Actor sel = focusedLookAtActorId == null && !actors.isEmpty() ? actors.getFirst()
                            : actors.stream().filter(a -> a.getActorId().equals(focusedLookAtActorId)).findFirst()
                            .orElse(actors.isEmpty() ? null : actors.getFirst());
                    if (sel != null) focusedLookAtActorId = sel.getActorId();
                    PropertyRow.field(subClipText("lookat_actor"));
                    if (ImGui.beginCombo("##fSubLookActor", sel != null ? sel.getName() : "-")) {
                        for (Actor a : actors) {
                            if (ImGui.selectable(a.getName() + "##fSubLA_" + a.getActorId(),
                                    a.getActorId().equals(focusedLookAtActorId))) {
                                focusedLookAtActorId = a.getActorId();
                            }
                        }
                        ImGui.endCombo();
                    }
                } else if (focusedLookAtMode == com.director.timeline.model.entity.EntityLookAtClip.TargetMode.WORLD_POINT) {
                    PropertyRow.field(subClipText("lookat_point"));
                    ImGui.dragFloat3("##fSubLookPt", focusedLookAtPoint, 0.25f);
                }
                if (ImGui.button(subClipText("update_lookat") + "##fSubApplyLook", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                    changed |= com.director.ui.actor.group.ActorGroupSubClipService.updateGroupLookAtTarget(
                            model, sub, focusedLookAtMode,
                            new org.joml.Vector3f(focusedLookAtPoint[0], focusedLookAtPoint[1], focusedLookAtPoint[2]),
                            focusedLookAtActorId);
                }
                ImGui.endDisabled();
            }
            Card.end();
        } else if (sub.kind() == com.director.ui.actor.group.ActorGroupSubClipService.SubClipKind.ROUTE) {
            com.director.timeline.model.entity.ActorRouteClip sourceRoute = null;
            if (sub.isGroupOwned() && sub.groupClip() instanceof com.director.timeline.model.entity.ActorRouteClip gRoute) {
                sourceRoute = gRoute;
            } else {
                for (var lc : sub.clips()) {
                    if (lc.clip() instanceof com.director.timeline.model.entity.ActorRouteClip r) {
                        sourceRoute = r;
                        break;
                    }
                }
            }
            if (sourceRoute != null) {
                if (!sub.batchId().equals(focusedRouteBatchId)) {
                    focusedRouteBatchId = sub.batchId();
                    focusedRouteSpeed[0] = sourceRoute.getSpeed();
                    focusedRouteLoop = sourceRoute.getLoopMode();
                    focusedRouteAlign.set(sourceRoute.isAlignRotationToRoute());
                }
                if (Card.begin("grpSubClipRoute_" + sub.batchId(), subClipText("route_settings"), true)) {
                    ImGui.beginDisabled(readOnly || locked);
                    PropertyRow.field(subClipText("route_speed"));
                    ImGui.sliderFloat("##fSubRouteSpd", focusedRouteSpeed, 0.1f, 20.0f, "%.2f");
                    if (ImGui.isItemDeactivatedAfterEdit()) {
                        changed |= com.director.ui.actor.group.ActorGroupSubClipService.updateGroupRouteSettings(
                                model, sub, focusedRouteSpeed[0], focusedRouteLoop, focusedRouteAlign.get());
                    }
                    PropertyRow.field(subClipText("route_loop"));
                    if (ImGui.beginCombo("##fSubRouteLoop", focusedRouteLoop.name())) {
                        for (var lm : com.director.timeline.model.entity.ActorRouteClip.LoopMode.values()) {
                            if (ImGui.selectable(lm.name() + "##fSubRL_" + lm.name(), lm == focusedRouteLoop)) {
                                focusedRouteLoop = lm;
                                changed |= com.director.ui.actor.group.ActorGroupSubClipService.updateGroupRouteSettings(
                                        model, sub, focusedRouteSpeed[0], focusedRouteLoop, focusedRouteAlign.get());
                            }
                        }
                        ImGui.endCombo();
                    }
                    if (ImGui.checkbox(subClipText("route_align") + "##fSubRouteAlign", focusedRouteAlign)) {
                        changed |= com.director.ui.actor.group.ActorGroupSubClipService.updateGroupRouteSettings(
                                model, sub, focusedRouteSpeed[0], focusedRouteLoop, focusedRouteAlign.get());
                    }
                    ImGui.endDisabled();
                }
                Card.end();
            }
        } else if (sub.kind() == com.director.ui.actor.group.ActorGroupSubClipService.SubClipKind.ACTION) {
            com.director.timeline.model.entity.EntityAnimationClip sourceAnim = null;
            if (sub.isGroupOwned() && sub.groupClip() instanceof com.director.timeline.model.entity.EntityAnimationClip gAnim) {
                sourceAnim = gAnim;
            } else {
                for (var lc : sub.clips()) {
                    if (lc.clip() instanceof com.director.timeline.model.entity.EntityAnimationClip a) {
                        sourceAnim = a;
                        break;
                    }
                }
            }
            if (sourceAnim != null) {
                if (!sub.batchId().equals(focusedAnimBatchId)) {
                    focusedAnimBatchId = sub.batchId();
                    focusedAnimLoop.set(sourceAnim.isLoop());
                }
                if (Card.begin("grpSubClipAnim_" + sub.batchId(), subClipText("anim_settings"), true)) {
                    ImGui.beginDisabled(readOnly || locked);
                    if (ImGui.checkbox(subClipText("anim_loop") + "##fSubAnimLoop", focusedAnimLoop)) {
                        changed |= com.director.ui.actor.group.ActorGroupSubClipService.updateGroupAnimationSettings(
                                model, sub, focusedAnimLoop.get());
                    }
                    ImGui.endDisabled();
                }
                Card.end();
            }
        } else if (sub.kind() == com.director.ui.actor.group.ActorGroupSubClipService.SubClipKind.PROP) {
            com.director.timeline.model.entity.EntityActionClip sourceProp = null;
            if (sub.isGroupOwned() && sub.groupClip() instanceof com.director.timeline.model.entity.EntityActionClip gProp) {
                sourceProp = gProp;
            } else {
                for (var lc : sub.clips()) {
                    if (lc.clip() instanceof com.director.timeline.model.entity.EntityActionClip p) {
                        sourceProp = p;
                        break;
                    }
                }
            }
            if (sourceProp != null) {
                if (!sub.batchId().equals(focusedPropBatchId)) {
                    focusedPropBatchId = sub.batchId();
                    Object rawSlot = sourceProp.getParams().get("slot");
                    focusedPropSlot = rawSlot != null ? String.valueOf(rawSlot) : "MAIN_HAND";
                }
                if (Card.begin("grpSubClipProp_" + sub.batchId(), subClipText("prop_settings"), true)) {
                    ImGui.beginDisabled(readOnly || locked);
                    PropertyRow.field(subClipText("prop_slot"));
                    String[] slots = {"MAIN_HAND", "OFF_HAND", "HEAD", "BACK"};
                    if (ImGui.beginCombo("##fSubPropSlot", focusedPropSlot)) {
                        for (String s : slots) {
                            if (ImGui.selectable(s + "##fSubPS_" + s, s.equals(focusedPropSlot))) {
                                focusedPropSlot = s;
                                changed |= com.director.ui.actor.group.ActorGroupSubClipService.updateGroupPropSlot(
                                        model, sub, focusedPropSlot);
                            }
                        }
                        ImGui.endCombo();
                    }
                    ImGui.endDisabled();
                }
                Card.end();
            }
        }

        ImGui.spacing();
        ImGui.beginDisabled(readOnly || locked);
        float[] danger = UITheme.toFloatArrayPublic(UITheme.Semantic.DANGER);
        ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, danger[0], danger[1], danger[2], danger[3]);
        try {
            if (ImGui.button(Icons.DELETE + " " + subClipText("delete_btn") + "##fSubDelBtn",
                    -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                if (com.director.ui.actor.group.ActorGroupSubClipService.deleteGroupSubClip(model, sub)) {
                    com.director.ui.timeline.render.ActorGroupTimelineFolders.clearSelectedGroupSubClip();
                    changed = true;
                }
            }
        } finally {
            ImGui.popStyleColor();
        }
        ImGui.endDisabled();
        return changed;
    }
}
