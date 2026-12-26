package com.director.ui.actor;

import com.director.ui.feedback.InlineNotice;
import com.director.ui.theme.UITheme;
import com.director.actor.*;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.actor.placement.ActorPlacementController;
import com.director.ui.actor.placement.ActorPlacementController.StartResult;
import com.director.timeline.model.TimelineModel;
import imgui.ImGui;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImString;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

public final class ActorSelectorPanel {

    private static final Logger LOGGER = LoggerFactory.getLogger(ActorSelectorPanel.class);

    private final TimelineModel timelineModel;

    private boolean createPopupOpen = false;
    private String createError = "";
    private boolean editNamePopupOpen = false;
    private boolean deleteConfirmPopupOpen = false;

    private final ImString newActorName = new ImString("Actor", 256);
    private ActorType newActorType = ActorType.VILLAGER;

    private Actor editingActor = null;
    private final ImString editingActorName = new ImString("", 256);

    private Actor deletingActor = null;

    public ActorSelectorPanel(ActorRegistry actorRegistry, TimelineModel timelineModel) {
        // PRE-02: do not cache ActorRegistry — project switch swaps the manager instance.
        this.timelineModel = timelineModel;
    }

    private ActorRegistry registry() {
        return ActorRegistryManager.getInstance();
    }

    public void render() {
        renderActorList();

        ImGui.spacing();
        if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.ADD_ACTOR))) {
            openCreatePopup();
        }

        renderCreatePopup();
        renderEditNamePopup();
        renderDeleteConfirmPopup();
    }

    private void renderActorList() {
        List<Actor> actors = registry().getAllActors();

        if (actors.isEmpty()) {
            ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.NO_ACTORS));
            return;
        }

        for (Actor actor : actors) {
            ImGui.pushID(actor.getActorId().toString());

            String displayText = actor.getName() + "  (" + ActorPropertyAdapterI18n.actorTypeLabel(actor.getType()) + ")";
            if (ImGui.selectable(displayText, actor.getActorId().equals(com.director.ui.actor.selection.ActorSelectionHub.getSelectedActorId()))) {
                com.director.ui.actor.selection.ActorSelectionHub.selectActor(actor.getActorId());
            }

            if (ImGui.beginPopupContextItem("ActorContextMenu")) {
                if (ImGui.menuItem(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.EDIT_NAME))) {
                    openEditActorNamePopup(actor);
                }
                if (ImGui.menuItem(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.DELETE))) {
                    openDeleteActorConfirmPopup(actor);
                }
                ImGui.endPopup();
            }

            ImGui.popID();
        }
    }

    private void openCreatePopup() {
        newActorName.set("Actor");
        newActorType = ActorType.VILLAGER;
        createError = "";
        createPopupOpen = true;
        ImGui.openPopup(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.POPUP_CREATE));
    }

    private void renderCreatePopup() {
        if (!createPopupOpen) {
            return;
        }

        String popupCreate = ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.POPUP_CREATE);
        ImGui.setNextWindowSize(420f, 0f, imgui.flag.ImGuiCond.Appearing);
        ImGui.setNextWindowSizeConstraints(380f, 160f, 720f, 480f);
        if (ImGui.beginPopupModal(popupCreate)) {
            ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.NAME_LABEL));
            ImGui.sameLine();
            ImGui.setNextItemWidth(-1f);
            ImGui.inputText("##ActorName", newActorName);

            ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.TYPE_LABEL));
            ImGui.sameLine();
            ImGui.setNextItemWidth(-1f);
            renderActorTypeCombo();

            ImGui.pushTextWrapPos(ImGui.getCursorPosX() + Math.max(280f, ImGui.getContentRegionAvailX()));
            ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.PLACE_HINT));
            ImGui.popTextWrapPos();
            if (!createError.isEmpty()) {
                InlineNotice.draw(InlineNotice.Level.ERROR, createError);
            }

            ImGui.separator();

            float buttonW = 120f;
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.CREATE), buttonW, 0f)) {
                StartResult result = createActorAndTrack();
                if (result.success()) {
                    createError = "";
                    ImGui.closeCurrentPopup();
                    createPopupOpen = false;
                } else {
                    createError = ActorPropertyAdapterI18n.tr(result.failure().translationKey());
                }
            }

            ImGui.sameLine();

            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.CANCEL), buttonW, 0f)) {
                ImGui.closeCurrentPopup();
                createPopupOpen = false;
            }

            ImGui.endPopup();
        }
    }

    private void renderActorTypeCombo() {
        String currentTypeName = ActorPropertyAdapterI18n.actorTypeLabel(newActorType);
        String[] typeLabels = ActorPropertyAdapterI18n.actorTypeLabels();
        if (ImGui.beginCombo("##ActorType", currentTypeName)) {
            ActorType[] types = ActorType.values();
            for (int i = 0; i < types.length; i++) {
                ActorType type = types[i];
                boolean selected = (type == newActorType);
                if (ImGui.selectable(typeLabels[i], selected)) {
                    newActorType = type;
                }
                if (selected) {
                    ImGui.setItemDefaultFocus();
                }
            }
            ImGui.endCombo();
        }
    }

    private StartResult createActorAndTrack() {
        String actorName = newActorName.get();
        if (actorName == null || actorName.trim().isEmpty()) {
            actorName = "Actor";
        }

        ActorPlacementController placementController = ActorPlacementController.getInstance();
        StartResult result = placementController.startPlacement(actorName.trim(), newActorType);
        if (result.success()) {
            LOGGER.info("[ActorSelector] Start placement: {} ({})", actorName, newActorType);
        }
        return result;
    }

    private void openEditActorNamePopup(Actor actor) {
        editingActor = actor;
        editingActorName.set(actor.getName());
        editNamePopupOpen = true;
        ImGui.openPopup(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.POPUP_EDIT_NAME));
    }

    private void renderEditNamePopup() {
        if (!editNamePopupOpen || editingActor == null) {
            return;
        }

        ImGui.setNextWindowSizeConstraints(UITheme.scaled(340f), 0f, UITheme.scaled(520f), Float.MAX_VALUE);
        if (ImGui.beginPopupModal(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.POPUP_EDIT_NAME), ImGuiWindowFlags.AlwaysAutoResize)) {
            ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.ACTOR_NAME_LABEL));
            ImGui.sameLine();
            ImGui.inputText("##EditActorName", editingActorName);

            ImGui.separator();

            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.SAVE))) {
                String newName = editingActorName.get();
                if (newName != null && !newName.trim().isEmpty()) {
                    ActorPropertyEditing.rename(timelineModel, editingActor, newName);
                    LOGGER.info("[ActorSelector] 已更新 Actor 名称: {}", newName);
                }
                ImGui.closeCurrentPopup();
                editNamePopupOpen = false;
                editingActor = null;
            }

            ImGui.sameLine();

            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.CANCEL))) {
                ImGui.closeCurrentPopup();
                editNamePopupOpen = false;
                editingActor = null;
            }

            ImGui.endPopup();
        }
    }

    private void openDeleteActorConfirmPopup(Actor actor) {
        deletingActor = actor;
        deleteConfirmPopupOpen = true;
        ImGui.openPopup(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.POPUP_DELETE));
    }

    private void renderDeleteConfirmPopup() {
        if (!deleteConfirmPopupOpen || deletingActor == null) {
            return;
        }

        ImGui.setNextWindowSizeConstraints(UITheme.scaled(360f), 0f, UITheme.scaled(560f), Float.MAX_VALUE);
        if (ImGui.beginPopupModal(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.POPUP_DELETE), ImGuiWindowFlags.AlwaysAutoResize)) {
            ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.DELETE_CONFIRM));
            ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.DELETE_NAME_FMT, deletingActor.getName()));
            ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.DELETE_TYPE_FMT,
                    ActorPropertyAdapterI18n.actorTypeLabel(deletingActor.getType())));
            InlineNotice.draw(InlineNotice.Level.ERROR,
                    ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Selector.DELETE_WARNING));

            ImGui.separator();

            float modalBtnW = UITheme.scaled(100f);
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.DELETE), modalBtnW, 0)) {
                deleteActor(deletingActor);
                ImGui.closeCurrentPopup();
                deleteConfirmPopupOpen = false;
                deletingActor = null;
            }

            ImGui.sameLine();

            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.CANCEL), modalBtnW, 0)) {
                ImGui.closeCurrentPopup();
                deleteConfirmPopupOpen = false;
                deletingActor = null;
            }

            ImGui.endPopup();
        }
    }

    private void deleteActor(Actor actor) {
        if (actor != null) ActorDeletionService.delete(timelineModel, registry(), actor.getActorId());
    }

    private void updateActorTrackDisplayName(Actor actor) {
        if (actor == null || timelineModel == null) {
            return;
        }

        for (com.director.timeline.model.TimelineTrack track : timelineModel.getAllTracks()) {
            if (track.getType() == com.director.timeline.model.TrackType.ACTOR) {
                com.director.timeline.model.entity.ActorTrack actorTrack = track.getActorTrackPayload();
                if (actorTrack != null) {
                    com.director.actor.ActorRef ref = actorTrack.getActorRef();
                    if (ref != null && actor.getActorId().equals(ref.getActorId())) {
                        actorTrack.setDisplayName(actor.getName());
                        track.setName(actor.getName());
                    }
                }
            }
        }
    }
}
